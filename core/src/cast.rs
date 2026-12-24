use crate::connect::ConnectPlayback;
use crate::library::Library;
use crate::models::Track;
use crate::radio::known_ids;
use crate::recommendations::Recommendations;
use crate::rt::{now_ms, spawn};
use crate::smart::SmartPlaylists;
use crate::streams::Streams;
use futures::future::BoxFuture;
use rand::seq::SliceRandom;
use rust_cast::message_manager::{CastMessage, CastMessagePayload, MessageManager};
use rustls::client::danger::{HandshakeSignatureValid, ServerCertVerified, ServerCertVerifier};
use rustls::pki_types::{CertificateDer, ServerName, UnixTime};
use rustls::{ClientConfig, ClientConnection, DigitallySignedStruct, SignatureScheme, StreamOwned};
use serde_json::{json, Value};
use std::collections::HashMap;
use std::io::{self, Read, Write};
use std::net::{IpAddr, Ipv4Addr, TcpStream, ToSocketAddrs};
use std::sync::atomic::{AtomicU64, Ordering};
use std::sync::mpsc::{channel, Receiver, RecvTimeoutError, Sender, TryRecvError};
use std::sync::{Arc, Mutex};
use std::time::{Duration, Instant};

const APP: &str = "CC1AD845";
const SENDER: &str = "sender-0";
const PLATFORM: &str = "receiver-0";
const NS_CONNECTION: &str = "urn:x-cast:com.google.cast.tp.connection";
const NS_HEARTBEAT: &str = "urn:x-cast:com.google.cast.tp.heartbeat";
const NS_RECEIVER: &str = "urn:x-cast:com.google.cast.receiver";
const NS_MEDIA: &str = "urn:x-cast:com.google.cast.media";

const MAX_FRAME: usize = 1 << 20;
const TICK: Duration = Duration::from_millis(200);
const OPEN_TIMEOUT: Duration = Duration::from_secs(5);
const PING_EVERY: Duration = Duration::from_secs(5);
const SILENT_AFTER: Duration = Duration::from_secs(13);
const POLL_EVERY: Duration = Duration::from_secs(5);
const JOIN_TIMEOUT: Duration = Duration::from_secs(25);
const LOAD_TIMEOUT: Duration = Duration::from_secs(30);
const AWAY_AFTER_MS: i64 = 30_000;
const FINISH_GRACE: Duration = Duration::from_millis(2500);
const RESOLVE_GAP: Duration = Duration::from_millis(1500);
const RETRIES: u32 = 8;
const MAX_FAILS: u32 = 3;
const AHEAD: usize = 12;
const AUTOPLAY_BELOW: usize = 5;
const AUTOPLAY_ADD: usize = 10;
const KEEP_BEFORE: usize = 100;
const KEEP_TOTAL: usize = 1000;

#[derive(Debug, Clone, PartialEq, uniffi::Record)]
pub struct CastDevice {
    pub id: String,
    pub name: String,
    pub kind: String,
    pub host: String,
    pub port: u16,
}

#[derive(Debug, Clone, uniffi::Record)]
pub struct CastStatus {
    pub device: CastDevice,
    pub connecting: bool,
    pub buffering: bool,
    pub playback: ConnectPlayback,
    pub session: String,
    pub at_ms: i64,
}

#[derive(Debug, Clone, Copy, PartialEq, Eq, uniffi::Enum)]
pub enum CastEnd {
    Stopped,
    Closed,
    Lost,
    Unreachable,
    Failed,
}

#[uniffi::export(with_foreign)]
pub trait CastListener: Send + Sync {
    fn on_status(&self, status: CastStatus);
    fn on_end(&self, status: CastStatus, reason: CastEnd);
}

#[derive(Debug, Clone)]
pub(crate) struct Media {
    url: String,
    mime: &'static str,
}

pub(crate) trait CastSource: Send + Sync {
    fn resolve(&self, track: &Track, quality: &str) -> BoxFuture<'static, Option<Media>>;
    fn more(&self, seeds: Vec<Track>, queued: Vec<String>) -> BoxFuture<'static, Vec<Track>>;
    fn autoplay(&self) -> bool;
    fn started(&self, track: &Track);
    fn listening(&self, track: Option<Track>, session: String, playing: bool);
    fn completed(&self);
}

struct CoreSource {
    streams: Arc<Streams>,
    library: Arc<Library>,
    recommendations: Arc<Recommendations>,
    smart: Arc<SmartPlaylists>,
}

fn mime_of(format: &str) -> &'static str {
    match format {
        "flac" => "audio/flac",
        "aac" => "audio/mp4",
        "opus" => "audio/ogg",
        "wav" => "audio/wav",
        _ => "audio/mpeg",
    }
}

impl CastSource for CoreSource {
    fn resolve(&self, track: &Track, quality: &str) -> BoxFuture<'static, Option<Media>> {
        let (streams, id, quality) = (self.streams.clone(), track.id.clone(), quality.to_string());
        Box::pin(async move {
            let info = streams.resolve_remote(&id, &quality).await.ok()?;
            info.url.starts_with("http").then(|| Media { mime: mime_of(&info.format), url: info.url })
        })
    }

    fn more(&self, seeds: Vec<Track>, queued: Vec<String>) -> BoxFuture<'static, Vec<Track>> {
        let recs = self.recommendations.clone();
        let exclude = known_ids(&self.library.get(), &queued);
        Box::pin(async move { recs.similar_to_inner(&seeds, &exclude, AUTOPLAY_ADD, &|_| {}).await })
    }

    fn autoplay(&self) -> bool {
        self.library.get().autoplay
    }

    fn started(&self, track: &Track) {
        self.library.record_play(track.clone());
    }

    fn listening(&self, track: Option<Track>, session: String, playing: bool) {
        self.smart.playback(track, session, playing);
    }

    fn completed(&self) {
        self.smart.ended();
    }
}

enum Cmd {
    Load(ConnectPlayback, String),
    Act(String, Option<f64>),
    Add(Vec<Track>, bool),
    Move(usize, usize),
    Refresh,
    Stop,
    Resolved { epoch: u64, slot: usize, media: Option<Media> },
    More { load: u64, tracks: Vec<Track> },
}

