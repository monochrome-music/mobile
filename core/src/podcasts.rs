use crate::error::{CoreError, Result};
use crate::http::{enc, Ctx};
use crate::json::*;
use crate::messages::CoreMessage;
use crate::models::{ArtistRef, Track};
use crate::rt::run;
use regex::Regex;
use serde_json::Value;
use std::sync::{Arc, LazyLock};
use std::time::Duration;

static BREAK: LazyLock<Regex> = LazyLock::new(|| Regex::new(r"(?i)<br\s*/?>|</p>\s*<p[^>]*>").unwrap());
static TAG: LazyLock<Regex> = LazyLock::new(|| Regex::new(r"<[^>]+>").unwrap());
static BLANK: LazyLock<Regex> = LazyLock::new(|| Regex::new(r"\n{3,}").unwrap());

#[derive(Debug, Clone, PartialEq, Eq, uniffi::Record)]
pub struct PodcastGenre {
    pub id: i32,
    pub name: String,
}

#[derive(Debug, Clone, PartialEq, Eq, uniffi::Record)]
pub struct PodcastShow {
    pub id: String,
    pub title: String,
    pub author: Option<String>,
    pub image: Option<String>,
    pub description: Option<String>,
    pub link: Option<String>,
    pub language: Option<String>,
    pub explicit: bool,
    pub categories: Vec<String>,
    pub episode_count: i64,
    pub latest_ms: Option<i64>,
    pub complete: bool,
    pub serial: bool,
}

#[derive(Debug, Clone, PartialEq, Eq, uniffi::Record)]
pub struct PodcastEpisode {
    pub id: String,
    pub title: String,
    pub description: Option<String>,
    pub published_ms: Option<i64>,
    pub duration_s: i64,
    pub image: Option<String>,
    pub season: Option<i32>,
    pub episode: Option<i32>,
    pub explicit: bool,
    pub video: bool,
    pub show_id: Option<String>,
    pub show_title: Option<String>,
    pub track: Track,
}

#[derive(Debug, Clone, PartialEq, Eq, uniffi::Record)]
pub struct PodcastShowPage {
    pub show: PodcastShow,
    pub episodes: Vec<PodcastEpisode>,
    pub total: i64,
    pub offset: i64,
}

#[derive(Debug, Clone, PartialEq, Eq, uniffi::Record)]
pub struct PodcastSearch {
    pub shows: Vec<PodcastShow>,
    pub episodes: Vec<PodcastEpisode>,
}

#[derive(uniffi::Object)]
pub struct Podcasts {
    ctx: Arc<Ctx>,
}

impl Podcasts {
    pub fn new(ctx: Arc<Ctx>) -> Self {
        Podcasts { ctx }
    }

