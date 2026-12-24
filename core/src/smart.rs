use crate::json::Obj;
use crate::library::{Library, LibraryState};
use crate::models::Track;
use crate::playlists::{Playlists, PlaylistsState, UserPlaylist};
use crate::rt::now_ms;
use crate::store::JsonFile;
use serde::{Deserialize, Serialize};
use serde_json::Value;
use std::cmp::Reverse;
use std::collections::HashMap;
use std::sync::{Arc, Mutex};
use std::time::{Duration, Instant};

const DAY_MS: i64 = 86_400_000;
const SKIP_BELOW: Duration = Duration::from_secs(5);
const NOISE_BELOW: Duration = Duration::from_secs(1);

const SORTS: [&str; 10] = [
    "recentlyLiked",
    "mostPlayed",
    "leastPlayed",
    "recentlyPlayed",
    "leastRecentlyPlayed",
    "newest",
    "oldest",
    "title",
    "artist",
    "random",
];

#[derive(Debug, Clone, PartialEq, Serialize, Deserialize, uniffi::Record)]
pub struct SmartRule {
    pub field: String,
    pub op: String,
    pub value: String,
}

#[derive(Debug, Clone, PartialEq, Serialize, Deserialize, uniffi::Record)]
pub struct SmartRules {
    #[serde(rename = "match")]
    pub mode: String,
    pub rules: Vec<SmartRule>,
    pub sort: String,
    #[serde(default)]
    #[uniffi(default = None)]
    pub limit: Option<u32>,
}

#[derive(Clone, Copy, PartialEq)]
enum Kind {
    Flag,
    Text,
    Number,
    Date,
}

fn kind_of(field: &str) -> Option<Kind> {
    Some(match field {
        "liked" => Kind::Flag,
        "artist" | "album" | "title" => Kind::Text,
        "year" | "playCount" | "skipCount" => Kind::Number,
        "likedAt" | "lastPlayed" | "lastSkipped" => Kind::Date,
        _ => return None,
    })
}

fn ops_of(kind: Kind) -> &'static [&'static str] {
    match kind {
        Kind::Flag => &["is"],
        Kind::Text => &["contains", "notContains", "is", "isNot"],
        Kind::Number => &["atLeast", "atMost", "is"],
        Kind::Date => &["inLast", "notInLast"],
    }
}

fn number(value: &str) -> Option<f64> {
    value.trim().parse::<f64>().ok().filter(|n| n.is_finite() && *n >= 0.0)
}

fn rule_ok(rule: &SmartRule) -> bool {
    let Some(kind) = kind_of(&rule.field) else { return false };
    let complete = match kind {
        Kind::Number | Kind::Date => number(&rule.value).is_some(),
        _ => !rule.value.trim().is_empty(),
    };
    complete && ops_of(kind).contains(&rule.op.as_str())
}

pub(crate) fn parse_rules(o: &Obj) -> Option<SmartRules> {
    serde_json::from_value(Value::Object(o.clone())).ok()
}

#[uniffi::export]
pub fn smart_fields() -> Vec<String> {
    ["liked", "artist", "album", "title", "year", "playCount", "skipCount", "likedAt", "lastPlayed", "lastSkipped"].map(String::from).to_vec()
}

#[uniffi::export]
pub fn smart_sorts() -> Vec<String> {
    SORTS.map(String::from).to_vec()
}

#[uniffi::export]
pub fn smart_ops(field: String) -> Vec<String> {
    kind_of(&field).map(|k| ops_of(k).iter().map(|s| s.to_string()).collect()).unwrap_or_default()
}

#[uniffi::export]
pub fn smart_new_rule(field: String) -> SmartRule {
    let kind = kind_of(&field).unwrap_or(Kind::Text);
    let value = match kind {
        _ if field == "year" => "",
        Kind::Flag => "true",
        Kind::Text => "",
        Kind::Number => "1",
        Kind::Date => "30",
    };
    SmartRule { op: ops_of(kind)[0].into(), value: value.into(), field }
}

#[uniffi::export]
pub fn smart_supported(rules: &SmartRules) -> bool {
    (rules.mode == "all" || rules.mode == "any") && SORTS.contains(&rules.sort.as_str()) && rules.rules.iter().all(rule_ok)
}

#[derive(Debug, Clone, Default, PartialEq, Serialize, Deserialize)]
#[serde(rename_all = "camelCase", default)]
struct Signal {
    play_count: u32,
    skip_count: u32,
    last_played: i64,
    last_skipped: i64,
}

