use crate::catalog::parse_track;
use crate::error::{CoreError, Result};
use crate::messages::CoreMessage;
use crate::http::enc_component;
use crate::models::*;
use crate::rt::run;
use crate::MonoCore;
use std::sync::Arc;

pub const SHARE_ORIGIN: &str = "https://monochrome.st";

#[derive(Debug, Clone, PartialEq, Eq, uniffi::Enum)]
pub enum LinkTarget {
    Album { id: String },
    Artist { id: String },
    Track { id: String },
    Playlist { id: String },
    UserPlaylist { id: String },
    Mix { id: String },
    User { name: String },
    Join { code: String },
}

#[derive(Debug, Clone, PartialEq, uniffi::Record)]
pub struct TrackPage {
    pub track: Track,
    pub album: Option<AlbumPage>,
}

fn decode(s: &str) -> String {
    let b = s.as_bytes();
    let mut out = Vec::with_capacity(b.len());
    let mut i = 0;
    while i < b.len() {
        if b[i] == b'%' && i + 2 < b.len() {
            if let Some(v) = std::str::from_utf8(&b[i + 1..i + 3]).ok().and_then(|h| u8::from_str_radix(h, 16).ok()) {
                out.push(v);
                i += 3;
                continue;
            }
        }
        out.push(b[i]);
        i += 1;
    }
    String::from_utf8_lossy(&out).into_owned()
}

fn is_host(h: &str) -> bool {
    let h = h.split(':').next().unwrap_or("").to_ascii_lowercase();
    h == "monochrome.st" || h.ends_with(".monochrome.st")
}

fn path_of(input: &str) -> Option<String> {
    let s = input.trim();
    let lower = s.to_ascii_lowercase();
    if let Some(rest) = lower.strip_prefix("monochrome://").map(|_| &s["monochrome://".len()..]) {
        return Some(rest.to_string());
    }
    let rest = if lower.starts_with("https://") {
        &s[8..]
    } else if lower.starts_with("http://") {
        &s[7..]
    } else {
        s
    };
    let (host, path) = rest.split_once('/').unwrap_or((rest, ""));
    is_host(host).then(|| path.to_string())
}

pub fn parse(input: &str) -> Option<LinkTarget> {
    let path = path_of(input)?;
    let path = path.split(['?', '#']).next().unwrap_or("");
    let mut parts = path.split('/').filter(|p| !p.is_empty());
    let kind = parts.next()?.to_ascii_lowercase();
    let id = decode(parts.next()?);
    if id.trim().is_empty() {
        return None;
    }
    Some(match kind.as_str() {
        "album" => LinkTarget::Album { id },
        "artist" => LinkTarget::Artist { id },
        "track" => LinkTarget::Track { id },
        "playlist" => LinkTarget::Playlist { id },
        "userplaylist" => LinkTarget::UserPlaylist { id },
        "mix" => LinkTarget::Mix { id },
        "join" => LinkTarget::Join { code: id },
        "user" => {
            let name = id.trim_start_matches('@').to_string();
            if name.is_empty() {
                return None;
            }
            LinkTarget::User { name }
        }
        _ => return None,
    })
}

pub fn share(kind: &str, id: &str) -> String {
    let kind = if kind == "user-playlist" { "userplaylist" } else { kind };
    if kind == "user" {
        return format!("{SHARE_ORIGIN}/user/@{}", enc_component(id.trim_start_matches('@')));
    }
    format!("{SHARE_ORIGIN}/{kind}/{}", enc_component(id))
}

#[uniffi::export]
pub fn parse_link(input: String) -> Option<LinkTarget> {
    parse(&input)
}

#[uniffi::export]
pub fn share_url(kind: String, id: String) -> String {
    share(&kind, &id)
}

#[uniffi::export]
impl MonoCore {
    pub async fn track_page(self: Arc<Self>, id: String) -> Result<TrackPage> {
        run(async move {
            let url = format!("{}/catalog/tracks/{}", self.ctx.root(), enc_component(&id));
            let res = self.ctx.http.get(&url).header("Accept", "application/json").send().await?;
            let code = res.status().as_u16();
            if !res.status().is_success() {
                return Err(CoreError::api(code, CoreMessage::RequestFailedCode { code }));
            }
            let v: serde_json::Value = serde_json::from_str(&res.text().await?)?;
            let mut track = v.as_object().and_then(parse_track).ok_or_else(|| CoreError::Malformed(CoreMessage::MalformedTrack.into()))?;
            let album = match track.album_id.clone() {
                Some(a) => self.catalog.album_inner(&a).await.ok(),
                None => None,
            };
            if let Some(p) = &album {
                if let Some(t) = p.tracks.iter().find(|t| t.id == track.id) {
                    track.track_number = track.track_number.or(t.track_number);
                    track.disc_number = track.disc_number.or(t.disc_number);
                }
                track.album_title = track.album_title.or_else(|| Some(p.album.title.clone()));
                track.artwork = track.artwork.or_else(|| p.album.artwork.clone());
            }
            Ok(TrackPage { track, album })
        })
        .await
    }
}

#[cfg(test)]
mod tests {
    use super::*;

    #[test]
    fn parses_links() {
        assert_eq!(parse("https://monochrome.st/album/123"), Some(LinkTarget::Album { id: "123".into() }));
        assert_eq!(parse(" www.monochrome.st/track/9?x=1 "), Some(LinkTarget::Track { id: "9".into() }));
        assert_eq!(parse("monochrome://artist/7"), Some(LinkTarget::Artist { id: "7".into() }));
        assert_eq!(parse("monochrome:///userplaylist/abc/"), Some(LinkTarget::UserPlaylist { id: "abc".into() }));
        assert_eq!(parse("https://monochrome.st/user/%40bob"), Some(LinkTarget::User { name: "bob".into() }));
        assert_eq!(parse("https://monochrome.st/mix/m1#x"), Some(LinkTarget::Mix { id: "m1".into() }));
        assert_eq!(parse("https://monochrome.st/join/aB3?x"), Some(LinkTarget::Join { code: "aB3".into() }));
        assert_eq!(parse("https://example.com/album/1"), None);
        assert_eq!(parse("monochrome://auth-callback?code=1"), None);
        assert_eq!(parse("hello world"), None);
        assert_eq!(parse("https://monochrome.st/settings"), None);
    }

    #[test]
    fn builds_share_urls() {
        assert_eq!(share("user-playlist", "x1"), "https://monochrome.st/userplaylist/x1");
        assert_eq!(share("album", "5"), "https://monochrome.st/album/5");
        assert_eq!(share("user", "@bob"), "https://monochrome.st/user/@bob");
    }
}
