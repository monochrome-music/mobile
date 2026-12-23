use crate::downloads::{DownloadIndex, DownloadItem, DownloadState};
use crate::http::{enc, enc_component, send_proxied, Ctx, DEFAULT_API_ROOT};
use crate::json::*;
use crate::models::{join_names, LyricLine, LyricWord, Lyrics, Track};
use crate::rt::{now_ms, run_ok, spawn};
use crate::session::Session;
use crate::store::{write_atomic, JsonFile};
use quick_xml::events::Event;
use quick_xml::name::{QName, ResolveResult};
use quick_xml::NsReader;
use regex::Regex;
use serde::{Deserialize, Serialize};
use serde_json::Value;
use std::collections::{HashMap, HashSet};
use std::path::PathBuf;
use std::sync::{Arc, LazyLock, Mutex};
use std::time::Duration;

const BASE: &str = "https://lrc.red";
const LRCLIB: &str = "https://lrclib.net/api";
const GOOGLE: &str = "https://translate.googleapis.com/translate_a/single";
const SRC_LRCRED: &str = "lrc.red";
const SRC_LRCLIB: &str = "LRCLIB";
const SRC_RIPPER: &str = "ripper";
const TTM: &[u8] = b"http://www.w3.org/ns/ttml#metadata";
const WS: &str = r"[ \t\n\x0B\x0C\r]";
const RECHECK_MS: i64 = 7 * 24 * 3600 * 1000;
const SPACING_FIXED_MS: i64 = 1_798_027_200_000;
const BATCH_CHARS: usize = 1500;

static PARENS: LazyLock<Regex> = LazyLock::new(|| Regex::new(&format!(r"{WS}*[(\[].*?[)\]]")).unwrap());
static DASH: LazyLock<Regex> = LazyLock::new(|| Regex::new(&format!(r"{WS}+-{WS}+.*$")).unwrap());
static NON_WORD: LazyLock<Regex> = LazyLock::new(|| Regex::new(r"[^\p{L}\p{N}]+").unwrap());
static WS_RUN: LazyLock<Regex> = LazyLock::new(|| Regex::new(&format!("{WS}+")).unwrap());
static LRC_TAG: LazyLock<Regex> = LazyLock::new(|| Regex::new(r"^\[(\d{1,3}):(\d{2})\.(\d{2,3})\]").unwrap());
static INSTRUMENTAL: LazyLock<Regex> = LazyLock::new(|| Regex::new(r"(?i)^[\s(\[]*(instrumental|[♪♫♬♩~\-–—.…\s]+)[\s)\]]*$").unwrap());
static LATIN: LazyLock<Regex> = LazyLock::new(|| Regex::new(r"^[\x{0000}-\x{024F}]*$").unwrap());

pub fn norm(s: &str) -> String {
    let s = s.to_lowercase();
    let s = PARENS.replace_all(&s, "");
    let s = DASH.replace_all(&s, "");
    let s = NON_WORD.replace_all(&s, " ");
    s.trim().to_string()
}

fn kotlin_double(s: &str) -> Option<f64> {
    let t = s.trim();
    if t.is_empty() {
        None
    } else {
        t.parse().ok()
    }
}

pub fn time(v: Option<&str>) -> i64 {
    let Some(v) = v.filter(|v| !v.trim().is_empty()) else { return 0 };
    let t = v.trim();
    if let Some(ms) = t.strip_suffix("ms") {
        return kotlin_double(ms).map(|d| d as i64).unwrap_or(0);
    }
    let t = t.strip_suffix('s').unwrap_or(t);
    (t.split(':').fold(0.0, |acc, part| acc * 60.0 + kotlin_double(part).unwrap_or(0.0)) * 1000.0) as i64
}

fn clean(s: &str) -> Option<String> {
    Some(WS_RUN.replace_all(s, " ").trim().to_string()).filter(|s| !s.is_empty())
}

fn is_latin(s: &str) -> bool {
    LATIN.is_match(s)
}

struct Span {
    begin: Option<i64>,
    end: Option<i64>,
    role: Option<String>,
}

fn pad(target: &mut [LyricWord]) {
    if let Some(last) = target.last_mut() {
        if !last.text.ends_with(' ') {
            last.text.push(' ');
        }
    }
}

#[derive(Default)]
struct Ttml {
    out: Vec<(LyricLine, Option<String>)>,
    first_agent: Option<String>,
    in_p: bool,
    begin: i64,
    end: i64,
    agent: Option<String>,
    key: Option<String>,
    words: Vec<LyricWord>,
    bg: Vec<LyricWord>,
    plain: String,
    tr: String,
    ro: String,
    stack: Vec<Span>,
    alt_kind: Option<bool>,
    alt: Option<(bool, String, String)>,
    translations: HashMap<String, String>,
    transliterations: HashMap<String, String>,
}

impl Ttml {
    fn text(&mut self, raw: &str) {
        if let Some((_, _, buf)) = self.alt.as_mut() {
            buf.push_str(raw);
            return;
        }
        if !self.in_p {
            return;
        }
        let role = |r: &str| self.stack.iter().any(|s| s.role.as_deref() == Some(r));
        if role("x-translation") {
            self.tr.push_str(raw);
            return;
        }
        if role("x-roman") {
            self.ro.push_str(raw);
            return;
        }
        let chunk = WS_RUN.replace_all(raw, " ").into_owned();
        let in_bg = role("x-bg");
        let top_begin = self.stack.last().and_then(|s| s.begin.map(|b| (b, s.end)));
        let target = if in_bg { &mut self.bg } else { &mut self.words };
        if chunk.is_empty() {
        } else if chunk.chars().all(char::is_whitespace) {
            pad(target);
        } else if let Some((b, e)) = top_begin {
            if chunk.starts_with(' ') {
                pad(target);
            }
            target.push(LyricWord { start_ms: b, end_ms: e.unwrap_or(b), text: chunk.trim_start().to_string() });
        } else {
            self.plain.push_str(&chunk);
        }
    }

    fn end_p(&mut self) {
        self.in_p = false;
        let main = if !self.words.is_empty() {
            self.words.iter().map(|w| w.text.as_str()).collect::<String>().trim().to_string()
        } else {
            self.plain.trim().to_string()
        };
        if main.is_empty() && self.bg.is_empty() {
            return;
        }
        let a = if self.begin > 0 { self.begin } else { i64::MAX };
        let b = self.words.first().map_or(i64::MAX, |w| w.start_ms);
        let t = a.min(b);
        let line = LyricLine {
            time_ms: if t == i64::MAX { 0 } else { t },
            text: main,
            end_ms: self.end.max(self.words.last().map_or(0, |w| w.end_ms)).max(self.bg.last().map_or(0, |w| w.end_ms)),
            words: self.words.clone(),
            background: self.bg.clone(),
            align_end: self.agent.is_some() && self.first_agent.is_some() && self.agent != self.first_agent,
            translation: clean(&self.tr),
            romanized: clean(&self.ro),
        };
        self.out.push((line, self.key.take()));
    }

    fn end_alt(&mut self) {
        if let Some((translit, key, buf)) = self.alt.take() {
            if let Some(v) = clean(&buf) {
                if translit { &mut self.transliterations } else { &mut self.translations }.insert(key, v);
            }
        }
    }

    fn finish(self) -> Vec<LyricLine> {
        let mut out: Vec<LyricLine> = self
            .out
            .into_iter()
            .map(|(mut line, key)| {
                if let Some(k) = key {
                    if line.translation.is_none() {
                        line.translation = self.translations.get(&k).cloned();
                    }
                    if line.romanized.is_none() {
                        line.romanized = self.transliterations.get(&k).cloned();
                    }
                }
                line
            })
            .collect();
        out.sort_by_key(|l| l.time_ms);
        out
    }
}

