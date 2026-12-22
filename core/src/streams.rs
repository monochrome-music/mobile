use crate::downloads::DownloadIndex;
use crate::error::{CoreError, Result};
use crate::messages::CoreMessage;
use crate::http::{enc, enc_component, read_prefix, Ctx};
use crate::json::{bool_opt, long_of, str_of, Obj};
use crate::podcasts::is_episode_id;
use crate::rt::{now_ms, run, run_ok, spawn};
use crate::session::Session;
use crate::store::JsonFile;
use serde_json::Value;
use std::collections::{BTreeMap, HashMap};
use std::sync::{Arc, Mutex};
use std::time::Duration;

const TTL_MS: i64 = 20 * 60 * 1000;
const EXPIRY_MARGIN_S: i64 = 10 * 60;
const UNAVAILABLE_MS: i64 = 10 * 60 * 1000;
const RATE_RETRIES: u32 = 2;
const MAX_WAIT_S: u64 = 60;
const MAX_FAILURES: u32 = 3;

#[derive(Debug, Clone, PartialEq, Eq, uniffi::Record)]
pub struct StreamProbe {
    pub codec: String,
    pub lossless: bool,
    pub sample_rate_hz: Option<i32>,
    pub channels: Option<i32>,
    pub bit_depth: Option<i32>,
    pub bitrate_kbps: Option<i32>,
}

#[derive(Debug, Clone, PartialEq, Eq, uniffi::Record)]
pub struct ProbeDetail {
    pub name: String,
    pub value: String,
}

#[derive(Debug, Clone, PartialEq, Eq, uniffi::Record)]
pub struct StreamInfo {
    pub url: String,
    pub format: String,
    pub source: String,
    pub lossless: bool,
    pub bitrate: Option<i32>,
    pub quality: String,
    pub excluded: i32,
    pub resolved_at: i64,
}

fn khz(hz: i32) -> String {
    if hz % 1000 == 0 {
        format!("{}", hz / 1000)
    } else {
        format!("{:.1}", hz as f64 / 1000.0)
    }
}

impl StreamProbe {
    fn new(codec: &str, lossless: bool) -> Self {
        StreamProbe { codec: codec.into(), lossless, sample_rate_hz: None, channels: None, bit_depth: None, bitrate_kbps: None }
    }

    fn is_flac(&self) -> bool {
        self.codec == "flac" || self.lossless
    }

    pub fn label(&self) -> String {
        if self.is_flac() {
            match (self.bit_depth, self.sample_rate_hz) {
                (Some(d), Some(r)) => format!("FLAC {d}/{}", khz(r)),
                _ => "FLAC".into(),
            }
        } else {
            let name = if self.codec.contains("aac") || self.codec.contains("mp4") {
                "AAC".to_string()
            } else if self.codec.is_empty() {
                "LOSSY".to_string()
            } else {
                self.codec.to_uppercase()
            };
            match self.bitrate_kbps {
                Some(k) => format!("{name} {k}"),
                None => name,
            }
        }
    }

    pub fn details(&self, excluded: i32) -> Vec<ProbeDetail> {
        let mut out = Vec::new();
        let mut add = |n: &str, v: String| out.push(ProbeDetail { name: n.into(), value: v });
        add("Source", "Auto".into());
        if self.is_flac() {
            add("Format", "FLAC (lossless)".into());
            if let Some(d) = self.bit_depth {
                add("Bit depth", format!("{d}-bit"));
            }
            if let Some(r) = self.sample_rate_hz {
                add("Sample rate", format!("{} kHz", khz(r)));
            }
        } else {
            let base = StreamProbe { bitrate_kbps: None, ..self.clone() };
            add("Format", format!("{} (lossy)", base.label()));
            if let Some(k) = self.bitrate_kbps {
                add("Bitrate", format!("{k} kbps"));
            }
        }
        if let Some(c) = self.channels {
            add(
                "Channels",
                match c {
                    2 => "Stereo".into(),
                    1 => "Mono".into(),
                    _ => c.to_string(),
                },
            );
        }
        if excluded > 0 {
            add("Note", format!("Switched after {excluded} {} failed", if excluded == 1 { "source" } else { "sources" }));
        }
        out
    }