    async fn get(&self, path: &str) -> Result<Value> {
        let url = format!("{}/podcasts{}", self.ctx.root(), path);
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
            tokio::time::sleep(Duration::from_millis(400 * (attempt + 1))).await;
        }
        Err(last.unwrap_or_else(|| CoreError::msg(CoreMessage::RequestFailed)))
    }

    async fn genres_inner(&self) -> Result<Vec<PodcastGenre>> {
        let root = self.get("/genres").await?;
        let root = root.as_object().ok_or_else(malformed)?;
        Ok(objects(arr_of(root, "genres"))
            .filter_map(|g| Some(PodcastGenre { id: int_of(g, "id")?, name: str_of(g, "name")? }))
            .collect())
    }

    async fn top_inner(&self, genre: Option<i32>, country: Option<String>, limit: u32) -> Result<Vec<PodcastShow>> {
        let mut path = format!("/top?limit={limit}");
        if let Some(g) = genre {
            path.push_str(&format!("&genre={g}"));
        }
        if let Some(c) = country.filter(|c| !c.trim().is_empty()) {
            path.push_str(&format!("&country={}", enc(&c.to_lowercase())));
        }
        let root = self.get(&path).await?;
        let root = root.as_object().ok_or_else(malformed)?;
        Ok(objects(arr_of(root, "shows")).filter_map(parse_show).collect())
    }

    async fn search_shows(&self, q: &str, limit: u32, country: Option<String>) -> Result<Vec<PodcastShow>> {
        let mut path = format!("/search?q={}&limit={limit}", enc(q));
        if let Some(c) = country.filter(|c| !c.trim().is_empty()) {
            path.push_str(&format!("&country={}", enc(&c.to_lowercase())));
        }
        let root = self.get(&path).await?;
        let root = root.as_object().ok_or_else(malformed)?;
        Ok(objects(arr_of(root, "shows")).filter_map(parse_show).collect())
    }

    async fn search_episodes(&self, q: &str, limit: u32) -> Result<Vec<PodcastEpisode>> {
        let root = self.get(&format!("/search/episodes?q={}&limit={limit}", enc(q))).await?;
        let root = root.as_object().ok_or_else(malformed)?;
        Ok(objects(arr_of(root, "episodes")).filter_map(|e| parse_episode(e, None)).collect())
    }

    async fn search_inner(&self, query: &str, limit: u32, country: Option<String>) -> Result<PodcastSearch> {
        let q = query.trim();
        if q.is_empty() {
            return Ok(PodcastSearch { shows: vec![], episodes: vec![] });
        }
        let (shows, episodes) = futures::join!(self.search_shows(q, limit, country), self.search_episodes(q, limit));
        match (shows, episodes) {
            (Err(e), Err(_)) => Err(e),
            (s, e) => Ok(PodcastSearch { shows: s.unwrap_or_default(), episodes: e.unwrap_or_default() }),
        }
    }

    async fn show_inner(&self, id: &str, offset: u32, limit: u32, oldest: bool) -> Result<PodcastShowPage> {
        let mut path = format!("/shows/{}?limit={limit}&offset={offset}", enc(id));
        if oldest {
            path.push_str("&sort=oldest");
        }
        let root = self.get(&path).await?;
        let root = root.as_object().ok_or_else(malformed)?;
        let show = obj_of(root, "show").and_then(parse_show).ok_or_else(malformed)?;
        let episodes = objects(arr_of(root, "episodes")).filter_map(|e| parse_episode(e, Some(&show))).collect();
        Ok(PodcastShowPage {
            total: long_of(root, "total").unwrap_or(show.episode_count),
            offset: long_of(root, "offset").unwrap_or(offset as i64),
            show,
            episodes,
        })
    }
}

#[uniffi::export]
impl Podcasts {
    pub async fn genres(self: Arc<Self>) -> Result<Vec<PodcastGenre>> {
        run(async move { self.genres_inner().await }).await
    }

    pub async fn top(self: Arc<Self>, genre: Option<i32>, country: Option<String>, limit: u32) -> Result<Vec<PodcastShow>> {
        run(async move { self.top_inner(genre, country, limit).await }).await
    }

    pub async fn search(self: Arc<Self>, query: String, country: Option<String>, limit: u32) -> Result<PodcastSearch> {
        run(async move { self.search_inner(&query, limit, country).await }).await
    }

    pub async fn show(self: Arc<Self>, id: String, offset: u32, limit: u32, oldest: bool) -> Result<PodcastShowPage> {
        run(async move { self.show_inner(&id, offset, limit, oldest).await }).await
    }
}

#[uniffi::export]
pub fn is_podcast_track(id: String) -> bool {
    is_episode_id(&id)
}

#[uniffi::export]
pub fn is_podcast_show(id: String) -> bool {
    id.starts_with("pod:")
}

pub(crate) fn is_episode_id(id: &str) -> bool {
    id.starts_with("ep:")
}

fn malformed() -> CoreError {
    CoreError::Malformed(CoreMessage::MalformedResponse.into())
}

fn time_ms(o: &Obj, key: &str) -> Option<i64> {
    str_of(o, key).and_then(|s| chrono::DateTime::parse_from_rfc3339(&s).ok()).map(|d| d.timestamp_millis())
}

