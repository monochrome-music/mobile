use crate::data::{DataPrefs, DownloadFormat};
use crate::error::{CoreError, Result};
use crate::models::*;
use crate::rt::run;
use crate::tags::{image_mime, write_tags, Cover, TagSet};
use crate::MonoCore;
use regex::Regex;
use std::collections::{HashMap, HashSet};
use std::path::Path;
use std::sync::{Arc, LazyLock};

pub(crate) const FILENAME_TEMPLATE: &str = "{trackNumber} - {artist} - {title}";
pub(crate) const FOLDER_TEMPLATE: &str = "{albumTitle} - {albumArtist}";

#[derive(Debug, Clone, PartialEq, uniffi::Record)]
pub struct ExportFile {
    pub track_id: String,
    pub source: String,
    pub folder: String,
    pub name: String,
    pub format: DownloadFormat,
}

fn sanitize(v: &str, fallback: &str) -> String {
    let v = if v.trim().is_empty() { fallback } else { v };
    let s: String = v.chars().map(|c| if matches!(c, '\\' | '/' | ':' | '*' | '?' | '"' | '<' | '>' | '|') { '_' } else { c }).collect();
    s.split_whitespace().collect::<Vec<_>>().join(" ")
}

static TOKEN: LazyLock<Regex> = LazyLock::new(|| Regex::new(r"\{([^{}]+)\}").unwrap());

pub(crate) fn format_template(template: &str, data: &HashMap<&str, String>, path: bool) -> String {
    let out = TOKEN.replace_all(template, |c: &regex::Captures| data.get(&c[1]).cloned().unwrap_or_else(|| c[0].to_string())).into_owned();
    if !path {
        return out;
    }
    out.replace('\\', "/").split('/').map(str::trim).filter(|p| !p.is_empty() && *p != "." && *p != "..").collect::<Vec<_>>().join("/")
}

pub(crate) fn track_tokens(t: &Track) -> HashMap<&'static str, String> {
    let artist = t.artists.first().map(|a| a.name.as_str()).unwrap_or("");
    let mut m = HashMap::new();
    m.insert("discNumber", t.disc_number.filter(|n| *n > 0).unwrap_or(1).to_string());
    m.insert("trackNumber", t.track_number.filter(|n| *n > 0).map(|n| format!("{n:02}")).unwrap_or_else(|| "00".into()));
    m.insert("artist", sanitize(artist, "Unknown Artist"));
    m.insert("title", sanitize(&t.title, "Unknown Title"));
    m.insert("album", sanitize(t.album_title.as_deref().unwrap_or(""), "Unknown Album"));
    m.insert("albumArtist", sanitize(artist, "Unknown Artist"));
    m.insert("albumTitle", sanitize(t.album_title.as_deref().unwrap_or(""), "Unknown Album"));
    m.insert("year", "Unknown".into());
    m
}

fn extension(format: DownloadFormat, source: &str) -> String {
    match format {
        DownloadFormat::Alac | DownloadFormat::Aac => "m4a".into(),
        DownloadFormat::Opus | DownloadFormat::Opus192 | DownloadFormat::Opus160 => "opus".into(),
        DownloadFormat::Original => Path::new(source).extension().and_then(|e| e.to_str()).unwrap_or("flac").to_string(),
    }
}

pub(crate) fn plan(items: &[(Track, String, bool)], folders: bool, format: DownloadFormat) -> Vec<ExportFile> {
    let mut used: HashSet<String> = HashSet::new();
    items
        .iter()
        .map(|(t, source, lossless)| {
            let tokens = track_tokens(t);
            let format = if *lossless && source.ends_with(".flac") { format } else { DownloadFormat::Original };
            let folder = if folders { format_template(FOLDER_TEMPLATE, &tokens, true) } else { String::new() };
            let stem = format_template(FILENAME_TEMPLATE, &tokens, false);
            let ext = extension(format, source);
            let mut name = format!("{stem}.{ext}");
            let mut n = 2;
            while !used.insert(format!("{folder}/{name}").to_lowercase()) {
                name = format!("{stem} ({n}).{ext}");
                n += 1;
            }
            ExportFile { track_id: t.id.clone(), source: source.clone(), folder, name, format }
        })
        .collect()
}

static SIZED: LazyLock<Regex> = LazyLock::new(|| Regex::new(r"/\d+x\d+\.(jpg|jpeg|png)$").unwrap());

pub(crate) fn sized_cover(url: &str, size: i32) -> String {
    if url.contains("resources.tidal.com/images/") {
        SIZED.replace(url, format!("/{size}x{size}.jpg").as_str()).into_owned()
    } else {
        url.to_string()
    }
}