struct Active {
    gen: u64,
    tx: Sender<Cmd>,
    status: CastStatus,
}

struct Shared {
    source: Arc<dyn CastSource>,
    open: Opener,
    listener: Mutex<Option<Arc<dyn CastListener>>>,
    active: Mutex<Option<Active>>,
    emitting: Mutex<()>,
    gen: AtomicU64,
}

impl Shared {
    fn publish(&self, gen: u64, status: CastStatus) {
        let _order = self.emitting.lock().unwrap();
        {
            let mut active = self.active.lock().unwrap();
            let Some(a) = active.as_mut().filter(|a| a.gen == gen) else { return };
            a.status = status.clone();
        }
        let l = self.listener.lock().unwrap().clone();
        if let Some(l) = l {
            l.on_status(status);
        }
    }

    fn finish(&self, gen: Option<u64>, reason: CastEnd) {
        let _order = self.emitting.lock().unwrap();
        let taken = self.active.lock().unwrap().take_if(|a| gen.is_none_or(|g| a.gen == g));
        let Some(a) = taken else { return };
        let _ = a.tx.send(Cmd::Stop);
        self.source.listening(None, String::new(), false);
        let mut status = a.status;
        let now = now_ms();
        if status.playback.playing && !status.buffering && !status.connecting {
            let p = &mut status.playback;
            p.position += (now - status.at_ms).max(0) as f64 / 1000.0;
            if p.duration > 0.0 {
                p.position = p.position.min(p.duration);
            }
        }
        status.at_ms = now;
        let l = self.listener.lock().unwrap().clone();
        if let Some(l) = l {
            l.on_end(status, reason);
        }
    }
}

#[derive(uniffi::Object)]
pub struct Cast {
    shared: Arc<Shared>,
}

impl Cast {
    pub(crate) fn new(streams: Arc<Streams>, library: Arc<Library>, recommendations: Arc<Recommendations>, smart: Arc<SmartPlaylists>) -> Arc<Self> {
        Self::with_source(Arc::new(CoreSource { streams, library, recommendations, smart }), open)
    }

    fn with_source(source: Arc<dyn CastSource>, open: Opener) -> Arc<Self> {
        Arc::new(Cast {
            shared: Arc::new(Shared { source, open, listener: Mutex::new(None), active: Mutex::new(None), emitting: Mutex::new(()), gen: AtomicU64::new(0) }),
        })
    }

    fn send(&self, cmd: Cmd) {
        if let Some(a) = self.shared.active.lock().unwrap().as_ref() {
            let _ = a.tx.send(cmd);
        }
    }
}

#[uniffi::export]
impl Cast {
    pub fn set_listener(&self, listener: Option<Arc<dyn CastListener>>) {
        *self.shared.listener.lock().unwrap() = listener;
    }

    pub fn start(&self, device: CastDevice, playback: ConnectPlayback, quality: String) {
        if playback.track.is_none() && playback.queue.is_empty() {
            return;
        }
        let gen = self.shared.gen.fetch_add(1, Ordering::Relaxed) + 1;
        let (tx, rx) = channel();
        let mut w = Worker::new(self.shared.clone(), gen, device, tx.clone(), playback.volume);
        w.load(playback, quality);
        let old = self.shared.active.lock().unwrap().replace(Active { gen, tx, status: w.status() });
        if let Some(old) = old {
            let _ = old.tx.send(Cmd::Stop);
        }
        w.publish();
        let _ = std::thread::Builder::new().name("mono-cast".into()).spawn(move || w.run(rx));
    }

    pub fn load(&self, playback: ConnectPlayback, quality: String) {
        self.send(Cmd::Load(playback, quality));
    }

    pub fn command(&self, action: String, value: Option<f64>) {
        self.send(Cmd::Act(action, value));
    }

    pub fn enqueue(&self, tracks: Vec<Track>, next: bool) {
        self.send(Cmd::Add(tracks, next));
    }

    pub fn move_item(&self, from: u32, to: u32) {
        self.send(Cmd::Move(from as usize, to as usize));
    }

    pub fn refresh(&self) {
        self.send(Cmd::Refresh);
    }

    pub fn stop(&self) {
        self.shared.finish(None, CastEnd::Stopped);
    }

    pub fn active(&self) -> bool {
        self.shared.active.lock().unwrap().is_some()
    }
}

#[derive(Debug)]
struct AnyCert;

impl ServerCertVerifier for AnyCert {
    fn verify_server_cert(&self, _: &CertificateDer<'_>, _: &[CertificateDer<'_>], _: &ServerName<'_>, _: &[u8], _: UnixTime) -> Result<ServerCertVerified, rustls::Error> {
        Ok(ServerCertVerified::assertion())
    }

    fn verify_tls12_signature(&self, m: &[u8], c: &CertificateDer<'_>, d: &DigitallySignedStruct) -> Result<HandshakeSignatureValid, rustls::Error> {
        let _ = (m, c, d);
        Ok(HandshakeSignatureValid::assertion())
    }

    fn verify_tls13_signature(&self, m: &[u8], c: &CertificateDer<'_>, d: &DigitallySignedStruct) -> Result<HandshakeSignatureValid, rustls::Error> {
        let _ = (m, c, d);
        Ok(HandshakeSignatureValid::assertion())
    }

    fn supported_verify_schemes(&self) -> Vec<SignatureScheme> {
        vec![
            SignatureScheme::RSA_PKCS1_SHA1,
            SignatureScheme::RSA_PKCS1_SHA256,
            SignatureScheme::RSA_PKCS1_SHA384,
            SignatureScheme::RSA_PKCS1_SHA512,
            SignatureScheme::ECDSA_NISTP256_SHA256,
            SignatureScheme::ECDSA_NISTP384_SHA384,
            SignatureScheme::RSA_PSS_SHA256,
            SignatureScheme::RSA_PSS_SHA384,
            SignatureScheme::RSA_PSS_SHA512,
            SignatureScheme::ED25519,
        ]
    }
}

struct Wire<S> {
    inner: S,
    buf: Vec<u8>,
    ready: usize,
}

