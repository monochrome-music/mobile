use crate::covers::Covers;
use crate::error::{CoreError, Result};
use crate::messages::CoreMessage;
use crate::http::Ctx;
use crate::library::Library;
use crate::listener::CoreListener;
use crate::models::{StreamQuality, Track};
use crate::podcasts::is_episode_id;
use crate::rt::{now_ms, spawn};
use crate::session::Session;
use crate::store::Store;
use crate::streams::{parse_head, StreamInfo, Streams};
use serde::{Deserialize, Serialize};
use std::collections::{HashMap, HashSet};
use std::io::Read;
use std::path::{Path, PathBuf};
use std::sync::{Arc, Mutex};
use std::time::Duration;
use tokio::io::AsyncWriteExt;
use tokio::sync::Semaphore;
use tokio::task::AbortHandle;

const MAX_ACTIVE: usize = 2;
const ATTEMPTS: u32 = 4;
const PROGRESS_INTERVAL_MS: i64 = 250;
const COVER_TIMEOUT: Duration = Duration::from_secs(15);
const LOSSLESS_RETRY: Duration = Duration::from_secs(3);

#[derive(Debug, Clone, Copy, Default, PartialEq, Eq, Serialize, Deserialize, uniffi::Enum)]
#[serde(rename_all = "lowercase")]
pub enum DownloadState {
    #[default]
    Queued,
    Downloading,
    Completed,
    Failed,
}

#[derive(Debug, Clone, PartialEq, Serialize, Deserialize, uniffi::Record)]
#[serde(rename_all = "camelCase")]
pub struct DownloadItem {
    pub track: Track,
    pub quality: StreamQuality,
    #[serde(default)]
    pub state: DownloadState,
    #[serde(default, skip_serializing_if = "Option::is_none")]
    pub file: Option<String>,
    #[serde(default, skip_serializing_if = "Option::is_none")]
    pub uri: Option<String>,
    #[serde(skip)]
    pub path: Option<String>,
    #[serde(default)]
    pub format: String,
    #[serde(default)]
    pub lossless: bool,
    #[serde(default, skip_serializing_if = "Option::is_none")]
    pub bitrate: Option<i32>,
    #[serde(default)]
    pub bytes: i64,
    #[serde(default)]
    pub total: i64,
    #[serde(default, skip_serializing_if = "Option::is_none")]
    pub error: Option<String>,
    #[serde(default)]
    pub added_at: i64,
    #[serde(default)]
    pub completed_at: i64,
}

#[derive(Debug, Clone, Default, PartialEq, Serialize, Deserialize, uniffi::Record)]
#[serde(rename_all = "camelCase")]
pub struct DownloadSettings {
    #[serde(default, skip_serializing_if = "Option::is_none")]
    pub quality: Option<StreamQuality>,
    #[serde(default)]
    pub liked: bool,
    #[serde(default, skip_serializing_if = "Option::is_none")]
    pub folder: Option<String>,
}

#[derive(Debug, Clone, PartialEq, uniffi::Record)]
pub struct DownloadsState {
    pub items: Vec<DownloadItem>,
    pub settings: DownloadSettings,
    pub total_bytes: i64,
    pub completed: i32,
    pub pending: i32,
    pub failed: i32,
}

#[derive(Debug, Clone, PartialEq, uniffi::Record)]
pub struct DownloadProgress {
    pub track_id: String,
    pub bytes: i64,
    pub total: i64,
}

#[derive(Debug, Clone, Default, PartialEq, uniffi::Record)]
pub struct DownloadSummary {
    pub total: i32,
    pub completed: i32,
    pub pending: i32,
    pub failed: i32,
}

#[derive(Debug, Clone, Default, PartialEq, Serialize, Deserialize)]
struct Index {
    #[serde(default)]
    items: Vec<DownloadItem>,
    #[serde(default)]
    settings: DownloadSettings,
}

pub(crate) struct DownloadIndex {
    store: Store<Index>,
    dir: PathBuf,
}

fn file_stem(id: &str) -> String {
    id.chars().map(|c| if c.is_ascii_alphanumeric() || c == '-' || c == '_' { c } else { '_' }).collect()
}

