use crate::library::{remove_first, SavedTrack};
use crate::listener::CoreListener;
use crate::models::*;
use crate::playlist_io::ImportedPlaylist;
use crate::rt::now_ms;
use crate::smart::SmartRules;
use crate::store::Store;
use serde::{Deserialize, Serialize};
use std::collections::{HashMap, HashSet};
use std::sync::Arc;
use std::time::Duration;

#[derive(Debug, Clone, PartialEq, Serialize, Deserialize, uniffi::Record)]
#[serde(rename_all = "camelCase")]
pub struct UserPlaylist {
    pub id: String,
    pub name: String,
    #[serde(default, skip_serializing_if = "Vec::is_empty")]
    #[uniffi(default)]
    pub tracks: Vec<SavedTrack>,
    #[serde(default, skip_serializing_if = "Option::is_none")]
    #[uniffi(default = None)]
    pub cover: Option<String>,
    #[serde(default, skip_serializing_if = "String::is_empty")]
    #[uniffi(default = "")]
    pub description: String,
    #[serde(default, skip_serializing_if = "is_zero")]
    #[uniffi(default = 0)]
    pub created_at: i64,
    #[serde(default, skip_serializing_if = "is_zero")]
    #[uniffi(default = 0)]
    pub updated_at: i64,
    #[serde(default, skip_serializing_if = "is_false")]
    #[uniffi(default = false)]
    pub is_public: bool,
    #[serde(default, skip_serializing_if = "Option::is_none")]
    #[uniffi(default = None)]
    pub smart: Option<SmartRules>,
}

impl UserPlaylist {
    pub fn images(&self) -> Vec<String> {
        if self.cover.as_deref().is_some_and(|c| !c.trim().is_empty()) {
            return vec![];
        }
        let mut out: Vec<String> = Vec::new();
        for a in self.tracks.iter().filter_map(|t| t.track.artwork.as_ref()) {
            if !out.contains(a) {
                out.push(a.clone());
                if out.len() == 4 {
                    break;
                }
            }
        }
        out
    }
}

#[derive(Debug, Clone, PartialEq, Serialize, Deserialize, uniffi::Record)]
#[serde(rename_all = "camelCase")]
pub struct UserFolder {
    pub id: String,
    pub name: String,
    #[serde(default, skip_serializing_if = "Vec::is_empty")]
    #[uniffi(default)]
    pub playlists: Vec<String>,
    #[serde(default, skip_serializing_if = "Option::is_none")]
    #[uniffi(default = None)]
    pub cover: Option<String>,
    #[serde(default, skip_serializing_if = "is_zero")]
    #[uniffi(default = 0)]
    pub created_at: i64,
    #[serde(default, skip_serializing_if = "is_zero")]
    #[uniffi(default = 0)]
    pub updated_at: i64,
    #[serde(default, skip_serializing_if = "Option::is_none")]
    #[uniffi(default = None)]
    pub kind: Option<String>,
    #[serde(default, skip_serializing_if = "Vec::is_empty")]
    #[uniffi(default)]
    pub albums: Vec<String>,
}

#[derive(Debug, Clone, Default, PartialEq, Serialize, Deserialize, uniffi::Record)]
pub struct PlaylistsState {
    #[serde(default, skip_serializing_if = "Vec::is_empty")]
    pub playlists: Vec<UserPlaylist>,
    #[serde(default, skip_serializing_if = "Vec::is_empty")]
    pub pinned: Vec<String>,
    #[serde(default, skip_serializing_if = "Vec::is_empty")]
    pub folders: Vec<UserFolder>,
}

impl PlaylistsState {
    pub fn by_id(&self, id: &str) -> Option<&UserPlaylist> {
        self.playlists.iter().find(|p| p.id == id)
    }
}

fn bump(prev: i64) -> i64 {
    now_ms().max(prev + 1)
}

fn clean_cover(c: Option<String>) -> Option<String> {
    c.map(|c| c.trim().to_string()).filter(|c| !c.is_empty())
}

fn new_playlist(name: String, tracks: Vec<Track>, description: String, cover: Option<String>, is_public: bool) -> UserPlaylist {
    let t = now_ms();
    UserPlaylist {
        id: uuid::Uuid::new_v4().to_string(),
        name: name.trim().to_string(),
        tracks: distinct_tracks(tracks).into_iter().map(|track| SavedTrack { track, at: t }).collect(),
        cover: clean_cover(cover),
        description: description.trim().to_string(),
        created_at: t,
        updated_at: t,
        is_public,
        smart: None,
    }
}