impl<S: Read> Wire<S> {
    fn frame(&self) -> io::Result<Option<usize>> {
        let Some(head) = self.buf.first_chunk::<4>() else { return Ok(None) };
        let len = u32::from_be_bytes(*head) as usize;
        if len > MAX_FRAME {
            return Err(io::Error::new(io::ErrorKind::InvalidData, "frame too large"));
        }
        Ok((self.buf.len() >= len + 4).then_some(len + 4))
    }
}

impl<S: Read> Read for Wire<S> {
    fn read(&mut self, out: &mut [u8]) -> io::Result<usize> {
        while self.ready == 0 {
            if let Some(n) = self.frame()? {
                self.ready = n;
                break;
            }
            let mut chunk = [0u8; 8192];
            let n = self.inner.read(&mut chunk)?;
            if n == 0 {
                return Err(io::ErrorKind::UnexpectedEof.into());
            }
            self.buf.extend_from_slice(&chunk[..n]);
        }
        let n = self.ready.min(out.len());
        out[..n].copy_from_slice(&self.buf[..n]);
        self.buf.drain(..n);
        self.ready -= n;
        Ok(n)
    }
}

impl<S: Write> Write for Wire<S> {
    fn write(&mut self, data: &[u8]) -> io::Result<usize> {
        self.inner.write(data)
    }

    fn flush(&mut self) -> io::Result<()> {
        self.inner.flush()
    }
}

trait Duplex: Read + Write + Send {}
impl<T: Read + Write + Send> Duplex for T {}

type Stream = Box<dyn Duplex>;
type Opener = fn(&str, u16) -> io::Result<Stream>;

struct Link {
    wire: MessageManager<Wire<Stream>>,
    heard: Instant,
    pinged: Instant,
    polled: Instant,
    opened: Instant,
    launch: Option<u64>,
    transport: Option<String>,
}

fn dial(host: &str, port: u16) -> io::Result<TcpStream> {
    let mut last = io::Error::from(io::ErrorKind::AddrNotAvailable);
    let mut tcp = None;
    for addr in (host, port).to_socket_addrs()?.take(3) {
        match TcpStream::connect_timeout(&addr, OPEN_TIMEOUT) {
            Ok(s) => {
                tcp = Some(s);
                break;
            }
            Err(e) => last = e,
        }
    }
    let tcp = tcp.ok_or(last)?;
    tcp.set_nodelay(true)?;
    tcp.set_read_timeout(Some(OPEN_TIMEOUT))?;
    tcp.set_write_timeout(Some(OPEN_TIMEOUT))?;
    Ok(tcp)
}

#[allow(deprecated)]
fn open(host: &str, port: u16) -> io::Result<Stream> {
    let mut tcp = dial(host, port)?;
    let cfg = ClientConfig::builder_with_provider(Arc::new(rustls::crypto::ring::default_provider()))
        .with_safe_default_protocol_versions()
        .map_err(io::Error::other)?
        .dangerous()
        .with_custom_certificate_verifier(Arc::new(AnyCert))
        .with_no_client_auth();
    let name = ServerName::from(IpAddr::V4(Ipv4Addr::LOCALHOST));
    let mut conn = ClientConnection::new(Arc::new(cfg), name).map_err(io::Error::other)?;
    while conn.is_handshaking() {
        conn.complete_io(&mut tcp)?;
    }
    tcp.set_read_timeout(Some(TICK))?;
    Ok(Box::new(StreamOwned::new(conn, tcp)))
}

struct Slot {
    pos: usize,
    media: Option<Media>,
    asked: bool,
    failed: bool,
    sent: bool,
}

impl Slot {
    fn new(pos: usize) -> Self {
        Slot { pos, media: None, asked: false, failed: false, sent: false }
    }
}

struct Worker {
    shared: Arc<Shared>,
    gen: u64,
    device: CastDevice,
    tx: Sender<Cmd>,
    link: Option<Link>,
    session: Option<String>,
    attempts: u32,
    retry_at: Instant,
    request: u64,
    queue: Vec<Track>,
    ranks: Vec<usize>,
    added: usize,
    plays: u64,
    carry: Option<String>,
    shuffle: bool,
    repeat: i32,
    quality: String,
    volume: f64,
    loads: u64,
    more_asked: Option<usize>,
    epoch: u64,
    slots: Vec<Slot>,
    cur: usize,
    items: HashMap<i64, usize>,
    asked_at: Option<Instant>,
    want: bool,
    needs_load: bool,
    loading: Option<(u64, Instant)>,
    media: Option<i64>,
    insert: Option<u64>,
    can_insert: bool,
    seek: Option<f64>,
    advancing: bool,
    buffering: bool,
    position: f64,
    position_at: Instant,
    duration: Option<f64>,
    idle_since: Option<Instant>,
    resync: bool,
    ticked: i64,
    fails: u32,
    end: Option<CastEnd>,
}

impl Worker {
    fn new(shared: Arc<Shared>, gen: u64, device: CastDevice, tx: Sender<Cmd>, volume: f64) -> Self {
        let now = Instant::now();
        Worker {
            shared,
            gen,
            device,
            tx,
            link: None,
            session: None,
            attempts: 0,
            retry_at: now,
            request: 0,
            queue: vec![],
            ranks: vec![],
            added: 0,
            plays: 0,
            carry: None,
            shuffle: false,
            repeat: 0,
            quality: String::new(),
            volume,
            loads: 0,
            more_asked: None,
            epoch: 0,
            slots: vec![],
            cur: 0,
            items: HashMap::new(),
            asked_at: None,
            want: true,
            needs_load: false,
            loading: None,
            media: None,
            insert: None,
            can_insert: true,
            seek: None,
            advancing: false,
            buffering: true,
            position: 0.0,
            position_at: now,
            duration: None,
            idle_since: None,
            resync: false,
            ticked: now_ms(),
            fails: 0,
            end: None,
        }
    }

    fn pos(&self) -> usize {
        self.slots.get(self.cur).map_or(0, |s| s.pos)
    }

    fn track(&self) -> Option<&Track> {
        self.queue.get(self.pos())
    }

    fn now_at(&self) -> f64 {
        let p = if self.advancing { self.position + self.position_at.elapsed().as_secs_f64() } else { self.position };
        match self.length() {
            d if d > 0.0 => p.min(d),
            _ => p,
        }
    }