type Signals = HashMap<String, Signal>;

#[derive(Debug, Clone)]
struct Candidate {
    track: Track,
    liked_at: i64,
    played_at: i64,
    skipped_at: i64,
    plays: u32,
    skips: u32,
}

fn year_of(t: &Track) -> u32 {
    t.release_date.as_deref().and_then(|d| d.get(..4)).and_then(|y| y.parse().ok()).unwrap_or(0)
}

fn normal(s: &str) -> String {
    s.trim().to_lowercase()
}

fn matches_text(values: &[&str], op: &str, wanted: &str) -> bool {
    let wanted = normal(wanted);
    let mut list = values.iter().map(|v| normal(v));
    match op {
        "contains" => list.any(|t| t.contains(&wanted)),
        "notContains" => !list.any(|t| t.contains(&wanted)),
        _ => list.any(|t| t == wanted) == (op == "is"),
    }
}

fn matches_number(actual: u32, op: &str, wanted: f64) -> bool {
    let actual = f64::from(actual);
    match op {
        "atLeast" => actual >= wanted,
        "atMost" => actual <= wanted,
        _ => actual == wanted,
    }
}

fn matches(c: &Candidate, r: &SmartRule, now: i64) -> bool {
    let n = number(&r.value).unwrap_or(0.0);
    let recent = |at: i64| (at > 0 && at as f64 >= now as f64 - n * DAY_MS as f64) == (r.op == "inLast");
    match r.field.as_str() {
        "liked" => (c.liked_at > 0) == (r.value == "true"),
        "year" => {
            let year = year_of(&c.track);
            year > 0 && matches_number(year, &r.op, n)
        }
        "playCount" => matches_number(c.plays, &r.op, n),
        "skipCount" => matches_number(c.skips, &r.op, n),
        "likedAt" => recent(c.liked_at),
        "lastPlayed" => recent(c.played_at),
        "lastSkipped" => recent(c.skipped_at),
        "artist" => matches_text(&c.track.artists.iter().map(|a| a.name.as_str()).collect::<Vec<_>>(), &r.op, &r.value),
        "album" => matches_text(&[c.track.album_title.as_deref().unwrap_or("")], &r.op, &r.value),
        _ => matches_text(&[&c.track.title], &r.op, &r.value),
    }
}

fn shuffle_key(id: &str, day: i64) -> u32 {
    let mut hash = 2_166_136_261u32 ^ day as u32;
    for c in id.encode_utf16() {
        hash = (hash ^ u32::from(c)).wrapping_mul(16_777_619);
    }
    hash = (hash ^ (hash >> 15)).wrapping_mul(2_246_822_519);
    hash ^ (hash >> 13)
}

fn evaluate(rules: &SmartRules, mut list: Vec<Candidate>, now: i64) -> Vec<Track> {
    list.retain(|c| {
        let mut hits = rules.rules.iter().map(|r| matches(c, r, now));
        rules.rules.is_empty() || if rules.mode == "any" { hits.any(|h| h) } else { hits.all(|h| h) }
    });
    match rules.sort.as_str() {
        "mostPlayed" => list.sort_by_key(|c| Reverse(c.plays)),
        "leastPlayed" => list.sort_by_key(|c| c.plays),
        "recentlyPlayed" => list.sort_by_key(|c| Reverse(c.played_at)),
        "leastRecentlyPlayed" => list.sort_by_key(|c| c.played_at),
        "newest" => list.sort_by_key(|c| Reverse(year_of(&c.track))),
        "oldest" => list.sort_by_key(|c| Some(year_of(&c.track)).filter(|y| *y > 0).unwrap_or(u32::MAX)),
        "title" => list.sort_by_cached_key(|c| normal(&c.track.title)),
        "artist" => list.sort_by_cached_key(|c| normal(c.track.artists.first().map_or("", |a| &a.name))),
        "random" => {
            let day = now.div_euclid(DAY_MS);
            list.sort_by_cached_key(|c| shuffle_key(&c.track.id, day))
        }
        _ => list.sort_by_key(|c| Reverse(c.liked_at)),
    }
    if let Some(n) = rules.limit.filter(|n| *n > 0) {
        list.truncate(n as usize);
    }
    list.into_iter().map(|c| c.track).collect()
}

