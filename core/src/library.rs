use crate::listener::CoreListener;
use crate::models::*;
use crate::playlists::UserPlaylist;
use crate::rt::now_ms;
use crate::store::Store;
use serde::{Deserialize, Serialize};
use std::collections::HashSet;
use std::sync::Arc;
use std::time::Duration;

#[derive(Debug, Clone, PartialEq, Serialize, Deserialize, uniffi::Record)]
pub struct SavedTrack {
    pub track: Track,
    pub at: i64,
}

#[derive(Debug, Clone, PartialEq, Serialize, Deserialize, uniffi::Record)]
pub struct SavedAlbum {
    pub album: Album,
    pub at: i64,
}

#[derive(Debug, Clone, PartialEq, Serialize, Deserialize, uniffi::Record)]
pub struct SavedArtist {
    pub artist: Artist,
    pub at: i64,
}

#[derive(Debug, Clone, PartialEq, Serialize, Deserialize, uniffi::Record)]
pub struct ItemRef {
    pub kind: String,
    pub id: String,
    pub title: String,
    #[serde(default, skip_serializing_if = "String::is_empty")]
    #[uniffi(default = "")]
    pub subtitle: String,
    #[serde(default, skip_serializing_if = "Option::is_none")]
    #[uniffi(default = None)]
    pub artwork: Option<String>,
    #[serde(default, skip_serializing_if = "is_zero")]
    #[uniffi(default = 0)]
    pub at: i64,
    #[serde(default, skip_serializing_if = "is_zero_i32")]
    #[uniffi(default = 0)]
    pub count: i32,
    #[serde(default, skip_serializing_if = "Option::is_none")]
    #[uniffi(default = None)]
    pub owner: Option<String>,
}

fn is_zero_i32(v: &i32) -> bool {
    *v == 0
}

pub(crate) fn saved_subtitle(count: i32, owner: Option<&str>) -> String {
    let mut parts = vec!["Playlist".to_string()];
    parts.extend(owner.map(|b| format!("by {b}")));
    if count > 0 {
        parts.push(format!("{count} {}", if count == 1 { "song" } else { "songs" }));
    }
    parts.join(" · ")
}

#[uniffi::export]
pub fn playlist_ref(playlist: UserPlaylist, owner: Option<String>) -> ItemRef {
    let count = playlist.tracks.len() as i32;
    ItemRef {
        kind: "playlist".into(),
        subtitle: saved_subtitle(count, owner.as_deref()),
        id: playlist.id,
        title: playlist.name,
        artwork: playlist.cover.or_else(|| playlist.tracks.iter().find_map(|t| t.track.artwork.clone())),
        at: 0,
        count,
        owner,
    }
}

fn is_lossless(q: &StreamQuality) -> bool {
    *q == StreamQuality::Lossless
}

#[derive(Debug, Clone, PartialEq, Serialize, Deserialize, uniffi::Record)]
pub struct LibraryState {
    #[serde(default, skip_serializing_if = "Vec::is_empty")]
    pub liked: Vec<SavedTrack>,
    #[serde(default, skip_serializing_if = "Vec::is_empty")]
    pub albums: Vec<SavedAlbum>,
    #[serde(default, skip_serializing_if = "Vec::is_empty")]
    pub artists: Vec<SavedArtist>,
    #[serde(default, skip_serializing_if = "Vec::is_empty")]
    pub history: Vec<SavedTrack>,
    #[serde(default, skip_serializing_if = "Vec::is_empty")]
    pub searches: Vec<String>,
    #[serde(default, skip_serializing_if = "is_lossless")]
    pub quality: StreamQuality,
    #[serde(default = "yes", skip_serializing_if = "is_true")]
    pub autoplay: bool,
    #[serde(default, skip_serializing_if = "Vec::is_empty")]
    pub recents: Vec<ItemRef>,
    #[serde(default, skip_serializing_if = "Vec::is_empty")]
    pub saved: Vec<ItemRef>,
}

impl Default for LibraryState {
    fn default() -> Self {
        LibraryState {
            liked: vec![],
            albums: vec![],
            artists: vec![],
            history: vec![],
            searches: vec![],
            quality: StreamQuality::Lossless,
            autoplay: true,
            recents: vec![],
            saved: vec![],
        }
    }
}

