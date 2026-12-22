use crate::covers::is_image;
use crate::error::{CoreError, Result};
use crate::export::sized_cover;
use crate::listener::CoreListener;
use crate::store::{read_json, write_atomic};
use serde::{Deserialize, Serialize};
use std::collections::{BTreeMap, HashMap};
use std::path::{Path, PathBuf};
use std::sync::{Arc, Mutex};

const MAX_BYTES: usize = 4 << 20;
const URL_SIZE: i32 = 640;

#[derive(Debug, Clone, Copy, PartialEq, Eq, uniffi::Enum)]
pub enum CoverKind {
    Album,
    Track,
}

#[derive(Debug, Clone, Default, PartialEq, uniffi::Record)]
pub struct CustomCoversState {
    pub tracks: HashMap<String, String>,
    pub albums: HashMap<String, String>,
    pub urls: HashMap<String, String>,
}

#[derive(Debug, Clone, Default, PartialEq, Serialize, Deserialize)]
struct Entry {
    file: String,
    #[serde(default, skip_serializing_if = "Option::is_none")]
    url: Option<String>,
}

#[derive(Debug, Clone, Default, Serialize, Deserialize)]
struct Index {
    #[serde(default)]
    tracks: BTreeMap<String, Entry>,
    #[serde(default)]
    albums: BTreeMap<String, Entry>,
}

impl Index {
    fn of(&mut self, kind: CoverKind) -> &mut BTreeMap<String, Entry> {
        match kind {
            CoverKind::Album => &mut self.albums,
            CoverKind::Track => &mut self.tracks,
        }
    }
}

#[uniffi::export]
pub fn cover_key(url: String) -> String {
    sized_cover(&url, URL_SIZE)
}

#[derive(uniffi::Object)]
pub struct CustomCovers {
    dir: PathBuf,
    index: Mutex<Index>,
    listener: Arc<dyn CoreListener>,
}

impl CustomCovers {
    pub(crate) fn new(data_dir: &Path, listener: Arc<dyn CoreListener>) -> Self {
        let dir = data_dir.join("custom_covers");
        let mut index: Index = read_json(&dir.join("index.json"));
        let present = |e: &mut Entry| dir.join(&e.file).is_file();
        index.tracks.retain(|_, e| present(e));
        index.albums.retain(|_, e| present(e));
        CustomCovers { dir, index: Mutex::new(index), listener }
    }

    fn snapshot(&self, index: &Index) -> CustomCoversState {
        let path = |e: &Entry| self.dir.join(&e.file).to_string_lossy().into_owned();
        let map = |m: &BTreeMap<String, Entry>| m.iter().map(|(k, e)| (k.clone(), path(e))).collect();
        CustomCoversState {
            tracks: map(&index.tracks),
            albums: map(&index.albums),
            urls: index.albums.values().filter_map(|e| Some((e.url.clone()?, path(e)))).collect(),
        }
    }

    fn save(&self, index: &Index) {
        if let Ok(s) = serde_json::to_string(index) {
            write_atomic(&self.dir.join("index.json"), &s);
        }
    }

    pub(crate) fn clear(&self) {
        let state = {
            let mut index = self.index.lock().unwrap();
            let old = std::mem::take(&mut *index);
            self.save(&index);
            for e in old.tracks.values().chain(old.albums.values()) {
                let _ = std::fs::remove_file(self.dir.join(&e.file));
            }
            self.snapshot(&index)
        };
        self.listener.on_custom_covers(state);
    }
}

#[uniffi::export]
impl CustomCovers {
    pub fn state(&self) -> CustomCoversState {
        self.snapshot(&self.index.lock().unwrap())
    }

