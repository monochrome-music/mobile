use std::collections::HashMap;
use std::sync::{LazyLock, Mutex};

static ALBUMS: LazyLock<Mutex<HashMap<String, (String, String)>>> = LazyLock::new(Default::default);
static ARTISTS: LazyLock<Mutex<HashMap<String, String>>> = LazyLock::new(Default::default);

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

pub fn album_hint(id: &str) -> Option<(String, String)> {
    ALBUMS.lock().unwrap_or_else(|e| e.into_inner()).get(id).cloned()
}

pub fn artist_hint(id: &str) -> Option<String> {
    ARTISTS.lock().unwrap_or_else(|e| e.into_inner()).get(id).cloned()
}

pub fn norm(s: &str) -> String {
    s.to_lowercase().split_whitespace().collect::<Vec<_>>().join(" ")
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

    #[test]
    fn legacy_ids() {
        assert!(is_legacy_id("17953419"));
        assert!(!is_legacy_id("158480925994713088"));
        assert!(!is_legacy_id("x:abc"));
    }
}
