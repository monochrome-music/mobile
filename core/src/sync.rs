use crate::account::{Account, Profile};
use crate::error::{CoreError, Result};
use crate::messages::CoreMessage;
use crate::http::{enc, Ctx};
use crate::json::{arr_of, bool_of, content, double_of, obj_of, str_of, Obj};
use crate::library::{saved_subtitle, ItemRef, Library, LibraryState, SavedAlbum, SavedArtist, SavedTrack};
use crate::listener::CoreListener;
use crate::models::*;
use crate::playlists::{Playlists, UserFolder, UserPlaylist};
use crate::rt::{now_ms, run, spawn};
use crate::store::{read_json, write_atomic};
use indexmap::IndexMap;
use regex::Regex;
use serde::{Deserialize, Serialize};
use serde_json::{json, Value};
use std::collections::{HashMap, HashSet};
use std::path::PathBuf;
use std::sync::atomic::{AtomicBool, AtomicI64, Ordering};
use std::sync::{Arc, LazyLock, Mutex};
use std::time::Duration;
use tokio::sync::mpsc;
use tokio::task::JoinHandle;

#[derive(Debug, Clone, Default, PartialEq, uniffi::Record)]
pub struct SyncStatus {
    pub syncing: bool,
    pub last_synced: i64,
    pub error: Option<String>,
}

#[derive(Debug, Clone, Default, Serialize, Deserialize)]
#[serde(rename_all = "camelCase")]
struct SyncMeta {
    #[serde(default, skip_serializing_if = "Option::is_none")]
    user_id: Option<String>,
    #[serde(default, skip_serializing_if = "Vec::is_empty")]
    tracks: Vec<String>,
    #[serde(default, skip_serializing_if = "Vec::is_empty")]
    albums: Vec<String>,
    #[serde(default, skip_serializing_if = "Vec::is_empty")]
    artists: Vec<String>,
    #[serde(default, skip_serializing_if = "Vec::is_empty")]
    playlists: Vec<String>,
    #[serde(default, skip_serializing_if = "Vec::is_empty")]
    folders: Vec<String>,
    #[serde(default, skip_serializing_if = "Vec::is_empty")]
    saved: Vec<String>,
}

#[uniffi::export]
pub fn is_url(s: Option<String>) -> bool {
    s.as_deref().is_some_and(url_like)
}

fn url_like(s: &str) -> bool {
    s.starts_with("https://") || s.starts_with("http://")
}

fn url_of(v: Option<String>) -> Option<String> {
    v.filter(|s| url_like(s))
}

fn as_object(v: Option<&Value>) -> Option<Obj> {
    match v? {
        Value::Object(o) => Some(o.clone()),
        Value::Null => None,
        p => content(p).and_then(|s| match serde_json::from_str(&s) {
            Ok(Value::Object(o)) => Some(o),
            _ => None,
        }),
    }
}

fn as_array(v: Option<&Value>) -> Option<Vec<Value>> {
    match v? {
        Value::Array(a) => Some(a.clone()),
        Value::Null => None,
        p => content(p).and_then(|s| match serde_json::from_str(&s) {
            Ok(Value::Array(a)) => Some(a),
            _ => None,
        }),
    }
}

pub(crate) fn ts(v: Option<&Value>) -> i64 {
    let Some(v) = v else { return 0 };
    let Some(c) = content(v) else { return 0 };
    if let Value::Number(n) = v {
        if let Some(d) = n.as_f64() {
            return d as i64;
        }
    }
    if let Ok(d) = c.parse::<f64>() {
        return d as i64;
    }
    chrono::DateTime::parse_from_rfc3339(&c).map(|d| d.timestamp_millis()).unwrap_or(0)
}

fn get_or<'a>(o: &'a Obj, a: &str, b: &str) -> Option<&'a Value> {
    o.get(a).or_else(|| o.get(b))
}

fn refs_from_array(o: &Obj, key: &str) -> Vec<ArtistRef> {
    arr_of(o, key)
        .iter()
        .filter_map(Value::as_object)
        .filter_map(|a| str_of(a, "name").map(|name| ArtistRef { id: str_of(a, "id").unwrap_or_default(), name }))
        .collect()
}

fn ref_from_obj(o: &Obj, key: &str) -> Option<ArtistRef> {
    obj_of(o, key).and_then(|a| str_of(a, "name").map(|name| ArtistRef { id: str_of(a, "id").unwrap_or_default(), name }))
}

fn ref_json(a: &ArtistRef) -> Value {
    json!({"id": a.id, "name": a.name})
}

pub(crate) fn min_track(t: &Track, added_at: i64) -> Obj {
    let album = if t.album_id.is_none() && t.artwork.is_none() {
        Value::Null
    } else {
        json!({
            "id": t.album_id, "title": t.album_title, "cover": t.artwork, "releaseDate": t.release_date,
            "vibrantColor": null, "artist": null, "numberOfTracks": null
        })
    };
    let v = json!({
        "id": t.id,
        "addedAt": added_at,
        "title": t.title,
        "duration": if t.duration_ms > 0 { Some((t.duration_ms + 500) / 1000) } else { None },
        "explicit": t.explicit,
        "artist": t.artists.first().map(ref_json),
        "artists": t.artists.iter().map(ref_json).collect::<Vec<_>>(),
        "album": album,
        "copyright": null,
        "isrc": t.isrc,
        "trackNumber": t.track_number,
        "streamStartDate": null,
        "version": null,
        "mixes": null,
        "isPodcast": null,
        "enclosureUrl": null,
        "enclosureType": null,
        "enclosureLength": null
    });
    let mut o = v.as_object().cloned().unwrap_or_default();
    crate::unreleased::add_wire(&t.id, &mut o);
    o
}

pub(crate) fn parse_track(o: &Obj, fallback: Option<&str>) -> Option<Track> {
    let id = str_of(o, "id").or_else(|| fallback.map(String::from))?;
    crate::unreleased::note_wire(&id, o);
    let album = obj_of(o, "album");
    let mut artists = refs_from_array(o, "artists");
    if artists.is_empty() {
        artists.extend(ref_from_obj(o, "artist"));
    }
    let d = o.get("duration").map(crate::legacy::duration_secs).unwrap_or(0.0);
    let kind = str_of(o, "type");
    let first_artist = artists.first().map(|a| a.name.clone()).unwrap_or_default();
    if let Some(a) = album {
        crate::legacy::note_album(&str_of(a, "id").unwrap_or_default(), &str_of(a, "title").unwrap_or_default(), &first_artist);
    }
    for a in &artists {
        crate::legacy::note_artist(&a.id, &a.name);
    }
    let track = Track {
        id,
        title: str_of(o, "title").unwrap_or_else(|| "Unknown title".into()),
        artists,
        album_id: album.and_then(|a| str_of(a, "id")),
        album_title: album.and_then(|a| str_of(a, "title")),
        artwork: [album.and_then(|a| str_of(a, "cover")), str_of(o, "cover"), str_of(o, "image")].into_iter().flatten().find(|s| url_like(s)),
        duration_ms: if d > 100_000.0 { d as i64 } else { (d * 1000.0) as i64 },
        explicit: bool_of(o, "explicit"),
        track_number: double_of(o, "trackNumber").map(|n| n as i32),
        disc_number: None,
        playable: kind.as_deref().is_none_or(|k| k == "track") && !bool_of(o, "isPodcast"),
        isrc: str_of(o, "isrc"),
        release_date: album.and_then(|a| str_of(a, "releaseDate")),
    };
    crate::legacy::note_track(&track);
    Some(track)
}

