use crate::error::{CoreError, Result};
use crate::http::{enc_component, Ctx};
use crate::json::*;
use crate::messages::CoreMessage;
use crate::models::*;
use crate::playlist_io::{match_all, ImportEntry, ImportProgressListener, Lookup};
use crate::rt::run;
use crate::{Catalog, MonoCore, UserPlaylist};
use serde::{Deserialize, Serialize};
use serde_json::Value;
use std::collections::{HashMap, HashSet};
use std::sync::{Arc, LazyLock, Mutex};
use std::time::{Duration, Instant};

const SERVICES: [(&str, &str); 5] = [("spotify", "Spotify"), ("apple", "Apple Music"), ("youtube", "YouTube Music"), ("deezer", "Deezer"), ("tidal", "Tidal")];
const REST: Duration = Duration::from_secs(600);
const MAX_MARKS: usize = 20_000;

static CHECKING: tokio::sync::Mutex<()> = tokio::sync::Mutex::const_new(());
static CHECKED: LazyLock<Mutex<HashMap<String, Instant>>> = LazyLock::new(Default::default);

#[derive(Debug, Clone, PartialEq, Eq, Hash, Serialize, Deserialize, uniffi::Record)]
pub struct PlaylistLink {
    pub url: String,
    pub service: String,
    #[serde(default)]
    pub seen: String,
    #[serde(default)]
    pub missed: String,
}

#[derive(Debug, Clone, uniffi::Record)]
pub struct LinkImport {
    pub title: String,
    pub tracks: Vec<Track>,
    pub missing: Vec<ImportEntry>,
    pub link: PlaylistLink,
    pub partial: Option<u32>,
}

#[derive(Debug, Clone, Default, uniffi::Record)]
pub struct LinkCheck {
    pub added: u32,
    pub missing: Vec<ImportEntry>,
}

struct Listed {
    mark: String,
    entry: ImportEntry,
}

struct LinkedList {
    url: String,
    service: String,
    title: String,
    partial: bool,
    songs: Vec<Listed>,
}

#[derive(Default)]
struct Matched {
    tracks: Vec<Track>,
    missing: Vec<(String, ImportEntry)>,
    seen: Vec<String>,
    missed: Vec<String>,
}

#[uniffi::export]
pub fn link_service_name(service: String) -> String {
    SERVICES.iter().find(|(id, _)| *id == service).map(|(_, name)| name.to_string()).unwrap_or(service)
}

pub(crate) fn parse_link(o: &Obj) -> Option<PlaylistLink> {
    let service = str_of(o, "service").filter(|s| SERVICES.iter().any(|(id, _)| id == s))?;
    Some(PlaylistLink { url: str_of(o, "url")?, service, seen: str_of(o, "seen").unwrap_or_default(), missed: str_of(o, "missed").unwrap_or_default() })
}

fn mark_of(id: &str, title: &str, artist: &str) -> String {
    let named = format!("{title}|{artist}").to_lowercase();
    let mut n = (if id.is_empty() { &named } else { id }).chars().fold(0x811c_9dc5u32, |h, c| (h ^ c as u32).wrapping_mul(0x0100_0193));
    let mut out = vec![];
    loop {
        out.push(char::from_digit(n % 36, 36).unwrap_or('0'));
        n /= 36;
        if n == 0 {
            return out.iter().rev().collect();
        }
    }
}

fn join_marks<'a>(marks: impl Iterator<Item = &'a str>) -> String {
    let all: Vec<&str> = marks.collect::<indexmap::IndexSet<_>>().into_iter().collect();
    all[all.len().saturating_sub(MAX_MARKS)..].join(" ")
}

fn parse_list(o: &Obj) -> Option<LinkedList> {
    let link = parse_link(o)?;
    let songs = arr_of(o, "tracks")
        .iter()
        .filter_map(Value::as_object)
        .map(|t| {
            let text = |key: &str| str_of(t, key).unwrap_or_default();
            let (title, artist) = (text("title"), text("artist"));
            Listed {
                mark: mark_of(&text("id"), &title, &artist),
                entry: ImportEntry { title, artist, album: text("album"), isrc: text("isrc"), explicit: t.get("explicit").and_then(Value::as_bool), playlist: String::new() },
            }
        })
        .collect();
    Some(LinkedList { url: link.url, service: link.service, title: str_of(o, "title").unwrap_or_default(), partial: bool_of(o, "partial"), songs })
}