fn extension(head: &[u8], format: &str) -> String {
    match parse_head(head).map(|p| p.codec) {
        Some(c) if c == "flac" => "flac".into(),
        Some(c) if c == "aac" => "m4a".into(),
        Some(c) if c == "mp3" || c == "ogg" => c,
        _ => {
            let f = format.to_ascii_lowercase();
            if !f.is_empty() && f.len() <= 5 && f.chars().all(|c| c.is_ascii_alphanumeric()) && f != "audio" {
                f
            } else {
                "bin".into()
            }
        }
    }
}

fn is_manifest(head: &[u8]) -> bool {
    let t = String::from_utf8_lossy(&head[..head.len().min(64)]).trim_start().to_ascii_lowercase();
    t.starts_with("<?xml") || t.starts_with("<mpd") || t.starts_with("#extm3u")
}

fn summarize<'a>(items: impl Iterator<Item = &'a DownloadItem>) -> DownloadSummary {
    let mut s = DownloadSummary::default();
    for i in items {
        s.total += 1;
        match i.state {
            DownloadState::Completed => s.completed += 1,
            DownloadState::Failed => s.failed += 1,
            _ => s.pending += 1,
        }
    }
    s
}

impl DownloadIndex {
    pub fn new(data_dir: &Path) -> Self {
        let dir = data_dir.join("downloads");
        let _ = std::fs::create_dir_all(&dir);
        DownloadIndex { store: Store::load(data_dir.join("downloads.json"), Duration::from_millis(300)), dir }
    }

    fn with_path(&self, mut i: DownloadItem) -> DownloadItem {
        i.path = (i.state == DownloadState::Completed)
            .then(|| i.uri.clone().or_else(|| i.file.as_ref().map(|f| self.dir.join(f).to_string_lossy().into_owned())))
            .flatten();
        i
    }

    fn get(&self, id: &str) -> Option<DownloadItem> {
        self.store.get().items.iter().find(|i| i.track.id == id).cloned()
    }

    pub fn local(&self, id: &str) -> Option<(String, DownloadItem)> {
        let item = self.get(id).filter(|i| i.state == DownloadState::Completed)?;
        if let Some(uri) = item.uri.clone() {
            return Some((uri, item));
        }
        let path = self.dir.join(item.file.as_ref()?);
        path.is_file().then(|| (path.to_string_lossy().into_owned(), item))
    }

    pub fn local_info(&self, id: &str) -> Option<StreamInfo> {
        let (loc, item) = self.local(id)?;
        let url = if item.uri.is_some() { loc } else { url::Url::from_file_path(&loc).ok()?.to_string() };
        Some(StreamInfo {
            url,
            format: item.format,
            source: "download".into(),
            lossless: item.lossless,
            bitrate: item.bitrate,
            quality: item.quality.param().into(),
            excluded: 0,
            resolved_at: now_ms(),
        })
    }

    fn part(&self, id: &str) -> PathBuf {
        self.dir.join(format!("{}.part", file_stem(id)))
    }

    fn remove_files(&self, item: &DownloadItem) {
        if let Some(f) = &item.file {
            let _ = std::fs::remove_file(self.dir.join(f));
        }
        let _ = std::fs::remove_file(self.part(&item.track.id));
    }

    pub(crate) fn items(&self) -> Vec<DownloadItem> {
        self.store.get().items.clone()
    }

    pub(crate) fn observe_items(&self, f: impl Fn(&[DownloadItem], &[DownloadItem]) + Send + Sync + 'static) {
        self.store.observe(Box::new(move |a, b| f(&a.items, &b.items)));
    }
}

struct Done {
    file: String,
    format: String,
    lossless: bool,
    bitrate: Option<i32>,
    bytes: i64,
}

#[derive(uniffi::Object)]
pub struct Downloads {
    ctx: Arc<Ctx>,
    session: Arc<Session>,
    streams: Arc<Streams>,
    library: Arc<Library>,
    listener: Arc<dyn CoreListener>,
    index: Arc<DownloadIndex>,
    covers: Covers,
    slots: Arc<Semaphore>,
    tasks: Mutex<HashMap<String, (u64, AbortHandle)>>,
    progress: Mutex<HashMap<String, (i64, i64, i64)>>,
    generation: std::sync::atomic::AtomicU64,
}