pub fn parse_ttml(xml: &str) -> Option<Vec<LyricLine>> {
    let mut r = NsReader::from_str(xml);
    r.config_mut().expand_empty_elements = true;
    let mut st = Ttml::default();
    let mut text = String::new();
    loop {
        let ev = r.read_event().ok()?;
        match &ev {
            Event::Text(t) => {
                text.push_str(&t.xml_content().ok()?);
                continue;
            }
            Event::CData(t) => {
                text.push_str(&t.decode().ok()?);
                continue;
            }
            Event::GeneralRef(g) => {
                if let Some(c) = g.resolve_char_ref().ok()? {
                    text.push(c);
                } else {
                    let name = g.decode().ok()?;
                    text.push_str(quick_xml::escape::resolve_predefined_entity(&name)?);
                }
                continue;
            }
            Event::Comment(_) | Event::PI(_) | Event::Decl(_) | Event::DocType(_) => continue,
            _ => {}
        }
        if !text.is_empty() {
            st.text(&std::mem::take(&mut text));
        }
        match ev {
            Event::Start(e) => {
                let mut plain_attr: HashMap<Vec<u8>, String> = HashMap::new();
                let mut ttm_attr: HashMap<Vec<u8>, String> = HashMap::new();
                let mut other_attr: HashMap<Vec<u8>, String> = HashMap::new();
                for a in e.attributes().with_checks(false).flatten() {
                    let value = a.unescape_value().ok()?.into_owned();
                    let (ns, local) = r.resolve_attribute(a.key);
                    match ns {
                        ResolveResult::Unbound => {
                            plain_attr.insert(local.as_ref().to_vec(), value);
                        }
                        ResolveResult::Bound(n) if n.as_ref() == TTM => {
                            ttm_attr.insert(local.as_ref().to_vec(), value);
                        }
                        _ => {
                            other_attr.insert(local.as_ref().to_vec(), value);
                        }
                    }
                }
                let attr = |k: &str| plain_attr.get(k.as_bytes()).cloned();
                let ttm = |k: &str| ttm_attr.get(k.as_bytes()).cloned();
                match e.local_name().as_ref() {
                    b"p" => {
                        st.in_p = true;
                        st.begin = time(attr("begin").as_deref());
                        st.end = time(attr("end").as_deref());
                        st.agent = ttm("agent");
                        st.key = attr("key").or_else(|| other_attr.get(b"key".as_slice()).cloned());
                        if st.first_agent.is_none() && st.agent.is_some() {
                            st.first_agent = st.agent.clone();
                        }
                        st.words.clear();
                        st.bg.clear();
                        st.plain.clear();
                        st.tr.clear();
                        st.ro.clear();
                        st.stack.clear();
                    }
                    b"span" if st.in_p => st.stack.push(Span {
                        begin: attr("begin").map(|v| time(Some(&v))),
                        end: attr("end").map(|v| time(Some(&v))),
                        role: ttm("role"),
                    }),
                    b"br" if st.in_p => st.plain.push(' '),
                    b"translation" => st.alt_kind = Some(false),
                    b"transliteration" => st.alt_kind = Some(true),
                    b"text" if !st.in_p => {
                        if let (Some(kind), Some(key)) = (st.alt_kind, attr("for")) {
                            st.alt = Some((kind, key, String::new()));
                        }
                    }
                    _ => {}
                }
            }
            Event::End(e) => match local(e.name()) {
                b"span" if st.in_p => {
                    st.stack.pop();
                }
                b"p" => st.end_p(),
                b"text" => st.end_alt(),
                b"translation" | b"transliteration" => st.alt_kind = None,
                _ => {}
            },
            Event::Eof => break,
            _ => {}
        }
    }
    Some(st.finish())
}

fn local(q: QName<'_>) -> &[u8] {
    let b = q.into_inner();
    match b.iter().position(|c| *c == b':') {
        Some(i) => &b[i + 1..],
        None => b,
    }
}

fn line(time_ms: i64, end_ms: i64, text: String) -> LyricLine {
    LyricLine { time_ms, text, end_ms, words: vec![], background: vec![], align_end: false, translation: None, romanized: None }
}

pub fn parse_lrc(lrc: &str) -> Vec<LyricLine> {
    let mut parsed: Vec<(i64, String)> = vec![];
    for raw in lrc.lines() {
        let mut rest = raw;
        let mut times = vec![];
        while let Some(c) = LRC_TAG.captures(rest) {
            let n = |i: usize| c[i].parse::<i64>().unwrap_or(0);
            let frac = if c[3].len() == 3 { n(3) } else { n(3) * 10 };
            times.push((n(1) * 60 + n(2)) * 1000 + frac);
            rest = &rest[c.get(0).map_or(0, |m| m.end())..];
        }
        let text = rest.trim().to_string();
        parsed.extend(times.into_iter().map(|t| (t, text.clone())));
    }
    parsed.sort_by_key(|p| p.0);
    (0..parsed.len())
        .filter(|&i| !parsed[i].1.is_empty())
        .map(|i| {
            let (t, text) = &parsed[i];
            line(*t, parsed.get(i + 1).map_or(t + 5000, |n| n.0), text.clone())
        })
        .collect()
}

fn instrumental(source: &str) -> Lyrics {
    Lyrics { instrumental: true, source: Some(source.into()), ..Default::default() }
}

fn build(lines: Vec<LyricLine>, synced: bool, source: &str) -> Option<Lyrics> {
    if lines.is_empty() {
        return None;
    }
    if lines.iter().all(|l| INSTRUMENTAL.is_match(l.text.trim())) {
        return Some(instrumental(source));
    }
    let source = Some(source.to_string());
    Some(if synced {
        Lyrics { synced: Some(lines), source, ..Default::default() }
    } else {
        let plain = lines.iter().map(|l| l.text.as_str()).collect::<Vec<_>>().join("\n");
        Lyrics { plain: Some(plain), plain_lines: lines, source, ..Default::default() }
    })
}

pub fn from_ttml(xml: &str) -> Option<Lyrics> {
    let lines = parse_ttml(xml)?;
    let synced = lines.iter().any(|l| l.time_ms > 0);
    build(lines, synced, SRC_LRCRED)
}

fn ms_of(v: &Value) -> Option<i64> {
    let f = v.as_f64()?;
    Some(if v.is_f64() { (f * 1000.0).round() as i64 } else { f as i64 })
}

fn close_ends(lines: &mut [LyricLine]) {
    for i in 0..lines.len() {
        if lines[i].end_ms <= lines[i].time_ms {
            lines[i].end_ms = lines.get(i + 1).map_or(lines[i].time_ms + 5000, |n| n.time_ms.max(lines[i].time_ms));
        }
    }
}

pub fn parse_kpoe(body: &Value) -> Vec<LyricLine> {
    let Some(arr) = body["lyrics"].as_array().or(body["data"]["lyrics"].as_array()).or(body["data"].as_array()) else { return vec![] };
    let line_only = matches!(body["type"].as_str(), Some("Line" | "line"));
    let mut out = vec![];
    for l in arr {
        let start = ms_of(&l["time"]).unwrap_or(0).max(0);
        let end = ms_of(&l["duration"]).map_or(0, |d| start + d.max(0));
        let (mut words, mut bg) = (vec![], vec![]);
        if !line_only {
            for s in l["syllabus"].as_array().or(l["words"].as_array()).into_iter().flatten() {
                let Some(text) = s["text"].as_str().filter(|t| !t.is_empty()) else { continue };
                let t0 = ms_of(&s["time"]).unwrap_or(start);
                let w = LyricWord { start_ms: t0, end_ms: ms_of(&s["duration"]).map_or(t0, |d| t0 + d.max(0)), text: text.to_string() };
                if s["isBackground"].as_bool() == Some(true) { bg.push(w) } else { words.push(w) }
            }
        }
        let text = match l["text"].as_str().map(str::trim).filter(|t| !t.is_empty()) {
            Some(t) => t.to_string(),
            None => words.iter().map(|w| w.text.as_str()).collect::<String>().trim().to_string(),
        };
        if text.is_empty() && bg.is_empty() {
            continue;
        }
        let first = words.iter().chain(&bg).map(|w| w.start_ms).filter(|t| *t > 0).min();
        let mut ln = line(first.map_or(start, |f| f.min(start)), end, text);
        ln.words = words;
        ln.background = bg;
        ln.align_end = l["element"]["singer"].as_str() == Some("v2");
        out.push(ln);
    }
    out.sort_by_key(|l| l.time_ms);
    close_ends(&mut out);
    out
}

fn plain_lines(text: &str) -> Vec<LyricLine> {
    text.lines().map(str::trim).filter(|t| !t.is_empty()).map(|t| line(0, 0, t.to_string())).collect()
}

pub fn from_src(v: &Value) -> Option<Lyrics> {
    let label = v["source"].as_str().filter(|s| !s.is_empty()).unwrap_or(SRC_RIPPER);
    let timed = v["timing"].as_u64().unwrap_or(2) < 2;
    let body = &v["body"];
    let lines = match v["kind"].as_str()? {
        "ttml" => parse_ttml(body.as_str()?)?,
        "kpoe" => parse_kpoe(body),
        "lrc" => match parse_lrc(body.as_str()?) {
            l if l.is_empty() => plain_lines(body.as_str()?),
            l => l,
        },
        "lrcred" => {
            let mut l: Vec<LyricLine> = body["lyrics"]["lines"].as_array()?.iter().filter_map(|x| {
                let text = x["text"].as_str().map(str::trim).filter(|t| !t.is_empty())?;
                let t0 = x["begin"].as_f64().map_or(0, |b| (b * 1000.0).round() as i64);
                Some(line(t0, x["end"].as_f64().map_or(0, |e| (e * 1000.0).round() as i64), text.to_string()))
            }).collect();
            close_ends(&mut l);
            l
        }
        "plain" => plain_lines(body.as_str()?),
        _ => return None,
    };
    let synced = timed && lines.iter().any(|l| l.time_ms > 0);
    build(lines, synced, label)
}

