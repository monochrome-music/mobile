use crate::account::{Account, ACCOUNT_BASE};
use crate::json::{str_of, Obj};
use crate::models::Track;
use crate::rt::{now_ms, rt};
use crate::sync::{min_track, parse_track};
use futures::{SinkExt, StreamExt};
use serde_json::{json, Value};
use std::sync::{Arc, Mutex};
use std::time::Duration;
use tokio::sync::{mpsc, Notify};
use tokio_tungstenite::tungstenite::Message;
use tokio_tungstenite::Connector;

const HEARTBEAT: Duration = Duration::from_secs(25);
const QUEUE_WINDOW: usize = 100;

#[derive(Debug, Clone, uniffi::Record)]
pub struct ConnectPlayback {
    pub track: Option<Track>,
    pub queue: Vec<Track>,
    pub index: u32,
    pub position: f64,
    pub duration: f64,
    pub playing: bool,
    pub volume: f64,
    pub shuffle: bool,
    pub repeat: i32,
}

#[derive(Debug, Clone, uniffi::Record)]
pub struct ConnectDevice {
    pub id: String,
    pub name: String,
    pub kind: String,
    pub active: bool,
    pub is_self: bool,
}

#[derive(Debug, Clone, uniffi::Record)]
pub struct ConnectStatus {
    pub connected: bool,
    pub devices: Vec<ConnectDevice>,
    pub active: Option<String>,
    pub active_name: Option<String>,
    pub remote: Option<ConnectPlayback>,
    pub remote_at_ms: i64,
}

#[uniffi::export(with_foreign)]
pub trait ConnectListener: Send + Sync {
    fn on_status(&self, status: ConnectStatus);
    fn on_takeover(&self, playback: ConnectPlayback, play: bool);
    fn on_release(&self, by_name: Option<String>);
    fn on_command(&self, action: String, value: Option<f64>);
}

#[derive(Default)]
struct State {
    enabled: bool,
    device_id: String,
    name: String,
    kind: String,
    connected: bool,
    devices: Vec<(String, String, String)>,
    active: Option<String>,
    remote: Option<ConnectPlayback>,
    remote_at: i64,
    skew: i64,
    tx: Option<mpsc::UnboundedSender<String>>,
}

#[derive(uniffi::Object)]
pub struct Connect {
    account: Arc<Account>,
    state: Mutex<State>,
    listener: Mutex<Option<Arc<dyn ConnectListener>>>,
    wake: Notify,
    started: Mutex<bool>,
}

impl Connect {
    pub(crate) fn new(account: Arc<Account>) -> Arc<Self> {
        Arc::new(Connect { account, state: Mutex::new(State::default()), listener: Mutex::new(None), wake: Notify::new(), started: Mutex::new(false) })
    }

    fn listener(&self) -> Option<Arc<dyn ConnectListener>> {
        self.listener.lock().unwrap().clone()
    }

    fn send(&self, kind: &str, payload: Value) -> bool {
        let msg = json!({"type": kind, "payload": payload}).to_string();
        self.state.lock().unwrap().tx.as_ref().is_some_and(|tx| tx.send(msg).is_ok())
    }

    fn status(&self) -> ConnectStatus {
        let s = self.state.lock().unwrap();
        let active_name = s.active.as_ref().and_then(|a| s.devices.iter().find(|d| &d.0 == a)).map(|d| d.1.clone());
        ConnectStatus {
            connected: s.connected,
            devices: s
                .devices
                .iter()
                .map(|(id, name, kind)| ConnectDevice { id: id.clone(), name: name.clone(), kind: kind.clone(), active: s.active.as_ref() == Some(id), is_self: *id == s.device_id })
                .collect(),
            active: s.active.clone(),
            active_name,
            remote: if s.active.is_some() && s.active.as_deref() != Some(&s.device_id) { s.remote.clone() } else { None },
            remote_at_ms: s.remote_at,
        }
    }