impl Downloads {
    pub(crate) fn new(
        ctx: Arc<Ctx>,
        session: Arc<Session>,
        streams: Arc<Streams>,
        library: Arc<Library>,
        index: Arc<DownloadIndex>,
        listener: Arc<dyn CoreListener>,
    ) -> Arc<Self> {
        let covers = Covers::new(&index.dir);
        let d = Arc::new(Downloads {
            ctx,
            session,
            streams,
            library: library.clone(),
            listener,
            index,
            covers,
            slots: Arc::new(Semaphore::new(MAX_ACTIVE)),
            tasks: Mutex::default(),
            progress: Mutex::default(),
            generation: Default::default(),
        });
        let weak = Arc::downgrade(&d);
        library.store.observe(Box::new(move |a, b| {
            if a.liked == b.liked {
                return;
            }
            let Some(d) = weak.upgrade() else { return };
            if !d.index.store.get().settings.liked {
                return;
            }
            let known: HashSet<&str> = a.liked.iter().map(|t| t.track.id.as_str()).collect();
            let added: Vec<Track> = b.liked.iter().filter(|t| !known.contains(t.track.id.as_str())).map(|t| t.track.clone()).collect();
            if !added.is_empty() {
                d.enqueue(added);
            }
        }));
        let me = d.clone();
        spawn(async move {
            let mut ids: Vec<(i64, String)> = vec![];
            me.edit(|idx| {
                let mut changed = false;
                for i in idx.items.iter_mut() {
                    if i.state == DownloadState::Downloading {
                        i.state = DownloadState::Queued;
                        changed = true;
                    }
                    if i.state == DownloadState::Queued {
                        ids.push((i.added_at, i.track.id.clone()));
                    }
                }
                changed
            });
            ids.sort_by_key(|(at, _)| *at);
            for (_, id) in ids {
                me.start(id);
            }
            me.covers.backfill(&me.ctx, &me.index).await;
        });
        d
    }

    fn edit(&self, f: impl FnOnce(&mut Index) -> bool) {
        let changed = self.index.store.update(|cur| {
            let mut n = cur.clone();
            f(&mut n).then_some(n)
        });
        if changed {
            self.notify();
        }
    }

    fn notify(&self) {
        self.listener.on_downloads(self.snapshot(), self.index.store.snapshot().1);
    }

    fn snapshot(&self) -> DownloadsState {
        let idx = self.index.store.get();
        let progress = self.progress.lock().unwrap().clone();
        let items: Vec<DownloadItem> = idx
            .items
            .iter()
            .cloned()
            .map(|mut i| {
                if let Some((b, t, _)) = progress.get(&i.track.id) {
                    if i.state == DownloadState::Downloading {
                        i.bytes = *b;
                        i.total = *t;
                    }
                }
                self.index.with_path(i)
            })
            .collect();
        let s = summarize(items.iter());
        DownloadsState {
            total_bytes: items.iter().filter(|i| i.state == DownloadState::Completed).map(|i| i.bytes).sum(),
            settings: idx.settings.clone(),
            completed: s.completed,
            pending: s.pending,
            failed: s.failed,
            items,
        }
    }

    fn update_item(&self, id: &str, f: impl FnOnce(&mut DownloadItem)) {
        self.edit(|idx| match idx.items.iter_mut().find(|i| i.track.id == id) {
            Some(i) => {
                f(i);
                true
            }
            None => false,
        })
    }

    fn effective_quality(&self) -> StreamQuality {
        self.index.store.get().settings.quality.unwrap_or_else(|| self.library.get().quality)
    }

