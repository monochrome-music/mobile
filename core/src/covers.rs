use crate::downloads::{DownloadIndex, DownloadState};
use crate::http::Ctx;
use futures::StreamExt;
use std::collections::HashSet;
use std::path::{Path, PathBuf};
use std::sync::atomic::{AtomicBool, Ordering};
use std::sync::{Arc, Mutex};
use std::time::Duration;

const PARALLEL: usize = 3;
const MAX_BYTES: usize = 8 << 20;
const RETRY_AFTER_S: [u64; 5] = [0, 30, 120, 600, 1800];

pub(crate) struct Covers {
    dir: PathBuf,
    known: Mutex<HashSet<String>>,
    busy: AtomicBool,
}

struct Busy<'a>(&'a AtomicBool);

impl Drop for Busy<'_> {
    fn drop(&mut self) {
        self.0.store(false, Ordering::Release);
    }
}

fn name_of(url: &str) -> String {
    let fnv = |seed: u64| url.bytes().fold(seed, |h, b| (h ^ b as u64).wrapping_mul(0x100_0000_01b3));
    format!("{:016x}{:016x}", fnv(0xcbf2_9ce4_8422_2325), fnv(0x9e37_79b9_7f4a_7c15))
}

pub(crate) fn is_image(b: &[u8]) -> bool {
    b.starts_with(&[0xff, 0xd8, 0xff]) || b.starts_with(b"\x89PNG") || b.starts_with(b"GIF8") || (b.len() > 12 && &b[..4] == b"RIFF" && &b[8..12] == b"WEBP") || (b.len() > 12 && &b[4..8] == b"ftyp")
}

fn wanted(index: &DownloadIndex) -> Vec<String> {
    let mut seen = HashSet::new();
    index
        .items()
        .into_iter()
        .filter(|i| i.state == DownloadState::Completed)
        .filter_map(|i| i.track.artwork)
        .filter(|u| u.starts_with("http") && seen.insert(u.clone()))
        .collect()
}

impl Covers {
    pub fn new(downloads: &Path) -> Self {
        let dir = downloads.join("art");
        let _ = std::fs::create_dir_all(&dir);
        let known = std::fs::read_dir(&dir)
            .map(|d| d.flatten().filter_map(|e| e.file_name().into_string().ok()).filter(|n| !n.ends_with(".part")).collect())
            .unwrap_or_default();
        Covers { dir, known: Mutex::new(known), busy: AtomicBool::new(false) }
    }

    pub fn path(&self, url: &str) -> Option<String> {
        let name = name_of(url);
        let hit = self.known.lock().unwrap().contains(&name);
        hit.then(|| self.dir.join(name).to_string_lossy().into_owned())
    }

    pub async fn save(&self, ctx: &Ctx, url: &str) -> bool {
        if self.path(url).is_some() {
            return true;
        }
        let Ok(res) = ctx.http.get(url).send().await else { return false };
        if !res.status().is_success() || res.content_length().is_some_and(|l| l as usize > MAX_BYTES) {
            return false;
        }
        let Ok(body) = res.bytes().await else { return false };
        self.store(url, &body)
    }

    fn store(&self, url: &str, body: &[u8]) -> bool {
        if body.len() > MAX_BYTES || !is_image(body) {
            return false;
        }
        let name = name_of(url);
        let part = self.dir.join(format!("{name}.{}.part", uuid::Uuid::new_v4()));
        if std::fs::write(&part, body).is_err() || std::fs::rename(&part, self.dir.join(&name)).is_err() {
            let _ = std::fs::remove_file(&part);
            return false;
        }
        self.known.lock().unwrap().insert(name);
        true
    }

    pub async fn backfill(&self, ctx: &Arc<Ctx>, index: &DownloadIndex) {
        if self.busy.swap(true, Ordering::AcqRel) {
            return;
        }
        let _busy = Busy(&self.busy);
        self.prune(index);
        for wait in RETRY_AFTER_S {
            tokio::time::sleep(Duration::from_secs(wait)).await;
            let missing: Vec<String> = wanted(index).into_iter().filter(|u| self.path(u).is_none()).collect();
            if missing.is_empty() {
                return;
            }
            futures::stream::iter(missing).for_each_concurrent(PARALLEL, |u| async move {
                self.save(ctx, &u).await;
            })
            .await;
        }
    }

    pub fn prune(&self, index: &DownloadIndex) {
        let keep: HashSet<String> = index.items().into_iter().filter_map(|i| i.track.artwork).map(|u| name_of(&u)).collect();
        self.known.lock().unwrap().retain(|n| {
            let kept = keep.contains(n);
            if !kept {
                let _ = std::fs::remove_file(self.dir.join(n));
            }
            kept
        });
    }
}

#[cfg(test)]
mod tests {
    use super::*;

    #[test]
    fn stores_reloads_and_prunes() {
        let dir = std::env::temp_dir().join(format!("mono-art-{}", uuid::Uuid::new_v4()));
        let c = Covers::new(&dir.join("downloads"));
        let url = "https://x/proxy/mi/a.jpg";
        assert!(c.path(url).is_none());
        assert!(!c.store(url, b"<html>nope</html>"));
        assert!(c.store(url, &[0xff, 0xd8, 0xff, 0xe0, 1]));
        assert!(std::fs::metadata(c.path(url).unwrap()).unwrap().is_file());
        assert!(c.path("https://x/proxy/mi/b.jpg").is_none());
        let again = Covers::new(&dir.join("downloads"));
        let p = again.path(url).unwrap();
        again.prune(&DownloadIndex::new(&dir));
        assert!(again.path(url).is_none() && std::fs::metadata(p).is_err());
    }

    #[test]
    fn names_are_stable() {
        assert_eq!(name_of("a"), name_of("a"));
        assert_ne!(name_of("a"), name_of("b"));
        assert_eq!(name_of("").len(), 32);
        assert_eq!(&name_of("a")[..16], "af63dc4c8601ec8c");
    }
}
