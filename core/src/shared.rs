use crate::account::{Account, ACCOUNT_BASE};
use crate::connect::open_socket;
use crate::error::{CoreError, Result};
use crate::http::enc_component;
use crate::json::{arr_of, bool_of, double_of, obj_of, str_of, Obj};
use crate::library::SavedTrack;
use crate::messages::CoreMessage;
use crate::playlists::{Playlists, UserPlaylist};
use crate::rt::{now_ms, run, spawn};
use crate::sync::{min_track, parse_track, ts};
use futures::{SinkExt, StreamExt};
use serde::{Deserialize, Serialize};
use serde_json::{json, Value};
use std::collections::{HashMap, HashSet};
use std::sync::atomic::{AtomicBool, Ordering};
use std::sync::Arc;
use std::time::Duration;
use tokio::sync::{mpsc, Notify};
use tokio_tungstenite::tungstenite::Message;

const ROOT: &str = "/api/shared";
const MAX_OPS: usize = 500;
const SETTLE: Duration = Duration::from_millis(300);
const HEARTBEAT: Duration = Duration::from_secs(25);

#[derive(Debug, Clone, PartialEq, Serialize, Deserialize, uniffi::Record)]
pub struct PlaylistMember {
    pub id: String,
    #[serde(default)]
    pub owner: bool,
    #[serde(default)]
    pub you: bool,
    #[serde(default)]
    pub name: Option<String>,
    #[serde(default)]
    pub avatar: Option<String>,
}

#[derive(Debug, Clone, PartialEq, Serialize, Deserialize, uniffi::Record)]
#[serde(rename_all = "camelCase")]
pub struct SharedInfo {
    pub account: String,
    pub owner: bool,
    #[serde(default)]
    pub rev: i64,
    #[serde(default)]
    pub invite: Option<String>,
    #[serde(default)]
    pub members: Vec<PlaylistMember>,
    #[serde(default)]
    pub added_by: HashMap<String, String>,
}

#[derive(Debug, Clone, PartialEq, uniffi::Record)]
pub struct InvitePreview {
    pub id: Option<String>,
    pub name: String,
    pub description: String,
    pub cover: Option<String>,
    pub owner_name: Option<String>,
    pub needs_name: bool,
    pub track_count: i32,
    pub member_count: i32,
}

pub(crate) enum Change {
    Edit(Vec<Value>),
    Remove { owner: bool },
}

fn longest_run(positions: &[usize]) -> HashSet<usize> {
    let mut tails: Vec<usize> = Vec::new();
    let mut previous: Vec<Option<usize>> = vec![None; positions.len()];
    for (index, position) in positions.iter().enumerate() {
        let low = tails.partition_point(|t| positions[*t] < *position);
        previous[index] = low.checked_sub(1).map(|l| tails[l]);
        if low == tails.len() {
            tails.push(index);
        } else {
            tails[low] = index;
        }
    }
    let mut kept = HashSet::new();
    let mut at = tails.last().copied();
    while let Some(index) = at {
        kept.insert(index);
        at = previous[index];
    }
    kept
}

fn diff_tracks(from: &[SavedTrack], to: &[SavedTrack]) -> Vec<Value> {
    let known: HashSet<&str> = from.iter().map(|t| t.track.id.as_str()).collect();
    let mut wanted = HashSet::new();
    let target: Vec<&SavedTrack> = to.iter().filter(|t| wanted.insert(t.track.id.as_str())).collect();
    let removed: Vec<&str> = from.iter().map(|t| t.track.id.as_str()).filter(|id| !wanted.contains(id)).collect();
    let added: Vec<Value> =
        target.iter().filter(|t| !known.contains(t.track.id.as_str())).map(|t| Value::Object(min_track(&t.track, t.at))).collect();
    let mut order: HashMap<&str, usize> = HashMap::new();
    let start = from.iter().map(|t| t.track.id.as_str()).filter(|id| wanted.contains(id));
    for id in start.chain(target.iter().map(|t| t.track.id.as_str()).filter(|id| !known.contains(id))) {
        let next = order.len();
        order.entry(id).or_insert(next);
    }
    let positions: Vec<usize> = target.iter().map(|t| order[t.track.id.as_str()]).collect();
    let still = longest_run(&positions);
    let mut ops = Vec::new();
    if !removed.is_empty() {
        ops.push(json!({"op": "remove", "ids": removed}));
    }
    if !added.is_empty() {
        ops.push(json!({"op": "add", "tracks": added}));
    }
    for i in (0..target.len()).rev().filter(|i| !still.contains(i)) {
        ops.push(json!({"op": "move", "id": target[i].track.id, "before": target.get(i + 1).map(|t| &t.track.id)}));
    }
    ops
}

