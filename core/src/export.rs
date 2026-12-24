use crate::data::{DataPrefs, DownloadFormat};
use crate::error::{CoreError, Result};
use crate::models::*;
use crate::rt::{run, run_ok};
use crate::tags::{image_mime, write_tags, Cover, TagSet};
use crate::MonoCore;
use futures::StreamExt;
use regex::Regex;
use std::collections::{HashMap, HashSet};
use std::path::Path;
use std::sync::{Arc, LazyLock};
use std::time::Duration;

pub(crate) const FILENAME_TEMPLATE: &str = "{trackNumber} - {artist} - {title}";
pub(crate) const FOLDER_TEMPLATE: &str = "{albumTitle} - {albumArtist}";
const MAX_SEGMENT: usize = 200;
const ALBUM_WAIT: Duration = Duration::from_secs(10);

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
    let year = t.release_date.as_deref().and_then(|d| d.get(..4)).filter(|y| y.bytes().all(|b| b.is_ascii_digit()));
    m.insert("year", year.unwrap_or("Unknown").into());
    m
}

fn segment(v: &str) -> String {
    let s = sanitize(v, "");
    let mut end = s.len().min(MAX_SEGMENT);
    while !s.is_char_boundary(end) {
        end -= 1;
    }
    s[..end].trim().to_string()
}

fn segments(template: &str, tokens: &HashMap<&str, String>) -> Vec<String> {
    format_template(template, tokens, true).split('/').map(segment).filter(|s| !s.is_empty()).collect()
}

fn target(folder: &str, filename: &str, tokens: &HashMap<&str, String>, folders: bool) -> (String, String) {
    let mut name = segments(filename, tokens);
    let stem = name.pop().unwrap_or_else(|| segment(&format_template(FILENAME_TEMPLATE, tokens, false)));
    if !folders {
        return (String::new(), stem);
    }
    let mut dirs = segments(folder, tokens);
    dirs.append(&mut name);
    (dirs.join("/"), stem)
}

fn extension(format: DownloadFormat, source: &str) -> String {
    match format {
        DownloadFormat::Alac | DownloadFormat::Aac => "m4a".into(),
        DownloadFormat::Opus | DownloadFormat::Opus192 | DownloadFormat::Opus160 => "opus".into(),
        DownloadFormat::Original => Path::new(source).extension().and_then(|e| e.to_str()).unwrap_or("flac").to_string(),
    }
}