    fn encode(&self) -> String {
        let o = |v: Option<i32>| v.map(|x| x.to_string()).unwrap_or_default();
        [
            self.codec.clone(),
            if self.lossless { "1" } else { "0" }.into(),
            o(self.sample_rate_hz),
            o(self.channels),
            o(self.bit_depth),
            o(self.bitrate_kbps),
        ]
        .join("|")
    }

    fn decode(s: &str) -> Option<Self> {
        let p: Vec<&str> = s.split('|').collect();
        if p.len() < 6 {
            return None;
        }
        let i = |x: &str| x.parse::<i32>().ok();
        Some(StreamProbe {
            codec: p[0].into(),
            lossless: p[1] == "1",
            sample_rate_hz: i(p[2]),
            channels: i(p[3]),
            bit_depth: i(p[4]),
            bitrate_kbps: i(p[5]),
        })
    }
}

impl StreamInfo {
    pub fn label(&self) -> String {
        if self.lossless {
            "FLAC".into()
        } else {
            match self.bitrate {
                Some(b) if b > 0 => format!("{} {b}k", self.format.to_uppercase()),
                _ => self.format.to_uppercase(),
            }
        }
    }
}

pub fn parse_head(b: &[u8]) -> Option<StreamProbe> {
    let u = |i: usize| b[i] as u32;
    let ascii = |from: usize, len: usize| if b.len() >= from + len { &b[from..from + len] } else { &b[0..0] };
    if ascii(0, 4) == b"fLaC" && b.len() >= 22 {
        let rate = (u(18) << 12) | (u(19) << 4) | (u(20) >> 4);
        let channels = ((u(20) >> 1) & 0x7) + 1;
        let depth = (((u(20) & 0x1) << 4) | (u(21) >> 4)) + 1;
        return Some(StreamProbe {
            sample_rate_hz: Some(rate as i32),
            channels: Some(channels as i32),
            bit_depth: Some(depth as i32),
            ..StreamProbe::new("flac", true)
        });
    }
    if ascii(4, 4) == b"ftyp" {
        return Some(StreamProbe::new("aac", false));
    }
    if ascii(0, 3) == b"ID3" || (b.len() > 1 && u(0) == 0xff && (u(1) & 0xe0) == 0xe0) {
        return Some(StreamProbe::new("mp3", false));
    }
    if ascii(0, 4) == b"OggS" {
        return Some(StreamProbe::new("ogg", false));
    }
    None
}

fn with_session(url: String, s: &str) -> String {
    if s.is_empty() {
        return url;
    }
    let sep = if url.contains('?') { '&' } else { '?' };
    format!("{url}{sep}s={}", enc_component(s))
}

pub(crate) fn play_url(root: &str, track_id: &str, quality: &str, failed: Option<&str>, s: &str) -> String {
    let mut url = format!("{root}/v2/play/{}?q={}", enc_component(track_id), enc(quality));
    if let Some(f) = failed.filter(|f| !f.is_empty()) {
        url.push_str(&format!("&failed={}", enc(f)));
    }
    with_session(url, s)
}

#[derive(Debug, Clone, PartialEq)]
pub(crate) struct Grant {
    url: String,
    rid: String,
    exp: i64,
    lossless: bool,
    format: String,
    bitrate: Option<i32>,
    source: String,
}

#[derive(Debug, Clone, PartialEq)]
pub(crate) enum PlayReply {
    Grant(Grant),
    Unavailable,
    RateLimited(u64),
    SessionRequired,
    Failed(u16),
}

fn format_of(raw: &str) -> &'static str {
    let f = raw.to_ascii_lowercase();
    if f.contains("flac") {
        "flac"
    } else if f.contains("mp4") || f.contains("aac") || f.contains("m4a") {
        "aac"
    } else if f.contains("mpeg") || f.contains("mp3") {
        "mp3"
    } else if f.contains("ogg") || f.contains("opus") {
        "opus"
    } else {
        "audio"
    }
}