    fn enqueue(self: &Arc<Self>, tracks: Vec<Track>) {
        let quality = self.effective_quality();
        let mut start = vec![];
        self.edit(|idx| {
            let now = now_ms();
            let mut fresh = vec![];
            for t in tracks {
                if !t.playable || fresh.iter().any(|i: &DownloadItem| i.track.id == t.id) {
                    continue;
                }
                match idx.items.iter_mut().find(|i| i.track.id == t.id) {
                    Some(i) if i.state == DownloadState::Failed => {
                        i.state = DownloadState::Queued;
                        i.quality = quality;
                        i.error = None;
                        start.push(t.id.clone());
                    }
                    Some(_) => {}
                    None => {
                        start.push(t.id.clone());
                        fresh.push(DownloadItem {
                            track: t,
                            quality,
                            state: DownloadState::Queued,
                            file: None,
                            uri: None,
                            path: None,
                            format: String::new(),
                            lossless: false,
                            bitrate: None,
                            bytes: 0,
                            total: 0,
                            error: None,
                            added_at: now,
                            completed_at: 0,
                        });
                    }
                }
            }
            let changed = !start.is_empty();
            idx.items.splice(0..0, fresh);
            changed
        });
        for id in start {
            self.start(id);
        }
    }

    fn start(self: &Arc<Self>, id: String) {
        let generation = self.generation.fetch_add(1, std::sync::atomic::Ordering::Relaxed);
        let mut tasks = self.tasks.lock().unwrap();
        if tasks.contains_key(&id) {
            return;
        }
        let me = self.clone();
        let key = id.clone();
        let handle = spawn(async move {
            let permit = me.slots.clone().acquire_owned().await;
            if permit.is_ok() {
                me.run_item(&key).await;
            }
            let mut t = me.tasks.lock().unwrap();
            if t.get(&key).is_some_and(|(g, _)| *g == generation) {
                t.remove(&key);
            }
        });
        tasks.insert(id, (generation, handle.abort_handle()));
    }

    fn stop(&self, id: &str) {
        if let Some((_, h)) = self.tasks.lock().unwrap().remove(id) {
            h.abort();
        }
        self.progress.lock().unwrap().remove(id);
    }

    async fn run_item(&self, id: &str) {
        let Some(item) = self.index.get(id) else { return };
        if item.state == DownloadState::Completed {
            return;
        }
        self.update_item(id, |i| {
            i.state = DownloadState::Downloading;
            i.error = None;
        });
        let mut error = String::new();
        for attempt in 0..ATTEMPTS {
            if attempt > 0 {
                tokio::time::sleep(Duration::from_secs(2u64.pow(attempt))).await;
            }
            match self.fetch(&item).await {
                Ok(done) => {
                    if let Some(url) = item.track.artwork.as_deref().filter(|u| u.starts_with("http")) {
                        let _ = tokio::time::timeout(COVER_TIMEOUT, self.covers.save(&self.ctx, url)).await;
                    }
                    self.progress.lock().unwrap().remove(id);
                    self.update_item(id, |i| {
                        i.state = DownloadState::Completed;
                        i.file = Some(done.file);
                        i.format = done.format;
                        i.lossless = done.lossless;
                        i.bitrate = done.bitrate;
                        i.bytes = done.bytes;
                        i.total = done.bytes;
                        i.completed_at = now_ms();
                    });
                    return;
                }
                Err(e) => {
                    error = e.to_string();
                    if matches!(e, CoreError::Api { code: 404 | 451, .. } | CoreError::Malformed(_)) {
                        break;
                    }
                }
            }
        }
        self.progress.lock().unwrap().remove(id);
        self.update_item(id, |i| {
            i.state = DownloadState::Failed;
            i.error = Some(error);
        });
    }

    fn report_progress(&self, id: &str, bytes: i64, total: i64, force: bool) {
        let now = now_ms();
        {
            let mut p = self.progress.lock().unwrap();
            let last = p.get(id).map(|e| e.2).unwrap_or(0);
            let emit = force || now - last >= PROGRESS_INTERVAL_MS;
            p.insert(id.to_string(), (bytes, total, if emit { now } else { last }));
            if !emit {
                return;
            }
        }
        self.listener.on_download_progress(DownloadProgress { track_id: id.to_string(), bytes, total });
    }

