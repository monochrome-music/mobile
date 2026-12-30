uniffi::setup_scaffolding!();

mod account;
mod audio;
mod automix;
mod blocking;
mod cast;
mod appearance;
mod catalog;
mod community_themes;
mod connect;
mod data;
mod covers;
mod custom_covers;
mod downloads;
mod dsp;
mod error;
mod export;
mod home;
mod http;
mod json;
mod legacy;
mod library;
mod links;
mod listener;
mod lyrics;
mod messages;
mod mixes;
mod models;
mod pins;
mod pages;
mod party;
mod playlist_io;
mod playlist_link;
mod playlists;
mod podcasts;
mod theme_spec;
mod radio;
mod profile;
mod recommendations;
mod rt;
mod scrobble;
mod session;
mod shared;
mod smart;
mod store;
mod streams;
mod sync;
mod tags;
mod unreleased;
mod user_fonts;

pub use account::*;
pub use audio::{replay_gain_info, replay_gain_scale, ReplayGainInfo};
pub use automix::{
    automix_fits_budget, automix_plan, automix_session, automix_should_prepare, AutomixAnalyzer, AutomixCache, AutomixDeck, AutomixMoment,
    AutomixOptions, AutomixPlan, AutomixSession, AutomixState, AutomixStyle,
};
pub use blocking::{BlockedArtist, BlockedContent, BlockedEntry, Blocking};
pub use appearance::*;
pub use cast::{Cast, CastDevice, CastEnd, CastListener, CastStatus};
pub use catalog::*;
pub use community_themes::{CommunitySort, CommunityTheme, CommunityThemePage};
pub use custom_covers::{cover_key, CoverKind, CustomCovers, CustomCoversState};
pub use downloads::{DownloadItem, DownloadProgress, DownloadSettings, DownloadState, DownloadSummary, Downloads, DownloadsState};
pub use dsp::*;
pub use error::*;
pub use home::*;
pub use library::*;
pub use links::{LinkTarget, TrackPage};
pub use listener::*;
pub use lyrics::*;
pub use messages::{core_message, CoreMessage};
pub use mixes::{saved_mix_seed, Mix, MixPage};
pub use models::*;
pub use party::*;
pub use pins::{PinnedItem, Pins};
pub use playlist_io::*;
pub use playlists::*;
pub use podcasts::*;
pub use theme_spec::*;
pub use profile::*;
pub use recommendations::*;
pub use scrobble::*;
pub use session::*;
pub use shared::{InvitePreview, PlaylistMember, SharedInfo, SharedPlaylists};
pub use smart::*;
pub use streams::*;
pub use sync::{is_url, CloudSync, SyncStatus};
pub use unreleased::*;

use crate::downloads::DownloadIndex;
use crate::http::{Ctx, DEFAULT_API_ROOT};
use crate::rt::run;
use crate::store::JsonFile;
use serde::{Deserialize, Serialize};
use std::collections::HashMap;
use std::path::PathBuf;
use std::sync::Arc;

const LYRICS_UA: &str = "Monochrome-Android/0.2 (https://monochrome.st)";

#[derive(Debug, Clone, uniffi::Record)]
pub struct CoreConfig {
    pub data_dir: String,
    pub user_agent: String,
    #[uniffi(default = None)]
    pub lyrics_user_agent: Option<String>,
}

#[derive(Debug, Clone, Default, uniffi::Record)]
pub struct LegacyData {
    #[uniffi(default = None)]
    pub api_root: Option<String>,
    #[uniffi(default = None)]
    pub session: Option<String>,
    #[uniffi(default = 0)]
    pub session_expires: i64,
    #[uniffi(default)]
    pub stream_probes: HashMap<String, String>,
}

#[derive(Debug, Clone, Default, Serialize, Deserialize)]
#[serde(rename_all = "camelCase")]
struct Settings {
    #[serde(default, skip_serializing_if = "Option::is_none")]
    api_root: Option<String>,
    #[serde(default, skip_serializing_if = "std::ops::Not::not")]
    legacy_imported: bool,
}

#[derive(uniffi::Object)]
pub struct MonoCore {
    ctx: Arc<Ctx>,
    settings: JsonFile<Settings>,
    listener: Arc<dyn CoreListener>,
    catalog: Arc<Catalog>,
    podcasts: Arc<Podcasts>,
    unreleased: Arc<Unreleased>,
    theme_fonts: Arc<ThemeFontsLoader>,
    session: Arc<Session>,
    streams: Arc<Streams>,
    lyrics: Arc<LyricsApi>,
    library: Arc<Library>,
    playlists: Arc<Playlists>,
    recommendations: Arc<Recommendations>,
    account: Arc<Account>,
    sync: Arc<CloudSync>,
    home: Arc<Home>,
    downloads: Arc<Downloads>,
    connect: Arc<connect::Connect>,
    cast: Arc<Cast>,
    custom_covers: Arc<CustomCovers>,
    smart: Arc<SmartPlaylists>,
    shared: Arc<SharedPlaylists>,
    party: Arc<Party>,
}