fn from_lrclib(o: &Obj) -> Option<Lyrics> {
    if let Some(l) = str_of(o, "syncedLyrics").and_then(|s| build(parse_lrc(&s), true, SRC_LRCLIB)) {
        return Some(l);
    }
    let plain = str_of(o, "plainLyrics").map(|p| p.lines().map(str::trim).filter(|t| !t.is_empty()).map(|t| line(0, 0, t.to_string())).collect());
    if let Some(l) = plain.and_then(|lines| build(lines, false, SRC_LRCLIB)) {
        return Some(l);
    }
    bool_of(o, "instrumental").then(|| instrumental(SRC_LRCLIB))
}

fn completed(items: &[DownloadItem]) -> Vec<Track> {
    items.iter().filter(|i| i.state == DownloadState::Completed).map(|i| i.track.clone()).collect()
}

fn lines(l: &Lyrics) -> impl Iterator<Item = &LyricLine> {
    l.synced.iter().flatten().chain(l.plain_lines.iter())
}

fn lines_mut(l: &mut Lyrics) -> impl Iterator<Item = &mut LyricLine> {
    l.synced.iter_mut().flatten().chain(l.plain_lines.iter_mut())
}

fn apply(l: &mut Lyrics, map: &HashMap<String, String>, translate: bool) {
    for line in lines_mut(l) {
        let slot = if translate { &mut line.translation } else { &mut line.romanized };
        if slot.is_none() {
            *slot = map.get(&line.text).cloned();
        }
    }
}

fn lrc_time(ms: i64) -> String {
    let ms = ms.max(0);
    format!("{:02}:{:02}.{:02}", ms / 60_000, (ms / 1000) % 60, (ms % 1000) / 10)
}

fn xml(s: &str) -> String {
    let clean: String = s.chars().filter(|c| !c.is_control() || matches!(c, '\t' | '\n')).collect();
    quick_xml::escape::escape(clean.as_str()).into_owned()
}

fn ttml_time(ms: i64) -> String {
    let ms = ms.max(0);
    format!("{:02}:{:02}:{:02}.{:03}", ms / 3_600_000, (ms / 60_000) % 60, (ms / 1000) % 60, ms % 1000)
}

fn ttml_words(words: &[LyricWord]) -> String {
    let mut out = String::new();
    for w in words {
        let text = w.text.trim();
        if w.text.starts_with(char::is_whitespace) && !out.ends_with(' ') {
            out.push(' ');
        }
        if !text.is_empty() {
            out.push_str(&format!("<span begin=\"{}\" end=\"{}\">{}</span>", ttml_time(w.start_ms), ttml_time(w.end_ms.max(w.start_ms)), xml(text)));
        }
        if w.text.ends_with(char::is_whitespace) && !out.ends_with(' ') {
            out.push(' ');
        }
    }
    out.trim().to_string()
}

fn ttml(track: &Track, artist: &str, synced: &[LyricLine]) -> String {
    let timing = if synced.iter().any(|l| !l.words.is_empty()) { "Word" } else { "Line" };
    let mut out = format!(
        "<?xml version=\"1.0\" encoding=\"UTF-8\"?>\n<tt xmlns=\"http://www.w3.org/ns/ttml\" xmlns:ttm=\"http://www.w3.org/ns/ttml#metadata\" xmlns:itunes=\"http://music.apple.com/lyric-ttml-internal\" itunes:timing=\"{timing}\">\n<head><metadata><ttm:title>{}</ttm:title><ttm:desc>{}</ttm:desc><ttm:agent type=\"person\" xml:id=\"v1\"/><ttm:agent type=\"person\" xml:id=\"v2\"/></metadata></head>\n<body><div>\n",
        xml(&track.title),
        xml(artist)
    );
    for l in synced {
        let end = l.end_ms.max(l.words.last().map_or(0, |w| w.end_ms)).max(l.time_ms);
        let main = if l.words.is_empty() { xml(l.text.trim()) } else { ttml_words(&l.words) };
        out.push_str(&format!("<p begin=\"{}\" end=\"{}\" ttm:agent=\"{}\">{main}", ttml_time(l.time_ms), ttml_time(end), if l.align_end { "v2" } else { "v1" }));
        if !l.background.is_empty() {
            out.push_str(&format!("<span ttm:role=\"x-bg\">{}</span>", ttml_words(&l.background)));
        }
        for (role, text) in [("x-translation", &l.translation), ("x-roman", &l.romanized)] {
            if let Some(t) = text {
                out.push_str(&format!("<span ttm:role=\"{role}\">{}</span>", xml(t)));
            }
        }
        out.push_str("</p>\n");
    }
    out.push_str("</div></body>\n</tt>\n");
    out
}

fn file_name(s: &str) -> String {
    s.chars().map(|c| if matches!(c, '/' | '\\' | ':' | '*' | '?' | '"' | '<' | '>' | '|') || c.is_control() { '_' } else { c }).collect::<String>().trim().to_string()
}

#[derive(Debug, Clone, Default, Serialize, Deserialize)]
#[serde(rename_all = "camelCase")]
struct Saved {
    #[serde(default, skip_serializing_if = "String::is_empty")]
    source: String,
    #[serde(default, skip_serializing_if = "String::is_empty")]
    raw: String,
    #[serde(default)]
    checked: i64,
    #[serde(default, skip_serializing_if = "HashMap::is_empty")]
    translations: HashMap<String, String>,
    #[serde(default, skip_serializing_if = "HashMap::is_empty")]
    romanized: HashMap<String, String>,
}

impl Saved {
    fn decode(&self) -> Option<Lyrics> {
        let mut l = match self.source.as_str() {
            SRC_LRCRED => from_ttml(&self.raw)?,
            SRC_LRCLIB => from_lrclib(serde_json::from_str::<Value>(&self.raw).ok()?.as_object()?)?,
            SRC_RIPPER => from_src(&serde_json::from_str::<Value>(&self.raw).ok()?)?,
            _ => return None,
        };
        apply(&mut l, &self.translations, true);
        apply(&mut l, &self.romanized, false);
        Some(l)
    }

    /// LRCLIB word-synced copies saved before the server kept every space between words.
    fn glued(&self) -> bool {
        if self.source != SRC_RIPPER || self.checked >= SPACING_FIXED_MS {
            return false;
        }
        let Ok(v) = serde_json::from_str::<Value>(&self.raw) else { return false };
        let body = v["body"].as_str().unwrap_or("");
        provider_of(v["source"].as_str().unwrap_or("")) == "lrclib" && body.contains("</span><span") && !body.contains("</span> <span")
    }

    fn lrclib(o: &Obj) -> Saved {
        let keep: Obj = ["id", "trackName", "artistName", "syncedLyrics", "plainLyrics", "instrumental"]
            .iter()
            .filter_map(|k| o.get(*k).map(|v| (k.to_string(), v.clone())))
            .collect();
        Saved { source: SRC_LRCLIB.into(), raw: Value::Object(keep).to_string(), checked: now_ms(), ..Default::default() }
    }
}

struct Cached {
    lyrics: Lyrics,
    saved: Saved,
}

#[derive(Debug, Clone, Copy, PartialEq, Eq, uniffi::Enum)]
pub enum LyricsFormat {
    Ttml,
    Lrc,
    Plain,
}

#[derive(Debug, Clone, PartialEq, Serialize, Deserialize, uniffi::Record)]
pub struct LyricsProvider {
    pub id: String,
    pub name: String,
    pub enabled: bool,
}

const PROVIDERS: &[(&str, &str)] = &[
    ("lrcred", "lrc.red"),
    ("apple", "Apple Music"),
    ("bini", "BiniLyrics"),
    ("spicy", "Spicy Lyrics"),
    ("unison", "Unison"),
    ("lyricsplus", "LyricsPlus"),
    ("lrclib", "LRCLIB"),
    ("genius", "Genius"),
];

