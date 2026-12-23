use super::md5::md5_hex;
use crate::messages::CoreMessage;
use crate::models::Track;
use regex::Regex;
use serde::{Deserialize, Serialize};
use serde_json::{json, Map, Value};
use std::sync::LazyLock;

pub const LASTFM_KEY: &str = "85214f5abbc730e78770f27784b9bdf7";
pub const LASTFM_SECRET: &str = "2c2c37fd86739191860db810dd063292";
pub const LASTFM_API: &str = "https://ws.audioscrobbler.com/2.0/";
pub const LASTFM_AUTH: &str = "https://www.last.fm/api/auth/";
pub const LIBREFM_KEY: &str = "monochrome_music_app";
pub const LIBREFM_SECRET: &str = "monochrome_music_secret_2024";
pub const LIBREFM_API: &str = "https://libre.fm/2.0/";
pub const LIBREFM_AUTH: &str = "https://libre.fm/api/auth/";
pub const SONOSPHERE_KEY: &str = "a400b71e205c5820fb0ba32e3b3ba880";
pub const SONOSPHERE_SECRET: &str = "4f28c9d33bad60c398a997d67842efcc";
pub const SONOSPHERE_API: &str = "https://sonosphere.fm/2.0/";
pub const SONOSPHERE_AUTH: &str = "https://sonosphere.fm/api/auth";
pub const LISTENBRAINZ_API: &str = "https://api.listenbrainz.org";
const UNKNOWN_ARTIST: &str = "Unknown Artist";

static FEAT: LazyLock<Regex> = LazyLock::new(|| Regex::new(r"(?i)\s*[&]\s*|\s+feat\.?\s+|\s+ft\.?\s+|\s+featuring\s+|\s+with\s+|\s+x\s+").unwrap());
static TRAILING_V1: LazyLock<Regex> = LazyLock::new(|| Regex::new(r"/1/?$").unwrap());

#[derive(Debug, Clone, PartialEq, Serialize, Deserialize)]
pub struct Entry {
    pub artist: String,
    pub track: String,
    #[serde(default, skip_serializing_if = "Option::is_none")]
    pub album: Option<String>,
    #[serde(default, skip_serializing_if = "Option::is_none")]
    pub duration: Option<i64>,
    #[serde(default, skip_serializing_if = "Option::is_none")]
    pub track_number: Option<i32>,
    #[serde(default, skip_serializing_if = "Option::is_none")]
    pub isrc: Option<String>,
}

impl Entry {
    pub fn from_track(t: &Track) -> Self {
        let artist = t.artists.first().map(|a| a.name.trim().to_string()).filter(|s| !s.is_empty()).unwrap_or_else(|| UNKNOWN_ARTIST.into());
        Entry {
            artist,
            track: t.title.clone(),
            album: t.album_title.clone().filter(|s| !s.trim().is_empty()),
            duration: (t.duration_ms >= 1000).then_some(t.duration_ms / 1000),
            track_number: t.track_number.filter(|n| *n > 0),
            isrc: t.isrc.clone().filter(|s| !s.is_empty()),
        }
    }

    pub fn primary_artist(&self) -> String {
        let first = FEAT.split(&self.artist).next().unwrap_or("").trim();
        if first.is_empty() {
            UNKNOWN_ARTIST.into()
        } else {
            first.into()
        }
    }
}

pub type Params = Vec<(String, String)>;

fn p(k: &str, v: impl ToString) -> (String, String) {
    (k.to_string(), v.to_string())
}

pub fn sign(params: &[(String, String)], secret: &str) -> String {
    let mut sorted: Vec<&(String, String)> = params.iter().filter(|(k, _)| k != "format" && k != "callback").collect();
    sorted.sort_by(|a, b| a.0.cmp(&b.0));
    let mut s: String = sorted.iter().map(|(k, v)| format!("{k}{v}")).collect();
    s.push_str(secret);
    md5_hex(s.as_bytes())
}

pub fn signed(api_key: &str, secret: &str, method: &str, params: Params, sk: Option<&str>) -> Params {
    let mut all = vec![p("method", method), p("api_key", api_key)];
    all.extend(params);
    if let Some(sk) = sk {
        all.push(p("sk", sk));
    }
    let sig = sign(&all, secret);
    all.push(p("api_sig", sig));
    all.push(p("format", "json"));
    all
}

