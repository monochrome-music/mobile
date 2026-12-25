use crate::error::Result;
use std::path::PathBuf;
use std::sync::RwLock;
use std::time::Duration;

pub const DEFAULT_API_ROOT: &str = "https://api.jukebox.work";
const RETIRED_ROOTS: [&str; 4] = ["conductor.monochrome.st", "apiv2.monochrome.st", "apiv2n2.monochrome.st", "apiv2n3.monochrome.st"];
const PROXY_SESSION: [(&str, &str); 9] = [
    ("lrc.red", "/"),
    ("lrclib.net", "/"),
    ("translate.googleapis.com", "/translate_a/single"),
    ("link.binimum.org", "/api/"),
    ("lyricsplus.binimum.org", "/"),
    ("lyrics-api.binimum.org", "/"),
    ("api.spicylyrics.org", "/"),
    ("unison.boidu.dev", "/"),
    ("unison.betterlyrics.org", "/"),
];
const PROXY_OPEN: [(&str, &str); 6] = [
    ("api.github.com", "/repos/jaakkopasanen/AutoEq/"),
    ("api.github.com", "/repos/monochrome-music/"),
    ("raw.githubusercontent.com", "/jaakkopasanen/AutoEq/"),
    ("cdn.jsdelivr.net", "/gh/jaakkopasanen/AutoEq@"),
    ("artists.artistgrid.cx", "/artists.csv"),
    ("trackerapi.artistgrid.cx", "/sh/"),
];

pub fn canonical_root(root: String) -> String {
    match host_of(&root) {
        Some(h) if RETIRED_ROOTS.contains(&h.as_str()) => DEFAULT_API_ROOT.into(),
        _ => root,
    }
}

pub struct Ctx {
    pub http: reqwest::Client,
    pub data_dir: PathBuf,
    pub lyrics_ua: String,
    root: RwLock<String>,
}

impl Ctx {
    pub fn new(data_dir: PathBuf, user_agent: &str, lyrics_ua: String, root: String) -> Self {
        let http = reqwest::Client::builder()
            .user_agent(user_agent)
            .connect_timeout(Duration::from_secs(15))
            .read_timeout(Duration::from_secs(30))
            .build()
            .expect("http client");
        Ctx { http, data_dir, lyrics_ua, root: RwLock::new(canonical_root(root)) }
    }

    pub fn root(&self) -> String {
        self.root.read().unwrap().clone()
    }

    pub fn set_root(&self, root: String) {
        *self.root.write().unwrap() = canonical_root(root);
    }

    pub fn is_default_root(&self) -> bool {
        let root = self.root();
        root == DEFAULT_API_ROOT || (cfg!(test) && root.starts_with("http://127.0.0.1:"))
    }

    pub fn file(&self, name: &str) -> PathBuf {
        self.data_dir.join(name)
    }
}

pub fn enc(s: &str) -> String {
    form_urlencoded::byte_serialize(s.as_bytes()).collect()
}

pub fn enc_component(s: &str) -> String {
    let mut out = String::new();
    for b in s.bytes() {
        if b.is_ascii_alphanumeric() || matches!(b, b'-' | b'_' | b'.' | b'~') {
            out.push(b as char);
        } else {
            out.push_str(&format!("%{b:02X}"));
        }
    }
    out
}

pub fn host_of(url: &str) -> Option<String> {
    url::Url::parse(url).ok().and_then(|u| u.host_str().map(str::to_string))
}

pub fn proxied(url: &str, session: Option<&str>) -> Option<String> {
    let u = url::Url::parse(url).ok().filter(|u| u.scheme() == "https" && u.port().is_none())?;
    let (host, path) = (u.host_str()?, u.path());
    let hit = |list: &[(&str, &str)]| list.iter().any(|(h, p)| *h == host && path.starts_with(p));
    let token = if hit(&PROXY_SESSION) {
        Some(session.filter(|s| !s.is_empty())?)
    } else if hit(&PROXY_OPEN) {
        None
    } else {
        return None;
    };
    let mut q: Vec<String> = u.query().unwrap_or("").split('&').filter(|p| !p.is_empty() && *p != "s" && !p.starts_with("s=")).map(str::to_string).collect();
    if let Some(t) = token {
        q.push(format!("s={}", enc_component(t)));
    }
    let mut out = format!("{DEFAULT_API_ROOT}/v2/x/{host}{path}");
    if !q.is_empty() {
        out.push('?');
        out.push_str(&q.join("&"));
    }
    Some(out)
}

pub async fn send_proxied(http: &reqwest::Client, req: reqwest::RequestBuilder, session: Option<&str>) -> reqwest::Result<reqwest::Response> {
    let proxy = req.try_clone().and_then(|r| r.build().ok()).filter(|r| r.method() == reqwest::Method::GET).and_then(|mut r| {
        *r.url_mut() = url::Url::parse(&proxied(r.url().as_str(), session)?).ok()?;
        r.headers_mut().clear();
        Some(r)
    });
    if let Some(r) = proxy {
        if let Ok(res) = http.execute(r).await {
            if res.headers().get("x-via").is_some_and(|v| v == "mono") {
                return Ok(res);
            }
        }
    }
    req.send().await
}