pub fn provider_of(label: &str) -> &'static str {
    let l = label.trim().to_lowercase();
    if l == "lrc.red" {
        "lrcred"
    } else if l.starts_with("spicy") {
        "spicy"
    } else if l.contains("apple") {
        "apple"
    } else if l.contains("bini") {
        "bini"
    } else if l.contains("unison") {
        "unison"
    } else if l.starts_with("lrclib") {
        "lrclib"
    } else if l.starts_with("genius") {
        "genius"
    } else {
        "lyricsplus"
    }
}

fn default_providers() -> Vec<LyricsProvider> {
    PROVIDERS.iter().map(|(id, name)| LyricsProvider { id: id.to_string(), name: name.to_string(), enabled: true }).collect()
}

pub fn normalize_providers(saved: &[LyricsProvider]) -> Vec<LyricsProvider> {
    let mut out: Vec<LyricsProvider> = vec![];
    for p in saved {
        if let Some((id, name)) = PROVIDERS.iter().find(|(id, _)| *id == p.id) {
            if !out.iter().any(|o| o.id == *id) {
                out.push(LyricsProvider { id: id.to_string(), name: name.to_string(), enabled: p.enabled });
            }
        }
    }
    for (id, name) in PROVIDERS {
        if !out.iter().any(|o| o.id == *id) {
            out.push(LyricsProvider { id: id.to_string(), name: name.to_string(), enabled: true });
        }
    }
    out
}

fn ranked<'a>(sources: &'a [Value], prefs: &[LyricsProvider]) -> Vec<(u8, &'a Value)> {
    let rank = |s: &Value| prefs.iter().position(|p| p.enabled && p.id == provider_of(s["source"].as_str().unwrap_or("")));
    let mut out: Vec<_> = sources.iter().filter_map(|s| Some((sync_tier(&from_src(s)?), rank(s)?, s))).collect();
    out.sort_by_key(|(t, r, _)| (*t, *r));
    out.into_iter().map(|(t, _, s)| (t, s)).collect()
}

pub fn pick_source<'a>(sources: &'a [Value], prefs: &[LyricsProvider]) -> Option<&'a Value> {
    ranked(sources, prefs).first().map(|(_, s)| *s)
}

fn saved_source(src: &Value) -> Saved {
    let keep = serde_json::json!({ "source": src["source"], "kind": src["kind"], "timing": src["timing"], "body": src["body"] });
    Saved { source: SRC_RIPPER.into(), raw: keep.to_string(), checked: now_ms(), ..Default::default() }
}

fn sync_tier(l: &Lyrics) -> u8 {
    match &l.synced {
        Some(lines) if lines.iter().any(|x| x.words.len() > 1) => 0,
        Some(_) => 1,
        None => 2,
    }
}

#[derive(Debug, Clone, Copy, PartialEq, Eq, uniffi::Enum)]
pub enum LyricsSync {
    Word,
    Line,
    Plain,
}

#[derive(Debug, Clone, PartialEq, uniffi::Record)]
pub struct LyricsSource {
    pub index: u32,
    pub name: String,
    pub sync: LyricsSync,
    pub current: bool,
}

#[derive(Debug, Clone, PartialEq, uniffi::Record)]
pub struct LyricsExport {
    pub filename: String,
    pub content: String,
    pub mime: String,
}

#[derive(uniffi::Object)]
pub struct LyricsApi {
    ctx: Arc<Ctx>,
    session: Arc<Session>,
    index: Arc<DownloadIndex>,
    dir: PathBuf,
    offsets: JsonFile<HashMap<String, i64>>,
    providers: JsonFile<Vec<LyricsProvider>>,
    cache: Mutex<HashMap<String, Cached>>,
    found: Mutex<Option<(String, Vec<Saved>)>>,
}

impl LyricsApi {
    pub(crate) fn new(ctx: Arc<Ctx>, session: Arc<Session>, index: Arc<DownloadIndex>) -> Arc<Self> {
        let api = Arc::new(LyricsApi {
            dir: ctx.file("lyrics"),
            offsets: JsonFile::load(ctx.file("lyrics-offsets.json")),
            providers: JsonFile::load(ctx.file("lyrics-providers.json")),
            ctx,
            session,
            index: index.clone(),
            cache: Mutex::default(),
            found: Mutex::default(),
        });
        let weak = Arc::downgrade(&api);
        index.observe_items(move |before, after| {
            let Some(api) = weak.upgrade() else { return };
            let done = |items: &[DownloadItem]| -> HashSet<String> { items.iter().filter(|i| i.state == DownloadState::Completed).map(|i| i.track.id.clone()).collect() };
            let (was, now) = (done(before), done(after));
            if was == now {
                return;
            }
            for id in was.difference(&now) {
                let _ = std::fs::remove_file(api.path(id));
            }
            let added: Vec<Track> = after.iter().filter(|i| now.contains(&i.track.id) && !was.contains(&i.track.id)).map(|i| i.track.clone()).collect();
            if !added.is_empty() {
                spawn(async move {
                    for t in added {
                        api.save_offline(&t).await;
                    }
                });
            }
        });
        let weak = Arc::downgrade(&api);
        spawn(async move {
            tokio::time::sleep(Duration::from_secs(8)).await;
            let Some(api) = weak.upgrade() else { return };
            for t in completed(&api.index.items()) {
                if api.needs_offline(&t.id) {
                    api.save_offline(&t).await;
                    tokio::time::sleep(Duration::from_millis(400)).await;
                }
            }
        });
        api
    }

    fn path(&self, id: &str) -> PathBuf {
        self.dir.join(format!("{}.json", crate::unreleased::safe_stem(id)))
    }

    fn read_saved(&self, id: &str) -> Option<Saved> {
        serde_json::from_str(&std::fs::read_to_string(self.path(id)).ok()?).ok()
    }

    fn write_saved(&self, id: &str, saved: &Saved) {
        if let Ok(s) = serde_json::to_string(saved) {
            write_atomic(&self.path(id), &s);
        }
    }

    fn needs_offline(&self, id: &str) -> bool {
        match self.read_saved(id) {
            None => true,
            Some(s) => s.glued() || (s.raw.is_empty() && now_ms() - s.checked > RECHECK_MS),
        }
    }

    fn downloaded(&self, id: &str) -> bool {
        self.index.local(id).is_some()
    }

    fn remember(&self, id: &str, lyrics: Lyrics, saved: Saved) {
        self.cache.lock().unwrap().insert(id.to_string(), Cached { lyrics, saved });
    }

    async fn save_offline(&self, track: &Track) {
        if !self.needs_offline(&track.id) {
            return;
        }
        let cached = self.cache.lock().unwrap().get(&track.id).map(|c| c.saved.clone());
        if let Some(saved) = cached {
            self.write_saved(&track.id, &saved);
            return;
        }
        match self.fetch_remote(track).await {
            Ok(Some(saved)) => {
                self.write_saved(&track.id, &saved);
                if let Some(l) = saved.decode() {
                    self.remember(&track.id, l, saved);
                }
            }
            Ok(None) => {
                let old = self.read_saved(&track.id).unwrap_or_default();
                self.write_saved(&track.id, &Saved { checked: now_ms(), ..old });
            }
            Err(()) => {}
        }
    }

    async fn fetch_text(&self, url: &str, lrclib: bool) -> Result<Option<String>, ()> {
        let mut req = self.ctx.http.get(url).header("User-Agent", &self.ctx.lyrics_ua);
        if lrclib {
            req = req.header("Lrclib-Client", &self.ctx.lyrics_ua);
        }
        let res = self.send(req).await.map_err(|_| ())?;
        if !res.status().is_success() {
            return Ok(None);
        }
        res.text().await.map(Some).map_err(|_| ())
    }

    async fn send(&self, req: reqwest::RequestBuilder) -> reqwest::Result<reqwest::Response> {
        let session = self.session.is_fresh().then(|| self.session.current());
        send_proxied(&self.ctx.http, req, session.as_deref()).await
    }

    async fn call(&self, url: &str) -> Option<String> {
        self.fetch_text(url, false).await.ok().flatten()
    }

    async fn find_isrc(&self, track: &Track) -> Option<String> {
        let first = track.first_artist();
        let q = format!("{} {}", track.title, first);
        let url = format!("{BASE}/search.json?q={}", enc_component(q.trim()));
        let v: serde_json::Value = serde_json::from_str(&self.call(&url).await?).ok()?;
        let hits = v.as_object()?.get("hits")?.as_array()?.clone();
        let want = norm(&track.title);
        let artist = norm(&first);
        let target = track.duration_ms as f64 / 1000.0;
        let found = objects(&hits)
            .find(|h| {
                let title = norm(&content_of(h, "title").unwrap_or_default());
                let a = norm(&content_of(h, "artist").unwrap_or_default());
                let d = double_of(h, "duration").unwrap_or(0.0);
                title == want
                    && (artist.is_empty() || a.contains(&artist) || artist.contains(&a))
                    && (target <= 0.0 || d <= 0.0 || (d - target).abs() < 4.0)
            })
            .and_then(|h| content_of(h, "isrc"));
        found
    }