fn refill(p: &UserPlaylist, tracks: Vec<Track>) -> Vec<SavedTrack> {
    let t = now_ms();
    let known: HashMap<&str, i64> = p.tracks.iter().map(|s| (s.track.id.as_str(), s.at)).collect();
    tracks.into_iter().map(|track| SavedTrack { at: known.get(track.id.as_str()).copied().unwrap_or(t), track }).collect()
}

fn distinct_tracks(tracks: Vec<Track>) -> Vec<Track> {
    let mut seen = HashSet::new();
    tracks.into_iter().filter(|t| seen.insert(t.id.clone())).collect()
}

#[derive(uniffi::Object)]
pub struct Playlists {
    pub(crate) store: Store<PlaylistsState>,
    listener: Arc<dyn CoreListener>,
}

impl Playlists {
    pub fn new(path: std::path::PathBuf, listener: Arc<dyn CoreListener>) -> Self {
        Playlists { store: Store::load(path, Duration::from_millis(400)), listener }
    }

    pub(crate) fn update(&self, f: impl FnOnce(&PlaylistsState) -> Option<PlaylistsState>) {
        if self.store.update(f) {
            let (s, rev) = self.store.snapshot();
            self.listener.on_playlists((*s).clone(), rev);
        }
    }

    fn edit(&self, id: &str, f: impl FnOnce(&UserPlaylist) -> Option<UserPlaylist>) {
        let mut f = Some(f);
        self.update(|s| {
            let mut n = s.clone();
            for p in n.playlists.iter_mut() {
                if p.id == id {
                    if let Some(next) = f.take().and_then(|f| f(p)) {
                        let updated_at = bump(p.updated_at);
                        *p = UserPlaylist { updated_at, ..next };
                    }
                }
            }
            Some(n)
        })
    }

    fn new_folder(&self, name: String, cover: Option<String>, kind: Option<String>) -> UserFolder {
        let t = now_ms();
        let f = UserFolder {
            id: uuid::Uuid::new_v4().to_string(),
            name: name.trim().to_string(),
            playlists: vec![],
            cover: clean_cover(cover),
            created_at: t,
            updated_at: t,
            kind,
            albums: vec![],
        };
        let created = f.clone();
        self.edit_folders(move |list| std::iter::once(f).chain(list.iter().cloned()).collect());
        created
    }

    fn edit_folders(&self, f: impl FnOnce(&[UserFolder]) -> Vec<UserFolder>) {
        self.update(|s| Some(PlaylistsState { folders: f(&s.folders), ..s.clone() }))
    }

    pub(crate) fn add_smart(&self, name: String, smart: SmartRules, tracks: Vec<Track>) -> UserPlaylist {
        let p = UserPlaylist { smart: Some(smart), ..new_playlist(name, tracks, String::new(), None, false) };
        let created = p.clone();
        self.update(move |s| {
            let mut n = s.clone();
            n.playlists.insert(0, p);
            Some(n)
        });
        created
    }

    pub(crate) fn edit_smart(&self, id: &str, name: String, smart: SmartRules, tracks: Vec<Track>) {
        self.edit(id, |p| {
            p.smart.as_ref()?;
            Some(UserPlaylist { name: name.trim().to_string(), smart: Some(smart), tracks: refill(p, tracks), ..p.clone() })
        })
    }

    pub(crate) fn fill_smart(&self, id: &str, smart: &SmartRules, tracks: Vec<Track>) {
        self.update(|s| {
            let mut n = s.clone();
            let p = n.playlists.iter_mut().find(|p| p.id == id && p.smart.as_ref() == Some(smart))?;
            if p.tracks.iter().map(|t| &t.track.id).eq(tracks.iter().map(|t| &t.id)) {
                return None;
            }
            p.tracks = refill(p, tracks);
            if p.is_public {
                p.updated_at = bump(p.updated_at);
            }
            Some(n)
        })
    }

    pub(crate) fn sync_update(&self, f: impl FnOnce(&[UserPlaylist]) -> Vec<UserPlaylist>) {
        self.update(|s| {
            let next = f(&s.playlists);
            let ids: HashSet<&str> = next.iter().map(|p| p.id.as_str()).collect();
            let pinned = s.pinned.iter().filter(|p| ids.contains(p.as_str())).cloned().collect();
            Some(PlaylistsState { playlists: next, pinned, folders: s.folders.clone() })
        })
    }

    pub(crate) fn sync_folders(&self, f: impl FnOnce(&[UserFolder]) -> Vec<UserFolder>) {
        self.edit_folders(f)
    }