fn grant_of(o: &Obj, requested: &str) -> Option<Grant> {
    let url = str_of(o, "url").filter(|u| u.starts_with("http"))?;
    let rid = str_of(o, "rid")?;
    let quality = str_of(o, "quality").unwrap_or_else(|| requested.to_string());
    let raw = str_of(o, "format").unwrap_or_default();
    let lossless = bool_opt(o, "lossless").unwrap_or_else(|| format_of(&raw) == "flac" || (raw.is_empty() && quality.eq_ignore_ascii_case("lossless")));
    let format = if raw.is_empty() && lossless { "flac" } else { format_of(&raw) };
    let bitrate = long_of(o, "bitrate").filter(|b| *b > 0).map(|b| if b >= 10_000 { b / 1000 } else { b } as i32);
    Some(Grant { url, rid, exp: long_of(o, "exp").unwrap_or(0), lossless, format: format.into(), bitrate, source: str_of(o, "source").unwrap_or_default() })
}

pub(crate) fn parse_play(status: u16, retry_after: Option<&str>, body: &str, requested: &str) -> PlayReply {
    let o = match serde_json::from_str::<Value>(body) {
        Ok(Value::Object(o)) => o,
        _ => Obj::new(),
    };
    if (200..300).contains(&status) {
        return grant_of(&o, requested).map(PlayReply::Grant).unwrap_or(PlayReply::Failed(status));
    }
    match (status, str_of(&o, "error").unwrap_or_default().as_str()) {
        (401, _) | (_, "SESSION_REQUIRED") => PlayReply::SessionRequired,
        (404, _) | (_, "NOT_AVAILABLE") => PlayReply::Unavailable,
        (429, _) | (_, "RATE_LIMITED") => {
            let wait = retry_after.and_then(|h| h.trim().parse::<u64>().ok()).or_else(|| long_of(&o, "retryAfter").map(|v| v.max(0) as u64));
            PlayReply::RateLimited(wait.unwrap_or(5).clamp(1, MAX_WAIT_S))
        }
        _ => PlayReply::Failed(status),
    }
}

fn no_stream(code: u16) -> CoreError {
    CoreError::api(code, CoreMessage::NoStream { code })
}

#[derive(Debug, Clone, Default)]
struct Play {
    rid: String,
    exp: i64,
    lossless: bool,
    started: i64,
    reported: bool,
    failed: Option<String>,
    failures: u32,
}

#[derive(Debug, Clone, PartialEq)]
struct Note {
    rid: String,
    ok: bool,
    ms: i64,
    lossless: bool,
}

impl Play {
    fn expired(&self, now: i64) -> bool {
        self.exp > 0 && now / 1000 >= self.exp - 60
    }

    fn settle(&mut self, ok: bool, live: bool, now: i64) -> Option<Note> {
        if !ok {
            if !live || self.expired(now) {
                return None;
            }
            self.failures = (self.failures + 1).min(MAX_FAILURES);
            if !self.rid.is_empty() {
                self.failed = Some(self.rid.clone());
            }
        }
        if self.rid.is_empty() || self.reported {
            return None;
        }
        self.reported = true;
        Some(Note { rid: self.rid.clone(), ok, ms: (now - self.started).max(0), lossless: self.lossless })
    }
}

fn fresh(info: &StreamInfo, exp: i64) -> bool {
    if exp > 0 {
        now_ms() / 1000 < exp - EXPIRY_MARGIN_S
    } else {
        now_ms() - info.resolved_at < TTL_MS
    }
}

#[derive(uniffi::Object)]
pub struct Streams {
    ctx: Arc<Ctx>,
    session: Arc<Session>,
    downloads: Arc<DownloadIndex>,
    cache: Mutex<HashMap<String, (StreamInfo, i64)>>,
    plays: Mutex<HashMap<String, Play>>,
    unavailable: Mutex<HashMap<String, i64>>,
    probes: Mutex<HashMap<String, StreamProbe>>,
    saved: JsonFile<BTreeMap<String, String>>,
}

impl Streams {
    pub(crate) fn new(ctx: Arc<Ctx>, session: Arc<Session>, downloads: Arc<DownloadIndex>) -> Self {
        let saved = JsonFile::load(ctx.file("stream_probes.json"));
        Streams {
            ctx,
            session,
            downloads,
            cache: Mutex::default(),
            plays: Mutex::default(),
            unavailable: Mutex::default(),
            probes: Mutex::default(),
            saved,
        }
    }

    pub fn import_saved(&self, entries: HashMap<String, String>) {
        self.saved.update(|m| {
            for (k, v) in entries {
                m.entry(k).or_insert(v);
            }
            true
        });
    }