pub(crate) fn ops_between(from: &UserPlaylist, to: &UserPlaylist) -> Vec<Value> {
    let mut edit = Obj::new();
    if from.name != to.name {
        edit.insert("name".into(), json!(to.name));
    }
    if from.description != to.description {
        edit.insert("description".into(), json!(to.description));
    }
    if from.cover != to.cover {
        edit.insert("cover".into(), json!(to.cover.clone().unwrap_or_default()));
    }
    if from.is_public != to.is_public {
        edit.insert("isPublic".into(), json!(to.is_public));
    }
    let mut ops = Vec::new();
    if !edit.is_empty() {
        edit.insert("op".into(), json!("edit"));
        ops.push(Value::Object(edit));
    }
    ops.extend(diff_tracks(&from.tracks, &to.tracks));
    ops
}

/// Orders `current` like `wanted` without dropping songs someone else added, or bringing back ones they removed.
pub(crate) fn rearranged(current: &[SavedTrack], wanted: &[SavedTrack]) -> Vec<SavedTrack> {
    let by_id: HashMap<&str, &SavedTrack> = current.iter().map(|t| (t.track.id.as_str(), t)).collect();
    let mut placed = HashSet::new();
    let mut out: Vec<SavedTrack> =
        wanted.iter().filter_map(|t| by_id.get(t.track.id.as_str())).filter(|t| placed.insert(t.track.id.clone())).map(|t| (*t).clone()).collect();
    for (i, t) in current.iter().enumerate() {
        if !placed.insert(t.track.id.clone()) {
            continue;
        }
        let at = i.checked_sub(1).and_then(|p| out.iter().position(|o| o.track.id == current[p].track.id)).map_or(0, |p| p + 1);
        out.insert(at, t.clone());
    }
    out
}

fn parse_doc(doc: &Obj, account: &str) -> Option<UserPlaylist> {
    let mut added_by = HashMap::new();
    let tracks: Vec<SavedTrack> = arr_of(doc, "tracks")
        .iter()
        .filter_map(Value::as_object)
        .filter_map(|row| {
            let track = parse_track(obj_of(row, "track")?, None)?;
            if let Some(by) = str_of(row, "addedBy") {
                added_by.insert(track.id.clone(), by);
            }
            Some(SavedTrack { track, at: ts(row.get("addedAt")) })
        })
        .collect();
    let rows: Vec<&Obj> = arr_of(doc, "members").iter().filter_map(Value::as_object).collect();
    let owner = bool_of(doc, "owner");
    let joined = rows.iter().find(|m| bool_of(m, "you")).map(|m| ts(m.get("joined"))).unwrap_or(0);
    let members = rows
        .iter()
        .filter_map(|m| {
            Some(PlaylistMember {
                id: str_of(m, "id")?,
                owner: bool_of(m, "owner"),
                you: bool_of(m, "you"),
                name: str_of(m, "name"),
                avatar: str_of(m, "avatar"),
            })
        })
        .collect();
    Some(UserPlaylist {
        id: str_of(doc, "id")?,
        name: str_of(doc, "name").unwrap_or_default(),
        tracks,
        cover: str_of(doc, "cover").filter(|c| c.starts_with("https://") || c.starts_with("http://")),
        description: str_of(doc, "description").unwrap_or_default(),
        created_at: if owner { ts(doc.get("created")) } else { joined },
        updated_at: ts(doc.get("updated")),
        is_public: bool_of(doc, "isPublic"),
        smart: None,
        shared: Some(SharedInfo {
            account: account.into(),
            owner,
            rev: double_of(doc, "rev").unwrap_or(0.0) as i64,
            invite: str_of(doc, "invite"),
            members,
            added_by,
        }),
        link: None,
    })
}