    pub(crate) fn get(&self) -> Arc<PlaylistsState> {
        self.store.get()
    }
}

#[uniffi::export]
impl Playlists {
    pub fn state(&self) -> PlaylistsState {
        (*self.store.get()).clone()
    }

    pub fn revision(&self) -> u64 {
        self.store.snapshot().1
    }

    pub fn create(&self, name: String, tracks: Vec<Track>, description: String, cover: Option<String>, is_public: bool) -> UserPlaylist {
        let p = new_playlist(name, tracks, description, cover, is_public);
        let created = p.clone();
        self.update(move |s| {
            let mut n = s.clone();
            n.playlists.insert(0, p);
            Some(n)
        });
        created
    }

    pub fn create_many(&self, playlists: Vec<ImportedPlaylist>, description: String, is_public: bool) -> Vec<UserPlaylist> {
        let made: Vec<UserPlaylist> = playlists.into_iter().map(|p| new_playlist(p.name, p.tracks, description.clone(), None, is_public)).collect();
        if made.is_empty() {
            return made;
        }
        let added = made.clone();
        self.update(move |s| {
            let mut n = s.clone();
            n.playlists.splice(0..0, added);
            Some(n)
        });
        made
    }

    pub fn update_playlist(&self, id: String, name: String, description: String, cover: Option<String>, is_public: bool) {
        self.edit(&id, |p| {
            Some(UserPlaylist {
                name: name.trim().to_string(),
                description: description.trim().to_string(),
                cover: clean_cover(cover),
                is_public,
                ..p.clone()
            })
        })
    }

    pub fn set_public(&self, id: String, is_public: bool) {
        self.edit(&id, |p| Some(UserPlaylist { is_public, ..p.clone() }))
    }

    pub fn delete(&self, id: String) {
        self.update(|s| {
            Some(PlaylistsState {
                playlists: s.playlists.iter().filter(|p| p.id != id).cloned().collect(),
                pinned: remove_first(&s.pinned, &id),
                folders: s
                    .folders
                    .iter()
                    .map(|f| {
                        if f.playlists.contains(&id) {
                            UserFolder { playlists: remove_first(&f.playlists, &id), updated_at: bump(f.updated_at), ..f.clone() }
                        } else {
                            f.clone()
                        }
                    })
                    .collect(),
            })
        })
    }

    pub fn create_folder(&self, name: String, cover: Option<String>) -> UserFolder {
        self.new_folder(name, cover, None)
    }

    pub fn create_album_folder(&self, name: String, cover: Option<String>) -> UserFolder {
        self.new_folder(name, cover, Some("album".into()))
    }

    pub fn set_folder_albums(&self, folder_id: String, album_ids: Vec<String>) {
        self.edit_folders(|list| {
            list.iter()
                .map(|f| {
                    if f.id == folder_id && f.albums != album_ids {
                        UserFolder { albums: album_ids.clone(), updated_at: bump(f.updated_at), ..f.clone() }
                    } else {
                        f.clone()
                    }
                })
                .collect()
        })
    }

    pub fn update_folder(&self, id: String, name: String, cover: Option<String>) {
        self.edit_folders(|list| {
            list.iter()
                .map(|f| {
                    if f.id == id {
                        UserFolder {
                            name: name.trim().to_string(),
                            cover: clean_cover(cover.clone()),
                            updated_at: bump(f.updated_at),
                            ..f.clone()
                        }
                    } else {
                        f.clone()
                    }
                })
                .collect()
        })
    }

    pub fn delete_folder(&self, id: String) {
        self.edit_folders(|list| list.iter().filter(|f| f.id != id).cloned().collect())
    }

    pub fn move_to_folder(&self, playlist_id: String, folder_id: Option<String>) {
        self.edit_folders(|list| {
            list.iter()
                .map(|f| {
                    let target = Some(&f.id) == folder_id.as_ref();
                    let has = f.playlists.contains(&playlist_id);
                    if target && !has {
                        let mut pl = f.playlists.clone();
                        pl.push(playlist_id.clone());
                        UserFolder { playlists: pl, updated_at: bump(f.updated_at), ..f.clone() }
                    } else if !target && has {
                        UserFolder { playlists: remove_first(&f.playlists, &playlist_id), updated_at: bump(f.updated_at), ..f.clone() }
                    } else {
                        f.clone()
                    }
                })
                .collect()
        })
    }