    pub fn clear(&self) {
        self.cache.lock().unwrap().clear();
        self.plays.lock().unwrap().clear();
        self.unavailable.lock().unwrap().clear();
    }

    fn failures(&self, track_id: &str) -> u32 {
        self.plays.lock().unwrap().get(track_id).map(|p| p.failures).unwrap_or(0)
    }

    fn touch(&self, track_id: &str) {
        let now = now_ms();
        if let Some(p) = self.plays.lock().unwrap().get_mut(track_id).filter(|p| !p.reported && now - p.started > 30_000) {
            p.started = now;
        }
    }

    pub async fn resolve_inner(&self, track_id: &str, quality: &str) -> Result<StreamInfo> {
        if let Some(local) = self.downloads.local_info(track_id) {
            return Ok(local);
        }
        self.resolve_remote(track_id, quality).await
    }

    pub async fn resolve_remote(&self, track_id: &str, quality: &str) -> Result<StreamInfo> {
        let key = format!("{track_id}|{quality}");
        let hit = self.cache.lock().unwrap().get(&key).cloned();
        if let Some((info, _)) = hit.filter(|(i, e)| fresh(i, *e)) {
            self.touch(track_id);
            return Ok(info);
        }
        if self.unavailable.lock().unwrap().get(&key).is_some_and(|t| *t > now_ms()) {
            return Err(no_stream(404));
        }
        let (info, exp) = if is_episode_id(track_id) || !self.ctx.is_default_root() {
            let s = self.session.ensure_inner(false).await;
            (self.direct(track_id, quality, &s).await?, 0)
        } else {
            self.play(track_id, quality, &key).await?
        };
        self.cache.lock().unwrap().insert(key, (info.clone(), exp));
        Ok(info)
    }

    async fn play(&self, track_id: &str, quality: &str, key: &str) -> Result<(StreamInfo, i64)> {
        let root = self.ctx.root();
        let mut renewed = false;
        let mut waits = 0;
        loop {
            let s = self.session.ensure_inner(false).await;
            let failed = self.plays.lock().unwrap().get(track_id).and_then(|p| p.failed.clone());
            let res = self.ctx.http.get(play_url(&root, track_id, quality, failed.as_deref(), &s)).send().await?;
            let status = res.status().as_u16();
            let retry_after = res.headers().get("retry-after").and_then(|h| h.to_str().ok()).map(str::to_string);
            let body = res.text().await.unwrap_or_default();
            match parse_play(status, retry_after.as_deref(), &body, quality) {
                PlayReply::Grant(g) => return Ok(self.granted(track_id, quality, g)),
                PlayReply::Unavailable => {
                    self.unavailable.lock().unwrap().insert(key.to_string(), now_ms() + UNAVAILABLE_MS);
                    return Err(no_stream(404));
                }
                PlayReply::RateLimited(wait) if waits < RATE_RETRIES => {
                    waits += 1;
                    tokio::time::sleep(Duration::from_secs(wait)).await;
                }
                PlayReply::RateLimited(_) => return Err(no_stream(429)),
                PlayReply::SessionRequired => {
                    self.session.invalidate();
                    if renewed {
                        return Err(CoreError::SessionRequired);
                    }
                    renewed = true;
                }
                PlayReply::Failed(code) => return Err(no_stream(code)),
            }
        }
    }

    fn granted(&self, track_id: &str, quality: &str, g: Grant) -> (StreamInfo, i64) {
        let now = now_ms();
        let mut plays = self.plays.lock().unwrap();
        let p = plays.entry(track_id.to_string()).or_default();
        *p = Play { rid: g.rid, exp: g.exp, lossless: g.lossless, started: now, reported: false, failed: None, failures: p.failures };
        let info = StreamInfo {
            url: g.url,
            format: g.format,
            source: g.source,
            lossless: g.lossless,
            bitrate: g.bitrate,
            quality: quality.into(),
            excluded: p.failures as i32,
            resolved_at: now,
        };
        (info, g.exp)
    }

