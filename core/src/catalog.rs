use crate::error::{CoreError, Result};
use crate::messages::CoreMessage;
use crate::http::{enc, Ctx};
use crate::json::*;
use crate::models::*;
use crate::rt::run;
use serde_json::Value;
use std::collections::HashMap;
use std::sync::{Arc, Mutex};
use std::time::Duration;

#[derive(uniffi::Object)]
pub struct Catalog {
    ctx: Arc<Ctx>,
    albums: Mutex<HashMap<String, AlbumPage>>,
    artists: Mutex<HashMap<String, ArtistPage>>,
    searches: Mutex<Vec<(String, SearchResults)>>,
}

impl Catalog {
    pub fn new(ctx: Arc<Ctx>) -> Self {
        Catalog { ctx, albums: Mutex::default(), artists: Mutex::default(), searches: Mutex::default() }
    }

    pub async fn search_inner(&self, query: &str) -> Result<SearchResults> {
        let q = query.trim();
        if q.is_empty() {
            return Ok(SearchResults { top: None, tracks: vec![], albums: vec![], artists: vec![] });
        }
        let key = q.to_lowercase();
        {
            let mut c = self.searches.lock().unwrap();
            if let Some(i) = c.iter().position(|(k, _)| *k == key) {
                let e = c.remove(i);
                let r = e.1.clone();
                c.push(e);
                return Ok(r);
            }
        }
        let root = self.get(&format!("/search?q={}", enc(q))).await?;
        let root = root.as_object().ok_or_else(malformed)?;
        let tracks = objects(arr_of(root, "tracks")).filter_map(parse_track).collect();
        let albums = objects(arr_of(root, "releases")).filter_map(parse_album).collect();
        let artists = objects(arr_of(root, "artists")).filter_map(parse_artist).collect();
        let top = arr_of(root, "topResults").first().and_then(Value::as_object).and_then(|t| {
            match str_of(t, "entityType").as_deref() {
                Some("artist") => parse_artist(t).map(|artist| TopResult::OfArtist { artist }),
                Some("release") | Some("album") => parse_album(t).map(|album| TopResult::OfAlbum { album }),
                Some("track") => parse_track(t).map(|track| TopResult::OfTrack { track }),
                _ => None,
            }
        });
        let result = SearchResults { top, tracks, albums, artists };
        let mut c = self.searches.lock().unwrap();
        c.retain(|(k, _)| *k != key);
        c.push((key, result.clone()));
        if c.len() > 40 {
            c.remove(0);
        }
        Ok(result)
    }

    pub async fn album_inner(&self, id: &str) -> Result<AlbumPage> {
        if let Some(p) = self.albums.lock().unwrap().get(id) {
            return Ok(p.clone());
        }
        if let Some(r) = crate::unreleased::unreleased_ref(id.to_string()) {
            return crate::unreleased::album_page(&self.ctx, &r).await;
        }
        if let Some(real) = self.legacy_album(id).await {
            let page = Box::pin(self.album_inner(&real)).await?;
            self.albums.lock().unwrap().insert(id.to_string(), page.clone());
            return Ok(page);
        }
        let root = self.get(&format!("/releases/{}", enc(id))).await?;
        let root = root.as_object().ok_or_else(malformed)?;
        let album = parse_album(root).ok_or_else(|| CoreError::Malformed(CoreMessage::MalformedAlbum.into()))?;
        let copyright = arr_of(root, "copyrights").first().and_then(Value::as_object).and_then(|o| str_of(o, "text"));
        let tracks = objects(arr_of(root, "tracks"))
            .filter_map(parse_track)
            .map(|mut t| {
                t.album_id = t.album_id.or_else(|| Some(album.id.clone()));
                t.album_title = Some(album.title.clone());
                t.artwork = t.artwork.or_else(|| album.artwork.clone());
                t
            })
            .collect();
        let page = AlbumPage { album, tracks, copyright };
        self.albums.lock().unwrap().insert(id.to_string(), page.clone());
        Ok(page)
    }

    async fn legacy_album(&self, id: &str) -> Option<String> {
        use crate::legacy::{album_hint, is_legacy_id, loose, norm};
        if !is_legacy_id(id) {
            return None;
        }
        let (title, artist) = album_hint(id)?;
        let root = self.get(&format!("/search/releases?q={}&limit=10", enc(format!("{artist} {title}").trim()))).await.ok()?;
        let (t, a) = (norm(&title), norm(&artist));
        let albums: Vec<_> = objects(arr_of(root.as_object()?, "releases")).filter_map(parse_album).collect();
        let (lt, la) = (loose(&title), loose(&artist));
        let hit = albums.iter().find(|al| norm(&al.title) == t && (a.is_empty() || al.artists.iter().any(|r| norm(&r.name) == a))).or_else(|| {
            albums.iter().find(|al| !lt.is_empty() && loose(&al.title) == lt && (la.is_empty() || al.artists.iter().any(|r| loose(&r.name) == la)))
        });
        hit.map(|al| al.id.clone())
    }