    pub fn add_to_folder(&self, folder_id: String, playlist_ids: Vec<String>) {
        let ids: HashSet<&String> = playlist_ids.iter().collect();
        self.edit_folders(|list| {
            list.iter()
                .map(|f| {
                    if f.id == folder_id {
                        let fresh: Vec<String> = playlist_ids.iter().filter(|p| !f.playlists.contains(p)).cloned().collect();
                        if fresh.is_empty() {
                            f.clone()
                        } else {
                            let mut pl = f.playlists.clone();
                            pl.extend(fresh);
                            UserFolder { playlists: pl, updated_at: bump(f.updated_at), ..f.clone() }
                        }
                    } else if f.playlists.iter().any(|p| ids.contains(p)) {
                        UserFolder {
                            playlists: f.playlists.iter().filter(|p| !ids.contains(p)).cloned().collect(),
                            updated_at: bump(f.updated_at),
                            ..f.clone()
                        }
                    } else {
                        f.clone()
                    }
                })
                .collect()
        })
    }

    pub fn add_tracks(&self, id: String, tracks: Vec<Track>) -> i32 {
        let Some(p) = self.store.get().by_id(&id).filter(|p| p.smart.is_none()).cloned() else { return 0 };
        let existing: HashSet<&String> = p.tracks.iter().map(|t| &t.track.id).collect();
        let fresh: Vec<Track> = distinct_tracks(tracks).into_iter().filter(|t| !existing.contains(&t.id)).collect();
        if fresh.is_empty() {
            return 0;
        }
        let n = fresh.len() as i32;
        let t = now_ms();
        self.edit(&id, |p| {
            let mut tracks = p.tracks.clone();
            tracks.extend(fresh.into_iter().map(|track| SavedTrack { track, at: t }));
            Some(UserPlaylist { tracks, ..p.clone() })
        });
        n
    }

    pub fn remove_at(&self, id: String, index: i32) {
        self.edit(&id, |p| {
            if p.smart.is_some() || index < 0 || index as usize >= p.tracks.len() {
                return None;
            }
            let mut tracks = p.tracks.clone();
            tracks.remove(index as usize);
            Some(UserPlaylist { tracks, ..p.clone() })
        })
    }

    pub fn set_order(&self, id: String, tracks: Vec<SavedTrack>) {
        self.edit(&id, |p| if p.smart.is_some() || p.tracks == tracks { None } else { Some(UserPlaylist { tracks, ..p.clone() }) })
    }

    pub fn toggle_pin(&self, id: String) {
        self.update(|s| {
            let pinned = if s.pinned.contains(&id) {
                remove_first(&s.pinned, &id)
            } else {
                std::iter::once(id.clone()).chain(s.pinned.iter().cloned()).collect()
            };
            Some(PlaylistsState { pinned, ..s.clone() })
        })
    }

    pub fn clear(&self) {
        self.update(|_| Some(PlaylistsState::default()))
    }
}

#[uniffi::export]
pub fn playlist_images(playlist: UserPlaylist) -> Vec<String> {
    playlist.images()
}

#[uniffi::export]
pub fn playlist_share_url(id: String) -> String {
    format!("https://monochrome.st/userplaylist/{id}")
}

#[cfg(test)]
mod tests {
    use super::*;

    fn track(id: &str, art: Option<&str>) -> SavedTrack {
        SavedTrack {
            track: Track {
                id: id.into(),
                title: id.into(),
                artists: vec![],
                album_id: None,
                album_title: None,
                artwork: art.map(Into::into),
                duration_ms: 0,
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

    #[test]
    fn images_are_distinct_and_capped() {
        let mut p = UserPlaylist {
            id: "p".into(),
            name: "P".into(),
            tracks: ["a", "b", "a", "c", "d", "e"].iter().enumerate().map(|(i, a)| track(&i.to_string(), Some(a))).collect(),
            cover: None,
            description: "".into(),
            created_at: 0,
            updated_at: 0,
            is_public: false,
            smart: None,
        };
        assert_eq!(p.images(), vec!["a", "b", "c", "d"]);
        p.cover = Some(" x ".into());
        assert!(p.images().is_empty());
        p.cover = Some("  ".into());
        assert_eq!(p.images().len(), 4);
    }

    #[test]
    fn playlist_json_shape() {
        let raw = r#"{"playlists":[{"id":"1","name":"N","isPublic":true,"createdAt":3}],"pinned":["1"]}"#;
        let s: PlaylistsState = serde_json::from_str(raw).unwrap();
        assert!(s.playlists[0].is_public);
        assert_eq!(serde_json::to_string(&s).unwrap(), r#"{"playlists":[{"id":"1","name":"N","createdAt":3,"isPublic":true}],"pinned":["1"]}"#);
    }
}