pub fn form(params: &[(String, String)]) -> String {
    form_urlencoded::Serializer::new(String::new()).extend_pairs(params.iter().map(|(k, v)| (k.as_str(), v.as_str()))).finish()
}

pub fn track_params(e: &Entry, split: bool, timestamp: Option<i64>) -> Params {
    let mut out = vec![p("artist", if split { e.primary_artist() } else { e.artist.clone() }), p("track", &e.track)];
    if let Some(ts) = timestamp {
        out.push(p("timestamp", ts));
    }
    if let Some(a) = &e.album {
        out.push(p("album", a));
    }
    if let Some(d) = e.duration {
        out.push(p("duration", d));
    }
    if let Some(n) = e.track_number {
        out.push(p("trackNumber", n));
    }
    out
}

pub fn love_params(e: &Entry, split: bool) -> Params {
    vec![p("artist", if split { e.primary_artist() } else { e.artist.clone() }), p("track", &e.track)]
}

#[derive(Debug, Clone, PartialEq, Serialize, Deserialize)]
pub struct Mbids {
    pub recording_mbid: String,
    #[serde(default, skip_serializing_if = "Option::is_none")]
    pub release_mbid: Option<String>,
    #[serde(default, skip_serializing_if = "Vec::is_empty")]
    pub artist_mbids: Vec<String>,
}

pub fn lb_metadata(e: &Entry, mbids: Option<&Mbids>) -> Value {
    let mut info = Map::new();
    info.insert("submission_client".into(), json!("Monochrome"));
    info.insert("submission_client_version".into(), json!("1.0.0"));
    if let Some(d) = e.duration {
        info.insert("duration".into(), json!(d));
    }
    if let Some(n) = e.track_number {
        info.insert("track_number".into(), json!(n));
    }
    if let Some(i) = &e.isrc {
        info.insert("isrc".into(), json!(i));
    }
    if let Some(m) = mbids {
        info.insert("recording_mbid".into(), json!(m.recording_mbid));
        if let Some(r) = &m.release_mbid {
            info.insert("release_mbid".into(), json!(r));
        }
        if !m.artist_mbids.is_empty() {
            info.insert("artist_mbids".into(), json!(m.artist_mbids));
        }
    }
    let mut meta = Map::new();
    meta.insert("artist_name".into(), json!(e.primary_artist()));
    meta.insert("track_name".into(), json!(e.track));
    if let Some(a) = &e.album {
        meta.insert("release_name".into(), json!(a));
    }
    meta.insert("additional_info".into(), Value::Object(info));
    Value::Object(meta)
}

pub fn lb_body(listen_type: &str, e: &Entry, mbids: Option<&Mbids>, listened_at: Option<i64>) -> Value {
    let mut item = Map::new();
    if let Some(ts) = listened_at {
        item.insert("listened_at".into(), json!(ts));
    }
    item.insert("track_metadata".into(), lb_metadata(e, mbids));
    json!({ "listen_type": listen_type, "payload": [Value::Object(item)] })
}

pub fn lb_feedback_body(mbid: &str, score: i32) -> Value {
    json!({ "recording_mbid": mbid, "score": score })
}

pub fn with_scheme(url: &str) -> String {
    let u = url.trim();
    if u.is_empty() || u.starts_with("http://") || u.starts_with("https://") {
        u.into()
    } else {
        format!("https://{u}")
    }
}

pub fn lb_base(custom: &str) -> String {
    let u = with_scheme(custom);
    let base = if u.is_empty() { LISTENBRAINZ_API.to_string() } else { u };
    TRAILING_V1.replace(&base, "").trim_end_matches('/').to_string()
}

pub fn maloja_base(url: &str) -> String {
    with_scheme(url).trim_end_matches('/').to_string()
}

pub fn maloja_form(e: &Entry, key: &str, time: Option<i64>) -> Params {
    let mut out = vec![p("artist", e.primary_artist()), p("title", &e.track), p("key", key)];
    if let Some(a) = &e.album {
        out.push(p("album", a));
    }
    if let Some(d) = e.duration {
        out.push(p("duration", d));
    }
    if let Some(n) = e.track_number {
        out.push(p("track_number", n));
    }
    if let Some(t) = time {
        out.push(p("time", t));
    }
    out
}