    fn length(&self) -> f64 {
        self.duration.filter(|d| *d > 0.0).unwrap_or_else(|| self.track().map_or(0.0, |t| t.duration_ms as f64 / 1000.0))
    }

    fn set_position(&mut self, seconds: f64) {
        self.position = seconds.max(0.0);
        self.position_at = Instant::now();
    }

    fn session_key(&self) -> String {
        format!("cast:{}:{}", self.gen, self.plays)
    }

    fn status(&self) -> CastStatus {
        CastStatus {
            device: self.device.clone(),
            connecting: self.link.as_ref().is_none_or(|l| l.transport.is_none()),
            buffering: self.buffering,
            playback: ConnectPlayback {
                track: self.track().cloned(),
                queue: self.queue.clone(),
                index: self.pos() as u32,
                position: self.now_at(),
                duration: self.length(),
                playing: self.want,
                volume: self.volume,
                shuffle: self.shuffle,
                repeat: self.repeat,
            },
            session: self.session_key(),
            at_ms: now_ms(),
        }
    }

    fn publish(&self) {
        self.shared.source.listening(self.track().cloned(), self.session_key(), self.advancing);
        self.shared.publish(self.gen, self.status());
    }

    fn load(&mut self, p: ConnectPlayback, quality: String) {
        let index = p.index as usize;
        let (mut queue, mut at) = if p.queue.get(index).is_some() { (p.queue, index) } else { (p.track.into_iter().collect(), 0) };
        if queue.is_empty() {
            return;
        }
        let mut ranks: Vec<usize> = (0..queue.len()).collect();
        if p.shuffle {
            ranks[at + 1..].shuffle(&mut rand::rng());
        }
        let cut = at.saturating_sub(KEEP_BEFORE);
        ranks.drain(..cut);
        at -= cut;
        ranks.truncate(KEEP_TOTAL);
        queue = ranks.iter().map(|i| queue[*i].clone()).collect();
        self.queue = queue;
        self.ranks = ranks;
        self.added = 0;
        self.plays += 1;
        self.shuffle = p.shuffle;
        self.repeat = p.repeat;
        self.quality = quality;
        self.loads += 1;
        self.more_asked = None;
        self.fails = 0;
        self.want = p.playing;
        self.play_from(at, p.position);
    }

    fn play_from(&mut self, pos: usize, seconds: f64) {
        self.epoch += 1;
        self.carry = None;
        self.slots = vec![Slot::new(pos)];
        self.cur = 0;
        self.items.clear();
        self.asked_at = None;
        self.needs_load = true;
        self.loading = None;
        self.insert = None;
        self.can_insert = true;
        self.seek = None;
        self.advancing = false;
        self.buffering = true;
        self.duration = None;
        self.idle_since = None;
        self.set_position(seconds);
    }

    fn go(&mut self, pos: usize) {
        self.want = true;
        self.plays += 1;
        self.moved(self.pos(), pos);
        self.play_from(pos, 0.0);
        if let Some(t) = self.track() {
            self.shared.source.started(t);
        }
        self.publish();
    }

    fn moved(&mut self, from: usize, to: usize) {
        self.added = if to >= from { self.added.saturating_sub(to - from) } else { 0 };
    }

    fn reorder(&mut self, pos: usize) {
        if self.needs_load || self.loading.is_some() {
            let at = self.position;
            self.play_from(pos, at);
            return self.publish();
        }
        let tag = self.carry.take().filter(|_| self.cur == 0).unwrap_or_else(|| self.tag(self.cur));
        let gone: Vec<i64> = self.items.iter().filter(|(_, i)| **i > self.cur).map(|(n, _)| *n).collect();
        self.items.retain(|_, i| *i == self.cur);
        self.items.values_mut().for_each(|i| *i = 0);
        let now = self.slots.swap_remove(self.cur);
        self.slots = vec![Slot { pos, ..now }];
        self.cur = 0;
        self.epoch += 1;
        self.carry = Some(tag);
        self.asked_at = None;
        self.insert = None;
        self.can_insert = true;
        if !gone.is_empty() {
            self.media_ask(json!({"type": "QUEUE_REMOVE", "itemIds": gone}));
        }
        self.publish();
    }

    fn add(&mut self, tracks: Vec<Track>, next: bool) {
        if tracks.is_empty() {
            return;
        }
        let pos = self.pos();
        let at = (pos + 1 + if next { 0 } else { self.added }).min(self.queue.len());
        let rank = self.ranks[pos];
        self.added += tracks.len();
        self.ranks.splice(at..at, vec![rank; tracks.len()]);
        self.queue.splice(at..at, tracks);
        self.reorder(pos);
    }

    fn remove(&mut self, i: usize) {
        let pos = self.pos();
        if i == pos || i >= self.queue.len() {
            return;
        }
        self.queue.remove(i);
        self.ranks.remove(i);
        if i > pos && i <= pos + self.added {
            self.added -= 1;
        }
        self.reorder(pos - usize::from(i < pos));
    }

    fn move_to(&mut self, from: usize, to: usize) {
        let pos = self.pos();
        if from == to || from.max(to) >= self.queue.len() {
            return;
        }
        let t = self.queue.remove(from);
        self.queue.insert(to, t);
        let rank = self.ranks.remove(from);
        self.ranks.insert(to, rank);
        self.reorder(match pos {
            p if p == from => to,
            p if from < p && to >= p => p - 1,
            p if from > p && to <= p => p + 1,
            p => p,
        });
    }

    fn set_shuffle(&mut self, on: bool) {
        if on == self.shuffle {
            return;
        }
        self.shuffle = on;
        let pos = self.pos();
        let start = (pos + 1 + self.added).min(self.queue.len());
        let mut rest: Vec<(usize, Track)> = self.ranks.drain(start..).zip(self.queue.drain(start..)).collect();
        if on {
            rest.shuffle(&mut rand::rng());
        } else {
            rest.sort_by_key(|r| r.0);
        }
        for (rank, track) in rest {
            self.ranks.push(rank);
            self.queue.push(track);
        }
        self.reorder(pos);
    }

