use super::*;
use std::collections::HashSet;
use std::net::TcpListener;
use std::sync::atomic::AtomicBool;

const SONG: f64 = 1.2;

fn track(id: &str) -> Track {
    serde_json::from_value(json!({"id": id, "title": format!("Song {id}"), "artists": [{"id": "a", "name": "Artist"}], "albumTitle": "Album", "artwork": "https://img.test/a.jpg", "durationMs": 1200})).unwrap()
}

fn playback(ids: &[&str], index: u32) -> ConnectPlayback {
    let queue: Vec<Track> = ids.iter().map(|i| track(i)).collect();
    ConnectPlayback { track: queue.get(index as usize).cloned(), queue, index, position: 0.0, duration: SONG, playing: true, volume: 1.0, shuffle: false, repeat: 0 }
}

#[derive(Default)]
struct FakeSource {
    missing: HashSet<String>,
    more: Vec<String>,
    started: Mutex<Vec<String>>,
    asked: Mutex<Vec<String>>,
    completed: Mutex<u32>,
}

impl CastSource for FakeSource {
    fn resolve(&self, track: &Track, quality: &str) -> BoxFuture<'static, Option<Media>> {
        self.asked.lock().unwrap().push(format!("{}:{quality}", track.id));
        let media = (!self.missing.contains(&track.id)).then(|| Media { url: format!("https://songs.test/{}?q={quality}", track.id), mime: "audio/flac" });
        Box::pin(async move { media })
    }
    fn more(&self, _: Vec<Track>, queued: Vec<String>) -> BoxFuture<'static, Vec<Track>> {
        let fresh = self.more.iter().filter(|i| !queued.contains(i)).map(|i| track(i)).collect();
        Box::pin(async move { fresh })
    }
    fn autoplay(&self) -> bool {
        !self.more.is_empty()
    }
    fn started(&self, track: &Track) {
        self.started.lock().unwrap().push(track.id.clone());
    }
    fn listening(&self, _: Option<Track>, _: String, _: bool) {}
    fn completed(&self) {
        *self.completed.lock().unwrap() += 1;
    }
}

struct Item {
    id: i64,
    body: Value,
}

#[derive(Default)]
struct Tv {
    running: bool,
    session: i64,
    items: Vec<Item>,
    at: usize,
    next_item: i64,
    position: f64,
    since: Option<Instant>,
    done: bool,
    volume: f64,
    played: Vec<String>,
    log: Vec<String>,
}

#[derive(Default)]
struct Rules {
    refuse: Vec<&'static str>,
    no_insert: bool,
    no_echo: bool,
    hide_items: bool,
}

struct FakeTv {
    port: u16,
    tv: Arc<Mutex<Tv>>,
    cut: Arc<AtomicBool>,
    close: Arc<AtomicBool>,
}

impl Tv {
    fn url(&self) -> String {
        self.items.get(self.at).and_then(|i| i.body["media"]["contentId"].as_str()).unwrap_or_default().to_string()
    }
    fn now(&self) -> f64 {
        self.position + self.since.map_or(0.0, |s| s.elapsed().as_secs_f64())
    }
    fn begin(&mut self, at: usize, position: f64, playing: bool) {
        self.at = at;
        self.position = position;
        self.since = playing.then(Instant::now);
        self.done = false;
        let url = self.url();
        self.played.push(url);
    }
    fn receiver(&self, id: u64) -> Value {
        let apps = if self.running { json!([{"appId": APP, "sessionId": "app-1", "transportId": "web-1"}]) } else { json!([]) };
        json!({"type": "RECEIVER_STATUS", "requestId": id, "status": {"applications": apps, "volume": {"level": self.volume}}})
    }
    fn media(&self, id: u64, rules: &Rules) -> Value {
        let echo = !rules.no_echo;
        let Some(item) = self.items.get(self.at) else { return json!({"type": "MEDIA_STATUS", "requestId": id, "status": []}) };
        let mut media = item.body["media"].clone();
        if !echo {
            media.as_object_mut().unwrap().remove("customData");
        }
        let state = if self.done { "IDLE" } else if self.since.is_some() { "PLAYING" } else { "PAUSED" };
        let items: Vec<Value> = self.items.iter().map(|i| json!({"itemId": i.id, "media": if echo { i.body["media"].clone() } else { Value::Null }})).collect();
        let mut st = json!({"items": items, "mediaSessionId": self.session, "playerState": state, "currentTime": self.now(), "currentItemId": item.id, "media": media});
        if rules.hide_items {
            st.as_object_mut().unwrap().remove("items");
        }
        if self.done {
            st["idleReason"] = json!("FINISHED");
        }
        json!({"type": "MEDIA_STATUS", "requestId": id, "status": [st]})
    }
}

