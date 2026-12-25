use crate::appearance::ThemePalette;
use crate::http::Ctx;
use crate::rt::run_ok;
use regex::Regex;
use serde::{Deserialize, Serialize};
use serde_json::{Map, Value};
use std::path::PathBuf;
use std::sync::{Arc, LazyLock};

pub const SHARE_PREFIX: &str = "MT1.";
const MAX_CODE: usize = 6000;

static FONT: LazyLock<Regex> = LazyLock::new(|| Regex::new(r"^[A-Za-z0-9][A-Za-z0-9 ]{0,47}$").unwrap());
static CODE: LazyLock<Regex> = LazyLock::new(|| Regex::new(r"MT1\.[A-Za-z0-9_-]+").unwrap());
static FONT_URL: LazyLock<Regex> = LazyLock::new(|| Regex::new(r"url\((https://fonts\.gstatic\.com/[A-Za-z0-9_./-]+)\)").unwrap());

const SIDEBAR_SIDES: [&str; 2] = ["left", "right"];
const PLAYER_STYLES: [&str; 3] = ["floating", "docked", "minimal"];
const CARD_SIZES: [&str; 3] = ["small", "medium", "large"];
const COVER_SHAPES: [&str; 3] = ["rounded", "square", "circle"];
const TEXT_CASES: [&str; 3] = ["normal", "upper", "lower"];

#[derive(Debug, Clone, PartialEq, Serialize, Deserialize, uniffi::Record)]
#[serde(rename_all = "camelCase")]
pub struct ThemeColors {
    pub background: String,
    pub surface: String,
    pub surface2: String,
    pub surface3: String,
    pub border: String,
    pub text: String,
    pub muted: String,
    pub accent: String,
    pub on_accent: String,
    pub danger: String,
}

#[derive(Debug, Clone, PartialEq, Serialize, Deserialize, uniffi::Record)]
pub struct ThemeFonts {
    pub body: String,
    pub display: String,
}

#[derive(Debug, Clone, PartialEq, Serialize, Deserialize, uniffi::Record)]
pub struct ThemeScale {
    pub text: f64,
    pub radius: f64,
    pub density: f64,
    pub weight: f64,
}

#[derive(Debug, Clone, PartialEq, Serialize, Deserialize, uniffi::Record)]
pub struct ThemeLayout {
    pub sidebar: String,
    pub player: String,
    pub cards: String,
    pub covers: String,
    pub headings: String,
}

#[derive(Debug, Clone, PartialEq, Serialize, Deserialize, uniffi::Record)]
pub struct ThemeEffects {
    pub blur: bool,
    pub glass: bool,
    pub shadows: bool,
    pub glow: f64,
    pub borders: bool,
}

#[derive(Debug, Clone, PartialEq, Serialize, Deserialize, uniffi::Record)]
pub struct ThemeSpec {
    pub v: u32,
    pub name: String,
    pub author: String,
    pub scheme: String,
    pub colors: ThemeColors,
    pub fonts: ThemeFonts,
    pub scale: ThemeScale,
    pub layout: ThemeLayout,
    pub effects: ThemeEffects,
}

fn hex(v: Option<&Value>) -> Option<String> {
    let s = v?.as_str()?.trim().to_ascii_lowercase();
    let body = s.strip_prefix('#')?;
    if !body.chars().all(|c| c.is_ascii_hexdigit()) {
        return None;
    }
    match body.len() {
        6 => Some(s),
        3 => Some(format!("#{}", body.chars().flat_map(|c| [c, c]).collect::<String>())),
        _ => None,
    }
}

pub fn clean_font(v: Option<&Value>) -> String {
    let Some(s) = v.and_then(Value::as_str) else { return String::new() };
    let name = s.split_whitespace().collect::<Vec<_>>().join(" ");
    if FONT.is_match(&name) {
        name
    } else {
        String::new()
    }
}

fn text(v: Option<&Value>, max: usize, fallback: &str) -> String {
    let Some(s) = v.and_then(Value::as_str) else { return fallback.into() };
    let kept: String = s.chars().filter(|&c| c >= ' ' && c != '\u{7f}' && c != '<' && c != '>').collect();
    let out: String = kept.trim().chars().take(max).collect();
    if out.is_empty() {
        fallback.into()
    } else {
        out
    }
}