    async fn legacy_artist(&self, id: &str) -> Option<String> {
        use crate::legacy::{artist_hint, is_legacy_id, norm};
        if !is_legacy_id(id) {
            return None;
        }
        let name = artist_hint(id)?;
        let root = self.get(&format!("/search/artists?q={}&limit=10", enc(&name))).await.ok()?;
        let n = norm(&name);
        let hit = objects(arr_of(root.as_object()?, "artists")).filter_map(parse_artist).find(|ar| norm(&ar.name) == n);
        hit.map(|ar| ar.id)
    }

    pub async fn artist_inner(&self, id: &str) -> Result<ArtistPage> {
        if let Some(p) = self.artists.lock().unwrap().get(id) {
            return Ok(p.clone());
        }
        if let Some(real) = self.legacy_artist(id).await {
            let page = Box::pin(self.artist_inner(&real)).await?;
            if !page.partial {
                self.artists.lock().unwrap().insert(id.to_string(), page.clone());
            }
            return Ok(page);
        }
        let root = self.get(&format!("/artists/{}", enc(id))).await?;
        let root = root.as_object().ok_or_else(malformed)?;
        let artist = parse_artist(root).ok_or_else(|| CoreError::Malformed(CoreMessage::MalformedArtist.into()))?;
        let releases = |key: &str| {
            let mut seen = std::collections::HashSet::new();
            objects(arr_of(root, key)).filter_map(parse_album).filter(|a| seen.insert(a.id.clone())).collect::<Vec<_>>()
        };
        let by_date = |mut v: Vec<Album>| {
            v.sort_by(|a, b| b.release_date.as_deref().unwrap_or("").cmp(a.release_date.as_deref().unwrap_or("")));
            v
        };
        let page = ArtistPage {
            banner: str_of(root, "banner"),
            top_tracks: objects(arr_of(root, "topTracks")).filter_map(parse_track).collect(),
            albums: by_date(releases("albums")),
            singles: by_date(releases("singles")),
            compilations: releases("compilations"),
            partial: root.get("partial").and_then(Value::as_bool).unwrap_or(false),
            artist,
        };
        if !page.partial {
            self.artists.lock().unwrap().insert(id.to_string(), page.clone());
        }
        Ok(page)
    }

    async fn get(&self, path: &str) -> Result<Value> {
        let url = format!("{}/catalog{}", self.ctx.root(), path);
        let mut last: Option<CoreError> = None;
        for attempt in 0..3u64 {
            match self.ctx.http.get(&url).header("Accept", "application/json").send().await {
                Ok(res) => {
                    let code = res.status().as_u16();
                    if (code == 429 || (502..=504).contains(&code)) && attempt < 2 {
                        last = Some(CoreError::api(code, CoreMessage::ServerBusy));
                    } else if !res.status().is_success() {
                        return Err(CoreError::api(code, CoreMessage::RequestFailedCode { code }));
                    } else {
                        match res.text().await {
                            Ok(body) => return Ok(serde_json::from_str(&body)?),
                            Err(e) => last = Some(e.into()),
                        }
                    }
                }
                Err(e) => last = Some(e.into()),
            }
            let wait = if matches!(&last, Some(CoreError::Api { code: 429, .. })) { 1500 } else { 250 };
            tokio::time::sleep(Duration::from_millis(wait * (attempt + 1))).await;
        }
        Err(last.unwrap_or_else(|| CoreError::msg(CoreMessage::RequestFailed)))
    }
}

#[uniffi::export]
impl Catalog {
    pub async fn search(self: Arc<Self>, query: String) -> Result<SearchResults> {
        run(async move { self.search_inner(&query).await.map(crate::blocking::filter_search) }).await
    }

    pub async fn album(self: Arc<Self>, id: String) -> Result<AlbumPage> {
        run(async move { self.album_inner(&id).await }).await
    }

    pub async fn artist(self: Arc<Self>, id: String) -> Result<ArtistPage> {
        run(async move { self.artist_inner(&id).await }).await
    }
}

fn malformed() -> CoreError {
    CoreError::Malformed(CoreMessage::MalformedResponse.into())
}