fn plain(host: &str, port: u16) -> io::Result<Stream> {
    let tcp = dial(host, port)?;
    tcp.set_read_timeout(Some(Duration::from_millis(20)))?;
    Ok(Box::new(tcp))
}

fn fake(rules: Rules) -> FakeTv {
    let server = TcpListener::bind("127.0.0.1:0").unwrap();
    let port = server.local_addr().unwrap().port();
    let tv = Arc::new(Mutex::new(Tv { volume: 0.5, ..Tv::default() }));
    let (cut, close) = (Arc::new(AtomicBool::new(false)), Arc::new(AtomicBool::new(false)));
    let out = FakeTv { port, tv: tv.clone(), cut: cut.clone(), close: close.clone() };
    std::thread::spawn(move || {
        for conn in server.incoming() {
            let Ok(conn) = conn else { return };
            serve(conn, &rules, &tv, &cut, &close);
        }
    });
    out
}

fn serve(conn: TcpStream, rules: &Rules, tv: &Mutex<Tv>, cut: &AtomicBool, close: &AtomicBool) {
    conn.set_read_timeout(Some(Duration::from_millis(20))).unwrap();
    let wire = MessageManager::new(Wire { inner: conn, buf: vec![], ready: 0 });
    let say = |ns: &str, from: &str, body: Value| {
        let _ = wire.send(CastMessage { namespace: ns.into(), source: from.into(), destination: SENDER.into(), payload: CastMessagePayload::String(body.to_string()) });
    };
    loop {
        if cut.swap(false, Ordering::SeqCst) {
            return;
        }
        let mut t = tv.lock().unwrap();
        if close.swap(false, Ordering::SeqCst) {
            t.running = false;
            say(NS_RECEIVER, PLATFORM, t.receiver(0));
        }
        if t.since.is_some() && t.now() >= SONG {
            if t.at + 1 < t.items.len() {
                let n = t.at + 1;
                t.begin(n, 0.0, true);
            } else {
                t.position = SONG;
                t.since = None;
                t.done = true;
            }
            say(NS_MEDIA, "web-1", t.media(0, rules));
        }
        drop(t);
        let m = match wire.receive() {
            Ok(m) => m,
            Err(rust_cast::errors::Error::Io(e)) if matches!(e.kind(), io::ErrorKind::WouldBlock | io::ErrorKind::TimedOut) => continue,
            Err(_) => return,
        };
        let CastMessagePayload::String(text) = m.payload else { continue };
        let b: Value = serde_json::from_str(&text).unwrap();
        let id = b["requestId"].as_u64().unwrap_or(0);
        let kind = b["type"].as_str().unwrap().to_string();
        let mut t = tv.lock().unwrap();
        t.log.push(kind.clone());
        match (m.namespace.as_str(), kind.as_str()) {
            (NS_HEARTBEAT, "PING") => say(NS_HEARTBEAT, PLATFORM, json!({"type": "PONG"})),
            (NS_RECEIVER, "LAUNCH") => {
                t.running = true;
                say(NS_RECEIVER, PLATFORM, t.receiver(id));
            }
            (NS_RECEIVER, "STOP") => {
                t.running = false;
                t.items.clear();
                say(NS_RECEIVER, PLATFORM, t.receiver(id));
            }
            (NS_RECEIVER, "SET_VOLUME") => {
                t.volume = b["volume"]["level"].as_f64().unwrap();
                say(NS_RECEIVER, PLATFORM, t.receiver(id));
            }
            (NS_RECEIVER, "GET_STATUS") => say(NS_RECEIVER, PLATFORM, t.receiver(id)),
            (NS_MEDIA, "QUEUE_LOAD") => {
                let url = b["items"][0]["media"]["contentId"].as_str().unwrap().to_string();
                if rules.refuse.iter().any(|r| url.contains(r)) {
                    say(NS_MEDIA, "web-1", json!({"type": "LOAD_FAILED", "requestId": id}));
                    continue;
                }
                t.session += 1;
                t.next_item += 1;
                t.items = vec![Item { id: t.next_item, body: b["items"][0].clone() }];
                t.begin(0, b["currentTime"].as_f64().unwrap(), b["items"][0]["autoplay"].as_bool().unwrap());
                say(NS_MEDIA, "web-1", t.media(id, rules));
            }
            (NS_MEDIA, "QUEUE_INSERT") => {
                if rules.no_insert {
                    say(NS_MEDIA, "web-1", json!({"type": "INVALID_REQUEST", "requestId": id}));
                    continue;
                }
                for i in b["items"].as_array().unwrap() {
                    t.next_item += 1;
                    let id = t.next_item;
                    t.items.push(Item { id, body: i.clone() });
                }
                say(NS_MEDIA, "web-1", t.media(id, rules));
            }
            (NS_MEDIA, "QUEUE_REMOVE") => {
                let gone: Vec<i64> = b["itemIds"].as_array().unwrap().iter().filter_map(Value::as_i64).collect();
                let now = t.items[t.at].id;
                assert!(!gone.contains(&now) || t.at > 0);
                t.items.retain(|i| i.id == now || !gone.contains(&i.id));
                t.at = t.items.iter().position(|i| i.id == now).unwrap();
                say(NS_MEDIA, "web-1", t.media(id, rules));
            }
            (NS_MEDIA, kind) => {
                match kind {
                    "PAUSE" => {
                        t.position = t.now();
                        t.since = None;
                    }
                    "PLAY" => {
                        t.since.get_or_insert_with(Instant::now);
                    }
                    "SEEK" => {
                        t.position = b["currentTime"].as_f64().unwrap();
                        t.since = t.since.map(|_| Instant::now());
                    }
                    _ => {}
                }
                say(NS_MEDIA, "web-1", t.media(id, rules));
            }
            _ => {}
        }
    }
}