#[derive(Debug, Clone, PartialEq)]
pub struct SendError {
    pub retry: bool,
    pub code: Option<i64>,
    pub message: String,
}

impl SendError {
    fn network(e: reqwest::Error) -> Self {
        SendError { retry: true, code: None, message: crate::error::CoreError::from(e).to_string() }
    }

    fn status(status: u16, text: &str) -> Self {
        let retry = status >= 500 || status == 429 || status == 408;
        let message = if text.trim().is_empty() { CoreMessage::RequestFailedCode { code: status }.text() } else { text.chars().take(200).collect() };
        SendError { retry, code: Some(status as i64), message }
    }
}

pub fn as_error(v: &Value) -> Option<SendError> {
    let code = v.get("error")?.as_i64().or_else(|| v.get("error")?.as_str()?.parse().ok())?;
    let message = v.get("message").and_then(Value::as_str).map(String::from).unwrap_or_else(|| CoreMessage::RequestFailed.text());
    Some(SendError { retry: matches!(code, 8 | 11 | 16 | 29), code: Some(code), message })
}

pub async fn as_call(http: &reqwest::Client, api_url: &str, params: &[(String, String)]) -> Result<Value, SendError> {
    let res = http
        .post(api_url)
        .header(reqwest::header::CONTENT_TYPE, "application/x-www-form-urlencoded")
        .body(form(params))
        .send()
        .await
        .map_err(SendError::network)?;
    let status = res.status().as_u16();
    let text = res.text().await.map_err(SendError::network)?;
    match serde_json::from_str::<Value>(&text) {
        Ok(v) => match as_error(&v) {
            Some(e) => Err(e),
            None if status >= 400 => Err(SendError::status(status, &text)),
            None => Ok(v),
        },
        Err(_) if status < 400 => Err(SendError { retry: true, code: None, message: CoreMessage::MalformedResponse.text() }),
        Err(_) => Err(SendError::status(status, &text)),
    }
}

async fn check(res: reqwest::Response) -> Result<String, SendError> {
    let status = res.status().as_u16();
    let text = res.text().await.map_err(SendError::network)?;
    if status >= 400 {
        Err(SendError::status(status, &text))
    } else {
        Ok(text)
    }
}

pub async fn lb_post(http: &reqwest::Client, url: &str, token: &str, body: &Value) -> Result<(), SendError> {
    let res = http
        .post(url)
        .header(reqwest::header::AUTHORIZATION, format!("Token {token}"))
        .header(reqwest::header::CONTENT_TYPE, "application/json")
        .body(body.to_string())
        .send()
        .await
        .map_err(SendError::network)?;
    check(res).await.map(|_| ())
}

async fn lb_lookup_once(http: &reqwest::Client, base: &str, token: &str, e: &Entry, with_album: bool) -> Result<Option<Mbids>, SendError> {
    let mut q = vec![p("recording_name", &e.track), p("artist_name", e.primary_artist())];
    if with_album {
        if let Some(a) = &e.album {
            q.push(p("release_name", a));
        }
    }
    let url = format!("{base}/1/metadata/lookup/?{}", form(&q));
    let res = http.get(url).header(reqwest::header::AUTHORIZATION, format!("Token {token}")).send().await.map_err(SendError::network)?;
    let text = check(res).await?;
    let v: Value = serde_json::from_str(&text).unwrap_or(Value::Null);
    let Some(rec) = v.get("recording_mbid").and_then(Value::as_str).filter(|s| !s.is_empty()) else { return Ok(None) };
    let artist_mbids =
        v.get("artist_mbids").and_then(Value::as_array).map(|a| a.iter().filter_map(Value::as_str).map(String::from).collect()).unwrap_or_default();
    let release_mbid = with_album.then(|| v.get("release_mbid").and_then(Value::as_str).map(String::from)).flatten();
    Ok(Some(Mbids { recording_mbid: rec.into(), release_mbid, artist_mbids }))
}

pub async fn lb_lookup(http: &reqwest::Client, base: &str, token: &str, e: &Entry) -> Result<Option<Mbids>, SendError> {
    match lb_lookup_once(http, base, token, e, true).await {
        Ok(r) => Ok(r),
        Err(err) if err.code.is_some() && !err.retry && e.album.is_some() => lb_lookup_once(http, base, token, e, false).await,
        Err(err) => Err(err),
    }
}