    async fn resolve(&self, id: &str, quality: StreamQuality) -> Result<StreamInfo> {
        let info = self.streams.resolve_remote(id, quality.param()).await?;
        if quality != StreamQuality::Lossless || info.lossless || is_episode_id(id) {
            return Ok(info);
        }
        tokio::time::sleep(LOSSLESS_RETRY).await;
        self.streams.forget_quality(id, quality.param());
        Ok(self.streams.resolve_remote(id, quality.param()).await.unwrap_or(info))
    }

    async fn fetch(&self, item: &DownloadItem) -> Result<Done> {
        let id = item.track.id.as_str();
        let info = self.resolve(id, item.quality).await?;
        let part = self.index.part(id);
        let mut have = tokio::fs::metadata(&part).await.map(|m| m.len() as i64).unwrap_or(0);
        let expected = self.index.get(id).map(|i| i.total).unwrap_or(0);
        let mut req = self.ctx.http.get(&info.url);
        if have > 0 {
            req = req.header("Range", format!("bytes={have}-"));
        }
        let mut res = req.send().await?;
        let code = res.status().as_u16();
        if code == 416 {
            let _ = tokio::fs::remove_file(&part).await;
            return Err(CoreError::msg(CoreMessage::DownloadRestarted));
        }
        if !res.status().is_success() {
            self.streams.forget_inner(id);
            if code == 401 {
                self.session.invalidate();
            }
            return Err(CoreError::api(code, CoreMessage::DownloadFailed { code }));
        }
        let append = code == 206 && have > 0;
        if append && !continues(have, expected, res.content_length(), res.headers().get("content-range").and_then(|h| h.to_str().ok())) {
            let _ = tokio::fs::remove_file(&part).await;
            return Err(CoreError::msg(CoreMessage::DownloadRestarted));
        }
        if !append {
            have = 0;
        }
        let total = res.content_length().map(|l| l as i64 + have).unwrap_or(0);
        let mut f = tokio::fs::OpenOptions::new().create(true).write(true).append(append).truncate(!append).open(&part).await.map_err(io)?;
        if total != expected {
            self.update_item(id, |i| i.total = total);
        }
        self.report_progress(id, have, total, true);
        while let Some(chunk) = res.chunk().await? {
            f.write_all(&chunk).await.map_err(io)?;
            have += chunk.len() as i64;
            self.report_progress(id, have, total, false);
        }
        f.flush().await.map_err(io)?;
        f.sync_all().await.map_err(io)?;
        drop(f);
        if total > 0 && have < total {
            return Err(CoreError::msg(CoreMessage::DownloadInterrupted));
        }
        let mut head = [0u8; 64];
        let n = std::fs::File::open(&part).and_then(|mut h| h.read(&mut head)).map_err(io)?;
        let head = &head[..n];
        if have == 0 || is_manifest(head) {
            let _ = tokio::fs::remove_file(&part).await;
            return Err(CoreError::Malformed(CoreMessage::DownloadUnsupported.into()));
        }
        let ext = extension(head, &info.format);
        let file = format!("{}.{ext}", file_stem(id));
        tokio::fs::rename(&part, self.index.dir.join(&file)).await.map_err(io)?;
        self.report_progress(id, have, have, true);
        let probe = parse_head(head);
        Ok(Done {
            file,
            format: if ext == "bin" { info.format.clone() } else { ext },
            lossless: probe.as_ref().map(|p| p.lossless).unwrap_or(info.lossless),
            bitrate: info.bitrate,
            bytes: have,
        })
    }
}

fn continues(have: i64, expected: i64, length: Option<u64>, range: Option<&str>) -> bool {
    let full = range.and_then(|r| r.rsplit('/').next()).and_then(|t| t.trim().parse::<i64>().ok()).or_else(|| length.map(|l| l as i64 + have));
    expected > 0 && full == Some(expected)
}

fn io(e: std::io::Error) -> CoreError {
    CoreError::Internal(e.to_string())
}

#[uniffi::export]
impl Downloads {
    pub fn state(&self) -> DownloadsState {
        self.snapshot()
    }

    pub fn revision(&self) -> u64 {
        self.index.store.snapshot().1
    }

    pub fn item(&self, track_id: String) -> Option<DownloadItem> {
        self.index.get(&track_id).map(|i| self.index.with_path(i))
    }