    fn emit(&self) {
        if let Some(l) = self.listener() {
            l.on_status(self.status());
        }
    }

    fn handle(&self, m: &Obj) {
        let kind = str_of(m, "type").unwrap_or_default();
        if let Some(t) = m.get("serverTime").and_then(Value::as_i64) {
            self.state.lock().unwrap().skew = now_ms() - t;
        }
        if let Some(list) = m.get("devices").and_then(Value::as_array) {
            let devices: Vec<_> = list
                .iter()
                .filter_map(Value::as_object)
                .filter_map(|d| Some((str_of(d, "id")?, str_of(d, "name").unwrap_or_default(), str_of(d, "kind").unwrap_or_default(), d.get("active").and_then(Value::as_bool).unwrap_or(false))))
                .collect();
            let mut s = self.state.lock().unwrap();
            if kind == "devices" {
                s.active = devices.iter().find(|d| d.3).map(|d| d.0.clone());
            }
            s.devices = devices.into_iter().map(|d| (d.0, d.1, d.2)).collect();
        }
        match kind.as_str() {
            "welcome" | "state" => {
                let mut s = self.state.lock().unwrap();
                s.active = str_of(m, "active");
                if s.active.as_deref() != Some(&s.device_id) {
                    let st = m.get("state").and_then(Value::as_object);
                    s.remote = st.and_then(|st| parse_playback(st, s.skew));
                    s.remote_at = now_ms();
                }
            }
            "release" => {
                let by = str_of(m, "by");
                let name = {
                    let mut s = self.state.lock().unwrap();
                    if s.active.as_deref() == Some(&s.device_id) {
                        s.active = by.clone();
                    }
                    by.as_ref().and_then(|b| s.devices.iter().find(|d| &d.0 == b)).map(|d| d.1.clone())
                };
                if let Some(l) = self.listener() {
                    l.on_release(name);
                }
            }
            "takeover" => {
                let play = m.get("play").and_then(Value::as_bool).unwrap_or(true);
                let pb = {
                    let mut s = self.state.lock().unwrap();
                    s.active = Some(s.device_id.clone());
                    s.remote = None;
                    m.get("state").and_then(Value::as_object).and_then(|st| parse_playback(st, i64::MIN))
                };
                if let (Some(l), Some(pb)) = (self.listener(), pb) {
                    l.on_takeover(pb, play);
                }
            }
            "command" => {
                let action = str_of(m, "action").unwrap_or_default();
                let value = m.get("value").and_then(Value::as_f64);
                if let Some(l) = self.listener() {
                    l.on_command(action, value);
                }
            }
            "error" if str_of(m, "error").as_deref() == Some("unauthorized") => {
                let mut s = self.state.lock().unwrap();
                s.tx = None;
            }
            _ => {}
        }
        self.emit();
    }

    fn reset(&self) {
        {
            let mut s = self.state.lock().unwrap();
            s.connected = false;
            s.devices.clear();
            s.active = None;
            s.remote = None;
            s.tx = None;
        }
        self.emit();
    }