pub async fn lb_validate(http: &reqwest::Client, base: &str, token: &str) -> Result<Option<String>, SendError> {
    let res = http
        .get(format!("{base}/1/validate-token"))
        .header(reqwest::header::AUTHORIZATION, format!("Token {token}"))
        .send()
        .await
        .map_err(SendError::network)?;
    let text = check(res).await?;
    let v: Value = serde_json::from_str(&text).unwrap_or(Value::Null);
    if v.get("valid").and_then(Value::as_bool) == Some(false) {
        return Err(SendError { retry: false, code: Some(401), message: CoreMessage::InvalidListenBrainzToken.text() });
    }
    Ok(v.get("user_name").and_then(Value::as_str).map(String::from))
}

pub async fn maloja_submit(http: &reqwest::Client, base: &str, params: &[(String, String)]) -> Result<(), SendError> {
    let send =
        |path: &str| http.post(format!("{base}{path}")).header(reqwest::header::CONTENT_TYPE, "application/x-www-form-urlencoded").body(form(params)).send();
    let first = send("/apis/mlj_1/newscrobble").await.map_err(SendError::network)?;
    if first.status().is_success() {
        return Ok(());
    }
    let res = send("/apis/native/newscrobble").await.map_err(SendError::network)?;
    check(res).await.map(|_| ())
}

#[cfg(test)]
mod tests {
    use super::*;
    use crate::models::ArtistRef;

    fn track() -> Track {
        Track {
            id: "1".into(),
            title: "Jóga".into(),
            artists: vec![ArtistRef { id: "a".into(), name: "Björk feat. Someone".into() }],
            album_id: None,
            album_title: Some("Homogenic".into()),
            artwork: None,
            duration_ms: 305_400,
            explicit: false,
            track_number: Some(2),
            disc_number: None,
            playable: true,
            isrc: Some("GBAAA9700001".into()),
            release_date: None,
        }
    }