pub(crate) fn min_album(a: &Album, added_at: i64) -> Obj {
    let v = json!({
        "id": a.id,
        "addedAt": added_at,
        "title": a.title,
        "cover": a.artwork,
        "releaseDate": a.release_date,
        "explicit": a.explicit,
        "artist": a.artists.first().map(|r| json!({"name": r.name, "id": r.id})),
        "type": a.release_type,
        "numberOfTracks": a.track_count
    });
    v.as_object().cloned().unwrap_or_default()
}

pub(crate) fn parse_album(o: &Obj, fallback: &str) -> Album {
    let mut artists: Vec<ArtistRef> = ref_from_obj(o, "artist").into_iter().collect();
    if artists.is_empty() {
        artists = refs_from_array(o, "artists");
    }
    let id = str_of(o, "id").unwrap_or_else(|| fallback.into());
    let title = str_of(o, "title").unwrap_or_else(|| "Unknown album".into());
    crate::legacy::note_album(&id, &title, artists.first().map(|a| a.name.as_str()).unwrap_or(""));
    Album {
        id,
        title,
        artists,
        artwork: [str_of(o, "cover"), str_of(o, "image")].into_iter().flatten().find(|s| url_like(s)),
        release_date: str_of(o, "releaseDate"),
        release_type: str_of(o, "type"),
        explicit: bool_of(o, "explicit"),
        label: None,
        track_count: double_of(o, "numberOfTracks").map(|n| n as i32),
    }
}

pub(crate) fn min_artist(a: &Artist, added_at: i64) -> Obj {
    let v = json!({"id": a.id, "addedAt": added_at, "name": a.name, "picture": a.avatar});
    v.as_object().cloned().unwrap_or_default()
}

pub(crate) fn parse_artist(o: &Obj, fallback: &str) -> Artist {
    let id = str_of(o, "id").unwrap_or_else(|| fallback.into());
    let name = str_of(o, "name").unwrap_or_else(|| "Unknown artist".into());
    crate::legacy::note_artist(&id, &name);
    Artist {
        id,
        name,
        avatar: [str_of(o, "picture"), str_of(o, "image")].into_iter().flatten().find(|s| url_like(s)),
    }
}

pub(crate) fn parse_playlist(o: &Obj, key: &str) -> UserPlaylist {
    let created = ts(get_or(o, "createdAt", "created"));
    let updated = ts(get_or(o, "updatedAt", "updated"));
    UserPlaylist {
        id: str_of(o, "id").unwrap_or_else(|| key.into()),
        name: str_of(o, "name").or_else(|| str_of(o, "title")).unwrap_or_else(|| "Untitled Playlist".into()),
        tracks: arr_of(o, "tracks")
            .iter()
            .filter_map(Value::as_object)
            .filter_map(|t| parse_track(t, None).map(|track| SavedTrack { track, at: ts(t.get("addedAt")) }))
            .collect(),
        cover: url_of(str_of(o, "cover").or_else(|| str_of(o, "image")).or_else(|| str_of(o, "cover_url"))),
        description: str_of(o, "description").unwrap_or_default(),
        created_at: created,
        updated_at: if updated > 0 { updated } else { created },
        is_public: bool_of(o, "isPublic") || bool_of(o, "is_public"),
        smart: obj_of(o, "smart").and_then(crate::smart::parse_rules),
        shared: None,
        link: obj_of(o, "link").and_then(crate::playlist_link::parse_link),
    }
}

pub(crate) fn build_playlist(p: &UserPlaylist, raw: Option<&Obj>, track: impl Fn(&SavedTrack) -> Obj) -> Obj {
    let mut m = raw.cloned().unwrap_or_default();
    m.insert("id".into(), json!(p.id));
    m.insert("name".into(), json!(p.name));
    m.insert("cover".into(), json!(p.cover));
    m.insert("description".into(), json!(p.description));
    m.insert("tracks".into(), Value::Array(p.tracks.iter().map(|t| Value::Object(track(t))).collect()));
    m.insert("createdAt".into(), json!(p.created_at));
    m.insert("updatedAt".into(), json!(p.updated_at));
    m.insert("numberOfTracks".into(), json!(p.tracks.len()));
    m.insert("images".into(), json!(p.images()));
    m.insert("isPublic".into(), json!(p.is_public));
    if let Some(rules) = &p.smart {
        if obj_of(&m, "smart").and_then(crate::smart::parse_rules).as_ref() != Some(rules) {
            m.insert("smart".into(), json!(rules));
        }
    }
    match &p.link {
        Some(link) => m.insert("link".into(), json!(link)),
        None => m.remove("link"),
    };
    m
}

pub(crate) fn parse_folder(o: &Obj, key: &str) -> UserFolder {
    let created = ts(get_or(o, "createdAt", "created"));
    let updated = ts(get_or(o, "updatedAt", "updated"));
    let ids = |field: &str| {
        let mut out: Vec<String> = Vec::new();
        for p in arr_of(o, field).iter().filter_map(content).filter(|s| !s.trim().is_empty()) {
            if !out.contains(&p) {
                out.push(p);
            }
        }
        out
    };
    UserFolder {
        id: str_of(o, "id").unwrap_or_else(|| key.into()),
        name: str_of(o, "name").unwrap_or_else(|| "Untitled Folder".into()),
        playlists: ids("playlists"),
        cover: url_of(str_of(o, "cover")),
        created_at: created,
        updated_at: if updated > 0 { updated } else { created },
        kind: str_of(o, "kind"),
        albums: ids("albums"),
    }
}

fn merge_playlist(local: &UserPlaylist, cloud: &UserPlaylist) -> UserPlaylist {
    if cloud.updated_at > local.updated_at {
        cloud.clone()
    } else {
        let link = if cloud.updated_at == local.updated_at { local.link.clone().or_else(|| cloud.link.clone()) } else { local.link.clone() };
        UserPlaylist { smart: local.smart.clone().or_else(|| cloud.smart.clone()), link, ..local.clone() }
    }
}