    async fn lrclib(&self, track: &Track) -> Result<Option<Saved>, ()> {
        let title = track.title.trim();
        let artist = join_names(&track.artists);
        let artist = artist.trim();
        if title.is_empty() || artist.is_empty() {
            return Ok(None);
        }
        let mut q = format!("track_name={}&artist_name={}", enc(title), enc(artist));
        if let Some(album) = track.album_title.as_deref().map(str::trim).filter(|a| !a.is_empty()) {
            q.push_str(&format!("&album_name={}", enc(album)));
        }
        if track.duration_ms > 0 {
            q.push_str(&format!("&duration={}", (track.duration_ms as f64 / 1000.0).round() as i64));
        }
        if let Ok(Some(body)) = self.fetch_text(&format!("{LRCLIB}/get?{q}"), true).await {
            if let Some(o) = serde_json::from_str::<Value>(&body).ok().as_ref().and_then(Value::as_object) {
                if from_lrclib(o).is_some() {
                    return Ok(Some(Saved::lrclib(o)));
                }
            }
        }
        let Some(body) = self.fetch_text(&format!("{LRCLIB}/search?q={}", enc(&format!("{artist} {title}"))), true).await? else {
            return Ok(None);
        };
        let Ok(Value::Array(results)) = serde_json::from_str::<Value>(&body) else { return Ok(None) };
        let best = objects(&results).find(|r| str_of(r, "syncedLyrics").is_some()).or_else(|| objects(&results).next());
        Ok(best
            .filter(|o| match from_lrclib(o) {
                Some(l) if l.instrumental => norm(&content_of(o, "trackName").unwrap_or_default()) == norm(title),
                Some(_) => true,
                None => false,
            })
            .map(Saved::lrclib))
    }

    async fn ripper(&self, track: &Track) -> Option<Saved> {
        let prefs = self.prefs();
        let sources = self.ripper_sources(track, prefs != default_providers()).await?;
        pick_source(&sources, &prefs).map(saved_source)
    }

    async fn ripper_sources(&self, track: &Track, all: bool) -> Option<Vec<Value>> {
        let session = self.session.current();
        if session.is_empty() || !self.session.is_fresh() {
            return None;
        }
        let mut q = vec![("title", track.title.trim().to_string()), ("artist", track.first_artist()), ("s", session)];
        if let Some(a) = track.album_title.as_deref().map(str::trim).filter(|a| !a.is_empty()) {
            q.push(("album", a.to_string()));
        }
        if track.duration_ms > 0 {
            q.push(("duration", ((track.duration_ms as f64) / 1000.0).round().to_string()));
        }
        if let Some(i) = track.isrc.as_deref().map(str::trim).filter(|i| !i.is_empty()) {
            q.push(("isrc", i.to_string()));
        }
        if !self.prefs().iter().any(|p| p.enabled) {
            return None;
        }
        if all {
            q.push(("all", "1".to_string()));
        }
        let qs = q.iter().map(|(k, v)| format!("{k}={}", enc_component(v))).collect::<Vec<_>>().join("&");
        let res = self.ctx.http.get(format!("{DEFAULT_API_ROOT}/v2/lyrics?{qs}")).timeout(Duration::from_secs(25)).send().await.ok()?;
        if !res.status().is_success() {
            return None;
        }
        let mut v: Value = serde_json::from_str(&res.text().await.ok()?).ok()?;
        match v["sources"].take() {
            Value::Array(a) => Some(a),
            _ => None,
        }
    }

    async fn list_sources(&self, track: &Track) -> Vec<LyricsSource> {
        let prefs = self.prefs();
        let mut saved: Vec<Saved> = match self.ripper_sources(track, true).await {
            Some(sources) => ranked(&sources, &prefs).into_iter().map(|(_, s)| saved_source(s)).collect(),
            None => vec![],
        };
        if saved.is_empty() {
            for p in prefs.iter().filter(|p| p.enabled) {
                match p.id.as_str() {
                    "lrcred" => saved.extend(self.lrcred(track).await),
                    "lrclib" => saved.extend(self.lrclib(track).await.ok().flatten()),
                    _ => {}
                }
            }
        }
        let found: Vec<(Saved, Lyrics)> = saved.into_iter().filter_map(|s| s.decode().map(|l| (s, l))).filter(|(_, l)| l.synced.is_some() || l.plain.is_some()).collect();
        let now = self.cache.lock().unwrap().get(&track.id).map(|c| (c.saved.raw.clone(), c.lyrics.source.clone(), sync_tier(&c.lyrics)));
        let current = now.and_then(|(raw, label, tier)| {
            found.iter().position(|(s, _)| s.raw == raw).or_else(|| found.iter().position(|(_, l)| sync_tier(l) == tier && l.source == label))
        });
        let out = found
            .iter()
            .enumerate()
            .map(|(i, (_, l))| LyricsSource {
                index: i as u32,
                name: l.source.clone().unwrap_or_default(),
                sync: match sync_tier(l) {
                    0 => LyricsSync::Word,
                    1 => LyricsSync::Line,
                    _ => LyricsSync::Plain,
                },
                current: current == Some(i),
            })
            .collect();
        *self.found.lock().unwrap() = Some((track.id.clone(), found.into_iter().map(|(s, _)| s).collect()));
        out
    }

    async fn lrcred(&self, track: &Track) -> Option<Saved> {
        let isrc = match track.isrc.clone().filter(|i| !i.trim().is_empty()) {
            Some(i) => i,
            None => self.find_isrc(track).await?,
        };
        let raw = self.call(&format!("{BASE}/s/{}.ttml", isrc.trim())).await?;
        Some(Saved { source: SRC_LRCRED.into(), raw, checked: now_ms(), ..Default::default() })
    }

    fn prefs(&self) -> Vec<LyricsProvider> {
        self.providers.read(|p| normalize_providers(p))
    }

    async fn fetch_remote(&self, track: &Track) -> Result<Option<Saved>, ()> {
        if let Some(s) = self.ripper(track).await {
            return Ok(Some(s));
        }
        let mut result = Ok(None);
        let mut best: Option<(u8, Saved)> = None;
        for p in self.prefs().into_iter().filter(|p| p.enabled) {
            match p.id.as_str() {
                "lrcred" => {
                    if let Some((saved, l)) = self.lrcred(track).await.and_then(|s| s.decode().map(|l| (s, l))) {
                        let tier = sync_tier(&l);
                        if tier == 0 {
                            return Ok(Some(saved));
                        }
                        if best.as_ref().is_none_or(|(t, _)| tier < *t) {
                            best = Some((tier, saved));
                        }
                    }
                }
                "lrclib" => match self.lrclib(track).await {
                    Ok(Some(s)) => {
                        let tier = s.decode().map_or(2, |l| sync_tier(&l));
                        if best.as_ref().is_none_or(|(t, _)| tier < *t) {
                            best = Some((tier, s));
                        }
                    }
                    r => result = r,
                },
                _ => {}
            }
        }
        best.map_or(result, |(_, s)| Ok(Some(s)))
    }

    async fn get_inner(&self, track: Track) -> Lyrics {
        if crate::podcasts::is_episode_id(&track.id) {
            return Lyrics::default();
        }
        if let Some(l) = self.peek(track.clone()) {
            return l;
        }
        if let Some(saved) = self.read_saved(&track.id).filter(|s| !s.raw.is_empty()) {
            let fresh = if saved.glued() { self.fetch_remote(&track).await.ok().flatten().filter(|s| s.decode().is_some()) } else { None };
            if let Some(s) = &fresh {
                self.write_saved(&track.id, s);
            }
            let saved = fresh.unwrap_or(saved);
            if let Some(l) = saved.decode() {
                self.remember(&track.id, l.clone(), saved);
                return l;
            }
        }
        match self.fetch_remote(&track).await {
            Ok(Some(saved)) => {
                let Some(l) = saved.decode() else { return Lyrics::default() };
                if self.downloaded(&track.id) {
                    self.write_saved(&track.id, &saved);
                }
                self.remember(&track.id, l.clone(), saved);
                l
            }
            Ok(None) => {
                if self.downloaded(&track.id) {
                    self.write_saved(&track.id, &Saved { checked: now_ms(), ..Default::default() });
                }
                Lyrics::default()
            }
            Err(()) => Lyrics::default(),
        }
    }