    fn get<'a>(params: &'a Params, k: &str) -> Option<&'a str> {
        params.iter().find(|(key, _)| key == k).map(|(_, v)| v.as_str())
    }

    #[test]
    fn signature_matches_lastfm_spec() {
        let params = vec![
            p("method", "track.scrobble"),
            p("api_key", LASTFM_KEY),
            p("artist", "Björk"),
            p("track", "Jóga"),
            p("timestamp", 1700000000),
            p("sk", "0123456789abcdef"),
            p("format", "json"),
        ];
        assert_eq!(sign(&params, LASTFM_SECRET), "6e7e52b9b3f28c8f263905f6adf8de70");
        let mobile = vec![p("username", "alice"), p("password", "p@ss word"), p("api_key", "K"), p("method", "auth.getMobileSession")];
        assert_eq!(sign(&mobile, "SECRET"), "f9c45789c0930601abd3ee87df0e3bd8");
    }

    #[test]
    fn signed_params_append_sig_and_format() {
        let e = Entry { artist: "Björk".into(), track: "Jóga".into(), album: None, duration: None, track_number: None, isrc: None };
        let all = signed(LASTFM_KEY, LASTFM_SECRET, "track.scrobble", track_params(&e, false, Some(1700000000)), Some("0123456789abcdef"));
        assert_eq!(get(&all, "api_sig"), Some("6e7e52b9b3f28c8f263905f6adf8de70"));
        assert_eq!(all.last().unwrap(), &p("format", "json"));
        let body = form(&all);
        assert!(body.starts_with("method=track.scrobble&api_key=85214f5abbc730e78770f27784b9bdf7&artist=Bj%C3%B6rk&track=J%C3%B3ga&timestamp=1700000000&sk=0123456789abcdef&api_sig="));
        assert!(body.ends_with("&format=json"));
    }

    #[test]
    fn entry_and_track_params() {
        let e = Entry::from_track(&track());
        assert_eq!(e.artist, "Björk feat. Someone");
        assert_eq!(e.primary_artist(), "Björk");
        assert_eq!(e.duration, Some(305));
        let lastfm = track_params(&e, false, None);
        assert_eq!(get(&lastfm, "artist"), Some("Björk feat. Someone"));
        assert_eq!(get(&lastfm, "album"), Some("Homogenic"));
        assert_eq!(get(&lastfm, "trackNumber"), Some("2"));
        assert_eq!(get(&lastfm, "timestamp"), None);
        let libre = track_params(&e, true, Some(5));
        assert_eq!(get(&libre, "artist"), Some("Björk"));
        assert_eq!(get(&libre, "timestamp"), Some("5"));
        let mut bare = track();
        bare.artists.clear();
        bare.album_title = None;
        bare.duration_ms = 0;
        bare.track_number = None;
        let b = Entry::from_track(&bare);
        assert_eq!(b.artist, "Unknown Artist");
        assert_eq!(track_params(&b, true, None).len(), 2);
    }

    #[test]
    fn splits_featured_artists() {
        let split = |s: &str| Entry { artist: s.into(), track: String::new(), album: None, duration: None, track_number: None, isrc: None }.primary_artist();
        assert_eq!(split("Simon & Garfunkel"), "Simon");
        assert_eq!(split("Drake ft. Rihanna"), "Drake");
        assert_eq!(split("A featuring B"), "A");
        assert_eq!(split("Skrillex x Diplo"), "Skrillex");
        assert_eq!(split("Xavier"), "Xavier");
        assert_eq!(split("Bon Iver With Friends"), "Bon Iver");
    }

    #[test]
    fn listenbrainz_payload() {
        let e = Entry::from_track(&track());
        let m = Mbids { recording_mbid: "rec".into(), release_mbid: Some("rel".into()), artist_mbids: vec!["art".into()] };
        let body = lb_body("single", &e, Some(&m), Some(1700000000));
        assert_eq!(body["listen_type"], "single");
        let item = &body["payload"][0];
        assert_eq!(item["listened_at"], 1700000000);
        let meta = &item["track_metadata"];
        assert_eq!(meta["artist_name"], "Björk");
        assert_eq!(meta["track_name"], "Jóga");
        assert_eq!(meta["release_name"], "Homogenic");
        let info = &meta["additional_info"];
        assert_eq!(info["submission_client"], "Monochrome");
        assert_eq!(info["duration"], 305);
        assert_eq!(info["track_number"], 2);
        assert_eq!(info["recording_mbid"], "rec");
        assert_eq!(info["release_mbid"], "rel");
        assert_eq!(info["artist_mbids"][0], "art");
        let now = lb_body("playing_now", &e, None, None);
        assert!(now["payload"][0].get("listened_at").is_none());
        assert!(now["payload"][0]["track_metadata"]["additional_info"].get("recording_mbid").is_none());
        assert_eq!(lb_feedback_body("rec", 0), json!({"recording_mbid": "rec", "score": 0}));
    }

    #[test]
    fn normalizes_urls() {
        assert_eq!(lb_base(""), "https://api.listenbrainz.org");
        assert_eq!(lb_base("https://lb.example.com/1/"), "https://lb.example.com");
        assert_eq!(lb_base("lb.example.com/"), "https://lb.example.com");
        assert_eq!(maloja_base(" http://maloja.local:42010/ "), "http://maloja.local:42010");
        assert_eq!(maloja_base(""), "");
    }

    #[test]
    fn maloja_payload() {
        let e = Entry::from_track(&track());
        let f = maloja_form(&e, "KEY", Some(10));
        assert_eq!(get(&f, "artist"), Some("Björk"));
        assert_eq!(get(&f, "title"), Some("Jóga"));
        assert_eq!(get(&f, "key"), Some("KEY"));
        assert_eq!(get(&f, "track_number"), Some("2"));
        assert_eq!(get(&f, "time"), Some("10"));
    }

    #[test]
    fn classifies_lastfm_errors() {
        assert_eq!(as_error(&json!({"error": 9, "message": "Invalid session key"})).map(|e| e.retry), Some(false));
        assert_eq!(as_error(&json!({"error": 11, "message": "Service Offline"})).map(|e| e.retry), Some(true));
        assert_eq!(as_error(&json!({"error": "29"})).map(|e| e.retry), Some(true));
        assert!(as_error(&json!({"scrobbles": {}})).is_none());
    }
}