fn merge_folder(local: &UserFolder, cloud: &UserFolder) -> UserFolder {
    if cloud.updated_at > local.updated_at {
        cloud.clone()
    } else if local.kind.is_none() && cloud.kind.is_some() {
        UserFolder { kind: cloud.kind.clone(), albums: cloud.albums.clone(), ..local.clone() }
    } else {
        local.clone()
    }
}

pub(crate) fn build_folder(f: &UserFolder, raw: Option<&Obj>) -> Obj {
    let mut m = raw.cloned().unwrap_or_default();
    m.insert("id".into(), json!(f.id));
    m.insert("name".into(), json!(f.name));
    m.insert("cover".into(), json!(f.cover));
    m.insert("playlists".into(), json!(f.playlists));
    if let Some(kind) = &f.kind {
        m.insert("kind".into(), json!(kind));
        m.insert("albums".into(), json!(f.albums));
    }
    m.insert("createdAt".into(), json!(f.created_at));
    m.insert("updatedAt".into(), json!(f.updated_at));
    m
}

static TIDAL_IMAGE: LazyLock<Regex> =
    LazyLock::new(|| Regex::new(r"^[0-9a-fA-F]{8}-[0-9a-fA-F]{4}-[0-9a-fA-F]{4}-[0-9a-fA-F]{4}-[0-9a-fA-F]{12}$").unwrap());

fn image(v: Option<String>) -> Option<String> {
    let v = v?;
    if url_like(&v) {
        Some(v)
    } else if TIDAL_IMAGE.is_match(&v) {
        Some(format!("https://resources.tidal.com/images/{}/320x320.jpg", v.replace('-', "/")))
    } else {
        None
    }
}

fn section(lib: &Obj, key: &str) -> Vec<(String, Obj)> {
    as_object(lib.get(key))
        .map(|o| o.into_iter().filter_map(|(k, v)| if let Value::Object(o) = v { Some((k, o)) } else { None }).collect())
        .unwrap_or_default()
}

fn saved_key(r: &ItemRef) -> String {
    format!("{}:{}", r.kind, r.id)
}

fn saved_entries(lib: &Obj) -> Vec<(ItemRef, Obj)> {
    let mut out: Vec<(ItemRef, Obj)> = section(lib, "playlists")
        .into_iter()
        .map(|(k, o)| {
            let count = double_of(&o, "numberOfTracks").map(|n| n as i32).unwrap_or(0);
            let owner = obj_of(&o, "user").and_then(|u| str_of(u, "name"));
            let r = ItemRef {
                kind: "playlist".into(),
                id: str_of(&o, "uuid").or_else(|| str_of(&o, "id")).unwrap_or(k),
                title: str_of(&o, "title").or_else(|| str_of(&o, "name")).unwrap_or_else(|| "Playlist".into()),
                subtitle: saved_subtitle(count, owner.as_deref()),
                artwork: image(str_of(&o, "image").or_else(|| str_of(&o, "squareImage")).or_else(|| str_of(&o, "cover"))),
                at: ts(o.get("addedAt")),
                count,
                owner,
            };
            (r, o)
        })
        .collect();
    out.extend(section(lib, "mixes").into_iter().map(|(k, o)| {
        let r = ItemRef {
            kind: "mix".into(),
            id: str_of(&o, "id").unwrap_or(k),
            title: str_of(&o, "title").unwrap_or_else(|| "Mix".into()),
            subtitle: str_of(&o, "subTitle").or_else(|| str_of(&o, "description")).unwrap_or_else(|| "Mix".into()),
            artwork: image(str_of(&o, "cover")),
            at: ts(o.get("addedAt")),
            count: 0,
            owner: None,
        };
        (r, o)
    }));
    out.sort_by_key(|(r, _)| std::cmp::Reverse(r.at));
    out
}

#[cfg(test)]
pub(crate) fn parse_saved(lib: &Obj) -> Vec<ItemRef> {
    saved_entries(lib).into_iter().map(|(r, _)| r).collect()
}

pub(crate) fn min_saved(r: &ItemRef) -> Obj {
    let mut m = Obj::new();
    if r.kind == "mix" {
        m.insert("id".into(), json!(r.id));
        m.insert("addedAt".into(), json!(r.at));
        m.insert("title".into(), json!(r.title));
        if !r.subtitle.is_empty() {
            m.insert("subTitle".into(), json!(r.subtitle));
        }
        if let Some(c) = &r.artwork {
            m.insert("cover".into(), json!(c));
        }
    } else {
        m.insert("uuid".into(), json!(r.id));
        m.insert("addedAt".into(), json!(r.at));
        m.insert("title".into(), json!(r.title));
        m.insert("image".into(), json!(r.artwork));
        m.insert("numberOfTracks".into(), json!(r.count));
        m.insert("user".into(), r.owner.as_ref().map(|n| json!({ "name": n })).unwrap_or(Value::Null));
    }
    m
}

pub(crate) fn parse_public(o: &Obj) -> UserPlaylist {
    let tracks = arr_of(o, "tracks")
        .iter()
        .filter_map(Value::as_object)
        .filter_map(|t| {
            let mut meta = obj_of(t, "metadata").cloned().unwrap_or_default();
            if let Some(v) = t.get("item_id") {
                meta.insert("id".into(), v.clone());
            }
            if let Some(v) = t.get("item_type") {
                meta.insert("type".into(), v.clone());
            }
            let at = ts(t.get("added_at").or_else(|| meta.get("addedAt")));
            parse_track(&meta, None).map(|track| SavedTrack { track, at })
        })
        .collect();
    UserPlaylist {
        id: str_of(o, "client_id").or_else(|| str_of(o, "id")).unwrap_or_default(),
        name: str_of(o, "name").unwrap_or_else(|| "Untitled Playlist".into()),
        tracks,
        cover: url_of(str_of(o, "cover_url")),
        description: str_of(o, "description").unwrap_or_default(),
        created_at: ts(get_or(o, "created", "createdAt")),
        updated_at: ts(get_or(o, "updated", "updatedAt")),
        is_public: true,
        smart: None,
        shared: None,
        link: None,
    }
}