fn explain(e: CoreError) -> CoreError {
    match e {
        CoreError::Api { code: 401, .. } => CoreError::api(401, CoreMessage::SharedSignIn),
        CoreError::Api { code: 403, .. } => CoreError::api(403, CoreMessage::SharedOwnerOnly),
        CoreError::Network(_) => CoreError::msg(CoreMessage::SharedOffline),
        e => e,
    }
}

fn is_gone(e: &CoreError) -> bool {
    matches!(e, CoreError::Api { code: 404, .. })
}

fn at(id: &str, rest: &str) -> String {
    format!("/{}{rest}", enc_component(id))
}

#[derive(uniffi::Object)]
pub struct SharedPlaylists {
    account: Arc<Account>,
    playlists: Arc<Playlists>,
    wake: Notify,
    active: AtomicBool,
    wanted: AtomicBool,
}

impl SharedPlaylists {
    pub(crate) fn new(account: Arc<Account>, playlists: Arc<Playlists>) -> Arc<Self> {
        let me = Arc::new(SharedPlaylists { account, playlists, wake: Notify::new(), active: AtomicBool::new(true), wanted: AtomicBool::new(false) });
        if let Some(changes) = me.playlists.take_changes() {
            spawn(me.clone().send_changes(changes));
        }
        spawn(me.clone().follow());
        me
    }

    async fn call(&self, method: &str, path: &str, body: Option<Value>) -> Result<Obj> {
        match self.account.request(method, &format!("{ROOT}{path}"), body, true).await {
            Ok(Some(Value::Object(o))) => Ok(o),
            Ok(_) => Ok(Obj::new()),
            Err(e) => {
                if matches!(e, CoreError::Api { code: 401, .. }) {
                    self.account.refresh_inner().await;
                }
                Err(explain(e))
            }
        }
    }

    async fn doc(&self, method: &str, path: &str, body: Option<Value>) -> Result<UserPlaylist> {
        let Some(user) = self.account.user_id() else { return Err(CoreError::api(401, CoreMessage::SharedSignIn)) };
        let doc = self.call(method, path, body).await?;
        parse_doc(&doc, &user).ok_or_else(|| CoreError::Malformed(CoreMessage::MalformedResponse.into()))
    }

    async fn pull(&self, id: &str) {
        match self.doc("GET", &at(id, ""), None).await {
            Ok(p) => self.playlists.apply_shared(p),
            Err(e) if is_gone(&e) => self.playlists.forget_shared(id),
            Err(_) => {}
        }
    }

    async fn send_changes(self: Arc<Self>, mut changes: mpsc::UnboundedReceiver<(String, Change)>) {
        while let Some((id, change)) = changes.recv().await {
            let removing = matches!(change, Change::Remove { .. });
            let result = match change {
                Change::Edit(ops) => self.patch(&id, &ops).await.map(Some),
                Change::Remove { owner } => {
                    let path = at(&id, if owner { "" } else { "/members/me" });
                    match self.call("DELETE", &path, None).await {
                        Err(e) if !is_gone(&e) => Err(e),
                        _ => Ok(None),
                    }
                }
            };
            match result {
                Ok(p) => self.playlists.settle_shared(&id, p),
                Err(e) => {
                    let gone = is_gone(&e);
                    self.account.message(e.to_string());
                    self.playlists.revert_shared(&id);
                    if gone && !removing {
                        self.playlists.forget_shared(&id);
                    }
                }
            }
        }
    }

