use crate::home::{Home, HomeState};
use crate::http::Ctx;
use crate::listener::CoreListener;
use crate::models::*;
use crate::rt::now_ms;
use crate::store::Store;
use crate::MonoCore;
use serde::{Deserialize, Serialize};
use std::sync::{Arc, OnceLock};
use std::time::Duration;

#[derive(Debug, Clone, Default, PartialEq, Serialize, Deserialize, uniffi::Record)]
#[serde(rename_all = "camelCase")]
pub struct BlockedArtist {
    pub id: String,
    #[serde(default)]
    pub name: String,
    #[serde(default)]
    pub blocked_at: i64,
}

#[derive(Debug, Clone, Default, PartialEq, Serialize, Deserialize, uniffi::Record)]
#[serde(rename_all = "camelCase")]
pub struct BlockedEntry {
    pub id: String,
    #[serde(default)]
    pub title: String,
    #[serde(default)]
    pub artist: String,
    #[serde(default)]
    pub blocked_at: i64,
}

#[derive(Debug, Clone, Default, PartialEq, Serialize, Deserialize, uniffi::Record)]
pub struct BlockedContent {
    #[serde(default)]
    pub artists: Vec<BlockedArtist>,
    #[serde(default)]
    pub albums: Vec<BlockedEntry>,
    #[serde(default)]
    pub tracks: Vec<BlockedEntry>,
}

impl BlockedContent {
    fn artist(&self, id: &str) -> bool {
        !id.is_empty() && self.artists.iter().any(|a| a.id == id)
    }

    fn album(&self, id: Option<&str>) -> bool {
        id.is_some_and(|id| !id.is_empty() && self.albums.iter().any(|a| a.id == id))
    }

    pub fn hides_track(&self, t: &Track) -> bool {
        self.tracks.iter().any(|b| b.id == t.id) || t.artists.iter().any(|a| self.artist(&a.id)) || self.album(t.album_id.as_deref())
    }

    pub fn hides_album(&self, a: &Album) -> bool {
        self.album(Some(&a.id)) || a.artists.iter().any(|r| self.artist(&r.id))
    }

    fn is_empty(&self) -> bool {
        self.artists.is_empty() && self.albums.is_empty() && self.tracks.is_empty()
    }

    fn filter_search(&self, mut r: SearchResults) -> SearchResults {
        r.tracks.retain(|t| !self.hides_track(t));
        r.albums.retain(|a| !self.hides_album(a));
        r.artists.retain(|a| !self.artist(&a.id));
        r.top = r.top.filter(|t| match t {
            TopResult::OfTrack { track } => !self.hides_track(track),
            TopResult::OfAlbum { album } => !self.hides_album(album),
            TopResult::OfArtist { artist } => !self.artist(&artist.id),
        });
        r
    }

    fn filter_home(&self, mut s: HomeState) -> HomeState {
        s.songs.items.retain(|t| !self.hides_track(t));
        s.albums.items.retain(|a| !self.hides_album(a));
        s.artists.items.retain(|a| !self.artist(&a.id));
        for e in s.explore.values_mut() {
            e.new_albums.items.retain(|a| !self.hides_album(a));
            e.albums.items.retain(|a| !self.hides_album(a));
            e.tracks.items.retain(|t| !self.hides_track(t));
        }
        s
    }
}

static STORE: OnceLock<Store<BlockedContent>> = OnceLock::new();

pub fn init(ctx: &Ctx) {
    let _ = STORE.set(Store::load(ctx.file("blocked.json"), Duration::ZERO));
}

fn current() -> Arc<BlockedContent> {
    STORE.get().map(|s| s.get()).unwrap_or_default()
}

pub fn hides_track(t: &Track) -> bool {
    current().hides_track(t)
}

pub fn filter_search(r: SearchResults) -> SearchResults {
    let b = current();
    if b.is_empty() {
        r
    } else {
        b.filter_search(r)
    }
}

pub fn filter_home(s: HomeState) -> HomeState {
    let b = current();
    if b.is_empty() {
        s
    } else {
        b.filter_home(s)
    }
}

#[derive(uniffi::Object)]
pub struct Blocking {
    home: Arc<Home>,
    listener: Arc<dyn CoreListener>,
}