pub(crate) fn merge_keyed<T: Clone>(local: &[T], cloud: &[T], known: &[String], id: impl Fn(&T) -> String, prefer: impl Fn(&T, &T) -> T) -> Vec<T> {
    let k: HashSet<&str> = if cloud.is_empty() && !local.is_empty() { HashSet::new() } else { known.iter().map(String::as_str).collect() };
    let mut local_map: HashMap<String, &T> = HashMap::new();
    for l in local {
        local_map.insert(id(l), l);
    }
    let mut out: IndexMap<String, T> = IndexMap::new();
    for c in cloud {
        let i = id(c);
        if let Some(l) = local_map.get(&i) {
            out.insert(i, prefer(l, c));
        } else if !k.contains(i.as_str()) {
            out.insert(i, c.clone());
        }
    }
    for l in local {
        let i = id(l);
        if !out.contains_key(&i) && !k.contains(i.as_str()) {
            out.insert(i, l.clone());
        }
    }
    out.into_values().collect()
}

fn with_added_at(raw: &Obj, at: i64) -> Obj {
    let mut m = raw.clone();
    m.shift_remove("timestamp");
    if ts(m.get("addedAt")) != at {
        m.insert("addedAt".into(), json!(at));
    }
    m
}

fn group_latest<T>(entries: Vec<(T, Obj)>, id: impl Fn(&T) -> String, updated: impl Fn(&T) -> i64) -> Vec<(T, Obj)> {
    let mut groups: IndexMap<String, (T, Obj)> = IndexMap::new();
    for (p, o) in entries {
        let i = id(&p);
        match groups.get(&i) {
            Some((cur, _)) if updated(&p) <= updated(cur) => {}
            _ => {
                groups.insert(i, (p, o));
            }
        }
    }
    groups.into_values().collect()
}

#[derive(Default)]
struct Inner {
    meta: SyncMeta,
    sent: HashMap<String, Value>,
    cloud_library: Obj,
    raw_tracks: HashMap<String, Obj>,
    raw_albums: HashMap<String, Obj>,
    raw_artists: HashMap<String, Obj>,
    raw_history: HashMap<i64, Obj>,
    raw_playlists: HashMap<String, (UserPlaylist, Obj)>,
    raw_folders: HashMap<String, (UserFolder, Obj)>,
    raw_saved: HashMap<String, Obj>,
}

impl Inner {
    fn clear_raw(&mut self) {
        self.raw_tracks.clear();
        self.raw_albums.clear();
        self.raw_artists.clear();
        self.raw_history.clear();
        self.raw_playlists.clear();
        self.raw_folders.clear();
        self.raw_saved.clear();
    }

    fn track_json(&self, s: &SavedTrack) -> Obj {
        self.raw_tracks.get(&s.track.id).map(|r| with_added_at(r, s.at)).unwrap_or_else(|| min_track(&s.track, s.at))
    }

    fn build_library(&self, s: &LibraryState) -> Obj {
        let mut m = self.cloud_library.clone();
        let tracks: Obj = s.liked.iter().map(|t| (t.track.id.clone(), Value::Object(self.track_json(t)))).collect();
        let albums: Obj = s
            .albums
            .iter()
            .map(|a| {
                let v = self.raw_albums.get(&a.album.id).map(|r| with_added_at(r, a.at)).unwrap_or_else(|| min_album(&a.album, a.at));
                (a.album.id.clone(), Value::Object(v))
            })
            .collect();
        let artists: Obj = s
            .artists
            .iter()
            .map(|a| {
                let v = self.raw_artists.get(&a.artist.id).map(|r| with_added_at(r, a.at)).unwrap_or_else(|| min_artist(&a.artist, a.at));
                (a.artist.id.clone(), Value::Object(v))
            })
            .collect();
        m.insert("tracks".into(), Value::Object(tracks));
        m.insert("albums".into(), Value::Object(albums));
        m.insert("artists".into(), Value::Object(artists));
        let mut playlists = Obj::new();
        let mut mixes = Obj::new();
        for r in &s.saved {
            let v = self.raw_saved.get(&saved_key(r)).map(|o| with_added_at(o, r.at)).unwrap_or_else(|| min_saved(r));
            let target = if r.kind == "mix" { &mut mixes } else { &mut playlists };
            target.insert(r.id.clone(), Value::Object(v));
        }
        m.insert("playlists".into(), Value::Object(playlists));
        m.insert("mixes".into(), Value::Object(mixes));
        m
    }

    fn build_history(&self, s: &LibraryState) -> Vec<Value> {
        s.history
            .iter()
            .take(100)
            .map(|h| {
                let raw = self.raw_history.get(&h.at).filter(|r| str_of(r, "id").as_deref() == Some(h.track.id.as_str()));
                Value::Object(raw.cloned().unwrap_or_else(|| {
                    let mut m = min_track(&h.track, h.at);
                    m.insert("timestamp".into(), json!(h.at));
                    m
                }))
            })
            .collect()
    }

    fn build_playlists(&self, list: &[UserPlaylist]) -> Obj {
        list.iter()
            .filter(|p| p.shared.is_none())
            .map(|p| {
                let raw = self.raw_playlists.get(&p.id);
                let v = match raw {
                    Some((rp, ro)) if rp == p => ro.clone(),
                    _ => build_playlist(p, raw.map(|r| &r.1), |t| self.track_json(t)),
                };
                (p.id.clone(), Value::Object(v))
            })
            .collect()
    }

    fn build_folders(&self, list: &[UserFolder]) -> Obj {
        list.iter()
            .map(|f| {
                let raw = self.raw_folders.get(&f.id);
                let v = match raw {
                    Some((rf, ro)) if rf == f => ro.clone(),
                    _ => build_folder(f, raw.map(|r| &r.1)),
                };
                (f.id.clone(), Value::Object(v))
            })
            .collect()
    }

    fn saved_keys(&self) -> Vec<String> {
        let mut out: Vec<String> = self.keys("library", Some("playlists")).into_iter().map(|k| format!("playlist:{k}")).collect();
        out.extend(self.keys("library", Some("mixes")).into_iter().map(|k| format!("mix:{k}")));
        out
    }

    fn keys(&self, field: &str, section: Option<&str>) -> Vec<String> {
        let v = self.sent.get(field);
        let v = match section {
            Some(s) => v.and_then(Value::as_object).and_then(|o| o.get(s)),
            None => v,
        };
        v.and_then(Value::as_object).map(|o| o.keys().cloned().collect()).unwrap_or_default()
    }
}

#[derive(uniffi::Object)]
pub struct CloudSync {
    account: Arc<Account>,
    library: Arc<Library>,
    playlists: Arc<Playlists>,
    listener: Arc<dyn CoreListener>,
    meta_path: PathBuf,
    inner: tokio::sync::Mutex<Inner>,
    ready: AtomicBool,
    blocked: AtomicBool,
    last_pull: AtomicI64,
    status: Mutex<SyncStatus>,
    retry: Mutex<Option<JoinHandle<()>>>,
    kick: mpsc::UnboundedSender<()>,
}