#[derive(Default)]
struct Seen {
    all: Mutex<Vec<CastStatus>>,
    end: Mutex<Option<(CastStatus, CastEnd)>>,
}

impl CastListener for Seen {
    fn on_status(&self, status: CastStatus) {
        assert!(self.end.lock().unwrap().is_none(), "status after end");
        self.all.lock().unwrap().push(status);
    }
    fn on_end(&self, status: CastStatus, reason: CastEnd) {
        *self.end.lock().unwrap() = Some((status, reason));
    }
}

struct Rig {
    cast: Arc<Cast>,
    seen: Arc<Seen>,
    source: Arc<FakeSource>,
    tv: FakeTv,
}

fn rig(source: FakeSource, rules: Rules) -> Rig {
    let (source, tv, seen) = (Arc::new(source), fake(rules), Arc::new(Seen::default()));
    let cast = Cast::with_source(source.clone(), plain);
    cast.set_listener(Some(seen.clone()));
    Rig { cast, seen, source, tv }
}

impl Rig {
    fn start(&self, p: ConnectPlayback) {
        let device = CastDevice { id: "d".into(), name: "TV".into(), kind: "tv".into(), host: "127.0.0.1".into(), port: self.tv.port };
        self.cast.start(device, p, "lossless".into());
    }
    fn wait(&self, what: &str, f: impl Fn(&Rig) -> bool) {
        let t = Instant::now();
        while !f(self) {
            if t.elapsed() > Duration::from_secs(12) {
                let log = self.tv.tv.lock().unwrap().log.clone();
                panic!("timed out: {what}; tv log {log:?}; played {:?}; end {:?}; queue {:?}", self.played(), self.end(), ids(&self.last().playback));
            }
            std::thread::sleep(Duration::from_millis(10));
        }
    }
    fn last(&self) -> CastStatus {
        self.seen.all.lock().unwrap().last().unwrap().clone()
    }
    fn song(&self) -> String {
        self.last().playback.track.unwrap().id
    }
    fn end(&self) -> Option<CastEnd> {
        self.seen.end.lock().unwrap().as_ref().map(|e| e.1)
    }
    fn played(&self) -> Vec<String> {
        self.tv.tv.lock().unwrap().played.iter().map(|u| u.trim_start_matches("https://songs.test/").to_string()).collect()
    }
    fn steady(&self) -> bool {
        let s = self.last();
        !s.connecting && !s.buffering && s.playback.playing
    }
}