    async fn google(&self, params: &str) -> Option<Value> {
        for attempt in 0..3u32 {
            if attempt > 0 {
                tokio::time::sleep(Duration::from_millis(1000 * 2u64.pow(attempt - 1))).await;
            }
            let Ok(res) = self.send(self.ctx.http.get(format!("{GOOGLE}?{params}")).timeout(Duration::from_secs(6))).await else { continue };
            if !res.status().is_success() {
                continue;
            }
            if let Some(v) = res.text().await.ok().and_then(|t| serde_json::from_str::<Value>(&t).ok()) {
                return Some(v);
            }
        }
        None
    }

    async fn translate_texts(&self, texts: &[String]) -> Vec<Option<String>> {
        let mut out = vec![None; texts.len()];
        let mut batches: Vec<Vec<usize>> = vec![];
        let mut cur: Vec<usize> = vec![];
        let mut len = 0;
        for (i, t) in texts.iter().enumerate() {
            if t.trim().is_empty() {
                continue;
            }
            let n = t.chars().count();
            if len + n > BATCH_CHARS && !cur.is_empty() {
                batches.push(std::mem::take(&mut cur));
                len = 0;
            }
            cur.push(i);
            len += n;
        }
        if !cur.is_empty() {
            batches.push(cur);
        }
        for batch in batches {
            let joined = batch.iter().map(|&i| texts[i].as_str()).collect::<Vec<_>>().join("\n");
            let Some(v) = self.google(&format!("client=gtx&sl=auto&tl=en&dt=t&q={}", enc_component(&joined))).await else { continue };
            let full: String = v
                .get(0)
                .and_then(Value::as_array)
                .map(|segs| segs.iter().filter_map(|s| s.get(0).and_then(Value::as_str)).collect())
                .unwrap_or_default();
            let parts: Vec<&str> = full.split('\n').collect();
            for (k, &i) in batch.iter().enumerate() {
                out[i] = parts.get(k).map(|p| p.trim().to_string()).filter(|p| !p.is_empty());
            }
        }
        out
    }

    async fn romanize_text(&self, text: &str) -> Option<String> {
        let v = self.google(&format!("client=gtx&sl=auto&tl=en&dt=rm&q={}", enc_component(text))).await?;
        v.get(0)?.get(0)?.get(3)?.as_str().map(str::trim).filter(|s| !s.is_empty()).map(str::to_string)
    }

    async fn augment(&self, track: Track, translate: bool) -> Lyrics {
        let mut l = self.get_inner(track.clone()).await;
        let pending: Vec<String> = lines(&l)
            .filter(|x| if translate { x.translation.is_none() && !x.text.trim().is_empty() } else { x.romanized.is_none() && !is_latin(&x.text) })
            .map(|x| x.text.clone())
            .collect::<HashSet<_>>()
            .into_iter()
            .collect();
        if pending.is_empty() {
            return l;
        }
        let results: Vec<Option<String>> = if translate {
            self.translate_texts(&pending).await
        } else {
            let mut out = vec![];
            for chunk in pending.chunks(4) {
                let mut futs = vec![];
                for t in chunk {
                    futs.push(Box::pin(self.romanize_text(t)));
                }
                out.extend(futures::future::join_all(futs).await);
            }
            out
        };
        let map: HashMap<String, String> = pending.into_iter().zip(results).filter_map(|(t, r)| r.map(|r| (t, r))).collect();
        if map.is_empty() {
            return l;
        }
        let updated = {
            let mut c = self.cache.lock().unwrap();
            c.get_mut(&track.id).map(|e| {
                apply(&mut e.lyrics, &map, translate);
                if translate { &mut e.saved.translations } else { &mut e.saved.romanized }.extend(map.clone());
                (e.lyrics.clone(), e.saved.clone())
            })
        };
        let Some((lyrics, saved)) = updated else {
            apply(&mut l, &map, translate);
            return l;
        };
        if self.path(&track.id).is_file() {
            self.write_saved(&track.id, &saved);
        }
        lyrics
    }
}

impl Default for Lyrics {
    fn default() -> Self {
        Lyrics { synced: None, plain: None, instrumental: false, plain_lines: vec![], source: None }
    }
}

#[uniffi::export]
impl LyricsApi {
    pub fn peek(&self, track: Track) -> Option<Lyrics> {
        self.cache.lock().unwrap().get(&track.id).map(|c| c.lyrics.clone())
    }

    pub async fn get(self: Arc<Self>, track: Track) -> Lyrics {
        run_ok(async move { self.get_inner(track).await }).await
    }

    pub async fn translate(self: Arc<Self>, track: Track) -> Lyrics {
        run_ok(async move { self.augment(track, true).await }).await
    }

    pub async fn romanize(self: Arc<Self>, track: Track) -> Lyrics {
        run_ok(async move { self.augment(track, false).await }).await
    }

    pub async fn sources(self: Arc<Self>, track: Track) -> Vec<LyricsSource> {
        run_ok(async move { self.list_sources(&track).await }).await
    }

    pub fn use_source(&self, track_id: String, index: u32) -> Option<Lyrics> {
        let saved = self.found.lock().unwrap().as_ref().filter(|(id, _)| *id == track_id)?.1.get(index as usize)?.clone();
        let lyrics = saved.decode()?;
        if self.downloaded(&track_id) {
            self.write_saved(&track_id, &saved);
        }
        self.remember(&track_id, lyrics.clone(), saved);
        Some(lyrics)
    }

    pub fn offset(&self, track_id: String) -> i64 {
        self.offsets.read(|m| m.get(&track_id).copied().unwrap_or(0))
    }

    pub fn set_offset(&self, track_id: String, offset_ms: i64) {
        self.offsets.update(|m| if offset_ms == 0 { m.remove(&track_id).is_some() } else { m.insert(track_id, offset_ms) != Some(offset_ms) });
    }

    pub fn providers(&self) -> Vec<LyricsProvider> {
        self.prefs()
    }

    pub fn set_providers(&self, providers: Vec<LyricsProvider>) {
        let next = normalize_providers(&providers);
        if next == self.prefs() {
            return;
        }
        self.providers.set(if next == default_providers() { vec![] } else { next });
        self.cache.lock().unwrap().clear();
    }

    pub fn export(&self, track: Track, format: LyricsFormat) -> Option<LyricsExport> {
        let l = self.peek(track.clone())?;
        export(&track, &l, format)
    }
}

pub fn export(track: &Track, l: &Lyrics, format: LyricsFormat) -> Option<LyricsExport> {
    let artist = join_names(&track.artists);
    let base = file_name(&if artist.trim().is_empty() { track.title.clone() } else { format!("{} - {}", track.title, artist) });
    let base = if base.is_empty() { "lyrics".to_string() } else { base };
    match format {
        LyricsFormat::Ttml => {
            let synced = l.synced.as_ref().filter(|s| !s.is_empty())?;
            Some(LyricsExport { filename: format!("{base}.ttml"), content: ttml(track, &artist, synced), mime: "application/ttml+xml".into() })
        }
        LyricsFormat::Lrc => {
            let synced = l.synced.as_ref().filter(|s| !s.is_empty())?;
            let mut out = format!("[ti:{}]\n", track.title);
            if !artist.is_empty() {
                out.push_str(&format!("[ar:{artist}]\n"));
            }
            if let Some(a) = track.album_title.as_deref().filter(|a| !a.is_empty()) {
                out.push_str(&format!("[al:{a}]\n"));
            }
            if let Some(s) = &l.source {
                out.push_str(&format!("[re:{s}]\n"));
            }
            for line in synced {
                out.push_str(&format!("[{}]{}\n", lrc_time(line.time_ms), line.text.trim()));
            }
            Some(LyricsExport { filename: format!("{base}.lrc"), content: out, mime: "text/plain".into() })
        }
        LyricsFormat::Plain => {
            let content = lines(l)
                .flat_map(|line| {
                    let bg = line.background.iter().map(|w| w.text.as_str()).collect::<String>().trim().to_string();
                    let bg = if bg.is_empty() || (bg.starts_with('(') && bg.ends_with(')')) { bg } else { format!("({bg})") };
                    [line.text.trim().to_string(), bg].into_iter().filter(|s| !s.is_empty())
                })
                .collect::<Vec<_>>()
                .join("\n");
            let content = if content.is_empty() { l.plain.clone().unwrap_or_default() } else { content };
            (!content.trim().is_empty()).then(|| LyricsExport { filename: format!("{base}.txt"), content, mime: "text/plain;charset=utf-8".into() })
        }
    }
}

#[cfg(test)]
mod tests {
    use super::*;
    use crate::models::ArtistRef;