impl CloudSync {
    pub fn new(ctx: &Ctx, account: Arc<Account>, library: Arc<Library>, playlists: Arc<Playlists>, listener: Arc<dyn CoreListener>) -> Arc<Self> {
        let meta_path = ctx.file("sync.json");
        let meta: SyncMeta = read_json(&meta_path);
        let (kick, mut rx) = mpsc::unbounded_channel::<()>();
        let sync = Arc::new(CloudSync {
            account: account.clone(),
            library: library.clone(),
            playlists: playlists.clone(),
            listener,
            meta_path,
            inner: tokio::sync::Mutex::new(Inner { meta, ..Default::default() }),
            ready: AtomicBool::new(false),
            blocked: AtomicBool::new(false),
            last_pull: AtomicI64::new(0),
            status: Mutex::default(),
            retry: Mutex::default(),
            kick: kick.clone(),
        });
        let k = kick.clone();
        library.store.observe(Box::new(move |a: &LibraryState, b: &LibraryState| {
            if a.liked != b.liked || a.albums != b.albums || a.artists != b.artists || a.history != b.history || a.saved != b.saved {
                let _ = k.send(());
            }
        }));
        let k = kick;
        playlists.store.observe(Box::new(move |a, b| {
            if a.playlists != b.playlists || a.folders != b.folders {
                let _ = k.send(());
            }
        }));
        let weak = Arc::downgrade(&sync);
        spawn(async move {
            while rx.recv().await.is_some() {
                while let Ok(Some(())) = tokio::time::timeout(Duration::from_millis(1500), rx.recv()).await {}
                let Some(s) = weak.upgrade() else { return };
                s.push().await;
            }
        });
        let mut users = account.subscribe_user();
        let weak = Arc::downgrade(&sync);
        spawn(async move {
            let mut id = users.borrow_and_update().clone();
            loop {
                let Some(s) = weak.upgrade() else { return };
                if id.is_none() {
                    s.reset().await;
                } else {
                    s.pull().await;
                }
                drop(s);
                if users.changed().await.is_err() {
                    return;
                }
                id = users.borrow_and_update().clone();
            }
        });
        sync
    }

    fn set_status(&self, f: impl FnOnce(&SyncStatus) -> SyncStatus) {
        let next = {
            let mut s = self.status.lock().unwrap();
            let n = f(&s);
            if n == *s {
                return;
            }
            *s = n.clone();
            n
        };
        self.listener.on_sync_status(next);
    }

    fn save_meta(&self, meta: &SyncMeta) {
        if let Ok(s) = serde_json::to_string(meta) {
            write_atomic(&self.meta_path, &s);
        }
    }

    fn cancel_retry(&self) {
        if let Some(j) = self.retry.lock().unwrap().take() {
            j.abort();
        }
    }

    fn schedule_retry(&self) {
        let k = self.kick.clone();
        let mut r = self.retry.lock().unwrap();
        if let Some(j) = r.take() {
            j.abort();
        }
        *r = Some(spawn(async move {
            tokio::time::sleep(Duration::from_secs(30)).await;
            let _ = k.send(());
        }));
    }

    async fn reset(&self) {
        let mut i = self.inner.lock().await;
        self.ready.store(false, Ordering::SeqCst);
        self.blocked.store(false, Ordering::SeqCst);
        i.sent.clear();
        i.clear_raw();
        i.cloud_library = Obj::new();
        self.cancel_retry();
        self.set_status(|_| SyncStatus::default());
    }

    pub(crate) async fn pull(&self) -> bool {
        let mut i = self.inner.lock().await;
        self.pull_locked(&mut i).await
    }

    pub(crate) async fn forget(&self) {
        let mut i = self.inner.lock().await;
        i.meta = SyncMeta::default();
        self.save_meta(&i.meta);
    }

    async fn push(&self) {
        let mut i = self.inner.lock().await;
        if self.account.user_id().is_none() || self.blocked.load(Ordering::SeqCst) {
            return;
        }
        if !self.ready.load(Ordering::SeqCst) {
            if !self.pull_locked(&mut i).await {
                self.schedule_retry();
            }
            return;
        }
        self.push_locked(&mut i).await;
    }

    async fn pull_locked(&self, i: &mut Inner) -> bool {
        let Some(uid) = self.account.user_id() else { return false };
        if self.blocked.load(Ordering::SeqCst) {
            return false;
        }
        self.set_status(|s| SyncStatus { syncing: true, error: None, ..s.clone() });
        match self.pull_body(i, uid).await {
            Ok(()) => self.push_locked(i).await,
            Err(e) => {
                let msg = match &e {
                    CoreError::Api { code, message } => {
                        if *code == 401 {
                            self.account.refresh_inner().await;
                        }
                        message.clone()
                    }
                    _ => CoreMessage::SyncUnreachable.text(),
                };
                self.set_status(|s| SyncStatus { syncing: false, error: Some(msg), ..s.clone() });
                false
            }
        }
    }