    fn following(&self, pos: usize) -> Option<usize> {
        match self.repeat {
            2 => Some(pos),
            _ if pos + 1 < self.queue.len() => Some(pos + 1),
            1 => Some(0),
            _ => None,
        }
    }

    fn plan(&mut self) {
        while self.slots.len() <= self.cur + AHEAD {
            let Some(next) = self.slots.last().and_then(|s| self.following(s.pos)) else { break };
            self.slots.push(Slot::new(next));
        }
        let left = self.queue.len().saturating_sub(self.pos() + 1);
        if self.repeat == 0 && left < AUTOPLAY_BELOW && self.more_asked != Some(self.queue.len()) && self.media.is_some() && self.shared.source.autoplay() {
            self.more_asked = Some(self.queue.len());
            let at = self.pos();
            let mut seeds: Vec<Track> = self.queue[..=at].iter().rev().take(5).cloned().collect();
            seeds.dedup_by(|a, b| a.id == b.id);
            let job = self.shared.source.more(seeds, self.queue.iter().map(|t| t.id.clone()).collect());
            let (tx, load) = (self.tx.clone(), self.loads);
            spawn(async move {
                let _ = tx.send(Cmd::More { load, tracks: job.await });
            });
        }
        self.resolve_next();
    }

    fn resolve_next(&mut self) {
        let open = self.slots.iter().skip(self.cur).any(|s| s.asked && s.media.is_none() && !s.failed);
        if open {
            return;
        }
        let Some(i) = (self.cur..self.slots.len()).find(|i| !self.slots[*i].asked) else { return };
        if i > self.cur + 1 && self.asked_at.is_some_and(|t| t.elapsed() < RESOLVE_GAP) {
            return;
        }
        self.asked_at = Some(Instant::now());
        self.slots[i].asked = true;
        let job = self.shared.source.resolve(&self.queue[self.slots[i].pos], &self.quality);
        let (tx, epoch) = (self.tx.clone(), self.epoch);
        spawn(async move {
            let _ = tx.send(Cmd::Resolved { epoch, slot: i, media: job.await });
        });
    }

    fn run(mut self, rx: Receiver<Cmd>) {
        loop {
            let first = if self.link.is_none() {
                match rx.recv_timeout(TICK) {
                    Ok(c) => Some(c),
                    Err(RecvTimeoutError::Timeout) => None,
                    Err(RecvTimeoutError::Disconnected) => return,
                }
            } else {
                None
            };
            let mut next = first;
            loop {
                let cmd = match next.take() {
                    Some(c) => c,
                    None => match rx.try_recv() {
                        Ok(c) => c,
                        Err(TryRecvError::Empty) => break,
                        Err(TryRecvError::Disconnected) => return,
                    },
                };
                if matches!(cmd, Cmd::Stop) {
                    return self.leave();
                }
                self.handle(cmd);
            }
            if self.link.is_none() && Instant::now() >= self.retry_at {
                self.connect();
            }
            self.plan();
            self.tick();
            if self.link.is_some() {
                self.pump();
            }
            if let Some(reason) = self.end {
                if reason == CastEnd::Failed {
                    self.leave();
                }
                return self.shared.finish(Some(self.gen), reason);
            }
        }
    }

    fn leave(&mut self) {
        if let Some(s) = self.session.clone().filter(|_| self.link.as_ref().is_some_and(|l| l.transport.is_some())) {
            self.ask(NS_RECEIVER, PLATFORM, json!({"type": "STOP", "sessionId": s}));
            self.post(NS_CONNECTION, PLATFORM, json!({"type": "CLOSE"}));
        }
        self.link = None;
    }

    fn connect(&mut self) {
        match (self.shared.open)(&self.device.host, self.device.port) {
            Ok(stream) => {
                let now = Instant::now();
                self.link = Some(Link {
                    wire: MessageManager::new(Wire { inner: stream, buf: vec![], ready: 0 }),
                    heard: now,
                    pinged: now,
                    polled: now,
                    opened: now,
                    launch: None,
                    transport: None,
                });
                self.post(NS_CONNECTION, PLATFORM, json!({"type": "CONNECT", "origin": {}}));
                if self.session.is_some() {
                    self.ask(NS_RECEIVER, PLATFORM, json!({"type": "GET_STATUS"}));
                } else {
                    let id = self.ask(NS_RECEIVER, PLATFORM, json!({"type": "LAUNCH", "appId": APP}));
                    if let Some(l) = &mut self.link {
                        l.launch = id;
                    }
                }
            }
            Err(_) => self.drop_link(),
        }
    }

    fn drop_link(&mut self) {
        self.link = None;
        if self.loading.take().is_some() {
            self.needs_load = true;
        }
        if self.insert.take().is_some() {
            self.can_insert = false;
        }
        self.attempts += 1;
        let limit = if self.session.is_some() { RETRIES } else { 2 };
        if self.attempts > limit {
            self.end = Some(if self.session.is_some() { CastEnd::Lost } else { CastEnd::Unreachable });
            return;
        }
        self.retry_at = Instant::now() + Duration::from_secs(u64::from(self.attempts.min(5)));
        self.publish();
    }

    fn post(&mut self, ns: &str, to: &str, body: Value) -> bool {
        let Some(l) = &self.link else { return false };
        let sent = l.wire.send(CastMessage {
            namespace: ns.into(),
            source: SENDER.into(),
            destination: to.into(),
            payload: CastMessagePayload::String(body.to_string()),
        });
        if sent.is_err() {
            self.drop_link();
            return false;
        }
        true
    }

    fn ask(&mut self, ns: &str, to: &str, mut body: Value) -> Option<u64> {
        self.request += 1;
        let id = self.request;
        body["requestId"] = json!(id);
        self.post(ns, to, body).then_some(id)
    }

    fn media_ask(&mut self, mut body: Value) -> Option<u64> {
        let to = self.link.as_ref()?.transport.clone()?;
        body["mediaSessionId"] = json!(self.media?);
        self.ask(NS_MEDIA, &to, body)
    }