fn number(v: Option<&Value>, min: f64, max: f64, fallback: f64) -> f64 {
    match v.and_then(Value::as_f64).filter(|n| n.is_finite()) {
        Some(n) => (n.clamp(min, max) * 100.0).round() / 100.0,
        None => fallback,
    }
}

fn pick(options: &[&str], v: Option<&Value>, fallback: &str) -> String {
    v.and_then(Value::as_str).filter(|s| options.contains(s)).unwrap_or(fallback).into()
}

fn flag(v: Option<&Value>, fallback: bool) -> bool {
    v.and_then(Value::as_bool).unwrap_or(fallback)
}

fn rgb(h: &str) -> u32 {
    u32::from_str_radix(&h[1..], 16).unwrap_or(0)
}

pub fn luminance(h: &str) -> f64 {
    let v = rgb(h);
    let ch = |c: u32| {
        let s = c as f64 / 255.0;
        if s <= 0.03928 {
            s / 12.92
        } else {
            ((s + 0.055) / 1.055).powf(2.4)
        }
    };
    0.2126 * ch((v >> 16) & 255) + 0.7152 * ch((v >> 8) & 255) + 0.0722 * ch(v & 255)
}

pub fn contrast(a: &str, b: &str) -> f64 {
    let (x, y) = (luminance(a), luminance(b));
    (x.max(y) + 0.05) / (x.min(y) + 0.05)
}

pub fn mix(a: &str, b: &str, amount: f64) -> String {
    let (x, y) = (rgb(a), rgb(b));
    let ch = |s: u32| (((x >> s) & 255) as f64 * amount + ((y >> s) & 255) as f64 * (1.0 - amount)).round() as u32;
    format!("#{:02x}{:02x}{:02x}", ch(16), ch(8), ch(0))
}

fn readable(fg: String, bg: &str) -> String {
    if contrast(&fg, bg) >= 3.0 {
        fg
    } else if luminance(bg) > 0.4 {
        "#111111".into()
    } else {
        "#f5f5f5".into()
    }
}

pub fn validate(input: &Value) -> ThemeSpec {
    let empty = Map::new();
    let obj = |v: Option<&Value>| v.and_then(Value::as_object).cloned().unwrap_or_default();
    let raw = input.as_object().unwrap_or(&empty);
    let colors_in = obj(raw.get("colors"));
    let given = |k: &str| hex(colors_in.get(k));
    let light = raw.get("scheme").and_then(Value::as_str) == Some("light");
    let background = given("background").unwrap_or_else(|| if light { "#f5f5f5" } else { "#0a0a0a" }.into());
    let dark_bg = luminance(&background) > 0.4;
    let ink = readable(given("text").unwrap_or_else(|| if dark_bg { "#111111" } else { "#f5f5f5" }.into()), &background);
    let accent = given("accent").unwrap_or_else(|| ink.clone());
    let derived = |k: &str, amount: f64| given(k).unwrap_or_else(|| mix(&ink, &background, amount));
    let on_accent = readable(given("onAccent").unwrap_or_else(|| if luminance(&accent) > 0.4 { "#000000" } else { "#ffffff" }.into()), &accent);
    let colors = ThemeColors {
        surface: derived("surface", 0.05),
        surface2: derived("surface2", 0.1),
        surface3: derived("surface3", 0.16),
        border: derived("border", 0.14),
        muted: derived("muted", 0.6),
        text: ink.clone(),
        on_accent,
        danger: given("danger").unwrap_or_else(|| "#f87171".into()),
        accent,
        background: background.clone(),
    };
    let scheme = pick(&["dark", "light"], raw.get("scheme"), if dark_bg { "light" } else { "dark" });
    let fonts = obj(raw.get("fonts"));
    let scale = obj(raw.get("scale"));
    let layout = obj(raw.get("layout"));
    let effects = obj(raw.get("effects"));
    let body = clean_font(fonts.get("body"));
    ThemeSpec {
        v: 1,
        name: text(raw.get("name"), 40, "Custom"),
        author: text(raw.get("author"), 40, ""),
        scheme,
        colors,
        fonts: ThemeFonts { body: if body.is_empty() { "Inter".into() } else { body }, display: clean_font(fonts.get("display")) },
        scale: ThemeScale {
            text: number(scale.get("text"), 0.8, 1.4, 1.0),
            radius: number(scale.get("radius"), 0.0, 2.5, 1.0),
            density: number(scale.get("density"), 0.7, 1.4, 1.0),
            weight: number(scale.get("weight"), 0.8, 1.3, 1.0),
        },
        layout: ThemeLayout {
            sidebar: pick(&SIDEBAR_SIDES, layout.get("sidebar"), "left"),
            player: pick(&PLAYER_STYLES, layout.get("player"), "floating"),
            cards: pick(&CARD_SIZES, layout.get("cards"), "medium"),
            covers: pick(&COVER_SHAPES, layout.get("covers"), "rounded"),
            headings: pick(&TEXT_CASES, layout.get("headings"), "normal"),
        },
        effects: ThemeEffects {
            blur: flag(effects.get("blur"), true),
            glass: flag(effects.get("glass"), flag(effects.get("blur"), true)),
            shadows: flag(effects.get("shadows"), true),
            glow: number(effects.get("glow"), 0.0, 1.0, 0.0),
            borders: flag(effects.get("borders"), true),
        },
    }
}