    #[test]
    fn kpoe_lines_follow_the_clock() {
        let body = serde_json::json!({"type": "Word", "lyrics": [
            {"time": 1000, "duration": 6000, "text": "one", "syllabus": [{"time": 1000, "duration": 6000, "text": "one"}]},
            {"time": 9000, "duration": 1000, "text": "three", "syllabus": [{"time": 9000, "duration": 1000, "text": "three"}]},
            {"time": 4500, "duration": 2000, "text": "two", "element": {"singer": "v2"}, "syllabus": [{"time": 4000, "duration": 2000, "text": "two"}]}
        ]});
        let l = parse_kpoe(&body);
        assert_eq!(l.iter().map(|x| (x.time_ms, x.text.as_str())).collect::<Vec<_>>(), [(1000, "one"), (4000, "two"), (9000, "three")]);
        assert!(l[1].align_end);
    }

    #[test]
    fn normalizes_titles() {
        assert_eq!(norm("Song (feat. X) [Remastered] - Live at Y"), "song");
        assert_eq!(norm("Héllo, World!"), "héllo world");
        assert_eq!(norm("  A--B  "), "a b");
    }

    #[test]
    fn parses_times() {
        assert_eq!(time(Some("1500ms")), 1500);
        assert_eq!(time(Some("1:02.5")), 62500);
        assert_eq!(time(Some("12.25s")), 12250);
        assert_eq!(time(Some("00:01:00.000")), 60000);
        assert_eq!(time(Some(" ")), 0);
        assert_eq!(time(None), 0);
        assert_eq!(time(Some("x:2")), 2000);
    }

    const TTML: &str = r#"<?xml version="1.0" encoding="utf-8"?>
<tt xmlns="http://www.w3.org/ns/ttml" xmlns:ttm="http://www.w3.org/ns/ttml#metadata">
<body><div>
<p begin="10.5" end="12.0" ttm:agent="v2"><span begin="10.6" end="11.0">World</span></p>
<p begin="1.0" end="3.0" ttm:agent="v1"><span begin="1.0" end="1.5">Hel</span><span begin="1.5" end="2.0">lo</span> <span begin="2.0" end="2.5">there &amp; you</span><span ttm:role="x-bg"><span begin="2.5" end="3.5">(ooh)</span></span><span ttm:role="x-translation">Hola</span></p>
<p begin="4.0" end="5.0" ttm:agent="v1">Plain<br/>line</p>
<p begin="6" end="7"><span ttm:role="x-translation">only</span></p>
</div></body></tt>"#;

    #[test]
    fn parses_word_synced_ttml() {
        let lines = parse_ttml(TTML).unwrap();
        assert_eq!(lines.len(), 3);
        let l = &lines[0];
        assert_eq!(l.time_ms, 1000);
        assert_eq!(l.text, "Hello there & you");
        assert_eq!(l.words.len(), 3);
        assert_eq!(l.words[1].text, "lo ");
        assert_eq!(l.background, vec![LyricWord { start_ms: 2500, end_ms: 3500, text: "(ooh)".into() }]);
        assert_eq!(l.end_ms, 3500);
        assert!(l.align_end);
        assert_eq!(lines[1].text, "Plain line");
        assert_eq!(lines[2].text, "World");
        assert!(!lines[2].align_end);
        assert_eq!(lines[2].time_ms, 10500);
    }