    async fn direct(&self, track_id: &str, quality: &str, s: &str) -> Result<StreamInfo> {
        let root = self.ctx.root();
        let podcast = is_episode_id(track_id);
        let n = if podcast { 0 } else { self.failures(track_id) };
        let mut url = if podcast {
            format!("{root}/podcasts/listen/{}", enc_component(track_id))
        } else {
            format!("{root}/listen/{}?q={quality}", enc(track_id))
        };
        if n > 0 {
            url.push_str(&format!("&n={n}"));
        }
        let stream_url = with_session(url, s);
        let res = self.ctx.http.get(&stream_url).header("Range", "bytes=0-0").send().await?;
        let code = res.status().as_u16();
        if code == 401 {
            self.session.invalidate();
            return Err(CoreError::SessionRequired);
        }
        if !res.status().is_success() {
            return Err(no_stream(code));
        }
        let header = |k: &str| res.headers().get(k).and_then(|h| h.to_str().ok()).map(str::to_string);
        let source = header("x-source").unwrap_or_default();
        let bitrate = header("x-bitrate").and_then(|b| b.parse::<i32>().ok()).filter(|b| *b > 0);
        let ctype = header("content-type").unwrap_or_default().to_ascii_lowercase();
        let lossless = ctype.contains("flac") || (!podcast && ctype.is_empty() && quality.eq_ignore_ascii_case("lossless"));
        self.plays.lock().unwrap().entry(track_id.to_string()).or_default();
        Ok(StreamInfo {
            url: stream_url,
            format: format_of(&ctype).into(),
            source,
            lossless,
            bitrate,
            quality: quality.into(),
            excluded: n as i32,
            resolved_at: now_ms(),
        })
    }

    fn send_report(&self, note: Note) {
        let url = format!("{}/v2/report/{}", self.ctx.root(), enc_component(&note.rid));
        let body = serde_json::json!({ "ok": note.ok, "ms": note.ms, "lossless": note.lossless }).to_string();
        let http = self.ctx.http.clone();
        spawn(async move {
            let _ = http.post(url).header("Content-Type", "text/plain").body(body).send().await;
        });
    }

    pub fn info_any(&self, track_id: &str) -> Option<StreamInfo> {
        let prefix = format!("{track_id}|");
        self.cache.lock().unwrap().iter().find(|(k, _)| k.starts_with(&prefix)).map(|(_, v)| v.0.clone())
    }

    pub fn forget_inner(&self, track_id: &str) {
        let prefix = format!("{track_id}|");
        self.cache.lock().unwrap().retain(|k, _| !k.starts_with(&prefix));
    }

    pub fn forget_quality(&self, track_id: &str, quality: &str) {
        self.cache.lock().unwrap().remove(&format!("{track_id}|{quality}"));
    }

    async fn probe_inner(&self, info: &StreamInfo) -> Option<StreamProbe> {
        if let Some(p) = self.probes.lock().unwrap().get(&info.url) {
            return Some(p.clone());
        }
        if !info.url.starts_with("http") {
            return None;
        }
        let res = self.ctx.http.get(&info.url).header("Range", "bytes=0-41").send().await.ok()?;
        if !res.status().is_success() {
            return None;
        }
        let bitrate = res
            .headers()
            .get("X-Bitrate")
            .and_then(|h| h.to_str().ok())
            .and_then(|s| s.parse::<i32>().ok())
            .filter(|b| *b > 0);
        let bytes = read_prefix(res, 42).await.ok()?;
        let mut p = parse_head(&bytes)?;
        if !p.lossless {
            p.bitrate_kbps = bitrate.or(info.bitrate);
        }
        self.probes.lock().unwrap().insert(info.url.clone(), p.clone());
        Some(p)
    }
}

#[uniffi::export]
impl Streams {
    pub async fn resolve(self: Arc<Self>, track_id: String, quality: String) -> Result<StreamInfo> {
        run(async move { self.resolve_inner(&track_id, &quality).await }).await
    }

    pub fn info(&self, track_id: String) -> Option<StreamInfo> {
        self.info_any(&track_id)
    }

    pub fn info_for(&self, track_id: String, quality: String) -> Option<StreamInfo> {
        self.cache.lock().unwrap().get(&format!("{track_id}|{quality}")).map(|v| v.0.clone())
    }

    pub fn forget(&self, track_id: String) {
        self.forget_inner(&track_id)
    }

    pub fn report(&self, track_id: String, ok: bool) {
        let live = self.info_any(&track_id).is_some();
        let note = self.plays.lock().unwrap().get_mut(&track_id).and_then(|p| p.settle(ok, live, now_ms()));
        if !ok && live {
            self.forget_inner(&track_id);
        }
        if let Some(n) = note {
            self.send_report(n);
        }
    }