#[uniffi::export]
impl MonoCore {
    #[uniffi::constructor]
    pub fn new(config: CoreConfig, storage: Arc<dyn SecureStorage>, challenge: Arc<dyn ChallengeHandler>, listener: Arc<dyn CoreListener>) -> Arc<Self> {
        let dir = PathBuf::from(&config.data_dir);
        let _ = std::fs::create_dir_all(&dir);
        let settings: JsonFile<Settings> = JsonFile::load(dir.join("settings.json"));
        let root = settings.read(|s| s.api_root.clone()).unwrap_or_else(|| DEFAULT_API_ROOT.into());
        let ctx = Arc::new(Ctx::new(dir, &config.user_agent, config.lyrics_user_agent.unwrap_or_else(|| LYRICS_UA.into()), root));
        blocking::init(&ctx);
        let catalog = Arc::new(Catalog::new(ctx.clone()));
        let podcasts = Arc::new(Podcasts::new(ctx.clone()));
        let unreleased = Arc::new(Unreleased::new(ctx.clone()));
        let theme_fonts = Arc::new(ThemeFontsLoader::new(ctx.clone()));
        let session = Arc::new(Session::new(ctx.clone(), challenge));
        let index = Arc::new(DownloadIndex::new(&ctx.data_dir));
        let streams = Arc::new(Streams::new(ctx.clone(), session.clone(), index.clone(), listener.clone()));
        let lyrics = LyricsApi::new(ctx.clone(), session.clone(), index.clone());
        let library = Arc::new(Library::new(ctx.file("library.json"), listener.clone()));
        let playlists = Arc::new(Playlists::new(ctx.file("playlists.json"), listener.clone()));
        let (lib, pl) = (library.get(), playlists.get());
        let saved = lib.liked.iter().map(|t| &t.track).chain(lib.history.iter().map(|h| &h.track));
        saved.chain(pl.playlists.iter().flat_map(|p| p.tracks.iter()).map(|t| &t.track)).for_each(legacy::note_track);
        library.store.observe(Box::new(|_, b| {
            unreleased::keep(b.liked.iter().map(|t| t.track.id.as_str()).chain(b.history.iter().map(|h| h.track.id.as_str())));
        }));
        playlists.store.observe(Box::new(|_, b| {
            unreleased::keep(b.playlists.iter().flat_map(|p| p.tracks.iter()).map(|t| t.track.id.as_str()));
        }));
        let recommendations = Arc::new(Recommendations::new(ctx.clone()));
        let account = Account::new(ctx.clone(), storage, listener.clone());
        let sync = CloudSync::new(&ctx, account.clone(), library.clone(), playlists.clone(), listener.clone());
        let shared = SharedPlaylists::new(account.clone(), playlists.clone());
        let home = Arc::new(Home::new(recommendations.clone(), library.clone(), playlists.clone(), listener.clone()));
        let downloads = Downloads::new(ctx.clone(), session.clone(), streams.clone(), library.clone(), index, listener.clone());
        let connect = connect::Connect::new(account.clone());
        let party = Party::new(ctx.file("party.json"), account.clone());
        let custom_covers = Arc::new(CustomCovers::new(&ctx.data_dir, listener.clone()));
        let smart = Arc::new(SmartPlaylists::new(ctx.file("listening.json"), library.clone(), playlists.clone()));
        let cast = Cast::new(streams.clone(), library.clone(), recommendations.clone(), smart.clone());
        Arc::new(MonoCore { ctx, settings, listener, catalog, podcasts, unreleased, theme_fonts, session, streams, lyrics, library, playlists, recommendations, account, sync, home, downloads, connect, cast, custom_covers, smart, shared, party })
    }

    pub fn catalog(&self) -> Arc<Catalog> {
        self.catalog.clone()
    }

    pub fn podcasts(&self) -> Arc<Podcasts> {
        self.podcasts.clone()
    }

    pub fn unreleased(&self) -> Arc<Unreleased> {
        self.unreleased.clone()
    }