    async fn pull_body(&self, i: &mut Inner, uid: String) -> Result<()> {
        let data = self.account.request("GET", "/api/sync", None, true).await?;
        let Some(Value::Object(data)) = data else { return Err(CoreError::msg(CoreMessage::EmptyResponse)) };
        if let Some(p) = as_object(data.get("profile")) {
            if let Ok(p) = serde_json::from_value::<Profile>(Value::Object(p)) {
                self.account.set_profile_inner(Some(p));
            }
        }
        if i.meta.user_id.as_deref() != Some(uid.as_str()) {
            i.meta = SyncMeta { user_id: Some(uid), ..Default::default() };
        }
        i.clear_raw();
        let lib = as_object(data.get("library")).unwrap_or_default();
        let cloud_liked: Vec<SavedTrack> = section(&lib, "tracks")
            .into_iter()
            .filter_map(|(k, o)| {
                let t = parse_track(&o, Some(&k))?;
                let at = ts(o.get("addedAt"));
                i.raw_tracks.insert(t.id.clone(), o);
                Some(SavedTrack { track: t, at })
            })
            .collect();
        let cloud_albums: Vec<SavedAlbum> = section(&lib, "albums")
            .into_iter()
            .map(|(k, o)| {
                let a = parse_album(&o, &k);
                let at = ts(o.get("addedAt"));
                i.raw_albums.insert(a.id.clone(), o);
                SavedAlbum { album: a, at }
            })
            .collect();
        let cloud_artists: Vec<SavedArtist> = section(&lib, "artists")
            .into_iter()
            .map(|(k, o)| {
                let a = parse_artist(&o, &k);
                let at = ts(o.get("addedAt"));
                i.raw_artists.insert(a.id.clone(), o);
                SavedArtist { artist: a, at }
            })
            .collect();
        let history_raw = as_array(data.get("history")).unwrap_or_default();
        let cloud_history: Vec<SavedTrack> = history_raw
            .iter()
            .filter_map(Value::as_object)
            .filter_map(|o| {
                let at = ts(o.get("timestamp"));
                if at <= 0 {
                    return None;
                }
                let t = parse_track(o, None)?;
                i.raw_history.insert(at, o.clone());
                Some(SavedTrack { track: t, at })
            })
            .collect();
        let playlists_raw = as_object(data.get("userPlaylists")).unwrap_or_default();
        let entries: Vec<(UserPlaylist, Obj)> =
            playlists_raw.iter().filter_map(|(k, v)| v.as_object().map(|o| (parse_playlist(o, k), o.clone()))).collect();
        let cloud_playlists: Vec<UserPlaylist> = group_latest(entries, |p| p.id.clone(), |p| p.updated_at)
            .into_iter()
            .map(|(p, o)| {
                for t in arr_of(&o, "tracks").iter().filter_map(Value::as_object) {
                    if let Some(id) = str_of(t, "id") {
                        i.raw_tracks.entry(id).or_insert_with(|| t.clone());
                    }
                }
                i.raw_playlists.insert(p.id.clone(), (p.clone(), o));
                p
            })
            .collect();
        let folders_raw = as_object(data.get("userFolders")).unwrap_or_default();
        let entries: Vec<(UserFolder, Obj)> =
            folders_raw.iter().filter_map(|(k, v)| v.as_object().map(|o| (parse_folder(o, k), o.clone()))).collect();
        let cloud_folders: Vec<UserFolder> = group_latest(entries, |f| f.id.clone(), |f| f.updated_at)
            .into_iter()
            .map(|(f, o)| {
                i.raw_folders.insert(f.id.clone(), (f.clone(), o));
                f
            })
            .collect();
        let cloud_saved: Vec<ItemRef> = saved_entries(&lib)
            .into_iter()
            .map(|(r, o)| {
                i.raw_saved.insert(saved_key(&r), o);
                r
            })
            .collect();
        let meta = i.meta.clone();
        let dates: HashMap<String, String> = cloud_liked
            .iter()
            .chain(&cloud_history)
            .chain(cloud_playlists.iter().flat_map(|p| &p.tracks))
            .filter_map(|t| Some((t.track.id.clone(), t.track.release_date.clone()?)))
            .collect();
        let add_date = |t: &mut SavedTrack| {
            if t.track.release_date.is_none() {
                t.track.release_date = dates.get(&t.track.id).cloned();
            }
        };
        self.library.edit(|cur| {
            let mut liked = merge_keyed(&cur.liked, &cloud_liked, &meta.tracks, |t| t.track.id.clone(), |l, _| l.clone());
            liked.iter_mut().for_each(add_date);
            liked.sort_by_key(|t| std::cmp::Reverse(t.at));
            let mut albums = merge_keyed(&cur.albums, &cloud_albums, &meta.albums, |a| a.album.id.clone(), |l, _| l.clone());
            albums.sort_by_key(|a| std::cmp::Reverse(a.at));
            let mut artists = merge_keyed(&cur.artists, &cloud_artists, &meta.artists, |a| a.artist.id.clone(), |l, _| l.clone());
            artists.sort_by_key(|a| std::cmp::Reverse(a.at));
            let mut history: Vec<SavedTrack> = cur.history.iter().cloned().chain(cloud_history).collect();
            history.sort_by_key(|t| std::cmp::Reverse(t.at));
            let mut seen = HashSet::new();
            let history: Vec<SavedTrack> = history.into_iter().filter(|t| seen.insert(t.track.id.clone())).take(200).collect();
            let mut saved = merge_keyed(&cur.saved, &cloud_saved, &meta.saved, saved_key, |l, _| l.clone());
            saved.sort_by_key(|r| std::cmp::Reverse(r.at));
            Some(LibraryState { liked, albums, artists, history, saved, ..cur.clone() })
        });
        self.playlists.sync_update(|cur| {
            let (shared, own): (Vec<_>, Vec<_>) = cur.iter().cloned().partition(|p| p.shared.is_some());
            let mut v = merge_keyed(&own, &cloud_playlists, &meta.playlists, |p| p.id.clone(), merge_playlist);
            v.retain(|p| shared.iter().all(|s| s.id != p.id));
            v.extend(shared);
            for t in v.iter_mut().flat_map(|p| &mut p.tracks) {
                add_date(t);
            }
            v.sort_by_key(|p| std::cmp::Reverse(p.created_at));
            v
        });
        self.playlists.sync_folders(|cur| {
            let mut v = merge_keyed(cur, &cloud_folders, &meta.folders, |f| f.id.clone(), merge_folder);
            v.sort_by_key(|f| std::cmp::Reverse(f.created_at));
            v
        });
        i.cloud_library = lib.clone();
        i.sent.insert("library".into(), Value::Object(lib));
        i.sent.insert("history".into(), Value::Array(history_raw));
        i.sent.insert("userPlaylists".into(), Value::Object(playlists_raw));
        i.sent.insert("userFolders".into(), Value::Object(folders_raw));
        self.ready.store(true, Ordering::SeqCst);
        self.last_pull.store(now_ms(), Ordering::SeqCst);
        Ok(())
    }

    async fn push_locked(&self, i: &mut Inner) -> bool {
        let lib = self.library.get();
        let pl = self.playlists.get();
        let payloads = [
            ("library", Value::Object(i.build_library(&lib))),
            ("history", Value::Array(i.build_history(&lib))),
            ("userPlaylists", Value::Object(i.build_playlists(&pl.playlists))),
            ("userFolders", Value::Object(i.build_folders(&pl.folders))),
        ];
        let mut error: Option<String> = None;
        for (field, value) in payloads {
            if i.sent.get(field) == Some(&value) {
                continue;
            }
            let mut body = Obj::new();
            body.insert(field.into(), value.clone());
            match self.account.request("PATCH", "/api/sync", Some(Value::Object(body)), true).await {
                Ok(_) => {
                    if field == "library" {
                        if let Value::Object(o) = &value {
                            i.cloud_library = o.clone();
                        }
                    }
                    i.sent.insert(field.into(), value);
                }
                Err(CoreError::Api { code, message }) => {
                    if code == 401 {
                        self.account.refresh_inner().await;
                    }
                    error = Some(message);
                }
                Err(_) => error = Some(CoreMessage::SyncUnreachable.text()),
            }
        }
        i.meta.tracks = i.keys("library", Some("tracks"));
        i.meta.albums = i.keys("library", Some("albums"));
        i.meta.artists = i.keys("library", Some("artists"));
        i.meta.playlists = i.keys("userPlaylists", None);
        i.meta.folders = i.keys("userFolders", None);
        i.meta.saved = i.saved_keys();
        self.save_meta(&i.meta);
        let ok = error.is_none();
        self.set_status(|s| match &error {
            None => SyncStatus { syncing: false, last_synced: now_ms(), error: None },
            Some(e) => SyncStatus { syncing: false, error: Some(e.clone()), ..s.clone() },
        });
        if !ok {
            self.schedule_retry();
        }
        ok
    }