    pub fn probed(&self, info: StreamInfo) -> Option<StreamProbe> {
        self.probes.lock().unwrap().get(&info.url).cloned()
    }

    pub async fn probe(self: Arc<Self>, info: StreamInfo) -> Option<StreamProbe> {
        run_ok(async move { self.probe_inner(&info).await }).await
    }

    pub fn saved(&self, track_id: String, quality: String) -> Option<StreamProbe> {
        self.saved.read(|m| m.get(&format!("{track_id}|{quality}")).and_then(|s| StreamProbe::decode(s)))
    }

    pub fn save(&self, track_id: String, quality: String, probe: StreamProbe) {
        let k = format!("{track_id}|{quality}");
        let v = probe.encode();
        self.saved.update(|m| {
            if m.get(&k) == Some(&v) {
                false
            } else {
                m.insert(k, v);
                true
            }
        });
    }

    pub fn clear_cache(&self) {
        self.clear()
    }
}

#[uniffi::export]
pub fn probe_label(probe: StreamProbe) -> String {
    probe.label()
}

#[uniffi::export]
pub fn probe_details(probe: StreamProbe, excluded: i32) -> Vec<ProbeDetail> {
    probe.details(excluded)
}

#[uniffi::export]
pub fn stream_info_label(info: StreamInfo) -> String {
    info.label()
}

#[uniffi::export]
pub fn probe_file(path: String) -> Option<StreamProbe> {
    use std::io::Read;
    let mut b = Vec::with_capacity(64);
    std::fs::File::open(path).ok()?.take(64).read_to_end(&mut b).ok()?;
    parse_head(&b)
}

#[cfg(test)]
mod tests {
    use super::*;

    fn flac_head(rate: u32, channels: u32, depth: u32) -> Vec<u8> {
        let mut b = vec![0u8; 42];
        b[..4].copy_from_slice(b"fLaC");
        b[18] = (rate >> 12) as u8;
        b[19] = (rate >> 4) as u8;
        b[20] = (((rate & 0xf) << 4) | ((channels - 1) << 1) | ((depth - 1) >> 4)) as u8;
        b[21] = (((depth - 1) & 0xf) << 4) as u8;
        b
    }

    #[test]
    fn parses_flac_streaminfo() {
        let p = parse_head(&flac_head(96000, 2, 24)).unwrap();
        assert_eq!((p.sample_rate_hz, p.channels, p.bit_depth), (Some(96000), Some(2), Some(24)));
        assert_eq!(p.label(), "FLAC 24/96");
        let p = parse_head(&flac_head(44100, 1, 16)).unwrap();
        assert_eq!(p.label(), "FLAC 16/44.1");
        let d = p.details(2);
        assert_eq!(d[1].value, "FLAC (lossless)");
        assert_eq!(d[3].value, "44.1 kHz");
        assert_eq!(d[4].value, "Mono");
        assert_eq!(d[5].value, "Switched after 2 sources failed");
    }

    #[test]
    fn detects_lossy_containers() {
        let mut mp4 = vec![0u8; 12];
        mp4[4..8].copy_from_slice(b"ftyp");
        assert_eq!(parse_head(&mp4).unwrap().codec, "aac");
        assert_eq!(parse_head(b"ID3\x04").unwrap().codec, "mp3");
        assert_eq!(parse_head(&[0xff, 0xfb, 0x90]).unwrap().codec, "mp3");
        assert_eq!(parse_head(b"OggS\0").unwrap().codec, "ogg");
        assert!(parse_head(b"fLaC").is_none());
        assert!(parse_head(b"").is_none());
        let mut p = parse_head(&mp4).unwrap();
        p.bitrate_kbps = Some(320);
        assert_eq!(p.label(), "AAC 320");
        assert_eq!(p.details(0)[1].value, "AAC (lossy)");
        assert_eq!(StreamProbe::new("", false).label(), "LOSSY");
    }

    #[test]
    fn saved_probe_round_trip() {
        let p = StreamProbe { bitrate_kbps: None, ..parse_head(&flac_head(48000, 2, 16)).unwrap() };
        assert_eq!(p.encode(), "flac|1|48000|2|16|");
        assert_eq!(StreamProbe::decode(&p.encode()), Some(p));
        assert_eq!(StreamProbe::decode("aac|0||||"), Some(StreamProbe::new("aac", false)));
        assert_eq!(StreamProbe::decode("aac|0|"), None);
    }