    fn item(&self, i: usize) -> Option<Value> {
        let slot = &self.slots[i];
        let (t, m) = (self.queue.get(slot.pos)?, slot.media.as_ref()?);
        let mut meta = json!({"metadataType": 3, "title": t.title, "artist": t.artist_line()});
        if let Some(a) = &t.album_title {
            meta["albumName"] = json!(a);
        }
        if let Some(a) = t.artwork.as_ref().filter(|a| a.starts_with("http")) {
            meta["images"] = json!([{"url": a}]);
        }
        let mut media = json!({
            "contentId": m.url,
            "contentType": m.mime,
            "streamType": "BUFFERED",
            "metadata": meta,
            "customData": {"mono": self.tag(i)},
        });
        if t.duration_ms > 0 {
            media["duration"] = json!(t.duration_ms as f64 / 1000.0);
        }
        Some(json!({"media": media, "autoplay": true, "startTime": 0, "preloadTime": 20}))
    }

    fn tag(&self, i: usize) -> String {
        format!("{}:{}:{i}", self.gen, self.epoch)
    }

    fn send_load(&mut self) {
        let Some(to) = self.link.as_ref().and_then(|l| l.transport.clone()) else { return };
        let Some(mut item) = self.item(self.cur) else { return };
        item["autoplay"] = json!(self.want);
        item["startTime"] = json!(self.position);
        let body = json!({
            "type": "QUEUE_LOAD",
            "sessionId": self.session,
            "items": [item],
            "startIndex": 0,
            "currentTime": self.position,
            "repeatMode": "REPEAT_OFF",
        });
        self.needs_load = false;
        self.slots[self.cur].sent = true;
        match self.ask(NS_MEDIA, &to, body) {
            Some(id) => self.loading = Some((id, Instant::now())),
            None => self.needs_load = true,
        }
    }

    fn send_insert(&mut self) {
        let Some(last) = self.slots.iter().rposition(|s| s.sent) else { return };
        let mut picks = vec![];
        for i in last.max(self.cur) + 1..self.slots.len() {
            let s = &self.slots[i];
            if s.failed {
                continue;
            }
            if s.media.is_none() {
                break;
            }
            picks.push(i);
        }
        let items: Vec<Value> = picks.iter().filter_map(|i| self.item(*i)).collect();
        if items.is_empty() {
            return;
        }
        if let Some(id) = self.media_ask(json!({"type": "QUEUE_INSERT", "items": items})) {
            self.insert = Some(id);
            for i in picks {
                self.slots[i].sent = true;
            }
        }
    }

    fn tick(&mut self) {
        let clock = now_ms();
        if clock - self.ticked > AWAY_AFTER_MS {
            self.resync = true;
        }
        self.ticked = clock;
        if self.needs_load && self.slots[self.cur].failed {
            self.fail();
        }
        let Some(l) = &mut self.link else { return };
        let now = Instant::now();
        if now - l.heard > SILENT_AFTER {
            return self.drop_link();
        }
        let ping = now - l.pinged > PING_EVERY;
        if ping {
            l.pinged = now;
        }
        let joined = l.transport.is_some();
        let poll = now - l.polled > if joined { POLL_EVERY } else { Duration::from_secs(3) };
        if poll {
            l.polled = now;
        }
        let waited = now - l.opened;
        if ping {
            self.post(NS_HEARTBEAT, PLATFORM, json!({"type": "PING"}));
        }
        if !joined {
            if waited > JOIN_TIMEOUT {
                self.end = Some(CastEnd::Failed);
            } else if poll {
                self.ask(NS_RECEIVER, PLATFORM, json!({"type": "GET_STATUS"}));
            }
            return;
        }
        if self.needs_load {
            return self.send_load();
        }
        if self.loading.is_some_and(|(_, at)| at.elapsed() > LOAD_TIMEOUT) {
            self.loading = None;
            return self.fail();
        }
        if self.loading.is_some() {
            return;
        }
        if self.idle_since.is_some_and(|t| t.elapsed() > FINISH_GRACE) {
            return self.finished();
        }
        if self.media.is_none() {
            return;
        }
        if self.can_insert && self.insert.is_none() && self.idle_since.is_none() {
            self.send_insert();
        }
        if poll {
            self.media_ask(json!({"type": "GET_STATUS"}));
        }
    }

    fn finished(&mut self) {
        self.idle_since = None;
        self.media = None;
        self.shared.source.completed();
        let next = (self.cur + 1..self.slots.len()).find(|i| !self.slots[*i].failed).map(|i| self.slots[i].pos);
        let next = next.or_else(|| self.following(self.pos()).filter(|_| self.slots.len() == self.cur + 1));
        match next {
            Some(pos) => self.go(pos),
            None => self.rest(0.0),
        }
    }

    fn rest(&mut self, seconds: f64) {
        self.want = false;
        self.advancing = false;
        self.buffering = false;
        self.media = None;
        self.set_position(seconds);
        self.publish();
    }

    fn fail(&mut self) {
        self.needs_load = false;
        self.idle_since = None;
        let unresolved = self.slots[self.cur].failed;
        if !unresolved && self.quality == "lossless" {
            self.quality = "high".into();
            let (pos, at) = (self.pos(), self.now_at());
            self.play_from(pos, at);
            return self.publish();
        }
        self.fails += 1;
        let next = self.following(self.pos()).filter(|n| *n != self.pos());
        match next {
            Some(n) if self.fails < MAX_FAILS => self.go(n),
            _ => self.end = Some(CastEnd::Failed),
        }
    }

    fn handle(&mut self, cmd: Cmd) {
        match cmd {
            Cmd::Load(p, quality) => {
                self.load(p, quality);
                self.publish();
            }
            Cmd::Act(action, value) => self.act(&action, value),
            Cmd::Add(tracks, next) => self.add(tracks, next),
            Cmd::Move(from, to) => self.move_to(from, to),
            Cmd::Refresh => {
                let now = Instant::now();
                if let Some(l) = &mut self.link {
                    l.pinged = now;
                    l.polled = now;
                    l.heard = l.heard.min(now.checked_sub(SILENT_AFTER - Duration::from_secs(4)).unwrap_or(now));
                    let joined = l.transport.is_some();
                    self.post(NS_HEARTBEAT, PLATFORM, json!({"type": "PING"}));
                    if joined {
                        self.ask(NS_RECEIVER, PLATFORM, json!({"type": "GET_STATUS"}));
                        self.media_ask(json!({"type": "GET_STATUS"}));
                    }
                } else {
                    self.attempts = 0;
                    self.retry_at = now;
                }
            }
            Cmd::Stop => {}
            Cmd::Resolved { epoch, slot, media } => {
                if epoch != self.epoch {
                    return;
                }
                if let Some(s) = self.slots.get_mut(slot) {
                    s.failed = media.is_none();
                    s.media = media;
                }
            }
            Cmd::More { load, tracks } => {
                if load == self.loads && !tracks.is_empty() {
                    let from = self.ranks.iter().max().map_or(0, |r| r + 1);
                    self.ranks.extend(from..from + tracks.len());
                    self.queue.extend(tracks);
                    self.publish();
                }
            }
        }
    }