    async fn clear_cloud_inner(&self, also_local: bool) -> Result<()> {
        let mut i = self.inner.lock().await;
        let empties = [
            ("library", Value::Object(Obj::new())),
            ("history", Value::Array(vec![])),
            ("userPlaylists", Value::Object(Obj::new())),
            ("userFolders", Value::Object(Obj::new())),
        ];
        for (field, value) in empties {
            let mut body = Obj::new();
            body.insert(field.into(), value.clone());
            self.account.request("PATCH", "/api/sync", Some(Value::Object(body)), true).await?;
            i.sent.insert(field.into(), value);
        }
        i.cloud_library = Obj::new();
        i.clear_raw();
        i.meta = SyncMeta { user_id: i.meta.user_id.clone(), ..Default::default() };
        self.save_meta(&i.meta);
        self.ready.store(false, Ordering::SeqCst);
        self.blocked.store(true, Ordering::SeqCst);
        self.cancel_retry();
        if also_local {
            self.library.edit(|s| Some(LibraryState { liked: vec![], albums: vec![], artists: vec![], history: vec![], saved: vec![], ..s.clone() }));
            self.playlists.clear();
        }
        Ok(())
    }

    async fn public_inner(&self, id: String) -> Result<Option<UserPlaylist>> {
        match self.account.request("GET", &format!("/api/public/playlists/{}", enc(&id)), None, false).await {
            Ok(v) => Ok(v.as_ref().and_then(Value::as_object).map(parse_public)),
            Err(CoreError::Api { code: 404, .. }) => Ok(None),
            Err(e) => Err(e),
        }
    }
}

#[uniffi::export]
impl CloudSync {
    pub fn status(&self) -> SyncStatus {
        self.status.lock().unwrap().clone()
    }

    pub fn sync_now(self: Arc<Self>) {
        spawn(async move {
            self.pull().await;
        });
    }

    pub fn refresh_if_stale(self: Arc<Self>) {
        if self.account.user_id().is_some() && now_ms() - self.last_pull.load(Ordering::SeqCst) > 5 * 60_000 {
            self.sync_now();
        }
    }

    pub async fn clear_cloud(self: Arc<Self>, also_local: bool) -> Result<()> {
        run(async move { self.clear_cloud_inner(also_local).await }).await
    }

    pub async fn public_playlist(self: Arc<Self>, id: String) -> Result<Option<UserPlaylist>> {
        run(async move { self.public_inner(id).await }).await
    }
}

#[cfg(test)]
mod tests {
    use super::*;

    fn obj(v: Value) -> Obj {
        v.as_object().cloned().unwrap()
    }

    fn track(id: &str) -> Track {
        Track {
            id: id.into(),
            title: format!("T{id}"),
            artists: vec![ArtistRef { id: "a".into(), name: "A".into() }],
            album_id: None,
            album_title: None,
            artwork: None,
            duration_ms: 0,
            explicit: false,
            track_number: None,
            disc_number: None,
            playable: true,
            isrc: None,
            release_date: None,
        }
    }

    #[test]
    fn ts_variants() {
        assert_eq!(ts(Some(&json!(1500.9))), 1500);
        assert_eq!(ts(Some(&json!("1700000000000"))), 1_700_000_000_000);
        assert_eq!(ts(Some(&json!("2024-01-01T00:00:00Z"))), 1_704_067_200_000);
        assert_eq!(ts(Some(&json!("2024-01-01T01:00:00+01:00"))), 1_704_067_200_000);
        assert_eq!(ts(Some(&json!("nope"))), 0);
        assert_eq!(ts(Some(&Value::Null)), 0);
        assert_eq!(ts(Some(&json!({}))), 0);
        assert_eq!(ts(None), 0);
    }

    #[test]
    fn min_track_key_order() {
        let mut t = track("1");
        t.duration_ms = 1499;
        t.artwork = Some("https://x".into());
        let m = min_track(&t, 7);
        let keys: Vec<&str> = m.keys().map(String::as_str).collect();
        assert_eq!(
            keys,
            vec![
                "id", "addedAt", "title", "duration", "explicit", "artist", "artists", "album", "copyright", "isrc", "trackNumber",
                "streamStartDate", "version", "mixes", "isPodcast", "enclosureUrl", "enclosureType", "enclosureLength"
            ]
        );
        assert_eq!(m["duration"], json!(1));
        assert_eq!(m["album"]["cover"], json!("https://x"));
        let album_keys: Vec<&str> = m["album"].as_object().unwrap().keys().map(String::as_str).collect();
        assert_eq!(album_keys, vec!["id", "title", "cover", "releaseDate", "vibrantColor", "artist", "numberOfTracks"]);
        assert_eq!(min_track(&track("2"), 0)["album"], Value::Null);
        assert_eq!(min_track(&track("2"), 0)["duration"], Value::Null);
    }

    #[test]
    fn parse_track_shapes() {
        let t = parse_track(&obj(json!({"title": "X", "artist": {"name": "B"}, "duration": 200, "album": {"cover": "https://c"}, "type": "video"})), Some("9")).unwrap();
        assert_eq!(t.id, "9");
        assert_eq!(t.duration_ms, 200_000);
        assert_eq!(t.artists[0].name, "B");
        assert_eq!(t.artwork.as_deref(), Some("https://c"));
        assert!(!t.playable);
        let t = parse_track(&obj(json!({"id": "1", "duration": "200000", "cover": "uuid", "isPodcast": "true"})), None).unwrap();
        assert_eq!(t.duration_ms, 200_000);
        assert_eq!(t.title, "Unknown title");
        assert!(t.artwork.is_none() && !t.playable);
        let t = parse_track(&obj(json!({"id": "1", "duration": 250000})), None).unwrap();
        assert_eq!(t.duration_ms, 250_000);
        assert!(parse_track(&obj(json!({"title": "x"})), None).is_none());
    }