async fn read_list(ctx: &Ctx, link: &str) -> Result<LinkedList> {
    let url = format!("{}/v2/playlist?url={}", ctx.root(), enc_component(link.trim()));
    let res = ctx.http.get(&url).header("Accept", "application/json").send().await.map_err(|_| CoreError::msg(CoreMessage::LinkFailed))?;
    let code = res.status().as_u16();
    let message = match code {
        200 => {
            let body = res.text().await.map_err(|_| CoreError::msg(CoreMessage::LinkFailed))?;
            let value: Option<Value> = serde_json::from_str(&body).ok();
            return value.as_ref().and_then(Value::as_object).and_then(parse_list).ok_or_else(|| CoreError::Malformed(CoreMessage::LinkFailed.into()));
        }
        400 => CoreMessage::LinkInvalid,
        404 => CoreMessage::LinkNotFound,
        429 => CoreMessage::LinkBusy,
        _ => CoreMessage::LinkFailed,
    };
    Err(CoreError::api(code, message))
}

fn sort_out(songs: Vec<Listed>, found: Vec<Lookup>) -> Matched {
    let mut out = Matched::default();
    for (song, hit) in songs.into_iter().zip(found) {
        match hit {
            Lookup::Found(track) => {
                out.tracks.push(*track);
                out.seen.push(song.mark);
                continue;
            }
            Lookup::Missing => out.missed.push(song.mark.clone()),
            Lookup::Failed => {}
        }
        out.missing.push((song.mark, song.entry));
    }
    out
}

async fn match_songs(ctx: &Ctx, catalog: &Catalog, songs: Vec<Listed>, listener: Option<Arc<dyn ImportProgressListener>>) -> Matched {
    let entries: Vec<ImportEntry> = songs.iter().map(|s| s.entry.clone()).collect();
    let found = match_all(ctx, catalog, &entries, false, listener.as_ref()).await;
    sort_out(songs, found)
}

fn advance(link: &PlaylistLink, found: &Matched) -> PlaylistLink {
    let seen = join_marks(link.seen.split_whitespace().chain(found.seen.iter().map(String::as_str)));
    let now: HashSet<&str> = found.seen.iter().map(String::as_str).collect();
    let missed = join_marks(link.missed.split_whitespace().chain(found.missed.iter().map(String::as_str)).filter(|m| !now.contains(m)));
    PlaylistLink { seen, missed, ..link.clone() }
}

#[uniffi::export]
impl MonoCore {
    pub async fn import_playlist_link(self: Arc<Self>, url: String, listener: Option<Arc<dyn ImportProgressListener>>) -> Result<LinkImport> {
        let (ctx, catalog) = (self.ctx.clone(), self.catalog.clone());
        run(async move {
            let list = read_list(&ctx, &url).await?;
            if list.songs.is_empty() {
                return Err(CoreError::Malformed(CoreMessage::LinkEmpty.into()));
            }
            let partial = list.partial.then_some(list.songs.len() as u32);
            let found = match_songs(&ctx, &catalog, list.songs, listener).await;
            let link = advance(&PlaylistLink { url: list.url, service: list.service, seen: String::new(), missed: String::new() }, &found);
            Ok(LinkImport { title: list.title, tracks: found.tracks, missing: found.missing.into_iter().map(|(_, e)| e).collect(), link, partial })
        })
        .await
    }

    pub fn create_linked_playlist(&self, name: String, tracks: Vec<Track>, description: String, is_public: bool, link: PlaylistLink) -> UserPlaylist {
        let p = self.playlists.create_linked(name, tracks, description, is_public, link);
        CHECKED.lock().unwrap().insert(p.id.clone(), Instant::now());
        p
    }

    pub fn stop_playlist_link(&self, id: String) {
        self.playlists.unlink(&id);
    }