fn parse_artist_refs(o: &Obj) -> Vec<ArtistRef> {
    let list: Vec<ArtistRef> = objects(arr_of(o, "artists"))
        .filter_map(|a| {
            let name = str_of(a, "displayName").or_else(|| str_of(a, "name"))?;
            Some(ArtistRef { id: str_of(a, "artistId").or_else(|| str_of(a, "id")).unwrap_or_default(), name })
        })
        .collect();
    if !list.is_empty() {
        return list;
    }
    let ids: Vec<String> = arr_of(o, "artistIds").iter().map(|v| content(v).unwrap_or_default()).collect();
    arr_of(o, "artistNames")
        .iter()
        .enumerate()
        .filter_map(|(i, v)| {
            let n = content(v).unwrap_or_default();
            (!n.trim().is_empty()).then(|| ArtistRef { id: ids.get(i).cloned().unwrap_or_default(), name: n })
        })
        .collect()
}

pub fn parse_track(o: &Obj) -> Option<Track> {
    let id = str_of(o, "trackId").or_else(|| str_of(o, "id"))?;
    Some(Track {
        id,
        title: str_of(o, "title")?,
        artists: parse_artist_refs(o),
        album_id: str_of(o, "releaseId"),
        album_title: str_of(o, "albumTitle").or_else(|| str_of(o, "releaseTitle")),
        artwork: str_of(o, "artwork"),
        duration_ms: long_of(o, "duration").unwrap_or(0),
        explicit: bool_of(o, "explicit"),
        track_number: long_of(o, "trackNumber").map(|v| v as i32),
        disc_number: long_of(o, "discNumber").map(|v| v as i32),
        playable: bool_opt(o, "playable").unwrap_or(true),
        isrc: str_of(o, "isrc"),
        release_date: str_of(o, "releaseDate"),
    })
}

pub fn parse_album(o: &Obj) -> Option<Album> {
    let id = str_of(o, "releaseId").or_else(|| str_of(o, "id"))?;
    Some(Album {
        id,
        title: str_of(o, "title")?,
        artists: parse_artist_refs(o),
        artwork: str_of(o, "artwork"),
        release_date: str_of(o, "releaseDate"),
        release_type: str_of(o, "releaseType"),
        explicit: bool_of(o, "explicit"),
        label: str_of(o, "label"),
        track_count: long_of(o, "trackCount").map(|v| v as i32),
    })
}

pub fn parse_artist(o: &Obj) -> Option<Artist> {
    let id = str_of(o, "artistId").or_else(|| str_of(o, "id"))?;
    Some(Artist { id, name: str_of(o, "displayName").or_else(|| str_of(o, "name"))?, avatar: str_of(o, "avatar") })
}

#[cfg(test)]
mod tests {
    use super::*;
    use serde_json::json;

    #[test]
    fn parses_track_with_fallbacks() {
        let v = json!({"id": 42, "title": "Song", "artistNames": ["A", " ", "C"], "artistIds": ["1", "2"],
            "releaseTitle": "R", "duration": "215000", "playable": false, "explicit": true, "trackNumber": 3});
        let t = parse_track(v.as_object().unwrap()).unwrap();
        assert_eq!(t.id, "42");
        assert_eq!(t.artists, vec![ArtistRef { id: "1".into(), name: "A".into() }, ArtistRef { id: "".into(), name: "C".into() }]);
        assert_eq!(t.album_title.as_deref(), Some("R"));
        assert_eq!(t.duration_ms, 215000);
        assert!(!t.playable && t.explicit);
        assert_eq!(t.track_number, Some(3));
        assert_eq!(t.artist_line(), "A, C");
    }

    #[test]
    fn parses_artist_objects_and_requires_title() {
        let v = json!({"trackId": "t", "title": "  ", "artists": [{"displayName": "X", "artistId": "9"}]});
        assert!(parse_track(v.as_object().unwrap()).is_none());
        let v = json!({"releaseId": "r", "title": "T", "artists": [{"name": "X"}], "releaseType": "ep", "releaseDate": "2021-02-03"});
        let a = parse_album(v.as_object().unwrap()).unwrap();
        assert_eq!(a.artists[0], ArtistRef { id: "".into(), name: "X".into() });
        assert_eq!(a.type_label(), "EP");
        assert_eq!(a.year().as_deref(), Some("2021"));
    }

    #[test]
    fn track_json_round_trip_matches_kotlin_shape() {
        let t = Track {
            id: "1".into(),
            title: "T".into(),
            artists: vec![],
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
        };
        assert_eq!(serde_json::to_string(&t).unwrap(), r#"{"id":"1","title":"T","artists":[]}"#);
        let back: Track = serde_json::from_str(r#"{"id":"1","title":"T","artists":[],"durationMs":5,"extra":1}"#).unwrap();
        assert!(back.playable);
        assert_eq!(back.duration_ms, 5);
    }
}