#[test]
fn plays_the_queue_by_itself() {
    let r = rig(FakeSource::default(), Rules::default());
    r.start(playback(&["1", "2", "3"], 0));
    r.wait("ended", |r| r.played().len() == 3 && !r.last().playback.playing);
    assert_eq!(r.played(), ["1?q=lossless", "2?q=lossless", "3?q=lossless"]);
    let log = r.tv.tv.lock().unwrap().log.clone();
    assert_eq!(log.iter().filter(|l| *l == "QUEUE_LOAD").count(), 1);
    assert_eq!(*r.source.started.lock().unwrap(), ["2", "3"]);
    assert_eq!(*r.source.completed.lock().unwrap(), 3);
    assert_eq!(r.song(), "3");
    assert!(r.end().is_none());
    r.cast.command("play".into(), None);
    r.wait("replay", |r| r.played().len() == 4);
}

#[test]
fn follows_songs_without_custom_data() {
    let r = rig(FakeSource::default(), Rules { no_echo: true, ..Rules::default() });
    r.start(playback(&["1", "2", "3"], 0));
    r.wait("third song", |r| r.song() == "3");
    assert_eq!(r.played().len(), 3);
}

#[test]
fn controls() {
    let r = rig(FakeSource::default(), Rules::default());
    r.start(playback(&["1", "2", "3"], 1));
    r.wait("playing", Rig::steady);
    assert_eq!(r.last().playback.volume, 0.5);
    r.cast.command("toggle".into(), None);
    r.wait("tv paused", |r| r.tv.tv.lock().unwrap().since.is_none());
    assert!(!r.last().playback.playing);
    r.cast.command("seek".into(), Some(0.7));
    r.wait("tv seeked", |r| r.tv.tv.lock().unwrap().position == 0.7);
    r.cast.command("volume".into(), Some(0.25));
    r.wait("tv volume", |r| r.tv.tv.lock().unwrap().volume == 0.25);
    r.cast.command("previous".into(), None);
    r.wait("restart", |r| r.song() == "1" || r.last().playback.position < 0.1);
    r.cast.command("next".into(), None);
    r.wait("next", |r| r.song() == "3" && r.steady());
    r.cast.command("jump".into(), Some(0.0));
    r.wait("jump", |r| r.song() == "1" && r.steady());
    r.cast.load(playback(&["8", "9"], 1), "high".into());
    r.wait("new queue", |r| r.song() == "9" && r.steady());
    assert_eq!(r.played().last().unwrap(), "9?q=high");
    r.cast.stop();
    r.wait("app stopped", |r| !r.tv.tv.lock().unwrap().running);
    assert_eq!(r.end(), Some(CastEnd::Stopped));
    assert!(!r.cast.active());
}

#[test]
fn starts_paused_and_midway() {
    let r = rig(FakeSource::default(), Rules::default());
    let mut p = playback(&["1", "2"], 0);
    p.playing = false;
    p.position = 0.6;
    r.start(p);
    r.wait("loaded", |r| !r.last().buffering && r.played().len() == 1);
    let tv = r.tv.tv.lock().unwrap();
    assert!(tv.since.is_none());
    assert_eq!(tv.position, 0.6);
    drop(tv);
    assert!(!r.last().playback.playing);
}