    fn act(&mut self, action: &str, value: Option<f64>) {
        match action {
            "play" => self.set_playing(true),
            "pause" => self.set_playing(false),
            "toggle" => self.set_playing(!self.want),
            "next" => {
                let pos = self.pos();
                let next = if pos + 1 < self.queue.len() { Some(pos + 1) } else { (self.repeat == 1).then_some(0) };
                if let Some(n) = next {
                    self.go(n);
                }
            }
            "previous" => {
                if self.now_at() > 3.0 || self.pos() == 0 {
                    self.seek_to(0.0);
                } else {
                    self.go(self.pos() - 1);
                }
            }
            "jump" => {
                if let Some(i) = value.map(|v| v.max(0.0) as usize).filter(|i| *i < self.queue.len()) {
                    self.go(i);
                }
            }
            "remove" => {
                if let Some(v) = value.filter(|v| *v >= 0.0) {
                    self.remove(v as usize);
                }
            }
            "shuffle" => self.set_shuffle(value.map_or(!self.shuffle, |v| v > 0.0)),
            "repeat" => {
                let to = value.map_or((self.repeat + 1) % 3, |v| v as i32);
                if to != self.repeat {
                    self.repeat = to;
                    self.reorder(self.pos());
                }
            }
            "seek" => {
                if let Some(v) = value.filter(|v| v.is_finite()) {
                    self.seek_to(v);
                }
            }
            "volume" => {
                if let Some(v) = value.filter(|v| v.is_finite()) {
                    self.volume = v.clamp(0.0, 1.0);
                    self.ask(NS_RECEIVER, PLATFORM, json!({"type": "SET_VOLUME", "volume": {"level": self.volume}}));
                    self.publish();
                }
            }
            _ => {}
        }
    }

    fn set_playing(&mut self, on: bool) {
        if on == self.want {
            return;
        }
        let at = self.now_at();
        self.set_position(at);
        self.want = on;
        if self.loading.is_none() && !self.needs_load {
            if self.media.is_some() {
                self.advancing = self.advancing && on;
                self.media_ask(json!({"type": if on { "PLAY" } else { "PAUSE" }}));
            } else if on {
                let pos = self.pos();
                self.play_from(pos, at);
            }
        }
        self.publish();
    }

    fn seek_to(&mut self, seconds: f64) {
        self.set_position(seconds);
        if self.loading.is_some() {
            self.seek = Some(seconds);
        } else if !self.needs_load && self.media.is_some() {
            self.media_ask(json!({"type": "SEEK", "currentTime": self.position}));
        }
        self.publish();
    }

    fn pump(&mut self) {
        loop {
            let Some(l) = &mut self.link else { return };
            match l.wire.receive() {
                Ok(m) => {
                    l.heard = Instant::now();
                    self.receive(m);
                    if self.end.is_some() || self.needs_load {
                        return;
                    }
                }
                Err(rust_cast::errors::Error::Io(e)) if matches!(e.kind(), io::ErrorKind::WouldBlock | io::ErrorKind::TimedOut) => return,
                Err(rust_cast::errors::Error::Protobuf(_)) => return,
                Err(_) => return self.drop_link(),
            }
        }
    }

    fn receive(&mut self, m: CastMessage) {
        let CastMessagePayload::String(text) = &m.payload else { return };
        let Ok(body) = serde_json::from_str::<Value>(text) else { return };
        let kind = body["type"].as_str().unwrap_or_default();
        match (m.namespace.as_str(), kind) {
            (NS_HEARTBEAT, "PING") => {
                self.post(NS_HEARTBEAT, &m.source, json!({"type": "PONG"}));
            }
            (NS_CONNECTION, "CLOSE") => {
                if m.source == PLATFORM {
                    self.drop_link();
                } else if self.link.as_ref().is_some_and(|l| l.transport.as_deref() == Some(&m.source)) {
                    self.ask(NS_RECEIVER, PLATFORM, json!({"type": "GET_STATUS"}));
                }
            }
            (NS_RECEIVER, "RECEIVER_STATUS") => self.receiver_status(&body),
            (NS_RECEIVER, "LAUNCH_ERROR") => self.end = Some(CastEnd::Failed),
            (NS_MEDIA, "MEDIA_STATUS") => self.media_status(&body),
            (NS_MEDIA, "LOAD_FAILED" | "INVALID_REQUEST" | "INVALID_PLAYER_STATE") => self.refused(&body),
            _ => {}
        }
    }

    fn refused(&mut self, body: &Value) {
        let id = body["requestId"].as_u64().unwrap_or(0);
        if self.loading.is_some_and(|(r, _)| r == id) {
            self.loading = None;
            self.fail();
        } else if self.insert == Some(id) {
            self.insert = None;
            self.can_insert = false;
        }
    }

