use std::collections::HashMap;
use std::sync::{LazyLock, Mutex};

use regex::Regex;

use crate::models::Track;

static ALBUMS: LazyLock<Mutex<HashMap<String, (String, String)>>> = LazyLock::new(Default::default);
static ARTISTS: LazyLock<Mutex<HashMap<String, String>>> = LazyLock::new(Default::default);
static TRACKS: LazyLock<Mutex<HashMap<String, Known>>> = LazyLock::new(Default::default);

const MAX_LENGTH_GAP_MS: i64 = 3000;

/// What a library says about a song whose id the catalog no longer has.
#[derive(Clone, Debug, PartialEq)]
pub struct Known {
    pub title: String,
    pub artist: String,
    isrc: String,
    duration_ms: i64,
    explicit: bool,
}

pub fn is_legacy_id(id: &str) -> bool {
    !id.is_empty() && id.len() <= 12 && id.bytes().all(|b| b.is_ascii_digit())
}

pub fn note_album(id: &str, title: &str, artist: &str) {
    if is_legacy_id(id) && !title.is_empty() {
        let mut m = ALBUMS.lock().unwrap_or_else(|e| e.into_inner());
        if m.len() < 50_000 {
            m.insert(id.to_string(), (title.to_string(), artist.to_string()));
        }
    }
}

pub fn note_artist(id: &str, name: &str) {
    if is_legacy_id(id) && !name.is_empty() {
        let mut m = ARTISTS.lock().unwrap_or_else(|e| e.into_inner());
        if m.len() < 50_000 {
            m.insert(id.to_string(), name.to_string());
        }
    }
}

pub fn note_track(t: &Track) {
    // The old catalog had no ids this short.
    if is_legacy_id(&t.id) && t.id.len() > 3 && !t.title.is_empty() && t.playable {
        let known = Known { title: t.title.clone(), artist: t.first_artist(), isrc: isrc_key(t.isrc.as_deref()), duration_ms: t.duration_ms, explicit: t.explicit };
        let mut m = TRACKS.lock().unwrap_or_else(|e| e.into_inner());
        if m.len() < 50_000 {
            m.insert(t.id.clone(), known);
        }
    }
}

pub fn track_hint(id: &str) -> Option<Known> {
    TRACKS.lock().unwrap_or_else(|e| e.into_inner()).get(id).cloned()
}

fn isrc_key(s: Option<&str>) -> String {
    s.unwrap_or_default().chars().filter(char::is_ascii_alphanumeric).map(|c| c.to_ascii_uppercase()).collect()
}

/// Letters and digits only, without the guests some catalogs put in the title.
fn title_key(s: &str) -> String {
    static GUESTS: LazyLock<Regex> = LazyLock::new(|| Regex::new(r"(?i)[(\[]\s*(?:feat|ft|featuring)\b[^)\]]*[)\]]|\s(?:feat|ft)\.[^()\[\]]*").unwrap());
    letters(&GUESTS.replace_all(s, " "))
}

fn letters(s: &str) -> String {
    s.to_lowercase().chars().filter(|c| c.is_alphanumeric()).collect()
}

/// The catalog's current copy of a song. Another song is worse than none, so it
/// must have the same ISRC, or the same title, artist and length.
pub fn current_copy<'a>(old: &Known, found: &'a [Track]) -> Option<&'a Track> {
    let usable = || found.iter().filter(|t| t.playable && !is_legacy_id(&t.id));
    let gap = |t: &Track| if old.duration_ms > 0 && t.duration_ms > 0 { (t.duration_ms - old.duration_ms).abs() } else { 0 };
    let same_isrc = usable().filter(|t| !old.isrc.is_empty() && isrc_key(t.isrc.as_deref()) == old.isrc).min_by_key(|t| (t.explicit != old.explicit, gap(t)));
    same_isrc.or_else(|| {
        let (title, artist) = (title_key(&old.title), letters(&old.artist));
        usable()
            .filter(|t| !title.is_empty() && !artist.is_empty() && title_key(&t.title) == title && t.artists.iter().any(|a| letters(&a.name) == artist))
            .filter(|t| gap(t) <= MAX_LENGTH_GAP_MS)
            .min_by_key(|t| (t.explicit != old.explicit, gap(t)))
    })
}

pub fn album_hint(id: &str) -> Option<(String, String)> {
    ALBUMS.lock().unwrap_or_else(|e| e.into_inner()).get(id).cloned()
}

pub fn artist_hint(id: &str) -> Option<String> {
    ARTISTS.lock().unwrap_or_else(|e| e.into_inner()).get(id).cloned()
}

pub fn norm(s: &str) -> String {
    s.to_lowercase().split_whitespace().collect::<Vec<_>>().join(" ")
}