    pub fn theme_fonts(&self) -> Arc<ThemeFontsLoader> {
        self.theme_fonts.clone()
    }

    pub fn session(&self) -> Arc<Session> {
        self.session.clone()
    }

    pub fn streams(&self) -> Arc<Streams> {
        self.streams.clone()
    }

    pub fn lyrics(&self) -> Arc<LyricsApi> {
        self.lyrics.clone()
    }

    pub fn library(&self) -> Arc<Library> {
        self.library.clone()
    }

    pub fn playlists(&self) -> Arc<Playlists> {
        self.playlists.clone()
    }

    pub fn cast(&self) -> Arc<Cast> {
        self.cast.clone()
    }

    pub fn smart(&self) -> Arc<SmartPlaylists> {
        self.smart.clone()
    }

    pub fn shared(&self) -> Arc<SharedPlaylists> {
        self.shared.clone()
    }

    pub fn party(&self) -> Arc<Party> {
        self.party.clone()
    }

    pub fn recommendations(&self) -> Arc<Recommendations> {
        self.recommendations.clone()
    }

    pub fn account(&self) -> Arc<Account> {
        self.account.clone()
    }

    pub fn sync(&self) -> Arc<CloudSync> {
        self.sync.clone()
    }

    pub fn home(&self) -> Arc<Home> {
        self.home.clone()
    }

    pub fn downloads(&self) -> Arc<Downloads> {
        self.downloads.clone()
    }

    pub fn connect(&self) -> Arc<connect::Connect> {
        self.connect.clone()
    }

    pub fn custom_covers(&self) -> Arc<CustomCovers> {
        self.custom_covers.clone()
    }

    pub fn api_root(&self) -> String {
        self.ctx.root()
    }

    pub fn is_default_api_root(&self) -> bool {
        self.ctx.is_default_root()
    }

    pub fn set_api_root(&self, root: Option<String>) {
        let root = root.map(crate::http::canonical_root).filter(|r| r != DEFAULT_API_ROOT);
        let value = root.clone().unwrap_or_else(|| DEFAULT_API_ROOT.into());
        if value == self.ctx.root() {
            return;
        }
        self.ctx.set_root(value.clone());
        self.settings.update(|s| {
            s.api_root = root;
            true
        });
        self.session.invalidate();
        self.streams.clear();
        self.listener.on_api_root(value);
    }

    pub fn needs_legacy_import(&self) -> bool {
        !self.settings.read(|s| s.legacy_imported)
    }

    pub fn import_legacy(&self, data: LegacyData) {
        if !self.needs_legacy_import() {
            return;
        }
        if let Some(root) = data.api_root.filter(|r| !r.is_empty()) {
            if self.settings.read(|s| s.api_root.is_none()) {
                self.ctx.set_root(root.clone());
                self.settings.update(|s| {
                    s.api_root = Some(root.clone());
                    true
                });
                self.listener.on_api_root(root);
            }
        }
        if let Some(s) = data.session.filter(|s| !s.is_empty()) {
            self.session.import(s, data.session_expires);
        }
        if !data.stream_probes.is_empty() {
            self.streams.import_saved(data.stream_probes);
        }
        self.settings.update(|s| {
            s.legacy_imported = true;
            true
        });
    }
}

#[derive(Debug, Clone, uniffi::Record)]
pub struct HttpResponse {
    pub status: u16,
    pub content_type: Option<String>,
    pub content_range: Option<String>,
    pub content_length: Option<u64>,
    pub body: Vec<u8>,
}

#[uniffi::export]
impl MonoCore {
    pub async fn fetch(self: Arc<Self>, url: String, range: Option<String>) -> Result<HttpResponse> {
        let http = self.ctx.http.clone();
        run(async move {
            let mut req = http.get(&url);
            if let Some(r) = range {
                req = req.header(reqwest::header::RANGE, r);
            }
            let res = req.send().await?;
            let header = |k: reqwest::header::HeaderName| res.headers().get(k).and_then(|v| v.to_str().ok()).map(str::to_string);
            let content_type = header(reqwest::header::CONTENT_TYPE);
            let content_range = header(reqwest::header::CONTENT_RANGE);
            let content_length = res.content_length();
            let status = res.status().as_u16();
            let body = res.bytes().await?.to_vec();
            Ok(HttpResponse { status, content_type, content_range, content_length, body })
        })
        .await
    }
}

#[uniffi::export]
pub fn default_api_root() -> String {
    DEFAULT_API_ROOT.into()
}

#[uniffi::export]
pub fn normalize_api_root(input: String) -> Option<String> {
    http::normalize_root(&input)
}