    async fn patch(&self, id: &str, ops: &[Value]) -> Result<UserPlaylist> {
        let mut last = Err(CoreError::Malformed(CoreMessage::MalformedResponse.into()));
        for part in ops.chunks(MAX_OPS) {
            last = Ok(self.doc("PATCH", &at(id, ""), Some(json!({"ops": part}))).await?);
        }
        last
    }

    async fn check(&self) -> Result<bool> {
        let list = self.call("GET", "", None).await?;
        let remote: HashMap<String, i64> = arr_of(&list, "playlists")
            .iter()
            .filter_map(Value::as_object)
            .filter_map(|p| Some((str_of(p, "id")?, double_of(p, "rev").unwrap_or(0.0) as i64)))
            .collect();
        let local = self.playlists.shared_revisions();
        let stale = remote.iter().filter(|(id, rev)| local.get(*id) != Some(rev)).map(|(id, _)| id.clone());
        let gone = local.keys().filter(|id| !remote.contains_key(*id)).cloned();
        futures::stream::iter(stale.chain(gone).collect::<Vec<_>>()).for_each_concurrent(4, |id| async move { self.pull(&id).await }).await;
        Ok(!remote.is_empty())
    }

    async fn follow(self: Arc<Self>) {
        let mut user = self.account.subscribe_user();
        let mut signed_in = false;
        let mut retry = 0u32;
        loop {
            let id = user.borrow_and_update().clone();
            if id.is_some() || signed_in {
                self.playlists.forget_shared_except(id.as_deref());
            }
            signed_in = id.is_some();
            let token = if signed_in && self.active.load(Ordering::SeqCst) { self.account.bearer() } else { None };
            let Some(token) = token else {
                retry = 0;
                tokio::select! {
                    _ = self.wake.notified() => {}
                    r = user.changed() => if r.is_err() { return },
                }
                continue;
            };
            let checked = self.check().await;
            if let Ok(any) = checked {
                if !any && !self.wanted.swap(false, Ordering::SeqCst) {
                    retry = 0;
                    tokio::select! {
                        _ = self.wake.notified() => {}
                        r = user.changed() => if r.is_err() { return },
                    }
                    continue;
                }
                let started = now_ms();
                self.listen(token, &mut user).await;
                if now_ms() - started > 30_000 {
                    retry = 0;
                }
            }
            if user.has_changed().unwrap_or(false) || !self.active.load(Ordering::SeqCst) {
                continue;
            }
            let delay = Duration::from_millis((1000u64 << retry.min(6)).min(60_000) + rand::random::<u64>() % 500);
            retry += 1;
            tokio::select! {
                _ = tokio::time::sleep(delay) => {}
                _ = self.wake.notified() => {}
                r = user.changed() => if r.is_err() { return },
            }
        }
    }

    async fn listen(&self, token: String, user: &mut tokio::sync::watch::Receiver<Option<String>>) {
        let url = format!("{}{ROOT}/ws", ACCOUNT_BASE.replacen("https://", "wss://", 1).replacen("http://", "ws://", 1));
        let Some(ws) = open_socket(&url).await else { return };
        let (mut sink, mut stream) = ws.split();
        let hello = json!({"type": "auth", "payload": {"token": token}}).to_string();
        if sink.send(Message::Text(hello.into())).await.is_err() {
            return;
        }
        let mut waiting: HashSet<String> = HashSet::new();
        let mut due = tokio::time::Instant::now();
        let mut heard = tokio::time::Instant::now();
        let mut beat = tokio::time::interval(HEARTBEAT);
        beat.tick().await;
        loop {
            tokio::select! {
                msg = stream.next() => {
                    heard = tokio::time::Instant::now();
                    match msg {
                        Some(Ok(Message::Text(t))) => {
                            let Ok(Value::Object(m)) = serde_json::from_str::<Value>(&t) else { continue };
                            let id = str_of(&m, "id").unwrap_or_default();
                            match str_of(&m, "type").unwrap_or_default().as_str() {
                                "ready" => { let _ = self.check().await; }
                                "removed" => {
                                    waiting.remove(&id);
                                    self.playlists.forget_shared(&id);
                                }
                                "changed" => {
                                    let rev = double_of(&m, "rev").unwrap_or(0.0) as i64;
                                    if self.playlists.shared_revisions().get(&id).is_none_or(|r| *r < rev) {
                                        waiting.insert(id);
                                        due = tokio::time::Instant::now() + SETTLE;
                                    }
                                }
                                "error" => break,
                                _ => {}
                            }
                        }
                        Some(Ok(Message::Ping(p))) => { let _ = sink.send(Message::Pong(p)).await; }
                        Some(Ok(Message::Close(_))) | None | Some(Err(_)) => break,
                        _ => {}
                    }
                }
                _ = tokio::time::sleep_until(due), if !waiting.is_empty() => {
                    for id in std::mem::take(&mut waiting) {
                        self.pull(&id).await;
                    }
                }
                _ = beat.tick() => {
                    if heard.elapsed() > HEARTBEAT * 3 || sink.send(Message::Ping(Default::default())).await.is_err() { break }
                }
                _ = user.changed() => { user.mark_changed(); break }
                _ = self.wake.notified() => if !self.active.load(Ordering::SeqCst) { break },
            }
        }
        let _ = sink.close().await;
    }

