use crate::catalog::{parse_album, parse_artist, parse_track};
use crate::http::{enc, enc_component, Ctx};
use crate::json::{arr_of, bool_opt, content_of, long_of, objects, Obj};
use crate::models::*;
use crate::unreleased::off_catalog;
use crate::rt::{now_ms, run_ok};
use indexmap::IndexMap;
use rand::seq::SliceRandom;
use serde_json::Value;
use std::collections::HashSet;
use std::hash::Hash;
use std::sync::{Arc, Mutex};

const TTL: i64 = 30 * 60_000;

#[derive(Debug, Clone, PartialEq, uniffi::Record)]
pub struct Genre {
    pub id: i32,
    pub name: String,
}

#[derive(Debug, Clone, PartialEq)]
pub struct Explore {
    pub complete: bool,
    pub new_albums: Vec<Album>,
    pub albums: Vec<Album>,
    pub tracks: Vec<Track>,
}

#[uniffi::export(with_foreign)]
pub trait TrackBatchListener: Send + Sync {
    fn on_batch(&self, tracks: Vec<Track>);
}

#[derive(uniffi::Object)]
pub struct Recommendations {
    ctx: Arc<Ctx>,
    memo: Mutex<IndexMap<String, (i64, Arc<Obj>)>>,
}

pub(crate) fn shuffled<T>(mut v: Vec<T>) -> Vec<T> {
    v.shuffle(&mut rand::rng());
    v
}

pub(crate) fn distinct_by<T, K: Hash + Eq>(v: impl IntoIterator<Item = T>, key: impl Fn(&T) -> K) -> Vec<T> {
    let mut seen = HashSet::new();
    v.into_iter().filter(|x| seen.insert(key(x))).collect()
}

pub(crate) fn seed_ids(seeds: &[Track], max: usize) -> String {
    let usable = seeds.iter().filter(|t| !t.id.is_empty() && !off_catalog(&t.id));
    let picked: Vec<&Track> = distinct_by(usable, |t| t.artists.first().map(|a| a.name.trim().to_lowercase()).unwrap_or_else(|| t.id.clone()));
    picked.into_iter().take(max).map(|t| t.id.as_str()).collect::<Vec<_>>().join(",")
}

fn list<T>(o: &Obj, key: &str, parse: fn(&Obj) -> Option<T>) -> Vec<T> {
    objects(arr_of(o, key)).filter_map(parse).collect()
}

pub(crate) fn parse_explore(o: &Obj) -> Explore {
    Explore {
        complete: bool_opt(o, "complete").unwrap_or(true),
        new_albums: list(o, "newAlbums", parse_album),
        albums: list(o, "albums", parse_album),
        tracks: list(o, "tracks", parse_track).into_iter().filter(|t| t.playable).collect(),
    }
}

fn take<T: Clone>(items: Vec<T>, keep: impl Fn(&T) -> bool, id: impl Fn(&T) -> String, limit: usize, on_found: &(dyn Fn(T) + Send + Sync)) -> Vec<T> {
    let out: Vec<T> = distinct_by(items.into_iter().filter(|x| keep(x)), |x| id(x)).into_iter().take(limit).collect();
    out.iter().cloned().for_each(on_found);
    out
}

impl Recommendations {
    pub fn new(ctx: Arc<Ctx>) -> Self {
        Recommendations { ctx, memo: Mutex::default() }
    }

    fn url(&self, path: &str) -> String {
        format!("{}/v2/discover{path}", self.ctx.root())
    }

    async fn get(&self, url: &str) -> Option<Obj> {
        let res = self.ctx.http.get(url).send().await.ok()?;
        if !res.status().is_success() {
            return None;
        }
        match serde_json::from_str::<Value>(&res.text().await.ok()?).ok()? {
            Value::Object(o) if !o.contains_key("error") => Some(o),
            _ => None,
        }
    }

    async fn cached(&self, url: &str) -> Arc<Obj> {
        let now = now_ms();
        if let Some((t, v)) = self.memo.lock().unwrap().get(url) {
            if now - t < TTL {
                return v.clone();
            }
        }
        let Some(v) = self.get(url).await else { return Arc::new(Obj::new()) };
        let v = Arc::new(v);
        let mut m = self.memo.lock().unwrap();
        m.shift_remove(url);
        m.insert(url.to_string(), (now, v.clone()));
        if m.len() > 200 {
            m.drain(..50);
        }
        v
    }

    pub async fn similar_to_inner(&self, seeds: &[Track], exclude: &HashSet<String>, limit: usize, on_batch: &(dyn Fn(Vec<Track>) + Send + Sync)) -> Vec<Track> {
        let ids = seed_ids(seeds, 6);
        if ids.is_empty() || limit == 0 {
            return vec![];
        }
        let ask = (limit * 2).clamp(20, 50);
        let Some(o) = self.get(&self.url(&format!("/radio?ids={}&limit={ask}", enc(&ids)))).await else { return vec![] };
        let seen: HashSet<&str> = seeds.iter().map(|t| t.id.as_str()).collect();
        let keep = |t: &Track| t.playable && !exclude.contains(&t.id) && !seen.contains(t.id.as_str()) && !crate::blocking::hides_track(t);
        let out = take(list(&o, "tracks", parse_track), keep, |t| t.id.clone(), limit, &|_| {});
        if !out.is_empty() {
            on_batch(out.clone());
        }
        out
    }