    pub fn local_path(&self, track_id: String) -> Option<String> {
        self.index.local(&track_id).map(|(p, _)| p)
    }

    pub fn artwork_path(&self, url: String) -> Option<String> {
        self.covers.path(&url)
    }

    pub fn is_downloaded(&self, track_id: String) -> bool {
        self.index.local(&track_id).is_some()
    }

    pub fn summary(&self, track_ids: Vec<String>) -> DownloadSummary {
        let idx = self.index.store.get();
        let by_id: HashMap<&str, &DownloadItem> = idx.items.iter().map(|i| (i.track.id.as_str(), i)).collect();
        let mut s = summarize(track_ids.iter().filter_map(|id| by_id.get(id.as_str()).copied()));
        s.total = track_ids.len() as i32;
        s
    }

    pub fn total_bytes(&self) -> i64 {
        self.snapshot().total_bytes
    }

    pub fn download(self: Arc<Self>, tracks: Vec<Track>) {
        self.enqueue(tracks)
    }

    pub fn retry_failed(self: Arc<Self>) {
        let failed: Vec<Track> = self.index.store.get().items.iter().filter(|i| i.state == DownloadState::Failed).map(|i| i.track.clone()).collect();
        self.enqueue(failed)
    }

    pub fn cancel(&self, track_ids: Vec<String>) {
        let ids: HashSet<String> = track_ids.into_iter().collect();
        for id in &ids {
            self.stop(id);
        }
        let mut gone = vec![];
        self.edit(|idx| {
            let before = idx.items.len();
            idx.items.retain(|i| {
                let drop = ids.contains(&i.track.id) && i.state != DownloadState::Completed;
                if drop {
                    gone.push(i.clone());
                }
                !drop
            });
            idx.items.len() != before
        });
        for i in gone {
            self.index.remove_files(&i);
        }
    }

    pub fn remove(&self, track_ids: Vec<String>) {
        let ids: HashSet<String> = track_ids.into_iter().collect();
        for id in &ids {
            self.stop(id);
        }
        let mut gone = vec![];
        self.edit(|idx| {
            let before = idx.items.len();
            idx.items.retain(|i| {
                let drop = ids.contains(&i.track.id);
                if drop {
                    gone.push(i.clone());
                }
                !drop
            });
            idx.items.len() != before
        });
        for i in gone {
            self.index.remove_files(&i);
        }
        self.covers.prune(&self.index);
    }

    pub fn remove_all(&self) {
        let ids: Vec<String> = self.tasks.lock().unwrap().keys().cloned().collect();
        for id in ids {
            self.stop(&id);
        }
        self.edit(|idx| {
            let changed = !idx.items.is_empty();
            idx.items.clear();
            changed
        });
        if let Ok(entries) = std::fs::read_dir(&self.index.dir) {
            for e in entries.flatten() {
                if e.path().is_file() {
                    let _ = std::fs::remove_file(e.path());
                }
            }
        }
        self.covers.prune(&self.index);
    }

    pub fn set_folder(&self, folder: Option<String>) {
        let folder = folder.filter(|f| !f.is_empty());
        self.edit(|idx| {
            let changed = idx.settings.folder != folder;
            idx.settings.folder = folder;
            changed
        })
    }

    pub fn relocate(&self, track_id: String, uri: String) -> bool {
        let mut old = None;
        self.edit(|idx| {
            let Some(i) = idx.items.iter_mut().find(|i| i.track.id == track_id && i.state == DownloadState::Completed && i.uri.is_none()) else {
                return false;
            };
            old = Some(i.clone());
            i.uri = Some(uri);
            i.file = None;
            true
        });
        if let Some(i) = &old {
            self.index.remove_files(i);
        }
        old.is_some()
    }

    pub fn set_quality(&self, quality: Option<StreamQuality>) {
        self.edit(|idx| {
            let changed = idx.settings.quality != quality;
            idx.settings.quality = quality;
            changed
        })
    }