#[derive(uniffi::Object)]
pub struct Library {
    pub(crate) store: Store<LibraryState>,
    listener: Arc<dyn CoreListener>,
}

pub(crate) fn remove_first<T: PartialEq>(v: &[T], x: &T) -> Vec<T>
where
    T: Clone,
{
    let mut out = v.to_vec();
    if let Some(i) = out.iter().position(|e| e == x) {
        out.remove(i);
    }
    out
}

impl Library {
    pub fn new(path: std::path::PathBuf, listener: Arc<dyn CoreListener>) -> Self {
        Library { store: Store::load(path, Duration::from_millis(400)), listener }
    }

    pub(crate) fn edit(&self, f: impl FnOnce(&LibraryState) -> Option<LibraryState>) {
        if self.store.update(f) {
            self.notify();
        }
    }

    pub(crate) fn notify(&self) {
        let (s, rev) = self.store.snapshot();
        self.listener.on_library((*s).clone(), rev);
    }

    pub(crate) fn get(&self) -> Arc<LibraryState> {
        self.store.get()
    }
}

fn with_liked(s: &LibraryState, tracks: Vec<Track>, liked: bool, now: i64) -> Option<LibraryState> {
    let mut n = s.clone();
    if liked {
        let mut seen: HashSet<String> = s.liked.iter().map(|t| t.track.id.clone()).collect();
        let mut fresh: Vec<Track> = tracks.into_iter().filter(|t| seen.insert(t.id.clone())).collect();
        fresh.reverse();
        n.liked = fresh.into_iter().enumerate().map(|(i, track)| SavedTrack { track, at: now - i as i64 }).chain(n.liked).collect();
    } else {
        let ids: HashSet<&str> = tracks.iter().map(|t| t.id.as_str()).collect();
        n.liked.retain(|t| !ids.contains(t.track.id.as_str()));
    }
    (n.liked.len() != s.liked.len()).then_some(n)
}

#[uniffi::export]
impl Library {
    pub fn state(&self) -> LibraryState {
        (*self.store.get()).clone()
    }

    pub fn revision(&self) -> u64 {
        self.store.snapshot().1
    }

    pub fn quality(&self) -> StreamQuality {
        self.store.get().quality
    }

    pub fn toggle_like(&self, track: Track) {
        self.edit(|s| {
            let mut n = s.clone();
            if s.liked.iter().any(|t| t.track.id == track.id) {
                n.liked.retain(|t| t.track.id != track.id);
            } else {
                n.liked.insert(0, SavedTrack { track, at: now_ms() });
            }
            Some(n)
        })
    }

    pub fn set_liked(&self, tracks: Vec<Track>, liked: bool) {
        self.edit(|s| with_liked(s, tracks, liked, now_ms()))
    }

    pub fn toggle_album(&self, album: Album) {
        self.edit(|s| {
            let mut n = s.clone();
            if s.albums.iter().any(|a| a.album.id == album.id) {
                n.albums.retain(|a| a.album.id != album.id);
            } else {
                n.albums.insert(0, SavedAlbum { album, at: now_ms() });
            }
            Some(n)
        })
    }

    pub fn toggle_artist(&self, artist: Artist) {
        self.edit(|s| {
            let mut n = s.clone();
            if s.artists.iter().any(|a| a.artist.id == artist.id) {
                n.artists.retain(|a| a.artist.id != artist.id);
            } else {
                n.artists.insert(0, SavedArtist { artist, at: now_ms() });
            }
            Some(n)
        })
    }

    pub fn record_play(&self, track: Track) {
        self.edit(|s| {
            if s.history.first().map(|h| &h.track.id) == Some(&track.id) {
                return None;
            }
            let mut n = s.clone();
            n.history.retain(|h| h.track.id != track.id);
            n.history.insert(0, SavedTrack { track, at: now_ms() });
            n.history.truncate(200);
            Some(n)
        })
    }

    pub fn record_search(&self, query: String) {
        let q = query.trim();
        if q.chars().count() < 2 {
            return;
        }
        let lower = q.to_lowercase();
        self.edit(|s| {
            let mut n = s.clone();
            n.searches.retain(|x| x.to_lowercase() != lower);
            n.searches.insert(0, q.to_string());
            n.searches.truncate(12);
            Some(n)
        })
    }