    pub async fn albums_for(&self, seeds: &[Track], exclude: &HashSet<String>, limit: usize, on_found: &(dyn Fn(Album) + Send + Sync)) -> Vec<Album> {
        let ids = seed_ids(seeds, 5);
        if ids.is_empty() || limit == 0 {
            return vec![];
        }
        let ask = (limit + exclude.len().min(8)).min(30);
        let Some(o) = self.get(&self.url(&format!("/albums?ids={}&limit={ask}", enc(&ids)))).await else { return vec![] };
        take(list(&o, "albums", parse_album), |a| !exclude.contains(&a.id), |a| a.id.clone(), limit, on_found)
    }

    fn artist_url(&self, artist: &ArtistRef, kind: &str, limit: usize) -> Option<String> {
        if artist.id.is_empty() && artist.name.trim().is_empty() {
            return None;
        }
        let id = if artist.id.is_empty() { "_".to_string() } else { enc_component(&artist.id) };
        Some(self.url(&format!("/artist/{id}/{kind}?name={}&limit={limit}", enc_component(&artist.name))))
    }

    pub async fn similar_artists(&self, artist: &ArtistRef, exclude: &HashSet<String>, limit: usize, on_found: &(dyn Fn(Artist) + Send + Sync)) -> Vec<Artist> {
        let Some(url) = self.artist_url(artist, "similar", (limit + 4).min(30)) else { return vec![] };
        let o = self.cached(&url).await;
        take(list(&o, "artists", parse_artist), |a| a.id != artist.id && !exclude.contains(&a.id), |a| a.id.clone(), limit, on_found)
    }

    pub async fn similar_albums(&self, artist: &ArtistRef, exclude: &HashSet<String>, limit: usize, on_found: &(dyn Fn(Album) + Send + Sync)) -> Vec<Album> {
        let Some(url) = self.artist_url(artist, "similar-albums", (limit + 2).min(30)) else { return vec![] };
        let o = self.cached(&url).await;
        take(list(&o, "albums", parse_album), |a| !exclude.contains(&a.id), |a| a.id.clone(), limit, on_found)
    }

    pub async fn genres_inner(&self) -> Vec<Genre> {
        let o = self.cached(&self.url("/genres")).await;
        objects(arr_of(&o, "genres"))
            .filter_map(|g| {
                let id = long_of(g, "id").filter(|i| *i != 0)? as i32;
                content_of(g, "name").filter(|n| !n.trim().is_empty()).map(|name| Genre { id, name })
            })
            .collect()
    }

    pub async fn explore(&self, genre: i32) -> Option<Explore> {
        self.get(&self.url(&format!("/explore?genre={genre}"))).await.map(|o| parse_explore(&o))
    }
}

#[uniffi::export]
impl Recommendations {
    pub async fn similar_to(self: Arc<Self>, seeds: Vec<Track>, exclude: Vec<String>, limit: u32, listener: Option<Arc<dyn TrackBatchListener>>) -> Vec<Track> {
        run_ok(async move {
            if seeds.first().is_some_and(|t| off_catalog(&t.id)) {
                return vec![];
            }
            let exclude: HashSet<String> = exclude.into_iter().collect();
            let cb = move |b: Vec<Track>| {
                if let Some(l) = &listener {
                    l.on_batch(b)
                }
            };
            self.similar_to_inner(&seeds, &exclude, limit as usize, &cb).await
        })
        .await
    }

    pub async fn genres(self: Arc<Self>) -> Vec<Genre> {
        run_ok(async move { self.genres_inner().await }).await
    }
}

#[cfg(test)]
mod tests {
    use super::*;
    use serde_json::json;

    fn track(id: &str, artist: &str) -> Track {
        Track {
            id: id.into(),
            title: "t".into(),
            artists: vec![ArtistRef { id: "a".into(), name: artist.into() }],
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
    fn picks_one_seed_per_artist() {
        let seeds = [track("1", "A"), track("2", "a "), track("ep:3", "B"), track("4", "C"), track("5", "D")];
        assert_eq!(seed_ids(&seeds, 6), "1,4,5");
        assert_eq!(seed_ids(&seeds, 2), "1,4");
        assert_eq!(distinct_by(vec![(1, 'a'), (2, 'a'), (3, 'b')], |x| x.1), vec![(1, 'a'), (3, 'b')]);
    }

    #[test]
    fn parses_explore() {
        let o = json!({
            "updated": 1, "complete": false,
            "newAlbums": [{"releaseId": "r1", "title": "N"}],
            "albums": [{"id": "r2", "title": "A"}, {"title": "no id"}],
            "tracks": [{"trackId": "t1", "title": "T"}, {"trackId": "t2", "title": "U", "playable": false}]
        });
        let e = parse_explore(o.as_object().unwrap());
        assert!(!e.complete);
        assert_eq!((e.new_albums.len(), e.albums.len(), e.tracks.len()), (1, 1, 1));
        assert_eq!(e.tracks[0].id, "t1");
    }
}