pub(crate) fn revalidate(spec: &ThemeSpec) -> ThemeSpec {
    validate(&serde_json::to_value(spec).unwrap_or(Value::Null))
}

const B64: &[u8; 64] = b"ABCDEFGHIJKLMNOPQRSTUVWXYZabcdefghijklmnopqrstuvwxyz0123456789-_";

fn b64url_encode(bytes: &[u8]) -> String {
    let mut out = String::with_capacity(bytes.len() * 4 / 3 + 4);
    for chunk in bytes.chunks(3) {
        let n = chunk.iter().enumerate().fold(0u32, |acc, (i, &b)| acc | (b as u32) << (16 - 8 * i));
        for i in 0..=chunk.len() {
            out.push(B64[(n >> (18 - 6 * i) & 63) as usize] as char);
        }
    }
    out
}

fn b64url_decode(s: &str) -> Option<Vec<u8>> {
    let mut out = Vec::with_capacity(s.len() * 3 / 4);
    let (mut acc, mut bits) = (0u32, 0u32);
    for c in s.bytes() {
        let v = B64.iter().position(|&b| b == c)? as u32;
        acc = acc << 6 | v;
        bits += 6;
        if bits >= 8 {
            bits -= 8;
            out.push((acc >> bits & 255) as u8);
        }
    }
    Some(out)
}

#[uniffi::export]
pub fn theme_encode(spec: ThemeSpec) -> String {
    let json = serde_json::to_string(&revalidate(&spec)).unwrap_or_default();
    format!("{SHARE_PREFIX}{}", b64url_encode(json.as_bytes()))
}

#[uniffi::export]
pub fn theme_decode(input: String) -> Option<ThemeSpec> {
    let trimmed = input.trim();
    if let Some(m) = CODE.find(trimmed) {
        let code = m.as_str();
        if code.len() > MAX_CODE {
            return None;
        }
        let bytes = b64url_decode(&code[SHARE_PREFIX.len()..])?;
        let value: Value = serde_json::from_slice(&bytes).ok()?;
        return Some(validate(&value));
    }
    if trimmed.starts_with('{') && trimmed.len() <= MAX_CODE {
        let value: Value = serde_json::from_str(trimmed).ok()?;
        if value.get("v").and_then(Value::as_u64) == Some(1) {
            return Some(validate(&value));
        }
    }
    None
}

#[uniffi::export]
pub fn theme_validate(spec: ThemeSpec) -> ThemeSpec {
    revalidate(&spec)
}

#[uniffi::export]
pub fn theme_default() -> ThemeSpec {
    validate(&Value::Null)
}