    pub async fn check_playlist_link(self: Arc<Self>, id: String, manual: bool) -> Result<LinkCheck> {
        let (ctx, catalog, playlists) = (self.ctx.clone(), self.catalog.clone(), self.playlists.clone());
        run(async move {
            let linked = || playlists.get().by_id(&id).filter(|p| p.shared.is_none()).and_then(|p| p.link.clone());
            if linked().is_none() {
                return Ok(LinkCheck::default());
            }
            let _guard = if manual {
                CHECKING.lock().await
            } else {
                let rested = CHECKED.lock().unwrap().get(&id).is_none_or(|at| at.elapsed() >= REST);
                match CHECKING.try_lock() {
                    Ok(guard) if rested => guard,
                    _ => return Ok(LinkCheck::default()),
                }
            };
            let Some(link) = linked() else { return Ok(LinkCheck::default()) };
            CHECKED.lock().unwrap().insert(id.clone(), Instant::now());
            let list = read_list(&ctx, &link.url).await?;
            let missed: HashSet<&str> = link.missed.split_whitespace().collect();
            let mut known: HashSet<&str> = link.seen.split_whitespace().collect();
            if !manual {
                known.extend(&missed);
            }
            let fresh: Vec<Listed> = list.songs.into_iter().filter(|s| !known.contains(s.mark.as_str())).collect();
            if fresh.is_empty() {
                return Ok(LinkCheck::default());
            }
            let found = match_songs(&ctx, &catalog, fresh, None).await;
            let next = advance(&link, &found);
            let missing = found.missing.into_iter().filter(|(mark, _)| !missed.contains(mark.as_str())).map(|(_, e)| e).collect();
            let added = if next == link { 0 } else { playlists.add_linked(&id, found.tracks, next) };
            Ok(LinkCheck { added, missing })
        })
        .await
    }
}

#[cfg(test)]
mod tests {
    use super::*;
    use serde_json::json;

    const WEB_MARKS: [(&str, &str, &str, &str); 4] = [
        ("4uLU6hMCjMI75M1A2tKUQC", "x", "y", "xwqfho"),
        ("3135556", "", "", "rccuhz"),
        ("", "Déjà Vu", "Beyoncé", "1h7jx8w"),
        ("", "夜に駆ける 🎧", "YOASOBI", "1wje8c7"),
    ];

    fn listed(name: &str) -> Listed {
        Listed { mark: mark_of(name, "", ""), entry: ImportEntry { title: name.into(), ..Default::default() } }
    }

    #[test]
    fn marks_match_the_web_app() {
        WEB_MARKS.iter().for_each(|(id, title, artist, mark)| assert_eq!(mark_of(id, title, artist), *mark));
    }

    #[test]
    fn reads_a_list() {
        let v = json!({"service":"tidal","url":"https://tidal.com/playlist/x","title":"Mix","partial":true,"tracks":[{"id":"1","title":"A","artist":"B","album":"C","isrc":"","explicit":null},{"id":"","title":"D","artist":"E","explicit":true}]});
        let l = parse_list(v.as_object().unwrap()).unwrap();
        assert_eq!((l.title.as_str(), l.partial, l.songs.len()), ("Mix", true, 2));
        assert_eq!((l.songs[0].entry.explicit, l.songs[1].entry.explicit), (None, Some(true)));
        assert!(parse_link(json!({"service":"other","url":"x"}).as_object().unwrap()).is_none());
    }

    #[test]
    fn remembers_found_and_missing_songs() {
        let track = crate::catalog::parse_track(json!({"id":"1","title":"A","artists":[{"id":"9","name":"B"}]}).as_object().unwrap()).unwrap();
        let first = sort_out(vec![listed("a"), listed("b"), listed("c")], vec![Lookup::Found(Box::new(track.clone())), Lookup::Missing, Lookup::Failed]);
        assert_eq!((first.tracks.len(), first.missing.len()), (1, 2));
        let link = advance(&PlaylistLink { url: "u".into(), service: "deezer".into(), seen: String::new(), missed: String::new() }, &first);
        assert_eq!((link.seen.as_str(), link.missed.as_str()), (mark_of("a", "", "").as_str(), mark_of("b", "", "").as_str()));
        let again = advance(&link, &sort_out(vec![listed("b")], vec![Lookup::Found(Box::new(track))]));
        assert_eq!(again.seen, format!("{} {}", mark_of("a", "", ""), mark_of("b", "", "")));
        assert_eq!(again.missed, "");
    }

    #[test]
    fn link_survives_syncing_until_stopped() {
        let v = json!({"id":"p","name":"P","updatedAt":5,"tracks":[],"link":{"url":"u","service":"apple","seen":"a","missed":"b"},"other":1});
        let raw = v.as_object().unwrap();
        let mut p = crate::sync::parse_playlist(raw, "p");
        assert_eq!(p.link.as_ref().map(|l| (l.seen.as_str(), l.missed.as_str())), Some(("a", "b")));
        let track = |_: &crate::SavedTrack| Obj::default();
        assert_eq!(crate::sync::build_playlist(&p, Some(raw), track)["link"], v["link"]);
        p.link = None;
        let stopped = crate::sync::build_playlist(&p, Some(raw), track);
        assert!(!stopped.contains_key("link"));
        assert_eq!(stopped["other"], 1);
    }
}