    async fn create_inner(&self, id: String, display_name: Option<String>) -> Result<()> {
        let p = self.playlists.get().by_id(&id).filter(|p| p.smart.is_none() && p.shared.is_none()).cloned();
        let Some(p) = p else { return Ok(()) };
        let mut body = json!({
            "id": p.id,
            "name": p.name,
            "description": p.description,
            "cover": p.cover.clone().unwrap_or_default(),
            "isPublic": p.is_public,
            "tracks": p.tracks.iter().map(|t| Value::Object(min_track(&t.track, t.at))).collect::<Vec<_>>(),
        });
        if let Some(name) = display_name.map(|n| n.trim().to_string()).filter(|n| !n.is_empty()) {
            body["displayName"] = json!(name);
        }
        let made = self.doc("POST", "", Some(body)).await?;
        self.playlists.apply_shared(made);
        self.watch();
        Ok(())
    }

    async fn join_inner(&self, code: String, display_name: Option<String>) -> Result<String> {
        let name = display_name.map(|n| n.trim().to_string()).filter(|n| !n.is_empty());
        let body = name.map(|n| json!({"displayName": n}));
        let p = self.doc("POST", &format!("/invite/{}", enc_component(&code)), body).await?;
        let id = p.id.clone();
        self.playlists.apply_shared(p);
        self.watch();
        Ok(id)
    }

    fn watch(&self) {
        self.wanted.store(true, Ordering::SeqCst);
        self.wake.notify_one();
    }
}

#[uniffi::export]
impl SharedPlaylists {
    pub async fn create(self: Arc<Self>, id: String, display_name: Option<String>) -> Result<()> {
        run(async move { self.create_inner(id, display_name).await }).await
    }

    pub async fn needs_name(self: Arc<Self>) -> Result<bool> {
        run(async move { Ok(str_of(&self.call("GET", "", None).await?, "yourName").is_none()) }).await
    }

    pub async fn preview(self: Arc<Self>, code: String) -> Result<Option<InvitePreview>> {
        run(async move {
            let o = match self.call("GET", &format!("/invite/{}", enc_component(&code)), None).await {
                Err(e) if is_gone(&e) => return Ok(None),
                r => r?,
            };
            Ok(Some(InvitePreview {
                id: str_of(&o, "id"),
                name: str_of(&o, "name").unwrap_or_default(),
                description: str_of(&o, "description").unwrap_or_default(),
                cover: str_of(&o, "cover").filter(|c| !c.is_empty()),
                owner_name: str_of(&o, "ownerName"),
                needs_name: self.account.user_id().is_some() && str_of(&o, "yourName").is_none(),
                track_count: double_of(&o, "numberOfTracks").unwrap_or(0.0) as i32,
                member_count: double_of(&o, "members").unwrap_or(0.0) as i32,
            }))
        })
        .await
    }