    pub fn set_download_liked(self: Arc<Self>, on: bool) {
        self.edit(|idx| {
            let changed = idx.settings.liked != on;
            idx.settings.liked = on;
            changed
        });
        if on {
            let liked: Vec<Track> = self.library.get().liked.iter().map(|t| t.track.clone()).collect();
            self.enqueue(liked);
        }
    }
}

#[cfg(test)]
mod tests {
    use super::*;

    fn item(id: &str, state: DownloadState) -> DownloadItem {
        DownloadItem {
            track: Track {
                id: id.into(),
                title: "T".into(),
                artists: vec![],
                album_id: None,
                album_title: None,
                artwork: None,
                duration_ms: 0,
                explicit: false,
                track_number: None,
                disc_number: None,
                playable: true,
                isrc: None,
            },
            quality: StreamQuality::Lossless,
            state,
            file: Some(format!("{id}.flac")),
            uri: None,
            path: Some("/abs".into()),
            format: "flac".into(),
            lossless: true,
            bitrate: None,
            bytes: 10,
            total: 10,
            error: None,
            added_at: 1,
            completed_at: 2,
        }
    }

    #[test]
    fn helpers() {
        assert_eq!(file_stem("12/3:a"), "12_3_a");
        assert_eq!(extension(b"fLaC\0\0\0\x22\0\0\0\0\0\0\0\0\0\0\x0a\xc4\x42\xf0", "x"), "flac");
        assert_eq!(extension(b"ID3\x04", "audio"), "mp3");
        assert_eq!(extension(b"\0\0\0\x20ftypM4A ", "audio"), "m4a");
        assert_eq!(extension(b"????", "opus"), "opus");
        assert_eq!(extension(b"????", "audio"), "bin");
        assert!(is_manifest(b"  <?xml version"));
        assert!(!is_manifest(b"fLaC"));
        let s = summarize([item("1", DownloadState::Completed), item("2", DownloadState::Queued), item("3", DownloadState::Failed)].iter());
        assert_eq!(s, DownloadSummary { total: 3, completed: 1, pending: 1, failed: 1 });
    }

    #[test]
    fn resume_only_same_file() {
        assert!(continues(10, 100, Some(90), Some("bytes 10-99/100")));
        assert!(continues(10, 100, Some(90), None));
        assert!(!continues(10, 100, Some(40), Some("bytes 10-49/50")));
        assert!(!continues(10, 0, Some(90), Some("bytes 10-99/100")));
        assert!(!continues(10, 100, None, Some("bytes 10-99/*")));
    }

    #[test]
    fn index_shape_and_local() {
        let dir = std::env::temp_dir().join(format!("mono-dl-{}", uuid::Uuid::new_v4()));
        let json = serde_json::to_string(&item("7", DownloadState::Completed)).unwrap();
        assert!(!json.contains("/abs"));
        assert!(json.contains(r#""state":"completed""#));
        let idx = DownloadIndex::new(&dir);
        idx.store.update(|_| Some(Index { items: vec![item("7", DownloadState::Completed), item("8", DownloadState::Queued)], ..Default::default() }));
        assert!(idx.local("7").is_none());
        std::fs::write(idx.dir.join("7.flac"), b"fLaC").unwrap();
        let info = idx.local_info("7").unwrap();
        assert!(info.url.starts_with("file://") && info.url.ends_with("/downloads/7.flac"));
        assert_eq!((info.source.as_str(), info.quality.as_str(), info.lossless), ("download", "lossless", true));
        assert!(idx.local("8").is_none());
        assert_eq!(idx.with_path(item("8", DownloadState::Queued)).path, None);
        let _ = std::fs::remove_file(idx.dir.join("7.flac"));
        let mut ext = item("9", DownloadState::Completed);
        ext.uri = Some("content://tree/9.flac".into());
        ext.file = None;
        idx.store.update(|_| Some(Index { items: vec![ext.clone()], ..Default::default() }));
        assert_eq!(idx.local_info("9").unwrap().url, "content://tree/9.flac");
        assert_eq!(idx.with_path(ext).path.as_deref(), Some("content://tree/9.flac"));
        assert!(serde_json::to_string(&idx.items()[0]).unwrap().contains(r#""uri":"content://tree/9.flac""#));
    }
}