    pub fn set(&self, kind: CoverKind, id: String, original: Option<String>, image: Vec<u8>) -> Result<()> {
        if id.is_empty() || image.len() > MAX_BYTES || !is_image(&image) {
            return Err(CoreError::Internal("unusable image".into()));
        }
        let state = {
            let mut index = self.index.lock().unwrap();
            let _ = std::fs::create_dir_all(&self.dir);
            let file = format!("{}.img", uuid::Uuid::new_v4());
            let path = self.dir.join(&file);
            std::fs::write(&path, &image).map_err(|e| {
                let _ = std::fs::remove_file(&path);
                CoreError::Internal(e.to_string())
            })?;
            let url = original.filter(|u| u.starts_with("http")).map(cover_key);
            let old = index.of(kind).insert(id, Entry { file, url });
            self.save(&index);
            if let Some(e) = old {
                let _ = std::fs::remove_file(self.dir.join(e.file));
            }
            self.snapshot(&index)
        };
        self.listener.on_custom_covers(state);
        Ok(())
    }

    pub fn reset(&self, kind: CoverKind, id: String) -> bool {
        let state = {
            let mut index = self.index.lock().unwrap();
            let Some(old) = index.of(kind).remove(&id) else { return false };
            self.save(&index);
            let _ = std::fs::remove_file(self.dir.join(old.file));
            self.snapshot(&index)
        };
        self.listener.on_custom_covers(state);
        true
    }
}

#[cfg(test)]
mod tests {
    use super::*;
    use crate::listener::TestListener;

    const JPEG: &[u8] = &[0xff, 0xd8, 0xff, 0xe0, 1, 2, 3];
    const PNG: &[u8] = b"\x89PNG\r\n\x1a\n";

    fn files(c: &CustomCovers) -> usize {
        std::fs::read_dir(&c.dir).map(|d| d.flatten().filter(|e| e.file_name() != "index.json").count()).unwrap_or(0)
    }

    #[test]
    fn stores_replaces_and_resets() {
        let dir = std::env::temp_dir().join(format!("mono-cc-{}", uuid::Uuid::new_v4()));
        let l = Arc::new(TestListener::default());
        let c = CustomCovers::new(&dir, l.clone());
        assert!(c.set(CoverKind::Album, "9".into(), None, b"<html>".to_vec()).is_err());
        assert!(c.set(CoverKind::Album, "9".into(), None, [JPEG, &vec![0; MAX_BYTES]].concat()).is_err());
        assert!(c.set(CoverKind::Album, String::new(), None, JPEG.to_vec()).is_err());
        assert_eq!((files(&c), l.covers.lock().unwrap().len()), (0, 0));
        c.set(CoverKind::Album, "9".into(), Some("https://resources.tidal.com/images/a/b/320x320.jpg".into()), JPEG.to_vec()).unwrap();
        c.set(CoverKind::Track, "1".into(), Some("https://resources.tidal.com/images/a/b/640x640.jpg".into()), PNG.to_vec()).unwrap();
        let first = c.state();
        assert_eq!(std::fs::read(&first.tracks["1"]).unwrap(), PNG);
        assert_eq!(first.urls.len(), 1);
        assert_eq!(first.urls["https://resources.tidal.com/images/a/b/640x640.jpg"], first.albums["9"]);
        c.set(CoverKind::Album, "9".into(), None, PNG.to_vec()).unwrap();
        let second = c.state();
        assert_ne!(first.albums["9"], second.albums["9"]);
        assert!(!Path::new(&first.albums["9"]).exists());
        assert_eq!(files(&c), 2);

        let index = crate::downloads::DownloadIndex::new(&dir);
        crate::covers::Covers::new(&dir.join("downloads")).prune(&index);
        let again = CustomCovers::new(&dir, l.clone());
        assert_eq!(again.state(), second);
        assert!(again.reset(CoverKind::Album, "9".into()));
        assert!(!again.reset(CoverKind::Album, "9".into()));
        assert!(again.state().albums.is_empty() && again.state().tracks.contains_key("1"));
        assert_eq!(l.covers.lock().unwrap().last(), Some(&again.state()));
        std::fs::remove_file(&again.state().tracks["1"]).unwrap();
        assert_eq!(CustomCovers::new(&dir, l.clone()).state(), CustomCoversState::default());
        again.set(CoverKind::Track, "1".into(), None, JPEG.to_vec()).unwrap();
        again.clear();
        assert_eq!((files(&again), again.state()), (0, CustomCoversState::default()));
        let _ = std::fs::remove_dir_all(&dir);
    }
}