fn candidates(library: &LibraryState, playlists: &PlaylistsState, signals: &Signals) -> Vec<Candidate> {
    fn slot(out: &mut Vec<Candidate>, at: &mut HashMap<String, usize>, signals: &Signals, track: &Track) -> Option<usize> {
        if crate::podcasts::is_episode_id(&track.id) {
            return None;
        }
        if let Some(i) = at.get(&track.id) {
            let known = &mut out[*i].track.release_date;
            if known.is_none() {
                known.clone_from(&track.release_date);
            }
            return Some(*i);
        }
        let s = signals.get(&track.id).cloned().unwrap_or_default();
        at.insert(track.id.clone(), out.len());
        out.push(Candidate {
            track: track.clone(),
            liked_at: 0,
            played_at: s.last_played,
            skipped_at: s.last_skipped,
            plays: s.play_count.saturating_sub(s.skip_count),
            skips: s.skip_count,
        });
        Some(out.len() - 1)
    }
    let mut out = Vec::new();
    let mut at = HashMap::new();
    for l in &library.liked {
        if let Some(i) = slot(&mut out, &mut at, signals, &l.track) {
            out[i].liked_at = if l.at > 0 { l.at } else { 1 };
        }
    }
    for t in playlists.playlists.iter().filter(|p| p.smart.is_none()).flat_map(|p| &p.tracks) {
        slot(&mut out, &mut at, signals, &t.track);
    }
    for h in &library.history {
        if let Some(i) = slot(&mut out, &mut at, signals, &h.track) {
            out[i].played_at = out[i].played_at.max(h.at);
        }
    }
    let mut dates: HashMap<String, String> =
        library.albums.iter().filter_map(|a| Some((a.album.id.clone(), a.album.release_date.clone()?))).collect();
    for c in &out {
        if let (Some(id), Some(d)) = (&c.track.album_id, &c.track.release_date) {
            dates.entry(id.clone()).or_insert_with(|| d.clone());
        }
    }
    for c in out.iter_mut().filter(|c| c.track.release_date.is_none()) {
        c.track.release_date = c.track.album_id.as_ref().and_then(|id| dates.get(id)).cloned();
    }
    out
}

struct Play {
    track_id: String,
    session: String,
    listened: Duration,
    since: Option<Instant>,
}

impl Play {
    fn total(&self) -> Duration {
        self.listened + self.since.map_or(Duration::ZERO, |s| s.elapsed())
    }
}

fn record(signals: &mut Signals, id: &str, skipped: bool, now: i64) {
    let s = signals.entry(id.to_string()).or_default();
    s.play_count += 1;
    s.last_played = now;
    if skipped {
        s.skip_count += 1;
        s.last_skipped = now;
    }
}

#[derive(uniffi::Object)]
pub struct SmartPlaylists {
    signals: JsonFile<Signals>,
    play: Mutex<Option<Play>>,
    library: Arc<Library>,
    playlists: Arc<Playlists>,
}

impl SmartPlaylists {
    pub fn new(path: std::path::PathBuf, library: Arc<Library>, playlists: Arc<Playlists>) -> Self {
        SmartPlaylists { signals: JsonFile::load(path), play: Mutex::new(None), library, playlists }
    }

    pub(crate) fn clear(&self) {
        self.signals.set(Signals::default());
    }

    fn tracks(&self, rules: &SmartRules) -> Vec<Track> {
        let list = self.signals.read(|s| candidates(&self.library.get(), &self.playlists.get(), s));
        evaluate(rules, list, now_ms())
    }

    fn close(&self, play: Play, skipped: bool) {
        let skipped = skipped || play.total() < SKIP_BELOW;
        self.signals.update(|s| {
            record(s, &play.track_id, skipped, now_ms());
            true
        });
    }
}

#[uniffi::export]
impl SmartPlaylists {
    pub fn playback(&self, track: Option<Track>, session: String, playing: bool) {
        let mut guard = self.play.lock().unwrap();
        let track = track.filter(|t| !crate::podcasts::is_episode_id(&t.id));
        if let Some(old) = guard.take_if(|p| track.is_none() || p.session != session) {
            self.close(old, track.is_some());
        }
        let Some(track) = track else { return };
        if guard.is_none() && !playing {
            return;
        }
        let play = guard.get_or_insert_with(|| Play { track_id: track.id, session, listened: Duration::ZERO, since: None });
        match (playing, play.since) {
            (true, None) => play.since = Some(Instant::now()),
            (false, Some(_)) => {
                play.listened = play.total();
                play.since = None;
            }
            _ => {}
        }
    }