pub async fn read_prefix(mut res: reqwest::Response, n: usize) -> Result<Vec<u8>> {
    let mut out = Vec::with_capacity(n);
    while out.len() < n {
        let Some(chunk) = res.chunk().await? else { break };
        let take = (n - out.len()).min(chunk.len());
        out.extend_from_slice(&chunk[..take]);
    }
    Ok(out)
}

pub fn normalize_root(input: &str) -> Option<String> {
    let mut u = input.trim().trim_end_matches('/').to_string();
    if u.is_empty() {
        return None;
    }
    if !u.starts_with("http://") && !u.starts_with("https://") {
        u = format!("https://{u}");
    }
    let authority = u.split("://").nth(1).unwrap_or("").split(['/', '?', '#']).next().unwrap_or("");
    if authority.ends_with(':') {
        return None;
    }
    let parsed = url::Url::parse(&u).ok()?;
    if !matches!(parsed.scheme(), "http" | "https") || parsed.host_str().map_or(true, str::is_empty) {
        return None;
    }
    Some(parsed.to_string().trim_end_matches('/').to_string())
}

#[cfg(test)]
mod tests {
    use super::*;

    #[test]
    fn normalizes_roots() {
        assert_eq!(normalize_root(" apiv2.monochrome.st/ "), Some("https://apiv2.monochrome.st".into()));
        assert_eq!(normalize_root("http://Example.com:8080/api/"), Some("http://example.com:8080/api".into()));
        assert_eq!(normalize_root("   "), None);
        assert_eq!(normalize_root("https://"), None);
    }

    #[test]
    fn retires_old_roots() {
        assert_eq!(canonical_root("https://apiv2n2.monochrome.st".into()), DEFAULT_API_ROOT);
        assert_eq!(canonical_root("https://conductor.monochrome.st".into()), DEFAULT_API_ROOT);
        assert_eq!(canonical_root("https://my.host/api".into()), "https://my.host/api");
    }

    #[test]
    fn proxies_session_hosts() {
        assert_eq!(proxied("https://lrclib.net/api/get?track_name=a+b&duration=3", Some("t k")), Some("https://api.jukebox.work/v2/x/lrclib.net/api/get?track_name=a+b&duration=3&s=t%20k".into()));
        assert_eq!(proxied("https://lrc.red/s/X.ttml", Some("t")), Some("https://api.jukebox.work/v2/x/lrc.red/s/X.ttml?s=t".into()));
        assert_eq!(proxied("https://translate.googleapis.com/translate_a/single?client=gtx&q=%E3%81%82", Some("t")), Some("https://api.jukebox.work/v2/x/translate.googleapis.com/translate_a/single?client=gtx&q=%E3%81%82&s=t".into()));
        assert_eq!(proxied("https://lrc.red/search.json?s=old&q=x", Some("t")), Some("https://api.jukebox.work/v2/x/lrc.red/search.json?q=x&s=t".into()));
    }

    #[test]
    fn proxies_open_hosts_without_session() {
        assert_eq!(proxied("https://api.github.com/repos/jaakkopasanen/AutoEq/git/trees/master?recursive=1", None), Some("https://api.jukebox.work/v2/x/api.github.com/repos/jaakkopasanen/AutoEq/git/trees/master?recursive=1".into()));
        assert_eq!(proxied("https://raw.githubusercontent.com/jaakkopasanen/AutoEq/master/results/a/b%20c.csv", Some("t")), Some("https://api.jukebox.work/v2/x/raw.githubusercontent.com/jaakkopasanen/AutoEq/master/results/a/b%20c.csv".into()));
        assert_eq!(proxied("https://cdn.jsdelivr.net/gh/jaakkopasanen/AutoEq@master/results/a.csv", None), Some("https://api.jukebox.work/v2/x/cdn.jsdelivr.net/gh/jaakkopasanen/AutoEq@master/results/a.csv".into()));
    }

    #[test]
    fn rejects_unlisted_paths_and_hosts() {
        assert_eq!(proxied("https://translate.googleapis.com/other?q=x", Some("t")), None);
        assert_eq!(proxied("https://link.binimum.org/other", Some("t")), None);
        assert_eq!(proxied("https://api.github.com/repos/other/x", None), None);
        assert_eq!(proxied("https://musicbrainz.org/ws/2/artist", Some("t")), None);
        assert_eq!(proxied("http://lrclib.net/api/get", Some("t")), None);
    }

    #[test]
    fn requires_session_for_protected_hosts() {
        assert_eq!(proxied("https://lrclib.net/api/get?q=x", None), None);
        assert_eq!(proxied("https://lrc.red/search.json?q=x", Some("")), None);
    }

    #[test]
    fn encodes_like_java() {
        assert_eq!(enc("a b&c/é*~"), "a+b%26c%2F%C3%A9*%7E");
    }
}