#[test]
fn survives_a_dropped_connection() {
    let r = rig(FakeSource::default(), Rules::default());
    r.start(playback(&["1", "2", "3", "4"], 0));
    r.wait("queued", |r| r.tv.tv.lock().unwrap().items.len() == 4);
    r.tv.cut.store(true, Ordering::SeqCst);
    r.wait("noticed", |r| r.last().connecting);
    r.wait("caught up", |r| !r.last().connecting && r.song() != "1");
    r.wait("done", |r| r.song() == "4");
    let log = r.tv.tv.lock().unwrap().log.clone();
    assert_eq!(log.iter().filter(|l| *l == "LAUNCH").count(), 1);
    assert_eq!(log.iter().filter(|l| *l == "QUEUE_LOAD").count(), 1);
}

#[test]
fn ends_when_the_tv_closes_the_app() {
    let r = rig(FakeSource::default(), Rules::default());
    r.start(playback(&["1", "2"], 0));
    r.wait("playing", Rig::steady);
    r.tv.close.store(true, Ordering::SeqCst);
    r.wait("ended", |r| r.end().is_some());
    assert_eq!(r.end(), Some(CastEnd::Closed));
    assert_eq!(r.seen.end.lock().unwrap().as_ref().unwrap().0.playback.queue.len(), 2);
}

#[test]
fn drops_to_lossy_when_refused() {
    let r = rig(FakeSource::default(), Rules { refuse: vec!["q=lossless"], ..Rules::default() });
    r.start(playback(&["1", "2"], 0));
    r.wait("second", |r| r.song() == "2");
    assert_eq!(r.played(), ["1?q=high", "2?q=high"]);
}

#[test]
fn skips_songs_that_cannot_play() {
    let r = rig(FakeSource { missing: ["1".to_string(), "3".to_string()].into(), ..Default::default() }, Rules::default());
    r.start(playback(&["1", "2", "3", "4"], 0));
    r.wait("fourth", |r| r.song() == "4" && r.played().len() == 2);
    assert_eq!(r.played(), ["2?q=lossless", "4?q=lossless"]);
}

#[test]
fn gives_up_after_repeated_failures() {
    let r = rig(FakeSource::default(), Rules { refuse: vec!["songs"], ..Rules::default() });
    r.start(playback(&["1", "2", "3", "4", "5", "6"], 0));
    r.wait("ended", |r| r.end().is_some());
    assert_eq!(r.end(), Some(CastEnd::Failed));
}

#[test]
fn advances_without_queue_support() {
    let r = rig(FakeSource::default(), Rules { no_insert: true, ..Rules::default() });
    r.start(playback(&["1", "2"], 0));
    r.wait("second", |r| r.played().len() == 2);
    assert_eq!(r.song(), "2");
}

#[test]
fn autoplay_and_repeat() {
    let a = rig(FakeSource { more: vec!["x".into(), "y".into()], ..Default::default() }, Rules::default());
    a.start(playback(&["1"], 0));
    a.wait("autoplay", |r| r.song() == "x");
    assert_eq!(a.last().playback.queue.len(), 3);
    let b = rig(FakeSource::default(), Rules::default());
    let mut p = playback(&["1", "2"], 1);
    p.repeat = 1;
    b.start(p);
    b.wait("wrapped", |r| r.song() == "1");
    let c = rig(FakeSource::default(), Rules::default());
    let mut p = playback(&["1", "2"], 0);
    p.repeat = 2;
    c.start(p);
    c.wait("repeated", |r| r.played().len() == 3);
    assert_eq!(c.song(), "1");
}

#[test]
fn unreachable_device() {
    let port = TcpListener::bind("127.0.0.1:0").unwrap().local_addr().unwrap().port();
    let mut r = rig(FakeSource::default(), Rules::default());
    r.tv.port = port;
    r.start(playback(&["1"], 0));
    r.wait("ended", |r| r.end().is_some());
    assert_eq!(r.end(), Some(CastEnd::Unreachable));
}