fn tag_set(t: &Track, cover: Option<Vec<u8>>) -> TagSet {
    TagSet {
        title: t.title.clone(),
        artists: t.artists.iter().map(|a| a.name.clone()).collect(),
        album: t.album_title.clone(),
        album_artist: None,
        track_number: t.track_number,
        disc_number: t.disc_number,
        date: None,
        isrc: t.isrc.clone(),
        explicit: t.explicit,
        extra: [("TIDAL_TRACK_ID", Some(t.id.clone())), ("TIDAL_ALBUM_ID", t.album_id.clone())]
            .into_iter()
            .filter_map(|(k, v)| v.map(|v| (k.to_string(), v)))
            .collect(),
        cover: cover.map(|data| Cover { mime: image_mime(&data).to_string(), data }),
    }
}

#[uniffi::export]
impl MonoCore {
    pub fn export_plan(&self, track_ids: Vec<String>, folders: bool, supported: Vec<DownloadFormat>) -> Vec<ExportFile> {
        let pref = DataPrefs::load(&self.ctx.data_dir).format;
        let format = if supported.contains(&pref) { pref } else { DownloadFormat::Original };
        let items: Vec<(Track, String, bool)> = track_ids
            .into_iter()
            .filter_map(|id| self.downloads.item(id))
            .filter(|i| i.state == crate::downloads::DownloadState::Completed)
            .filter_map(|i| i.path.clone().map(|p| (i.track, p, i.lossless)))
            .collect();
        plan(&items, folders, format)
    }

    pub async fn tag_export(self: Arc<Self>, path: String, track_id: String) -> Result<bool> {
        run(async move { self.tag_file(path, track_id, false).await }).await
    }

    pub async fn tag_converted(self: Arc<Self>, path: String, track_id: String) -> Result<bool> {
        run(async move { self.tag_file(path, track_id, true).await }).await
    }
}

impl MonoCore {
    async fn tag_file(&self, path: String, track_id: String, need_cover: bool) -> Result<bool> {
        let Some(item) = self.downloads.item(track_id) else { return Ok(false) };
        let size = DataPrefs::load(&self.ctx.data_dir).cover();
        let mut cover = None;
        if let Some(url) = item.track.artwork.as_deref().map(|a| sized_cover(a, size)) {
            if let Ok(res) = self.ctx.http.get(&url).send().await {
                if res.status().is_success() {
                    cover = res.bytes().await.ok().map(|b| b.to_vec()).filter(|b| !b.is_empty());
                }
            }
        }
        if cover.is_none() {
            cover = item.track.artwork.clone().and_then(|u| self.downloads.artwork_path(u)).and_then(|p| std::fs::read(p).ok());
        }
        if need_cover && cover.is_none() && item.track.artwork.is_some() {
            return Ok(false);
        }
        let tags = tag_set(&item.track, cover);
        tokio::task::spawn_blocking(move || write_tags(Path::new(&path), &tags))
            .await
            .map_err(|e| CoreError::Internal(e.to_string()))?
            .map_err(|e| CoreError::Internal(e.to_string()))
    }
}

#[cfg(test)]
mod tests {
    use super::*;

    fn track(n: i32, title: &str) -> Track {
        Track {
            id: n.to_string(),
            title: title.into(),
            artists: vec![ArtistRef { id: "1".into(), name: "AC/DC".into() }],
            album_id: Some("9".into()),
            album_title: Some("Back: In Black".into()),
            artwork: None,
            duration_ms: 0,
            explicit: false,
            track_number: Some(n),
            disc_number: None,
            playable: true,
            isrc: None,
            release_date: None,
        }
    }

    #[test]
    fn web_templates() {
        let t = track(3, "Hells  Bells?");
        let tokens = track_tokens(&t);
        assert_eq!(format_template(FILENAME_TEMPLATE, &tokens, false), "03 - AC_DC - Hells Bells_");
        assert_eq!(format_template(FOLDER_TEMPLATE, &tokens, true), "Back_ In Black - AC_DC");
        assert_eq!(format_template("{artist}/../{album}/{nope}", &tokens, true), "AC_DC/Back_ In Black/{nope}");
    }

    #[test]
    fn plan_formats_and_dedupes() {
        let items = vec![
            (track(1, "A"), "/d/1.flac".to_string(), true),
            (track(1, "A"), "/d/2.flac".to_string(), true),
            (track(2, "B"), "/d/3.m4a".to_string(), false),
        ];
        let p = plan(&items, true, DownloadFormat::Alac);
        assert_eq!(p[0].name, "01 - AC_DC - A.m4a");
        assert_eq!(p[1].name, "01 - AC_DC - A (2).m4a");
        assert_eq!((p[2].name.as_str(), p[2].format), ("02 - AC_DC - B.m4a", DownloadFormat::Original));
        assert_eq!(p[0].folder, "Back_ In Black - AC_DC");
        let single = plan(&items[..1], false, DownloadFormat::Original);
        assert_eq!((single[0].folder.as_str(), single[0].name.as_str()), ("", "01 - AC_DC - A.flac"));
    }

    #[test]
    fn cover_urls_resize() {
        assert_eq!(sized_cover("https://resources.tidal.com/images/a/b/320x320.jpg", 1280), "https://resources.tidal.com/images/a/b/1280x1280.jpg");
        assert_eq!(sized_cover("https://example.com/x.jpg", 640), "https://example.com/x.jpg");
    }
}