    #[test]
    fn plain_ttml_and_errors() {
        let lines = parse_ttml(r#"<tt><body><p>One</p><p>Two</p></body></tt>"#).unwrap();
        assert!(lines.iter().all(|l| l.time_ms == 0));
        assert_eq!(lines.iter().map(|l| l.text.as_str()).collect::<Vec<_>>(), vec!["One", "Two"]);
        assert!(parse_ttml("<tt><p>&bogus;</p></tt>").is_none());
    }

    #[test]
    fn inline_alternates_attach_to_lines() {
        let lines = parse_ttml(TTML).unwrap();
        assert_eq!(lines[0].translation.as_deref(), Some("Hola"));
        assert_eq!(lines[0].romanized, None);
    }

    #[test]
    fn head_alternates_match_by_key() {
        let xml = r#"<tt xmlns="http://www.w3.org/ns/ttml" xmlns:itunes="http://music.apple.com/lyric-ttml-internal"><head><metadata><iTunesMetadata xmlns="http://music.apple.com/lyric-ttml-internal"><translations><translation xml:lang="en"><text for="L1">Like  sinking</text></translation></translations><transliterations><transliteration xml:lang="ja-Latn"><text for="L1"><span xmlns="http://www.w3.org/ns/ttml" begin="1" end="2">shizu</span><span xmlns="http://www.w3.org/ns/ttml" begin="2" end="3">mu</span> <span begin="3" end="4">you ni</span></text><text for="L2">tokete</text></transliteration></transliterations></iTunesMetadata></metadata></head><body><div><p begin="5" end="6" itunes:key="L2">溶けて</p><p begin="1" end="4" itunes:key="L1"><span begin="1" end="3">沈む</span> <span begin="3" end="4">ように</span></p></div></body></tt>"#;
        let lines = parse_ttml(xml).unwrap();
        assert_eq!(lines.len(), 2);
        assert_eq!(lines[0].text, "沈む ように");
        assert_eq!(lines[0].romanized.as_deref(), Some("shizumu you ni"));
        assert_eq!(lines[0].translation.as_deref(), Some("Like sinking"));
        assert_eq!(lines[1].romanized.as_deref(), Some("tokete"));
        assert_eq!(lines[1].translation, None);
    }

    #[test]
    fn parses_lrc() {
        let lines = parse_lrc("[ti:x]\n[00:01.50] One\n[00:03.123]\n[01:00.00][01:10.00]Two\n");
        assert_eq!(lines.iter().map(|l| (l.time_ms, l.end_ms, l.text.as_str())).collect::<Vec<_>>(), vec![(1500, 3123, "One"), (60000, 70000, "Two"), (70000, 75000, "Two")]);
    }

    #[test]
    fn lrclib_records() {
        let o = |v: Value| v.as_object().cloned().unwrap();
        let l = from_lrclib(&o(serde_json::json!({"syncedLyrics": "[00:01.00]A\n[00:02.00]B", "plainLyrics": "A\nB"}))).unwrap();
        assert_eq!(l.synced.unwrap().len(), 2);
        assert_eq!(l.source.as_deref(), Some("LRCLIB"));
        let l = from_lrclib(&o(serde_json::json!({"syncedLyrics": null, "plainLyrics": "A\n\nB"}))).unwrap();
        assert_eq!(l.plain.as_deref(), Some("A\nB"));
        assert_eq!(l.plain_lines.len(), 2);
        let l = from_lrclib(&o(serde_json::json!({"instrumental": true, "syncedLyrics": null, "plainLyrics": null}))).unwrap();
        assert!(l.instrumental);
        assert!(from_lrclib(&o(serde_json::json!({"instrumental": false}))).is_none());
    }

    #[test]
    fn ripper_sources() {
        let kpoe = serde_json::json!({"source": "Spicy Lyrics", "kind": "kpoe", "timing": 0, "body": {"type": "Word", "lyrics": [
            {"time": 1000, "duration": 1000, "text": "hello you", "element": {"singer": "v2"}, "syllabus": [
                {"text": "hel", "time": 1000, "duration": 200}, {"text": "lo ", "time": 1200, "duration": 300}, {"text": "you", "time": 1500, "duration": 500}, {"text": "(ooh)", "time": 1600, "duration": 300, "isBackground": true}]},
            {"time": 3000, "text": "next"}]}});
        let l = from_src(&kpoe).unwrap();
        assert_eq!(l.source.as_deref(), Some("Spicy Lyrics"));
        let s = l.synced.unwrap();
        assert_eq!((s[0].time_ms, s[0].end_ms, s[0].words.len(), s[0].background.len(), s[0].align_end), (1000, 2000, 3, 1, true));
        assert_eq!(s[0].words[1].text, "lo ");
        assert_eq!((s[1].time_ms, s[1].end_ms), (3000, 8000));
        let ttml = serde_json::json!({"source": "BiniLyrics", "kind": "ttml", "timing": 0, "body": TTML});
        assert!(from_src(&ttml).unwrap().synced.unwrap()[0].words.len() > 1);
        let plain = from_src(&serde_json::json!({"source": "Genius", "kind": "plain", "timing": 2, "body": "a\n\nb"})).unwrap();
        assert_eq!((plain.synced.is_none(), plain.plain_lines.len()), (true, 2));
        let lrc = from_src(&serde_json::json!({"source": "Unison", "kind": "lrc", "timing": 1, "body": "[00:01.00]A\n[00:02.00]B"})).unwrap();
        assert_eq!(lrc.synced.unwrap().len(), 2);
        let saved = Saved { source: SRC_RIPPER.into(), raw: kpoe.to_string(), ..Default::default() };
        assert_eq!(saved.decode().unwrap().source.as_deref(), Some("Spicy Lyrics"));
    }

    #[test]
    fn detects_instrumental_markers() {
        assert!(from_ttml(r#"<tt><body><p begin="1">♪</p><p begin="9">[Instrumental]</p></body></tt>"#).unwrap().instrumental);
        assert!(from_ttml(r#"<tt><body><p>Instrumental</p></body></tt>"#).unwrap().instrumental);
        assert!(!from_ttml(r#"<tt><body><p begin="1">♪ la la</p></body></tt>"#).unwrap().instrumental);
    }

    #[test]
    fn finds_saved_copies_without_spaces() {
        let saved = |source: &str, gap: &str, checked: i64| Saved {
            source: SRC_RIPPER.into(),
            raw: serde_json::json!({ "source": source, "kind": "ttml", "body": format!("<p><span>a</span>{gap}<span>b</span></p>") }).to_string(),
            checked,
            ..Default::default()
        };
        assert!(saved("LRCLIB", "", 0).glued());
        assert!(!saved("LRCLIB", " ", 0).glued());
        assert!(!saved("LRCLIB", "", SPACING_FIXED_MS).glued());
        assert!(!saved("Spicy Lyrics", "", 0).glued());
    }

    #[test]
    fn saved_round_trip_applies_alternates() {
        let mut saved = Saved { source: SRC_LRCRED.into(), raw: TTML.into(), ..Default::default() };
        saved.translations.insert("World".into(), "Mundo".into());
        saved.romanized.insert("World".into(), "warudo".into());
        let l = saved.decode().unwrap();
        let s = l.synced.unwrap();
        assert_eq!(s[0].translation.as_deref(), Some("Hola"));
        assert_eq!(s[2].translation.as_deref(), Some("Mundo"));
        assert_eq!(s[2].romanized.as_deref(), Some("warudo"));
        let back: Saved = serde_json::from_str(&serde_json::to_string(&saved).unwrap()).unwrap();
        assert_eq!(back.translations.len(), 1);
    }

    #[test]
    fn ttml_export_round_trips() {
        let synced = parse_ttml(TTML).unwrap();
        assert!(synced.iter().any(|l| l.words.len() > 1 && !l.background.is_empty() && l.translation.is_some()));
        let track = Track {
            id: "1".into(),
            title: "A & B".into(),
            artists: vec![ArtistRef { id: "a".into(), name: "X <Y>".into() }],
            album_id: None,
            album_title: None,
            artwork: None,
            duration_ms: 0,
            explicit: false,
            track_number: None,
            disc_number: None,
            playable: true,
            isrc: None,
            release_date: None,
        };
        let l = Lyrics { synced: Some(synced.clone()), ..Default::default() };
        let out = export(&track, &l, LyricsFormat::Ttml).unwrap();
        assert!(out.filename.ends_with(".ttml") && out.content.contains("itunes:timing=\"Word\""));
        let back = parse_ttml(&out.content).unwrap();
        let shape = |ls: &[LyricLine]| {
            ls.iter()
                .map(|l| {
                    let w = |ws: &[LyricWord]| ws.iter().map(|w| (w.start_ms, w.end_ms, w.text.trim().to_string())).collect::<Vec<_>>();
                    (l.time_ms, l.text.clone(), w(&l.words), w(&l.background), l.translation.clone())
                })
                .collect::<Vec<_>>()
        };
        assert_eq!(shape(&back), shape(&synced));
        assert!(export(&track, &Lyrics::default(), LyricsFormat::Ttml).is_none());
    }

    #[test]
    fn exports_lrc_and_text() {
        let track = Track {
            id: "1".into(),
            title: "Song/1".into(),
            artists: vec![ArtistRef { id: "a".into(), name: "A".into() }, ArtistRef { id: "b".into(), name: "B".into() }],
            album_id: None,
            album_title: Some("Al".into()),
            artwork: None,
            duration_ms: 0,
            explicit: false,
            track_number: None,
            disc_number: None,
            playable: true,
            isrc: None,
            release_date: None,
        };
        let l = from_ttml(TTML).unwrap();
        let lrc = export(&track, &l, LyricsFormat::Lrc).unwrap();
        assert_eq!(lrc.filename, "Song_1 - A, B.lrc");
        assert_eq!(lrc.content, "[ti:Song/1]\n[ar:A, B]\n[al:Al]\n[re:lrc.red]\n[00:01.00]Hello there & you\n[00:04.00]Plain line\n[00:10.50]World\n");
        let txt = export(&track, &l, LyricsFormat::Plain).unwrap();
        assert_eq!(txt.filename, "Song_1 - A, B.txt");
        assert_eq!(txt.content, "Hello there & you\n(ooh)\nPlain line\nWorld");
        let plain = build(vec![line(0, 0, "x".into())], false, SRC_LRCLIB).unwrap();
        assert!(export(&track, &plain, LyricsFormat::Lrc).is_none());
        assert_eq!(export(&track, &plain, LyricsFormat::Plain).unwrap().content, "x");
        assert_eq!(lrc_time(61234), "01:01.23");
    }

    #[test]
    fn latin_detection() {
        assert!(is_latin("Héllo wörld"));
        assert!(!is_latin("夜に駆ける"));
    }
}

#[cfg(test)]
mod provider_tests {
    use super::*;

    #[test]
    fn picks_by_user_order() {
        let srcs = vec![
            serde_json::json!({ "source": "lrc.red", "kind": "lrc", "timing": 1, "body": "[00:01.00]a" }),
            serde_json::json!({ "source": "Spicy Lyrics (Apple Music)", "kind": "lrc", "timing": 1, "body": "[00:01.00]b" }),
            serde_json::json!({ "source": "LRCLIB", "kind": "lrc", "timing": 1, "body": "[00:01.00]c" }),
        ];
        let mut prefs = normalize_providers(&[LyricsProvider { id: "spicy".into(), name: String::new(), enabled: true }]);
        assert_eq!(prefs[0].id, "spicy");
        assert_eq!(prefs.len(), PROVIDERS.len());
        assert_eq!(pick_source(&srcs, &prefs).unwrap()["source"], "Spicy Lyrics (Apple Music)");
        prefs[0].enabled = false;
        assert_eq!(pick_source(&srcs, &prefs).unwrap()["source"], "lrc.red");
        prefs.iter_mut().for_each(|p| p.enabled = p.id == "lrclib");
        assert_eq!(pick_source(&srcs, &prefs).unwrap()["source"], "LRCLIB");
        assert_eq!(provider_of("LyricsPlus (KPoe)"), "lyricsplus");
    }

    #[test]
    fn prefers_better_synced_sources() {
        let word = r#"<tt itunes:timing="Word"><body><div><p begin="1.0" end="3.0"><span begin="1.0" end="2.0">a</span> <span begin="2.0" end="3.0">b</span></p></div></body></tt>"#;
        let plain = serde_json::json!({ "source": "Genius", "kind": "plain", "timing": 2, "body": "a b" });
        let line = serde_json::json!({ "source": "LRCLIB", "kind": "lrc", "timing": 1, "body": "[00:01.00]a b" });
        let line2 = serde_json::json!({ "source": "Unison", "kind": "lrc", "timing": 1, "body": "[00:01.00]a b" });
        let words = serde_json::json!({ "source": "BiniLyrics", "kind": "ttml", "timing": 0, "body": word });
        let on = |id: &str| LyricsProvider { id: id.into(), name: String::new(), enabled: true };
        let mut prefs = normalize_providers(&[on("genius"), on("lrclib"), on("unison"), on("bini")]);
        let name = |v: Option<&Value>| v.map(|s| s["source"].as_str().unwrap().to_string());
        let all = vec![plain.clone(), line2.clone(), line.clone(), words];
        assert_eq!(name(pick_source(&all, &prefs)).as_deref(), Some("BiniLyrics"));
        prefs.iter_mut().filter(|p| p.id == "bini").for_each(|p| p.enabled = false);
        assert_eq!(name(pick_source(&all, &prefs)).as_deref(), Some("LRCLIB"));
        assert_eq!(name(pick_source(&[plain], &prefs)).as_deref(), Some("Genius"));
        assert_eq!(name(pick_source(&[], &prefs)), None);
    }

    #[test]
    fn matches_provider_labels() {
        assert_eq!(provider_of("LRCLIB (unsynced)"), "lrclib");
    }
}