pub fn loose(s: &str) -> String {
    let mut out = String::new();
    let mut depth = 0u32;
    for c in s.to_lowercase().chars() {
        match c {
            '(' | '[' => depth += 1,
            ')' | ']' => depth = depth.saturating_sub(1),
            'º' | '°' | 'ª' => {}
            c if depth == 0 && c.is_alphanumeric() => out.push(c),
            _ => {}
        }
    }
    out
}

pub fn duration_secs(v: &serde_json::Value) -> f64 {
    match v {
        serde_json::Value::Number(n) => n.as_f64().filter(|d| d.is_finite() && *d > 0.0).unwrap_or(0.0),
        serde_json::Value::String(s) => parse_duration(s),
        _ => 0.0,
    }
}

fn parse_duration(s: &str) -> f64 {
    let s = s.trim();
    if let Ok(n) = s.parse::<f64>() {
        return if n.is_finite() && n > 0.0 { n } else { 0.0 };
    }
    let up = s.to_ascii_uppercase();
    if let Some(rest) = up.strip_prefix('P') {
        let (days, time) = rest.split_once('T').unwrap_or((rest, ""));
        let mut total = 0.0;
        let mut num = String::new();
        for (part, units) in [(days, &[('D', 86400.0)][..]), (time, &[('H', 3600.0), ('M', 60.0), ('S', 1.0)][..])] {
            for c in part.chars() {
                if c.is_ascii_digit() || c == '.' {
                    num.push(c);
                } else if let Some((_, mul)) = units.iter().find(|(u, _)| *u == c) {
                    total += num.parse::<f64>().unwrap_or(0.0) * mul;
                    num.clear();
                } else {
                    return 0.0;
                }
            }
            if !num.is_empty() {
                return 0.0;
            }
        }
        return total;
    }
    let parts: Vec<&str> = s.split(':').collect();
    if (2..=3).contains(&parts.len()) {
        let mut total = 0.0;
        for p in parts {
            match p.parse::<f64>() {
                Ok(n) if n >= 0.0 => total = total * 60.0 + n,
                _ => return 0.0,
            }
        }
        return total;
    }
    0.0
}

#[cfg(test)]
mod tests {
    use super::*;
    use serde_json::json;

    #[test]
    fn parses_durations() {
        assert_eq!(duration_secs(&json!("PT3M47S")), 227.0);
        assert_eq!(duration_secs(&json!("PT1H2M3S")), 3723.0);
        assert_eq!(duration_secs(&json!("pt4m55s")), 295.0);
        assert_eq!(duration_secs(&json!("4:08")), 248.0);
        assert_eq!(duration_secs(&json!("237")), 237.0);
        assert_eq!(duration_secs(&json!(237)), 237.0);
        assert_eq!(duration_secs(&json!("x")), 0.0);
        assert_eq!(duration_secs(&json!(null)), 0.0);
    }

    fn song(id: &str, title: &str, artist: &str, secs: i64, isrc: &str) -> Track {
        crate::catalog::parse_track(json!({"id": id, "title": title, "artists": [{"id": "9", "name": artist}], "duration": secs * 1000, "isrc": isrc}).as_object().unwrap()).unwrap()
    }

    #[test]
    fn finds_the_current_copy_of_an_old_song() {
        note_track(&song("77640617", "Stay (feat. X)", "The Band", 200, ""));
        note_track(&song("158480925994713088", "Stay", "The Band", 200, ""));
        assert_eq!(track_hint("158480925994713088"), None);
        let old = track_hint("77640617").unwrap();
        let good = song("158480925994713088", "Stay", "the band", 202, "");
        let others = [song("158480925994713081", "Stay (Remix)", "The Band", 200, ""), song("158480925994713082", "Stay", "Other", 200, ""), song("158480925994713083", "Stay", "The Band", 260, "")];
        assert_eq!(current_copy(&old, &others), None);
        assert_eq!(current_copy(&old, &[&others[..], &[good.clone()]].concat()).map(|t| &t.id), Some(&good.id));

        note_track(&song("17953419", "Old name", "Someone", 180, "US-ABC-12-34567"));
        let old = track_hint("17953419").unwrap();
        let renamed = song("158480925994713084", "New name", "Someone", 180, "USABC1234567");
        assert_eq!(current_copy(&old, &[others[1].clone(), renamed.clone()]).map(|t| &t.id), Some(&renamed.id));
    }

    #[test]
    fn legacy_ids() {
        assert!(is_legacy_id("17953419"));
        assert!(!is_legacy_id("158480925994713088"));
        assert!(!is_legacy_id("x:abc"));
    }

    #[test]
    fn loose_titles() {
        assert_eq!(loose("7800 Fahrenheit"), loose("7800º Fahrenheit"));
        assert_eq!(loose("Chariots Of Fire (Original Motion Picture Soundtrack)"), loose("Chariots of Fire (Original Motion Picture Score) [2019 Remaster]"));
        assert_ne!(loose("Abbey Road"), loose("Let It Be"));
    }
}