#[uniffi::export]
pub fn theme_spec_palette(spec: ThemeSpec) -> ThemePalette {
    let s = revalidate(&spec);
    let c = &s.colors;
    ThemePalette {
        id: "custom".into(),
        light: s.scheme == "light",
        background: rgb(&c.background),
        surface: rgb(&c.surface),
        raised: rgb(&c.surface2),
        elevated: rgb(&c.surface3),
        line: rgb(&c.border),
        text: rgb(&c.text),
        muted: rgb(&c.muted),
        faint: rgb(&mix(&c.muted, &c.background, 0.55)),
        accent: rgb(&c.accent),
        on_text: rgb(&c.on_accent),
        error: rgb(&c.danger),
    }
}

#[uniffi::export]
pub fn theme_presets() -> Vec<ThemeSpec> {
    let presets = [
        r##"{"name":"Paper","scheme":"light","colors":{"background":"#f4efe6","surface":"#ebe4d8","surface2":"#e2d9ca","surface3":"#d6ccbb","border":"#d6ccbb","text":"#2b2620","muted":"#6f655a","accent":"#b4532a","onAccent":"#ffffff","danger":"#b42318"},"fonts":{"body":"Source Serif 4","display":"Fraunces"},"scale":{"radius":0.4,"density":1.1},"layout":{"player":"docked","covers":"square","headings":"normal"},"effects":{"blur":false,"shadows":false}}"##,
        r##"{"name":"Neon","scheme":"dark","colors":{"background":"#07060d","surface":"#110f1f","surface2":"#1a1730","surface3":"#252042","border":"#2c2650","text":"#ece9ff","muted":"#9a93c9","accent":"#ff2bd6","onAccent":"#0b0014","danger":"#ff5577"},"fonts":{"body":"Space Grotesk","display":"Orbitron"},"scale":{"radius":1.4,"weight":1.1},"layout":{"cards":"large","headings":"upper"},"effects":{"glow":0.8}}"##,
        r##"{"name":"Terminal","scheme":"dark","colors":{"background":"#000000","surface":"#050f05","surface2":"#0a1a0a","surface3":"#123012","border":"#1c4a1c","text":"#33ff66","muted":"#1fa347","accent":"#33ff66","onAccent":"#000000","danger":"#ff4444"},"fonts":{"body":"JetBrains Mono","display":"VT323"},"scale":{"radius":0,"density":0.85,"text":0.95},"layout":{"player":"minimal","covers":"square","headings":"upper","cards":"small"},"effects":{"blur":false,"shadows":false,"glow":0.4}}"##,
        r##"{"name":"Soft","scheme":"light","colors":{"background":"#fbf7ff","surface":"#f3ecfb","surface2":"#ebe1f7","surface3":"#dfd2f0","border":"#e3d8f2","text":"#2d2540","muted":"#776b8f","accent":"#7c5cff","onAccent":"#ffffff","danger":"#e5484d"},"fonts":{"body":"Nunito","display":"Quicksand"},"scale":{"radius":2,"density":1.15},"layout":{"covers":"circle","cards":"large"}}"##,
    ];
    presets.iter().filter_map(|p| serde_json::from_str::<Value>(p).ok()).map(|v| validate(&v)).collect()
}

#[derive(uniffi::Object)]
pub struct ThemeFontsLoader {
    ctx: Arc<Ctx>,
}

impl ThemeFontsLoader {
    pub fn new(ctx: Arc<Ctx>) -> Self {
        ThemeFontsLoader { ctx }
    }