#[test]
fn frames_survive_short_reads_and_reject_huge_ones() {
    struct Drip(Vec<u8>, bool);
    impl Read for Drip {
        fn read(&mut self, out: &mut [u8]) -> io::Result<usize> {
            self.1 = !self.1;
            if self.1 {
                return Err(io::ErrorKind::WouldBlock.into());
            }
            if self.0.is_empty() {
                return Ok(0);
            }
            out[0] = self.0.remove(0);
            Ok(1)
        }
    }
    let mut w = Wire { inner: Drip(vec![0, 0, 0, 2, 7, 8], false), buf: vec![], ready: 0 };
    let mut out = [0u8; 6];
    let mut tries = 0;
    while let Err(e) = w.read_exact(&mut out) {
        assert_eq!(e.kind(), io::ErrorKind::WouldBlock);
        tries += 1;
    }
    assert_eq!((tries, out), (6, [0, 0, 0, 2, 7, 8]));
    let mut w = Wire { inner: Drip(vec![255, 0, 0, 0], true), buf: vec![], ready: 0 };
    let e = loop {
        match w.read(&mut out) {
            Err(e) if e.kind() == io::ErrorKind::WouldBlock => {}
            r => break r.unwrap_err(),
        }
    };
    assert_eq!(e.kind(), io::ErrorKind::InvalidData);
}

fn ids(p: &ConnectPlayback) -> Vec<String> {
    p.queue.iter().map(|t| t.id.clone()).collect()
}

fn edit(rules: Rules) {
    let r = rig(FakeSource::default(), rules);
    let mut p = playback(&["1", "2", "3"], 0);
    p.playing = false;
    r.start(p);
    r.wait("queued", |r| r.tv.tv.lock().unwrap().items.len() == 3);
    let session = r.last().session;
    r.cast.enqueue(vec![track("a")], false);
    r.cast.enqueue(vec![track("b")], false);
    r.cast.enqueue(vec![track("c")], true);
    r.cast.command("remove".into(), Some(4.0));
    r.wait("edited", |r| ids(&r.last().playback) == ["1", "c", "a", "b", "3"]);
    r.cast.move_item(4, 1);
    r.wait("moved", |r| ids(&r.last().playback) == ["1", "3", "c", "a", "b"]);
    assert_eq!(r.last().session, session);
    assert_eq!(r.song(), "1");
    r.cast.command("play".into(), None);
    r.wait("ended", |r| r.song() == "b" && !r.last().playback.playing);
    let mut heard = r.played();
    heard.dedup();
    let heard: Vec<&str> = heard.iter().map(|h| &h[..1]).filter(|h| *h != "2").collect();
    assert_eq!(heard, ["1", "3", "c", "a", "b"]);
    assert_eq!(*r.source.started.lock().unwrap(), ["3", "c", "a", "b"]);
}

#[test]
fn edits_the_queue_without_a_reload() {
    edit(Rules::default());
}

#[test]
fn recovers_when_removed_songs_still_play() {
    edit(Rules { hide_items: true, ..Rules::default() });
}

#[test]
fn shuffle_and_repeat_while_playing() {
    let r = rig(FakeSource::default(), Rules::default());
    let all = ["1", "2", "3", "4", "5", "6", "7", "8", "9", "10", "11", "12"];
    r.start(playback(&all, 0));
    r.wait("playing", Rig::steady);
    r.cast.command("shuffle".into(), None);
    r.wait("shuffled", |r| r.last().playback.shuffle);
    let mixed = ids(&r.last().playback);
    assert_ne!(mixed, all);
    assert_eq!(mixed[0], "1");
    r.cast.command("shuffle".into(), None);
    r.wait("back", |r| !r.last().playback.shuffle);
    assert_eq!(ids(&r.last().playback), all);
    r.cast.command("repeat".into(), Some(2.0));
    r.wait("same song again", |r| r.played().len() >= 2);
    r.wait("settled", Rig::steady);
    assert_eq!(r.song(), "1");
    assert_eq!(r.tv.tv.lock().unwrap().log.iter().filter(|l| *l == "QUEUE_LOAD").count(), 1);
}