    fn receiver_status(&mut self, body: &Value) {
        let st = &body["status"];
        if let Some(v) = st["volume"]["level"].as_f64() {
            if (v - self.volume).abs() > 0.001 {
                self.volume = v.clamp(0.0, 1.0);
                if self.link.as_ref().is_some_and(|l| l.transport.is_some()) {
                    self.publish();
                }
            }
        }
        let Some(l) = &self.link else { return };
        let apps = st["applications"].as_array().map(Vec::as_slice).unwrap_or_default();
        if l.transport.is_some() {
            if !apps.iter().any(|a| a["sessionId"].as_str() == self.session.as_deref()) {
                self.end = Some(CastEnd::Closed);
            }
            return;
        }
        let app = if let Some(s) = &self.session {
            let found = apps.iter().find(|a| a["sessionId"].as_str() == Some(s));
            if found.is_none() {
                self.end = Some(CastEnd::Closed);
                return;
            }
            found
        } else {
            let answered = l.launch.is_some() && l.launch == body["requestId"].as_u64();
            apps.iter().find(|a| a["appId"].as_str() == Some(APP)).filter(|_| answered || l.opened.elapsed() > Duration::from_secs(5))
        };
        let Some((Some(session), Some(transport))) = app.map(|a| (a["sessionId"].as_str(), a["transportId"].as_str())) else { return };
        self.resync = self.session.is_some();
        self.session = Some(session.to_string());
        self.attempts = 0;
        let transport = transport.to_string();
        if let Some(l) = &mut self.link {
            l.transport = Some(transport.clone());
        }
        self.post(NS_CONNECTION, &transport, json!({"type": "CONNECT", "origin": {}}));
        self.ask(NS_MEDIA, &transport, json!({"type": "GET_STATUS"}));
        self.publish();
    }

    fn slot_of(&self, media: &Value) -> Option<usize> {
        let tag = media["customData"]["mono"].as_str()?;
        if self.carry.as_deref() == Some(tag) {
            return Some(0);
        }
        let i: usize = tag.strip_prefix(&format!("{}:{}:", self.gen, self.epoch))?.parse().ok()?;
        (i < self.slots.len()).then_some(i)
    }

    fn stale(&self, media: &Value) -> bool {
        self.slot_of(media).is_none() && media["customData"]["mono"].as_str().is_some_and(|t| t.starts_with(&format!("{}:", self.gen)))
    }

    fn slot_by_url(&self, media: &Value) -> Option<usize> {
        let url = media["contentId"].as_str()?;
        let hit = |i: &usize| self.slots[*i].media.as_ref().is_some_and(|m| m.url == url);
        (self.cur..self.slots.len()).find(hit).or_else(|| (0..self.cur).find(hit))
    }

    fn media_status(&mut self, body: &Value) {
        let id = body["requestId"].as_u64().unwrap_or(0);
        if self.insert == Some(id) {
            self.insert = None;
        }
        let Some(st) = body["status"].as_array().and_then(|a| a.first()) else {
            if id != 0 && self.media.is_some() && self.loading.is_none() && !self.needs_load && self.idle_since.is_none() {
                let at = self.now_at();
                self.rest(at);
            }
            return;
        };
        let Some(sid) = st["mediaSessionId"].as_i64() else { return };
        let ours = self.slot_of(&st["media"]);
        if self.needs_load {
            return;
        }
        if let Some((req, _)) = self.loading {
            if req != id && ours.is_none() {
                return;
            }
            self.loading = None;
            self.media = Some(sid);
            self.insert = None;
            if let Some(s) = self.seek.take() {
                self.set_position(s);
                self.media_ask(json!({"type": "SEEK", "currentTime": s}));
            }
            if !self.want {
                self.media_ask(json!({"type": "PAUSE"}));
            }
        } else if self.media != Some(sid) {
            if ours.is_some() {
                self.media = Some(sid);
            } else if self.stale(&st["media"]) {
                return;
            } else {
                if self.media.is_some() && st["media"].is_object() && self.slot_by_url(&st["media"]).is_none() {
                    self.end = Some(CastEnd::Closed);
                }
                return;
            }
        }
        if self.stale(&st["media"]) {
            if self.slots.len() < 2 && self.following(self.pos()).is_none() {
                self.media_ask(json!({"type": "PAUSE"}));
            }
            return self.finished();
        }
        for it in st["items"].as_array().into_iter().flatten() {
            if let (Some(n), Some(i)) = (it["itemId"].as_i64(), self.slot_of(&it["media"])) {
                self.items.insert(n, i);
            }
        }
        let at = ours
            .or_else(|| st["currentItemId"].as_i64().and_then(|n| self.items.get(&n).copied()))
            .or_else(|| self.slot_by_url(&st["media"]))
            .unwrap_or(self.cur);
        if let (Some(n), Some(i)) = (st["currentItemId"].as_i64(), ours) {
            self.items.insert(n, i);
        }
        let before = (self.cur, self.want, self.advancing, self.buffering, self.now_at(), self.duration);
        if at != self.cur {
            self.shared.source.completed();
            let from = self.pos();
            self.cur = at;
            self.plays += 1;
            self.moved(from, self.pos());
            self.duration = None;
            self.set_position(0.0);
            if let Some(t) = self.track() {
                self.shared.source.started(t);
            }
        }
        if let Some(d) = st["media"]["duration"].as_f64().filter(|d| *d > 0.0) {
            self.duration = Some(d);
        }
        if let Some(t) = st["currentTime"].as_f64() {
            self.set_position(t);
        }
        let resync = std::mem::take(&mut self.resync);
        let state = st["playerState"].as_str().unwrap_or_default();
        self.advancing = state == "PLAYING";
        self.buffering = matches!(state, "BUFFERING" | "LOADING");
        match state {
            "PLAYING" | "BUFFERING" => {
                self.want = true;
                self.idle_since = None;
                if state == "PLAYING" {
                    self.fails = 0;
                }
            }
            "PAUSED" => {
                self.want = false;
                self.idle_since = None;
            }
            "IDLE" if st["loadingItemId"].is_null() && st["extendedStatus"].is_null() => match st["idleReason"].as_str() {
                Some("FINISHED") if resync => {
                    return self.rest(0.0);
                }
                Some("FINISHED") => {
                    self.idle_since.get_or_insert_with(Instant::now);
                }
                Some("ERROR") => return self.fail(),
                Some("CANCELLED") => {
                    let p = before.4;
                    return self.rest(p);
                }
                _ => {}
            },
            _ => {}
        }
        let after = (self.cur, self.want, self.advancing, self.buffering, self.now_at(), self.duration);
        if (before.0, before.1, before.2, before.3, before.5) != (after.0, after.1, after.2, after.3, after.5) || (before.4 - after.4).abs() > 1.5 {
            self.publish();
        }
    }
}

#[cfg(test)]
#[path = "cast_tests.rs"]
mod tests;