    pub fn remove_search(&self, query: String) {
        self.edit(|s| Some(LibraryState { searches: remove_first(&s.searches, &query), ..s.clone() }))
    }

    pub fn clear_searches(&self) {
        self.edit(|s| Some(LibraryState { searches: vec![], ..s.clone() }))
    }

    pub fn record_recent(&self, kind: String, id: String, title: String, subtitle: String, artwork: Option<String>) {
        self.edit(|s| {
            if let Some(h) = s.recents.first() {
                if h.kind == kind && h.id == id && h.title == title && h.artwork == artwork {
                    return None;
                }
            }
            let mut n = s.clone();
            n.recents.retain(|r| !(r.kind == kind && r.id == id));
            n.recents.insert(0, ItemRef { kind, id, title, subtitle, artwork, at: now_ms(), count: 0, owner: None });
            n.recents.truncate(30);
            Some(n)
        })
    }

    pub fn clear_recents(&self) {
        self.edit(|s| Some(LibraryState { recents: vec![], ..s.clone() }))
    }

    pub fn clear_history(&self) {
        self.edit(|s| Some(LibraryState { history: vec![], ..s.clone() }))
    }

    pub fn set_quality(&self, quality: StreamQuality) {
        self.edit(|s| Some(LibraryState { quality, ..s.clone() }))
    }

    pub fn set_autoplay(&self, on: bool) {
        self.edit(|s| Some(LibraryState { autoplay: on, ..s.clone() }))
    }

    pub fn is_saved(&self, kind: String, id: String) -> bool {
        self.store.get().saved.iter().any(|r| r.kind == kind && r.id == id)
    }

    pub fn toggle_saved(&self, item: ItemRef) -> bool {
        let mut saved = false;
        self.edit(|s| {
            let mut n = s.clone();
            let before = n.saved.len();
            n.saved.retain(|r| !(r.kind == item.kind && r.id == item.id));
            if n.saved.len() == before {
                n.saved.insert(0, ItemRef { at: if item.at > 0 { item.at } else { now_ms() }, ..item });
                saved = true;
            }
            Some(n)
        });
        saved
    }
}

#[cfg(test)]
mod tests {
    use super::*;

    #[test]
    fn library_json_matches_kotlin_defaults() {
        let s = LibraryState::default();
        assert_eq!(serde_json::to_string(&s).unwrap(), "{}");
        let s = LibraryState { quality: StreamQuality::High, autoplay: false, ..Default::default() };
        assert_eq!(serde_json::to_string(&s).unwrap(), r#"{"quality":"HIGH","autoplay":false}"#);
        let raw = r#"{"liked":[{"track":{"id":"1","title":"T","artists":[{"id":"a","name":"A"}],"durationMs":1000},"at":5}],
            "recents":[{"kind":"album","id":"x","title":"X"}],"unknown":true}"#;
        let s: LibraryState = serde_json::from_str(raw).unwrap();
        assert_eq!(s.liked[0].track.duration_ms, 1000);
        assert!(s.autoplay);
        assert_eq!(s.recents[0].subtitle, "");
        assert_eq!(s.quality, StreamQuality::Lossless);
    }

    #[test]
    fn set_liked_adds_once_and_removes_together() {
        let t = |id: &str| -> Track { serde_json::from_str(&format!(r#"{{"id":"{id}","title":"T","artists":[],"durationMs":1}}"#)).unwrap() };
        let ids = |s: &LibraryState| s.liked.iter().map(|l| l.track.id.clone()).collect::<Vec<_>>();
        let s = with_liked(&LibraryState::default(), vec![t("a")], true, 10).unwrap();
        let s = with_liked(&s, vec![t("b"), t("a"), t("c"), t("b")], true, 20).unwrap();
        assert_eq!(ids(&s), ["c", "b", "a"]);
        assert_eq!(s.liked.iter().map(|l| l.at).collect::<Vec<_>>(), [20, 19, 10]);
        assert!(with_liked(&s, vec![t("a")], true, 30).is_none());
        let s = with_liked(&s, vec![t("a"), t("c"), t("x")], false, 30).unwrap();
        assert_eq!(ids(&s), ["b"]);
    }

    #[test]
    fn remove_first_only_drops_one() {
        assert_eq!(remove_first(&["a".to_string(), "b".into(), "a".into()], &"a".to_string()), vec!["b".to_string(), "a".into()]);
    }
}