    async fn session(self: &Arc<Self>, token: String) {
        let url = format!("{}/api/connect/ws", ACCOUNT_BASE.replacen("https://", "wss://", 1).replacen("http://", "ws://", 1));
        let Some(ws) = open_socket(&url).await else { return };
        let (mut sink, mut stream) = ws.split();
        let (tx, mut rx) = mpsc::unbounded_channel::<String>();
        let hello = {
            let mut s = self.state.lock().unwrap();
            s.tx = Some(tx.clone());
            s.connected = true;
            json!({"deviceId": s.device_id, "name": s.name, "kind": s.kind})
        };
        let _ = tx.send(json!({"type": "auth", "payload": {"token": token}}).to_string());
        let _ = tx.send(json!({"type": "hello", "payload": hello}).to_string());
        let mut user = self.account.subscribe_user();
        user.borrow_and_update();
        let mut beat = tokio::time::interval(HEARTBEAT);
        beat.tick().await;
        loop {
            tokio::select! {
                out = rx.recv() => {
                    let Some(out) = out else { break };
                    if sink.send(Message::Text(out.into())).await.is_err() { break }
                }
                msg = stream.next() => match msg {
                    Some(Ok(Message::Text(t))) => {
                        if let Ok(Value::Object(m)) = serde_json::from_str::<Value>(&t) { self.handle(&m) }
                    }
                    Some(Ok(Message::Ping(p))) => { let _ = sink.send(Message::Pong(p)).await; }
                    Some(Ok(Message::Close(_))) | None | Some(Err(_)) => break,
                    _ => {}
                },
                _ = beat.tick() => { let _ = tx.send(json!({"type": "heartbeat", "payload": {}}).to_string()); }
                _ = user.changed() => break,
                _ = self.wake.notified() => {
                    if !self.state.lock().unwrap().enabled { break }
                }
            }
            if self.state.lock().unwrap().tx.is_none() {
                break;
            }
        }
        let _ = sink.close().await;
        self.reset();
    }

    async fn run(self: Arc<Self>) {
        let mut retry = 0u32;
        let mut user = self.account.subscribe_user();
        loop {
            let enabled = self.state.lock().unwrap().enabled;
            let token = if enabled { self.account.bearer() } else { None };
            let Some(token) = token else {
                tokio::select! {
                    _ = self.wake.notified() => {}
                    _ = user.changed() => {}
                }
                retry = 0;
                continue;
            };
            let started = now_ms();
            self.session(token).await;
            if now_ms() - started > 30_000 {
                retry = 0;
            }
            let delay = Duration::from_millis((1000u64 << retry.min(5)).min(30_000) + rand::random::<u64>() % 500);
            retry += 1;
            tokio::select! {
                _ = tokio::time::sleep(delay) => {}
                _ = self.wake.notified() => {}
                _ = user.changed() => { retry = 0; }
            }
        }
    }
}

pub(crate) type Socket = tokio_tungstenite::WebSocketStream<tokio_tungstenite::MaybeTlsStream<tokio::net::TcpStream>>;

#[allow(deprecated)]
pub(crate) async fn open_socket(url: &str) -> Option<Socket> {
    let mut roots = rustls::RootCertStore::empty();
    roots.extend(webpki_roots::TLS_SERVER_ROOTS.iter().cloned());
    let cfg = rustls::ClientConfig::builder_with_provider(Arc::new(rustls::crypto::ring::default_provider()))
        .with_safe_default_protocol_versions()
        .ok()?
        .with_root_certificates(roots)
        .with_no_client_auth();
    let req = tokio_tungstenite::tungstenite::client::IntoClientRequest::into_client_request(url).ok()?;
    let conn = tokio_tungstenite::connect_async_tls_with_config(req, None, false, Some(Connector::Rustls(Arc::new(cfg))));
    let (ws, _) = tokio::time::timeout(Duration::from_secs(15), conn).await.ok()?.ok()?;
    Some(ws)
}

fn track_json(t: &Track) -> Value {
    Value::Object(min_track(t, 0))
}

fn parse_one(v: &Value) -> Option<Track> {
    let o = v.as_object()?;
    let mut t = parse_track(o, None)?;
    if t.artwork.is_none() {
        let cover = o.get("album").and_then(Value::as_object).and_then(|a| str_of(a, "cover")).or_else(|| str_of(o, "cover"));
        t.artwork = cover.as_deref().and_then(|c| crate::pages::tidal_image(c, 640));
    }
    Some(t)
}

fn num(o: &Obj, k: &str) -> f64 {
    o.get(k).and_then(Value::as_f64).filter(|n| n.is_finite()).unwrap_or(0.0)
}