    #[test]
    fn merge_rules() {
        let id = |x: &(String, i32)| x.0.clone();
        let l = vec![("a".to_string(), 1), ("b".into(), 1), ("old".into(), 1)];
        let c = vec![("c".to_string(), 2), ("a".into(), 2), ("gone".into(), 2)];
        let known = vec!["old".to_string(), "gone".into()];
        let out = merge_keyed(&l, &c, &known, id, |l, _| l.clone());
        assert_eq!(out, vec![("c".into(), 2), ("a".into(), 1), ("b".into(), 1)]);
        let out = merge_keyed(&l, &[], &known, id, |l, _| l.clone());
        assert_eq!(out.len(), 3);
        let out = merge_keyed(&[], &c, &known, id, |l, _| l.clone());
        assert_eq!(out, vec![("c".into(), 2), ("a".into(), 2)]);
    }

    #[test]
    fn added_at_and_builders() {
        let raw = obj(json!({"id": "1", "timestamp": 5, "addedAt": "1970-01-01T00:00:00.010Z", "x": 1}));
        assert_eq!(with_added_at(&raw, 10), obj(json!({"id": "1", "addedAt": "1970-01-01T00:00:00.010Z", "x": 1})));
        let w = with_added_at(&raw, 11);
        assert_eq!(w.keys().collect::<Vec<_>>(), vec!["id", "addedAt", "x"]);
        assert_eq!(w["addedAt"], json!(11));
        let p = parse_playlist(&obj(json!({"title": "P", "created": 5, "cover_url": "https://c", "is_public": true, "tracks": [{"id": "1", "addedAt": 3}]})), "k");
        assert_eq!((p.id.as_str(), p.name.as_str(), p.updated_at, p.is_public, p.tracks[0].at), ("k", "P", 5, true, 3));
        let built = build_playlist(&p, Some(&obj(json!({"extra": 1, "name": "old"}))), |t| min_track(&t.track, t.at));
        assert_eq!(
            built.keys().collect::<Vec<_>>(),
            vec!["extra", "name", "id", "cover", "description", "tracks", "createdAt", "updatedAt", "numberOfTracks", "images", "isPublic"]
        );
        let f = parse_folder(&obj(json!({"playlists": ["a", "a", " ", 3], "cover": "x"})), "f");
        assert_eq!((f.name.as_str(), f.playlists.clone(), f.cover.is_none()), ("Untitled Folder", vec!["a".to_string(), "3".into()], true));
    }

    #[test]
    fn saved_and_public() {
        let lib = obj(json!({
            "playlists": {"k": {"uuid": "u", "title": "L", "numberOfTracks": 1, "user": {"name": "Me"}, "squareImage": "0a1b2c3d-0000-1111-2222-333344445555", "addedAt": 1}},
            "mixes": "{\"m\": {\"cover\": \"https://m\", \"addedAt\": 2}}"
        }));
        let s = parse_saved(&lib);
        assert_eq!(s[0].kind, "mix");
        assert_eq!(s[0].subtitle, "Mix");
        assert_eq!(s[1].subtitle, "Playlist · by Me · 1 song");
        assert_eq!(s[1].artwork.as_deref(), Some("https://resources.tidal.com/images/0a1b2c3d/0000/1111/2222/333344445555/320x320.jpg"));
        let p = parse_public(&obj(json!({"client_id": "c", "tracks": [{"item_id": "t1", "item_type": "track", "added_at": 4, "metadata": {"title": "S", "addedAt": 9}}]})));
        assert_eq!((p.id.as_str(), p.tracks[0].track.id.as_str(), p.tracks[0].at, p.is_public), ("c", "t1", 4, true));
    }

    #[test]
    fn meta_shape() {
        let m = SyncMeta { user_id: Some("u".into()), tracks: vec!["1".into()], ..Default::default() };
        assert_eq!(serde_json::to_string(&m).unwrap(), r#"{"userId":"u","tracks":["1"]}"#);
        let _ = SavedTrack { track: track("x"), at: 0 };
    }

    #[test]
    fn saved_round_trip() {
        let mut i = Inner::default();
        let lib = obj(json!({"playlists": {"u1": {"uuid": "u1", "title": "T", "image": "https://i", "numberOfTracks": 3, "user": {"name": "Ann"}, "addedAt": 5, "extra": 1}}}));
        for (r, o) in saved_entries(&lib) {
            i.raw_saved.insert(saved_key(&r), o);
        }
        let mine = ItemRef { kind: "playlist".into(), id: "p2".into(), title: "Mine".into(), subtitle: String::new(), artwork: None, at: 9, count: 2, owner: None };
        let mix = ItemRef { kind: "mix".into(), id: "m1".into(), title: "Daily".into(), subtitle: "Mix".into(), artwork: Some("https://c".into()), at: 7, count: 0, owner: None };
        let mut s = LibraryState { saved: parse_saved(&lib), ..Default::default() };
        assert_eq!(s.saved[0].subtitle, "Playlist · by Ann · 3 songs");
        s.saved.insert(0, mine);
        s.saved.push(mix);
        let built = i.build_library(&s);
        assert_eq!(serde_json::to_string(&built["playlists"]["p2"]).unwrap(), r#"{"uuid":"p2","addedAt":9,"title":"Mine","image":null,"numberOfTracks":2,"user":null}"#);
        assert_eq!(built["playlists"]["u1"]["extra"], json!(1));
        assert_eq!(serde_json::to_string(&built["mixes"]["m1"]).unwrap(), r#"{"id":"m1","addedAt":7,"title":"Daily","subTitle":"Mix","cover":"https://c"}"#);
        let local = vec![s.saved[0].clone()];
        let cloud = parse_saved(&lib);
        assert_eq!(merge_keyed(&local, &cloud, &[], saved_key, |l, _| l.clone()).len(), 2);
        let merged = merge_keyed(&local, &cloud, &["playlist:u1".to_string()], saved_key, |l, _| l.clone());
        assert_eq!(merged.iter().map(|r| r.id.as_str()).collect::<Vec<_>>(), vec!["p2"]);
    }

    #[test]
    fn album_folders_survive_sync() {
        let raw = json!({"id": "f", "name": "Jazz", "kind": "album", "playlists": [], "albums": ["x:a", "x:b"], "createdAt": 5, "updatedAt": 9});
        let raw = raw.as_object().unwrap();
        let cloud = parse_folder(raw, "f");
        assert_eq!(cloud.kind.as_deref(), Some("album"));
        assert_eq!(cloud.albums, ["x:a", "x:b"]);
        let old = UserFolder { kind: None, albums: vec![], ..cloud.clone() };
        assert_eq!(merge_folder(&old, &cloud), cloud);
        assert_eq!(build_folder(&old, Some(raw))["albums"], raw["albums"]);
        assert_eq!(build_folder(&cloud, None)["albums"], raw["albums"]);
        let plain = UserFolder { kind: None, albums: vec![], ..cloud };
        assert!(!build_folder(&plain, None).contains_key("kind"));
    }
}