fn plain(s: Option<String>) -> Option<String> {
    let s = s?;
    let s = BREAK.replace_all(&s, "\n");
    let s = TAG.replace_all(&s, "");
    let s = unescape(&s);
    let s = BLANK.replace_all(s.trim(), "\n\n").to_string();
    (!s.is_empty()).then_some(s)
}

fn unescape(s: &str) -> String {
    s.replace("&nbsp;", " ")
        .replace("&lt;", "<")
        .replace("&gt;", ">")
        .replace("&quot;", "\"")
        .replace("&#39;", "'")
        .replace("&#039;", "'")
        .replace("&apos;", "'")
        .replace("&amp;", "&")
}

fn parse_show(o: &Obj) -> Option<PodcastShow> {
    let id = str_of(o, "id")?;
    let title = str_of(o, "title").map(|t| unescape(&t))?;
    let mut categories: Vec<String> = arr_of(o, "categories").iter().filter_map(content).collect();
    if categories.is_empty() {
        categories = arr_of(o, "genres").iter().filter_map(content).collect();
    }
    Some(PodcastShow {
        id,
        title,
        author: str_of(o, "author").map(|a| unescape(&a).trim().to_string()),
        image: str_of(o, "image"),
        description: plain(str_of(o, "description")),
        link: str_of(o, "link"),
        language: str_of(o, "language"),
        explicit: bool_of(o, "explicit"),
        categories,
        episode_count: long_of(o, "episodeCount").unwrap_or(0),
        latest_ms: time_ms(o, "latest"),
        complete: bool_of(o, "complete"),
        serial: bool_of(o, "serial"),
    })
}

fn parse_episode(o: &Obj, show: Option<&PodcastShow>) -> Option<PodcastEpisode> {
    let id = str_of(o, "id")?;
    let title = str_of(o, "title").map(|t| unescape(&t))?;
    let ref_show = obj_of(o, "show");
    let show_id = show.map(|s| s.id.clone()).or_else(|| ref_show.and_then(|s| str_of(s, "id")));
    let show_title = show.map(|s| s.title.clone()).or_else(|| ref_show.and_then(|s| str_of(s, "title")).map(|t| unescape(&t)));
    let image = str_of(o, "image");
    let duration_s = long_of(o, "duration").unwrap_or(0).max(0);
    let explicit = bool_of(o, "explicit");
    let track = Track {
        id: id.clone(),
        title: title.clone(),
        artists: show_title.clone().map(|name| vec![ArtistRef { id: String::new(), name }]).unwrap_or_default(),
        album_id: show_id.clone(),
        album_title: show_title.clone(),
        artwork: image.clone().or_else(|| show.and_then(|s| s.image.clone())),
        duration_ms: duration_s * 1000,
        explicit,
        track_number: None,
        disc_number: None,
        playable: true,
        isrc: None,
        release_date: None,
    };
    Some(PodcastEpisode {
        id,
        title,
        description: plain(str_of(o, "description")),
        published_ms: time_ms(o, "published"),
        duration_s,
        image,
        season: int_of(o, "season"),
        episode: int_of(o, "episode"),
        explicit,
        video: bool_of(o, "video"),
        show_id,
        show_title,
        track,
    })
}

#[cfg(test)]
mod tests {
    use super::*;

    #[test]
    fn parses_episode() {
        let v: Value = serde_json::from_str(
            r#"{"id":"ep:1.a","title":"A &amp; B","description":"<p>Hi</p><p>there</p>","published":"2026-12-04T12:00:00Z","duration":60,"show":{"id":"pod:1","title":"Show"},"image":null}"#,
        )
        .unwrap();
        let e = parse_episode(v.as_object().unwrap(), None).unwrap();
        assert_eq!(e.title, "A & B");
        assert_eq!(e.description.as_deref(), Some("Hi\nthere"));
        assert_eq!(e.track.album_id.as_deref(), Some("pod:1"));
        assert_eq!(e.track.duration_ms, 60_000);
        assert_eq!(e.published_ms, Some(1_796_385_600_000));
        assert!(is_episode_id(&e.track.id));
    }
}