    async fn fetch(&self, family: String, weight: u32) -> Option<String> {
        let name = clean_font(Some(&Value::String(family)));
        if name.is_empty() {
            return None;
        }
        let weight = weight.clamp(100, 900) / 100 * 100;
        let dir = self.ctx.data_dir.join("fonts");
        let path: PathBuf = dir.join(format!("{}-{weight}.ttf", name.replace(' ', "_")));
        if tokio::fs::metadata(&path).await.is_ok_and(|m| m.len() > 0) {
            return Some(path.to_string_lossy().into_owned());
        }
        let css_url = format!("https://fonts.googleapis.com/css2?family={}:wght@{weight}", name.replace(' ', "+"));
        let css = self.ctx.http.get(&css_url).header("User-Agent", "Mozilla/4.0").send().await.ok()?.error_for_status().ok()?.text().await.ok()?;
        let font_url = FONT_URL.captures(&css)?.get(1)?.as_str().to_string();
        let bytes = self.ctx.http.get(&font_url).send().await.ok()?.error_for_status().ok()?.bytes().await.ok()?;
        if bytes.len() < 4 || bytes.len() > 8 * 1024 * 1024 || !matches!(&bytes[..4], [0, 1, 0, 0] | b"OTTO" | b"true") {
            return None;
        }
        tokio::fs::create_dir_all(&dir).await.ok()?;
        let tmp = path.with_extension("part");
        tokio::fs::write(&tmp, &bytes).await.ok()?;
        tokio::fs::rename(&tmp, &path).await.ok()?;
        Some(path.to_string_lossy().into_owned())
    }
}

#[uniffi::export]
impl ThemeFontsLoader {
    pub async fn font_file(self: Arc<Self>, family: String, weight: u32) -> Option<String> {
        run_ok(async move { self.fetch(family, weight).await }).await
    }
}

#[cfg(test)]
mod tests {
    use super::*;
    use serde_json::json;

    #[test]
    fn round_trip() {
        let p = theme_presets();
        assert_eq!(p.len(), 4);
        for t in p {
            assert_eq!(theme_decode(theme_encode(t.clone())), Some(t.clone()));
            assert_eq!(theme_decode(format!("https://monochrome.st/settings#theme={}", theme_encode(t.clone()))), Some(t));
        }
    }

    #[test]
    fn hostile() {
        let t = validate(&json!({"name":"<script>\u{0}x","colors":{"background":"red","text":"#fff"},"fonts":{"body":"x;}@import url(evil)"},"scale":{"text":99,"radius":-5},"layout":{"player":"evil"},"effects":{"glow":"1"},"extra":1}));
        assert_eq!(t.name, "scriptx");
        assert_eq!(t.colors.background, "#0a0a0a");
        assert_eq!(t.colors.text, "#ffffff");
        assert_eq!(t.fonts.body, "Inter");
        assert_eq!((t.scale.text, t.scale.radius), (1.4, 0.0));
        assert_eq!(t.layout.player, "floating");
        assert_eq!(t.effects.glow, 0.0);
    }

    #[test]
    fn glass_follows_blur_until_set() {
        let glass = |effects: Value| validate(&json!({ "effects": effects })).effects.glass;
        assert!(glass(json!({})));
        assert!(!glass(json!({"blur": false})));
        assert!(glass(json!({"blur": false, "glass": true})));
        assert!(!glass(json!({"blur": true, "glass": false})));
        let mut t = theme_presets().remove(1);
        t.effects.glass = false;
        assert_eq!(theme_decode(theme_encode(t.clone())), Some(t));
    }

    #[test]
    fn contrast_and_derive() {
        let t = validate(&json!({"scheme":"light","colors":{"background":"#ffffff","text":"#fefefe","accent":"#ffff00"}}));
        assert!(contrast(&t.colors.text, &t.colors.background) >= 3.0);
        assert!(contrast(&t.colors.on_accent, &t.colors.accent) >= 3.0);
        assert_eq!(t.colors.surface, mix(&t.colors.text, "#ffffff", 0.05));
        assert_eq!(theme_decode("MT1.@@@".into()), None);
        assert_eq!(theme_decode("garbage".into()), None);
        assert_eq!(b64url_decode(&b64url_encode(b"ab")).unwrap(), b"ab");
        assert_eq!(b64url_encode(b"\xfb\xff"), "-_8");
    }

    #[test]
    fn matches_web_code() {
        let web = "MT1.eyJ2IjoxLCJuYW1lIjoiWCIsInNjaGVtZSI6ImRhcmsifQ";
        let t = theme_decode(web.into()).unwrap();
        assert_eq!(t.name, "X");
        assert_eq!(t.scheme, "dark");
    }
}