    pub async fn join(self: Arc<Self>, code: String, display_name: Option<String>) -> Result<String> {
        run(async move { self.join_inner(code, display_name).await }).await
    }

    pub async fn set_invite(self: Arc<Self>, id: String, on: bool) -> Result<()> {
        run(async move {
            let p = self.doc("POST", &at(&id, if on { "/invite" } else { "/invite?off=1" }), None).await?;
            self.playlists.apply_shared(p);
            Ok(())
        })
        .await
    }

    pub async fn remove_member(self: Arc<Self>, id: String, member: String) -> Result<()> {
        run(async move {
            let p = self.doc("DELETE", &at(&id, &format!("/members/{}", enc_component(&member))), None).await?;
            self.playlists.apply_shared(p);
            Ok(())
        })
        .await
    }

    pub fn set_active(&self, active: bool) {
        if self.active.swap(active, Ordering::SeqCst) != active {
            self.wake.notify_one();
        }
    }
}

#[cfg(test)]
mod tests {
    use super::*;
    use crate::listener::TestListener;
    use crate::models::Track;

    fn track(id: &str) -> SavedTrack {
        SavedTrack {
            track: Track {
                id: id.into(),
                title: id.into(),
                artists: vec![],
                album_id: None,
                album_title: None,
                artwork: None,
                duration_ms: 1000,
                explicit: false,
                track_number: None,
                disc_number: None,
                playable: true,
                isrc: None,
                release_date: None,
            },
            at: 1,
        }
    }

    fn list(ids: &str) -> Vec<SavedTrack> {
        ids.chars().map(|c| track(&c.to_string())).collect()
    }

    fn ids(list: &[SavedTrack]) -> String {
        list.iter().map(|t| t.track.id.as_str()).collect()
    }

    fn replay(from: &str, ops: &[Value]) -> String {
        let mut v: Vec<String> = from.chars().map(String::from).collect();
        for op in ops {
            match op["op"].as_str().unwrap() {
                "remove" => v.retain(|t| !op["ids"].as_array().unwrap().iter().any(|i| i == t)),
                "add" => v.extend(op["tracks"].as_array().unwrap().iter().map(|t| t["id"].as_str().unwrap().to_string())),
                _ => {
                    let id = op["id"].as_str().unwrap();
                    v.retain(|t| t != id);
                    let i = op["before"].as_str().map_or(v.len(), |b| v.iter().position(|t| t == b).unwrap());
                    v.insert(i, id.into());
                }
            }
        }
        v.concat()
    }

    fn doc(rev: i64, tracks: &str) -> UserPlaylist {
        let rows: Vec<Value> = tracks
            .chars()
            .map(|c| json!({"track": {"id": c.to_string(), "title": "T", "duration": 3}, "addedBy": "m1", "addedAt": "2026-12-23 23:26:00.123Z"}))
            .collect();
        let v = json!({"id": "p", "name": "Trip", "description": "", "cover": null, "isPublic": false, "rev": rev, "created": "2026-12-23 20:00:00.000Z",
            "updated": "2026-12-23 23:26:00.123Z", "owner": false, "invite": null,
            "members": [{"id": "m1", "owner": true, "you": false, "joined": "2026-12-23 20:00:00.000Z", "name": "Anna", "username": null, "avatar": null},
                {"id": "m2", "owner": false, "you": true, "joined": "2026-12-23 21:00:00.000Z", "name": null, "username": null, "avatar": null}],
            "tracks": rows});
        parse_doc(v.as_object().unwrap(), "acct").unwrap()
    }

    fn store(name: &str) -> Playlists {
        let dir = std::env::temp_dir().join(format!("mono-shared-{}-{name}", uuid::Uuid::new_v4()));
        Playlists::new(dir.join("playlists.json"), Arc::new(TestListener::default()))
    }