    pub fn ended(&self) {
        if let Some(p) = self.play.lock().unwrap().take().filter(|p| p.total() >= NOISE_BELOW) {
            self.close(p, false);
        }
    }

    pub fn count(&self, rules: SmartRules) -> Option<u32> {
        smart_supported(&rules).then(|| self.tracks(&rules).len() as u32)
    }

    pub fn create(&self, name: String, rules: SmartRules) -> UserPlaylist {
        let tracks = self.tracks(&rules);
        self.playlists.add_smart(name, rules, tracks)
    }

    pub fn edit(&self, id: String, name: String, rules: SmartRules) {
        let tracks = self.tracks(&rules);
        self.playlists.edit_smart(&id, name, rules, tracks)
    }

    pub fn refresh(&self, id: String) {
        let Some(rules) = self.playlists.get().by_id(&id).and_then(|p| p.smart.clone()) else { return };
        if smart_supported(&rules) {
            let tracks = self.tracks(&rules);
            self.playlists.fill_smart(&id, &rules, tracks);
        }
    }
}

#[cfg(test)]
mod tests {
    use super::*;
    use crate::listener::TestListener;
    use crate::models::ArtistRef;

    const NOW: i64 = 1_800_000_000_000;

    fn track(id: &str) -> Track {
        serde_json::from_value(serde_json::json!({
            "id": id, "title": format!("Track {id}"), "artists": [{"id": "a", "name": "Artist"}],
            "albumId": "al", "albumTitle": "Album", "releaseDate": "2013-07-29"
        }))
        .unwrap()
    }

    fn item(id: &str) -> Candidate {
        Candidate { track: track(id), liked_at: 0, played_at: 0, skipped_at: 0, plays: 0, skips: 0 }
    }

    fn rule(field: &str, op: &str, value: &str) -> SmartRule {
        SmartRule { field: field.into(), op: op.into(), value: value.into() }
    }

    fn rules(list: &[(&str, &str, &str)], mode: &str, sort: &str) -> SmartRules {
        SmartRules { mode: mode.into(), rules: list.iter().map(|r| rule(r.0, r.1, r.2)).collect(), sort: sort.into(), limit: None }
    }

    fn run(r: &SmartRules, items: &[Candidate]) -> Vec<String> {
        evaluate(r, items.to_vec(), NOW).into_iter().map(|t| t.id).collect()
    }

    #[test]
    fn flags_and_counts_combine() {
        let items = [Candidate { liked_at: 5, ..item("1") }, Candidate { plays: 9, ..item("2") }, Candidate { liked_at: 5, plays: 9, ..item("3") }];
        let two = [("liked", "is", "true"), ("playCount", "atLeast", "5")];
        assert_eq!(run(&rules(&two, "all", "title"), &items), ["3"]);
        assert_eq!(run(&rules(&two, "any", "title"), &items), ["1", "2", "3"]);
        assert_eq!(run(&rules(&[("liked", "is", "false")], "all", "title"), &items), ["2"]);
    }

    #[test]
    fn never_played_is_not_recent() {
        let items = [item("1"), Candidate { played_at: NOW - DAY_MS, ..item("2") }, Candidate { played_at: NOW - 40 * DAY_MS, ..item("3") }];
        assert_eq!(run(&rules(&[("lastPlayed", "inLast", "30")], "all", "title"), &items), ["2"]);
        assert_eq!(run(&rules(&[("lastPlayed", "notInLast", "30")], "all", "title"), &items), ["1", "3"]);
    }

    #[test]
    fn text_checks_every_artist() {
        let mut first = item("1");
        first.track.artists.push(ArtistRef { id: "y".into(), name: "Sampha".into() });
        let items = [first, item("2")];
        assert_eq!(run(&rules(&[("artist", "is", " sampha")], "all", "title"), &items), ["1"]);
        assert_eq!(run(&rules(&[("artist", "notContains", "SAMP")], "all", "title"), &items), ["2"]);
    }

    #[test]
    fn unknown_years_never_match_and_sort_last() {
        let mut unknown = item("1");
        unknown.track.release_date = None;
        let items = [unknown, item("2")];
        assert_eq!(run(&rules(&[("year", "atMost", "2020")], "all", "title"), &items), ["2"]);
        assert_eq!(run(&rules(&[], "all", "oldest"), &items), ["2", "1"]);
    }