impl Blocking {
    fn update(&self, f: impl FnOnce(&mut BlockedContent)) {
        let Some(store) = STORE.get() else { return };
        let changed = store.update(|s| {
            let mut next = s.clone();
            f(&mut next);
            Some(next)
        });
        if changed {
            self.listener.on_home(self.home.state());
        }
    }
}

fn names(a: &[ArtistRef]) -> String {
    let s = join_names(a);
    if s.trim().is_empty() {
        "Unknown Artist".into()
    } else {
        s
    }
}

#[uniffi::export]
impl Blocking {
    pub fn state(&self) -> BlockedContent {
        (*current()).clone()
    }

    pub fn hides_track(&self, track: Track) -> bool {
        current().hides_track(&track)
    }

    pub fn hides_album(&self, album: Album) -> bool {
        current().hides_album(&album)
    }

    pub fn filter_tracks(&self, tracks: Vec<Track>) -> Vec<Track> {
        let b = current();
        tracks.into_iter().filter(|t| !b.hides_track(t)).collect()
    }

    pub fn block_track(&self, track: Track) {
        self.update(|s| {
            if !s.tracks.iter().any(|t| t.id == track.id) {
                let title = if track.title.trim().is_empty() { "Unknown Track".into() } else { track.title.clone() };
                s.tracks.push(BlockedEntry { id: track.id.clone(), title, artist: names(&track.artists), blocked_at: now_ms() });
            }
        });
    }

    pub fn unblock_track(&self, id: String) {
        self.update(|s| s.tracks.retain(|t| t.id != id));
    }

    pub fn block_album(&self, album: Album) {
        self.update(|s| {
            if !s.albums.iter().any(|a| a.id == album.id) {
                let title = if album.title.trim().is_empty() { "Unknown Album".into() } else { album.title.clone() };
                s.albums.push(BlockedEntry { id: album.id.clone(), title, artist: names(&album.artists), blocked_at: now_ms() });
            }
        });
    }

    pub fn unblock_album(&self, id: String) {
        self.update(|s| s.albums.retain(|a| a.id != id));
    }

    pub fn block_artist(&self, artist: ArtistRef) {
        self.update(|s| {
            if !artist.id.is_empty() && !s.artists.iter().any(|a| a.id == artist.id) {
                let name = if artist.name.trim().is_empty() { "Unknown Artist".into() } else { artist.name.clone() };
                s.artists.push(BlockedArtist { id: artist.id.clone(), name, blocked_at: now_ms() });
            }
        });
    }

    pub fn unblock_artist(&self, id: String) {
        self.update(|s| s.artists.retain(|a| a.id != id));
    }

    pub fn clear_all(&self) {
        self.update(|s| *s = BlockedContent::default());
    }
}

#[uniffi::export]
impl MonoCore {
    pub fn blocking(&self) -> Arc<Blocking> {
        Arc::new(Blocking { home: self.home.clone(), listener: self.listener.clone() })
    }
}

#[cfg(test)]
mod tests {
    use super::*;

    fn track(id: &str, artist: &str, album: Option<&str>) -> Track {
        Track {
            id: id.into(),
            title: "T".into(),
            artists: vec![ArtistRef { id: artist.into(), name: "A".into() }],
            album_id: album.map(Into::into),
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
    fn hides_by_track_artist_album() {
        let b = BlockedContent {
            artists: vec![BlockedArtist { id: "a1".into(), name: "A".into(), blocked_at: 1 }],
            albums: vec![BlockedEntry { id: "r1".into(), ..Default::default() }],
            tracks: vec![BlockedEntry { id: "t1".into(), ..Default::default() }],
        };
        assert!(b.hides_track(&track("t1", "x", None)));
        assert!(b.hides_track(&track("t2", "a1", None)));
        assert!(b.hides_track(&track("t3", "x", Some("r1"))));
        assert!(!b.hides_track(&track("t4", "x", Some("r2"))));
        assert!(!b.hides_track(&track("t5", "", None)));
    }

    #[test]
    fn web_format_round_trip() {
        let json = r#"{"artists":[{"id":"1","name":"N","blockedAt":5}],"tracks":[{"id":"2","title":"T","artist":"A","blockedAt":6}]}"#;
        let b: BlockedContent = serde_json::from_str(json).unwrap();
        assert_eq!(b.artists[0].blocked_at, 5);
        assert_eq!(b.tracks[0].artist, "A");
        assert!(serde_json::to_string(&b).unwrap().contains("\"blockedAt\":6"));
    }
}