fn parse_playback(o: &Obj, skew: i64) -> Option<ConnectPlayback> {
    let track = o.get("track").and_then(parse_one);
    track.as_ref()?;
    let queue: Vec<Track> = o.get("queue").and_then(Value::as_array).map(|a| a.iter().filter_map(parse_one).collect()).unwrap_or_default();
    let playing = o.get("playing").and_then(Value::as_bool).unwrap_or(false);
    let mut position = num(o, "position");
    if playing && skew != i64::MIN {
        if let Some(at) = o.get("updatedAt").and_then(Value::as_i64) {
            position += ((now_ms() - skew - at).max(0) as f64) / 1000.0;
        }
    }
    Some(ConnectPlayback {
        track,
        queue,
        index: num(o, "index").max(0.0) as u32,
        position,
        duration: num(o, "duration"),
        playing,
        volume: o.get("volume").and_then(Value::as_f64).unwrap_or(1.0),
        shuffle: o.get("shuffle").and_then(Value::as_bool).unwrap_or(false),
        repeat: num(o, "repeat") as i32,
    })
}

fn playback_json(p: &ConnectPlayback) -> Value {
    let index = p.index as usize;
    let start = index.saturating_sub(QUEUE_WINDOW / 2);
    let queue: Vec<Value> = p.queue.iter().skip(start).take(QUEUE_WINDOW).map(track_json).collect();
    json!({
        "track": p.track.as_ref().map(track_json),
        "queue": queue,
        "index": index - start.min(index),
        "position": p.position,
        "duration": p.duration,
        "playing": p.playing,
        "volume": p.volume,
        "shuffle": p.shuffle,
        "repeat": p.repeat,
    })
}

#[uniffi::export]
impl Connect {
    pub fn set_listener(&self, listener: Arc<dyn ConnectListener>) {
        *self.listener.lock().unwrap() = Some(listener);
        self.emit();
    }

    pub fn start(self: Arc<Self>, device_id: String, name: String, kind: String) {
        {
            let mut s = self.state.lock().unwrap();
            s.device_id = device_id;
            s.name = name;
            s.kind = kind;
            s.enabled = true;
        }
        let mut started = self.started.lock().unwrap();
        if !*started {
            *started = true;
            rt().spawn(self.clone().run());
        }
        drop(started);
        self.wake.notify_waiters();
    }

    pub fn stop(&self) {
        self.state.lock().unwrap().enabled = false;
        self.wake.notify_waiters();
    }

    pub fn reconnect(&self) {
        let connected = self.state.lock().unwrap().connected;
        if !connected {
            self.wake.notify_waiters();
        }
    }

    pub fn current_status(&self) -> ConnectStatus {
        self.status()
    }

    pub fn is_active(&self) -> bool {
        let s = self.state.lock().unwrap();
        s.active.as_deref() == Some(&s.device_id)
    }

    pub fn remote_active(&self) -> bool {
        let s = self.state.lock().unwrap();
        s.connected && s.active.is_some() && s.active.as_deref() != Some(&s.device_id)
    }

    pub fn report(&self, playback: ConnectPlayback, claim: bool) {
        if playback.track.is_none() {
            return;
        }
        {
            let s = self.state.lock().unwrap();
            if !s.connected || (!claim && s.active.as_deref() != Some(&s.device_id)) {
                return;
            }
        }
        if self.send("state", json!({"claim": claim, "state": playback_json(&playback)})) && claim {
            let mut s = self.state.lock().unwrap();
            s.active = Some(s.device_id.clone());
            s.remote = None;
            drop(s);
            self.emit();
        }
    }

    pub fn command(&self, action: String, value: Option<f64>) {
        let target = {
            let mut s = self.state.lock().unwrap();
            let target = s.active.clone().filter(|a| *a != s.device_id);
            let since = (now_ms() - s.remote_at).max(0) as f64 / 1000.0;
            if let (Some(_), Some(r)) = (&target, s.remote.as_mut()) {
                let elapsed = if r.playing { since } else { 0.0 };
                match action.as_str() {
                    "toggle" => {
                        r.position += elapsed;
                        r.playing = !r.playing;
                    }
                    "play" | "pause" => {
                        r.position += elapsed;
                        r.playing = action == "play";
                    }
                    "seek" => r.position = value.unwrap_or(r.position),
                    _ => {}
                }
                s.remote_at = now_ms();
            }
            target
        };
        let Some(target) = target else { return };
        self.send("command", json!({"target": target, "action": action, "value": value}));
        self.emit();
    }