    #[test]
    fn diffs_replay_to_the_target() {
        for (from, to, most) in [("abcde", "eabcd", 1), ("abcde", "acbde", 1), ("abc", "cxb", 3), ("", "ab", 1), ("abcd", "dcba", 3), ("ab", "ab", 0)] {
            let ops = diff_tracks(&list(from), &list(to));
            assert_eq!(replay(from, &ops), to);
            assert!(ops.len() <= most, "{from}->{to}: {ops:?}");
        }
    }

    #[test]
    fn reordering_keeps_what_others_did() {
        assert_eq!(ids(&rearranged(&list("abcx"), &list("cba"))), "cxba");
        assert_eq!(ids(&rearranged(&list("ac"), &list("cba"))), "ca");
    }

    #[test]
    fn reads_a_doc() {
        let p = doc(4, "ab");
        let s = p.shared.as_ref().unwrap();
        assert_eq!((s.rev, s.owner, s.members.len()), (4, false, 2));
        assert_eq!(s.added_by["a"], "m1");
        assert_eq!(s.members[0].name.as_deref(), Some("Anna"));
        assert_eq!(p.updated_at - p.created_at, 2 * 3_600_000 + 26 * 60_000 + 123);
        assert_eq!(p.tracks[0].at, p.updated_at);
        let back: UserPlaylist = serde_json::from_str(&serde_json::to_string(&p).unwrap()).unwrap();
        assert_eq!(back, p);
    }

    #[tokio::test]
    async fn edits_show_at_once_and_settle_or_revert() {
        let pl = store("edit");
        let mut sent = pl.take_changes().unwrap();
        pl.apply_shared(doc(1, "ab"));
        let now = || ids(&pl.get().by_id("p").unwrap().tracks);

        assert_eq!(pl.add_tracks("p".into(), vec![track("b").track, track("c").track]), 1);
        pl.remove_track("p".into(), "a".into(), 1);
        assert_eq!(now(), "bc");
        pl.apply_shared(doc(5, "zz"));
        assert_eq!(now(), "bc");
        assert!(matches!(sent.try_recv().unwrap().1, Change::Edit(ops) if ops[0]["op"] == "add"));
        assert!(matches!(sent.try_recv().unwrap().1, Change::Edit(ops) if ops[0]["ids"] == json!(["a"])));
        pl.settle_shared("p", Some(doc(6, "abc")));
        assert_eq!(now(), "bc");
        pl.settle_shared("p", Some(doc(7, "bc")));
        assert_eq!((now().as_str(), pl.shared_revisions()["p"]), ("bc", 7));
        pl.apply_shared(doc(6, "abc"));
        assert_eq!(now(), "bc");

        pl.set_order("p".into(), list("cb"));
        assert_eq!((now().as_str(), pl.shared_revisions()["p"]), ("cb", 0));
        pl.revert_shared("p");
        assert_eq!((now().as_str(), pl.shared_revisions()["p"]), ("bc", 7));

        pl.update_playlist("p".into(), "Mine now".into(), String::new(), None, true);
        assert_eq!(pl.get().by_id("p").unwrap().name, "Trip");
        assert!(sent.try_recv().is_ok());
        assert!(sent.try_recv().is_err());

        pl.toggle_pin("p".into());
        pl.delete("p".into());
        assert!(pl.get().by_id("p").is_none());
        pl.apply_shared(doc(8, "bc"));
        assert!(pl.get().by_id("p").is_none());
        assert!(matches!(sent.try_recv().unwrap().1, Change::Remove { owner: false }));
        pl.revert_shared("p");
        assert_eq!(now(), "bc");
        pl.delete("p".into());
        pl.settle_shared("p", None);
        assert!(pl.get().playlists.is_empty());
    }

    #[tokio::test]
    async fn signing_out_drops_shared_rows_only() {
        let pl = store("out");
        pl.create("Private".into(), vec![], String::new(), None, false);
        pl.apply_shared(doc(1, "a"));
        pl.forget_shared_except(Some("acct"));
        assert_eq!(pl.get().playlists.len(), 2);
        pl.forget_shared_except(None);
        assert_eq!(pl.get().playlists.len(), 1);
        assert_eq!(pl.get().playlists[0].name, "Private");
    }
}