    #[test]
    fn builds_play_urls() {
        let r = "https://conductor.monochrome.st";
        assert_eq!(play_url(r, "x:a/b", "lossless", None, ""), "https://conductor.monochrome.st/v2/play/x%3Aa%2Fb?q=lossless");
        assert_eq!(play_url(r, "123", "high", Some("r1"), "t k"), "https://conductor.monochrome.st/v2/play/123?q=high&failed=r1&s=t%20k");
        assert_eq!(with_session("https://h/a".into(), "s"), "https://h/a?s=s");
    }

    #[test]
    fn parses_play_replies() {
        let body = r#"{"url":"https://vega.monochrome.st/a/tk","rid":"r9","exp":1900000000,"quality":"lossless","lossless":true,"format":"flac","source":"x"}"#;
        let PlayReply::Grant(g) = parse_play(200, None, body, "lossless") else { panic!() };
        assert_eq!((g.url.as_str(), g.rid.as_str(), g.exp, g.lossless, g.format.as_str(), g.source.as_str()), ("https://vega.monochrome.st/a/tk", "r9", 1900000000, true, "flac", "x"));
        let PlayReply::Grant(g) = parse_play(200, None, r#"{"url":"https://r2/x","rid":"a","format":"aac","bitrate":256000}"#, "high") else { panic!() };
        assert_eq!((g.lossless, g.format.as_str(), g.bitrate, g.exp), (false, "aac", Some(256), 0));
        assert_eq!(parse_play(200, None, r#"{"rid":"a"}"#, "high"), PlayReply::Failed(200));
        assert_eq!(parse_play(404, None, r#"{"error":"NOT_AVAILABLE"}"#, "high"), PlayReply::Unavailable);
        assert_eq!(parse_play(401, None, r#"{"error":"SESSION_REQUIRED"}"#, "high"), PlayReply::SessionRequired);
        assert_eq!(parse_play(429, Some("7"), r#"{"error":"RATE_LIMITED","retryAfter":3}"#, "high"), PlayReply::RateLimited(7));
        assert_eq!(parse_play(429, None, r#"{"error":"RATE_LIMITED","retryAfter":300}"#, "high"), PlayReply::RateLimited(60));
        assert_eq!(parse_play(429, None, "", "high"), PlayReply::RateLimited(5));
        assert_eq!(parse_play(502, None, "<html>", "high"), PlayReply::Failed(502));
    }

    #[test]
    fn settles_attempts() {
        let now = 1_000_000_000;
        let mut p = Play { rid: "r1".into(), exp: now / 1000 + 3600, lossless: true, started: now - 800, ..Play::default() };
        assert_eq!(p.settle(false, false, now), None);
        assert_eq!(p.failures, 0);
        assert_eq!(p.settle(false, true, now), Some(Note { rid: "r1".into(), ok: false, ms: 800, lossless: true }));
        assert_eq!((p.failed.as_deref(), p.failures), (Some("r1"), 1));
        assert_eq!(p.settle(false, true, now), None);
        assert_eq!(p.failures, 2);
        let mut p = Play { rid: "r2".into(), exp: now / 1000 + 3600, started: now - 50, ..Play::default() };
        assert_eq!(p.settle(true, true, now).map(|n| (n.ok, n.ms)), Some((true, 50)));
        assert_eq!(p.settle(true, true, now), None);
        let mut p = Play { rid: "r3".into(), exp: now / 1000 - 10, ..Play::default() };
        assert_eq!(p.settle(false, true, now), None);
        assert_eq!((p.failed, p.failures), (None, 0));
        let mut p = Play::default();
        assert_eq!(p.settle(false, true, now), None);
        assert_eq!(p.failures, 1);
    }

    #[test]
    fn info_label() {
        let i = StreamInfo {
            url: "".into(),
            format: "aac".into(),
            source: "".into(),
            lossless: false,
            bitrate: Some(256),
            quality: "high".into(),
            excluded: 0,
            resolved_at: 0,
        };
        assert_eq!(i.label(), "AAC 256k");
    }
}