    pub fn transfer(&self, to: String, current: Option<ConnectPlayback>) {
        let (active, me) = {
            let s = self.state.lock().unwrap();
            (s.active.clone(), s.device_id.clone())
        };
        if active.as_deref() == Some(&to) {
            return;
        }
        if active.is_none() {
            if to == me {
                return;
            }
            if let Some(p) = current.filter(|p| p.track.is_some()) {
                self.send("state", json!({"claim": true, "state": playback_json(&p)}));
            }
        }
        self.send("transfer", json!({"to": to, "play": true}));
    }

    pub fn rename(&self, name: String) {
        let name: String = name.trim().chars().take(64).collect();
        if name.is_empty() {
            return;
        }
        self.state.lock().unwrap().name = name.clone();
        self.send("rename", json!({"name": name}));
    }
}

#[cfg(test)]
mod tests {
    use super::*;

    fn obj(v: Value) -> Obj {
        v.as_object().cloned().unwrap()
    }

    #[test]
    #[ignore]
    fn live_socket_rejects_bad_token() {
        rt().block_on(async {
            let mut ws = open_socket("wss://api.monochrome.st/api/connect/ws").await.expect("socket");
            ws.send(Message::Text(json!({"type": "auth", "payload": {"token": "bogus"}}).to_string().into())).await.unwrap();
            let reply = ws.next().await.unwrap().unwrap();
            assert!(reply.to_text().unwrap().contains("\"ok\":false"));
        });
    }

    #[test]
    fn parses_web_state() {
        let st = obj(json!({
            "track": {"id": 7, "title": "One", "duration": 200, "artists": [{"id": 1, "name": "A"}], "album": {"id": 9, "title": "Al", "cover": "a1b2c3d4-0000-1111-2222-333344445555"}},
            "queue": [{"id": 6, "title": "Zero"}, {"id": 7, "title": "One"}],
            "index": 1, "position": 10.0, "playing": false, "duration": 200.0
        }));
        let p = parse_playback(&st, 0).unwrap();
        let t = p.track.unwrap();
        assert_eq!(t.id, "7");
        assert_eq!(t.duration_ms, 200_000);
        assert!(t.artwork.unwrap().starts_with("https://resources.tidal.com/images/a1b2c3d4/"));
        assert_eq!(p.queue.len(), 2);
        assert_eq!(p.index, 1);
        assert_eq!(p.position, 10.0);
    }

    #[test]
    fn advances_playing_position() {
        let st = obj(json!({"track": {"id": 1, "title": "x"}, "position": 5.0, "playing": true, "updatedAt": now_ms() - 3000}));
        let p = parse_playback(&st, 0).unwrap();
        assert!(p.position > 7.5 && p.position < 9.0);
        let p = parse_playback(&st, i64::MIN).unwrap();
        assert_eq!(p.position, 5.0);
    }

    #[test]
    fn windows_long_queue() {
        let mk = |i: usize| Track { id: i.to_string(), title: format!("t{i}"), artists: vec![], album_id: None, album_title: None, artwork: None, duration_ms: 0, explicit: false, track_number: None, disc_number: None, playable: true, isrc: None, release_date: None };
        let queue: Vec<Track> = (0..300).map(mk).collect();
        let p = ConnectPlayback { track: Some(mk(200)), queue, index: 200, position: 0.0, duration: 0.0, playing: true, volume: 1.0, shuffle: false, repeat: 0 };
        let v = playback_json(&p);
        let q = v["queue"].as_array().unwrap();
        assert_eq!(q.len(), QUEUE_WINDOW);
        assert_eq!(q[v["index"].as_u64().unwrap() as usize]["id"], "200");
    }
}