pub(crate) fn plan(items: &[(Track, String, bool)], folders: bool, format: DownloadFormat, prefs: &DataPrefs) -> Vec<ExportFile> {
    let mut used: HashSet<String> = HashSet::new();
    items
        .iter()
        .map(|(t, source, lossless)| {
            let tokens = track_tokens(t);
            let format = if *lossless && source.ends_with(".flac") { format } else { DownloadFormat::Original };
            let (folder, stem) = target(prefs.folder_template(), prefs.filename_template(), &tokens, folders);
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

fn tag_set(t: &Track, album: Option<&AlbumPage>, cover: Option<Vec<u8>>) -> TagSet {
    let release = album.map(|p| &p.album);
    let text = |v: Option<&String>| v.filter(|s| !s.trim().is_empty()).cloned();
    let album_artist = release.map(|a| a.artists.iter().map(|a| a.name.as_str()).filter(|n| !n.is_empty()).collect::<Vec<_>>().join(", ")).filter(|s| !s.is_empty());
    let found = album.and_then(|p| p.tracks.iter().find(|x| x.id == t.id));
    let single_disc = album.is_some_and(|p| p.tracks.iter().all(|x| x.disc_number.unwrap_or(1) <= 1));
    TagSet {
        title: t.title.clone(),
        artists: t.artists.iter().map(|a| a.name.clone()).collect(),
        album: text(t.album_title.as_ref()).or_else(|| text(release.map(|a| &a.title))),
        album_artist: album_artist.or_else(|| t.artists.first().map(|a| a.name.clone())),
        track_number: t.track_number.or(found.and_then(|x| x.track_number)),
        track_total: album.filter(|_| single_disc).map(|p| p.tracks.len() as i32),
        disc_number: t.disc_number.or(found.and_then(|x| x.disc_number)),
        date: text(release.and_then(|a| a.release_date.as_ref())).or_else(|| text(t.release_date.as_ref())),
        isrc: text(t.isrc.as_ref()).or_else(|| text(found.and_then(|x| x.isrc.as_ref()))),
        label: text(release.and_then(|a| a.label.as_ref())),
        copyright: text(album.and_then(|p| p.copyright.as_ref())),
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
    pub async fn export_plan(self: Arc<Self>, track_ids: Vec<String>, folders: bool, supported: Vec<DownloadFormat>) -> Vec<ExportFile> {
        run_ok(async move { self.plan_export(track_ids, folders, supported).await }).await
    }

    pub fn export_example(&self) -> String {
        let prefs = DataPrefs::load(&self.ctx.data_dir);
        let tokens: HashMap<&str, String> = [
            ("discNumber", "1"),
            ("trackNumber", "03"),
            ("artist", "Artist"),
            ("title", "Title"),
            ("album", "Album"),
            ("albumArtist", "Artist"),
            ("albumTitle", "Album"),
            ("year", "2024"),
        ]
        .into_iter()
        .map(|(k, v)| (k, v.to_string()))
        .collect();
        let (folder, stem) = target(prefs.folder_template(), prefs.filename_template(), &tokens, true);
        if folder.is_empty() { stem } else { format!("{folder}/{stem}") }
    }

    pub async fn tag_export(self: Arc<Self>, path: String, track_id: String) -> Result<bool> {
        run(async move { self.tag_file(path, track_id, false).await }).await
    }

    pub async fn tag_converted(self: Arc<Self>, path: String, track_id: String) -> Result<bool> {
        run(async move { self.tag_file(path, track_id, true).await }).await
    }
}

impl MonoCore {
    async fn plan_export(&self, track_ids: Vec<String>, folders: bool, supported: Vec<DownloadFormat>) -> Vec<ExportFile> {
        let prefs = DataPrefs::load(&self.ctx.data_dir);
        let format = if supported.contains(&prefs.format) { prefs.format } else { DownloadFormat::Original };
        let mut items: Vec<(Track, String, bool)> = track_ids
            .into_iter()
            .filter_map(|id| self.downloads.item(id))
            .filter(|i| i.state == crate::downloads::DownloadState::Completed)
            .filter_map(|i| i.path.clone().map(|p| (i.track, p, i.lossless)))
            .collect();
        if folders && [prefs.folder_template(), prefs.filename_template()].iter().any(|t| t.contains("{year}")) {
            self.use_album_dates(&mut items).await;
        }
        plan(&items, folders, format, &prefs)
    }

    async fn use_album_dates(&self, items: &mut [(Track, String, bool)]) {
        let mut dates: HashMap<String, String> =
            self.library.get().albums.iter().filter_map(|a| Some((a.album.id.clone(), a.album.release_date.clone()?))).collect();
        let missing: HashSet<String> = items.iter().filter_map(|(t, ..)| t.album_id.clone()).filter(|id| !dates.contains_key(id)).collect();
        let found: Vec<_> = futures::stream::iter(missing)
            .map(|id| async move {
                let page = tokio::time::timeout(ALBUM_WAIT, self.catalog.album_inner(&id)).await.ok()?.ok()?;
                Some((id, page.album.release_date?))
            })
            .buffer_unordered(6)
            .collect()
            .await;
        dates.extend(found.into_iter().flatten());
        for (t, ..) in items {
            if let Some(d) = t.album_id.as_ref().and_then(|id| dates.get(id)) {
                t.release_date = Some(d.clone());
            }
        }
    }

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
        let album = match item.track.album_id.as_deref() {
            Some(id) => tokio::time::timeout(ALBUM_WAIT, self.catalog.album_inner(id)).await.ok().and_then(|p| p.ok()),
            None => None,
        };
        let tags = tag_set(&item.track, album.as_ref(), cover);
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
        let p = plan(&items, true, DownloadFormat::Alac, &DataPrefs::default());
        assert_eq!(p[0].name, "01 - AC_DC - A.m4a");
        assert_eq!(p[1].name, "01 - AC_DC - A (2).m4a");
        assert_eq!((p[2].name.as_str(), p[2].format), ("02 - AC_DC - B.m4a", DownloadFormat::Original));
        assert_eq!(p[0].folder, "Back_ In Black - AC_DC");
        let single = plan(&items[..1], false, DownloadFormat::Original, &DataPrefs::default());
        assert_eq!((single[0].folder.as_str(), single[0].name.as_str()), ("", "01 - AC_DC - A.flac"));
    }

    #[test]
    fn tags_use_the_album() {
        let t = track(3, "Hells Bells");
        let bare = tag_set(&t, None, None);
        assert_eq!((bare.album_artist.as_deref(), bare.date), (Some("AC/DC"), None));
        let album = Album {
            id: "9".into(),
            title: "Back: In Black".into(),
            artists: vec![ArtistRef { id: "1".into(), name: "AC/DC".into() }, ArtistRef { id: "2".into(), name: "Guest".into() }],
            artwork: None,
            release_date: Some("1980-07-25".into()),
            release_type: None,
            explicit: false,
            label: Some("Label".into()),
            track_count: None,
        };
        let other = Track { isrc: Some("USX".into()), ..t.clone() };
        let page = AlbumPage { album, tracks: vec![other, track(4, "Other")], copyright: Some("(P) 1980".into()) };
        let full = tag_set(&t, Some(&page), None);
        assert_eq!(full.album_artist.as_deref(), Some("AC/DC, Guest"));
        assert_eq!((full.date.as_deref(), full.track_total, full.isrc.as_deref()), (Some("1980-07-25"), Some(2), Some("USX")));
        assert_eq!((full.label.as_deref(), full.copyright.as_deref()), (Some("Label"), Some("(P) 1980")));
    }

    #[test]
    fn custom_templates() {
        let mut t = track(3, "Hells Bells");
        t.release_date = Some("1980-07-25".into());
        let run = |folder: &str, name: &str, folders: bool| {
            let prefs = DataPrefs { folder_template: Some(folder.into()), filename_template: Some(name.into()), ..Default::default() };
            let f = plan(&[(t.clone(), "/d/1.flac".into(), true)], folders, DownloadFormat::Original, &prefs).remove(0);
            (f.folder, f.name)
        };
        let is = |a: &str, b: &str| (a.to_string(), b.to_string());
        assert_eq!(run("{albumArtist}/{year} {albumTitle}", "{title}", true), is("AC_DC/1980 Back_ In Black", "Hells Bells.flac"));
        assert_eq!(run("{artist}", "CD{discNumber}/{trackNumber}. {title}", true), is("AC_DC/CD1", "03. Hells Bells.flac"));
        assert_eq!(run("{artist}", "CD{discNumber}/{trackNumber}. {title}", false), is("", "03. Hells Bells.flac"));
        assert_eq!(run("../a:b/..", "../..", true), is("a_b", "03 - AC_DC - Hells Bells.flac"));
        assert_eq!(run("x", &"é".repeat(150), true).1.len(), MAX_SEGMENT + 5);
    }

    #[test]
    fn cover_urls_resize() {
        assert_eq!(sized_cover("https://resources.tidal.com/images/a/b/320x320.jpg", 1280), "https://resources.tidal.com/images/a/b/1280x1280.jpg");
        assert_eq!(sized_cover("https://example.com/x.jpg", 640), "https://example.com/x.jpg");
    }
}