    #[test]
    fn limit_applies_after_sort_and_random_matches_web() {
        let items: Vec<Candidate> = (1..5).map(|i| Candidate { plays: i, ..item(&i.to_string()) }).collect();
        assert_eq!(run(&SmartRules { limit: Some(2), ..rules(&[], "all", "mostPlayed") }, &items), ["4", "3"]);
        assert_eq!(shuffle_key("abc123", 20_833), 1180928751);
    }

    #[test]
    fn newer_rules_are_unsupported_but_kept() {
        let raw = r#"{"match":"all","rules":[{"field":"mood","op":"is","value":"x"}],"sort":"title","limit":null}"#;
        let r = parse_rules(serde_json::from_str::<Value>(raw).unwrap().as_object().unwrap()).unwrap();
        assert!(!smart_supported(&r));
        assert_eq!(serde_json::to_string(&r).unwrap(), raw);
        assert!(!smart_supported(&rules(&[("year", "atLeast", "")], "all", "title")));
        assert!(smart_fields().into_iter().map(smart_new_rule).all(|r| ops_of(kind_of(&r.field).unwrap()).contains(&r.op.as_str())));
    }

    fn setup(name: &str) -> (Arc<Library>, Arc<Playlists>, SmartPlaylists) {
        let dir = std::env::temp_dir().join(format!("mono-smart-{name}-{}", uuid::Uuid::new_v4()));
        let l = Arc::new(TestListener::default());
        let library = Arc::new(Library::new(dir.join("library.json"), l.clone()));
        let playlists = Arc::new(Playlists::new(dir.join("playlists.json"), l));
        let smart = SmartPlaylists::new(dir.join("listening.json"), library.clone(), playlists.clone());
        (library, playlists, smart)
    }

    #[test]
    fn fills_from_library_and_ignores_manual_edits() {
        let (library, playlists, smart) = setup("fill");
        library.toggle_like(track("1"));
        let p = smart.create(" Likes ".into(), rules(&[("liked", "is", "true")], "all", "recentlyLiked"));
        assert_eq!((p.name.as_str(), p.tracks.len()), ("Likes", 1));
        library.toggle_like(track("2"));
        smart.refresh(p.id.clone());
        let now = playlists.get().by_id(&p.id).cloned().unwrap();
        assert_eq!(now.tracks.len(), 2);
        assert_eq!(now.updated_at, p.updated_at);
        assert_eq!(playlists.add_tracks(p.id.clone(), vec![track("9")]), 0);
        playlists.remove_track(p.id.clone(), "1".into(), 0);
        playlists.set_order(p.id.clone(), vec![]);
        assert_eq!(playlists.get().by_id(&p.id).unwrap().tracks.len(), 2);
        smart.edit(p.id.clone(), "None".into(), rules(&[("liked", "is", "false")], "all", "title"));
        let edited = playlists.get().by_id(&p.id).cloned().unwrap();
        assert!(edited.tracks.is_empty() && edited.updated_at > p.updated_at && edited.name == "None");
    }

    #[test]
    fn dates_come_from_the_same_album() {
        let (library, _, smart) = setup("dates");
        library.toggle_like(Track { release_date: None, ..track("1") });
        library.toggle_like(track("2"));
        assert_eq!(smart.count(rules(&[("year", "is", "2013")], "all", "title")), Some(2));
        assert_eq!(smart.count(rules(&[("year", "is", "")], "all", "title")), None);
    }

    #[test]
    fn plays_and_skips() {
        let (_, _, smart) = setup("plays");
        let get = |id: &str| smart.signals.read(|s| s.get(id).cloned().unwrap_or_default());
        let listen = |secs: u64| smart.play.lock().unwrap().as_mut().unwrap().listened = Duration::from_secs(secs);
        smart.playback(Some(track("1")), "a".into(), true);
        listen(60);
        smart.playback(Some(track("1")), "a".into(), false);
        smart.playback(Some(track("2")), "b".into(), true);
        assert_eq!((get("1").play_count, get("1").skip_count), (1, 1));
        listen(60);
        smart.ended();
        smart.ended();
        smart.playback(Some(track("2")), "b".into(), true);
        smart.ended();
        assert_eq!((get("2").play_count, get("2").skip_count), (1, 0));
        smart.playback(Some(track("2")), "b".into(), true);
        smart.playback(None, String::new(), false);
        assert_eq!((get("2").play_count, get("2").skip_count), (2, 1));
        smart.playback(Some(track("3")), "c".into(), false);
        smart.playback(Some(track("4")), "d".into(), false);
        assert_eq!(get("3").play_count, 0);
    }
}
