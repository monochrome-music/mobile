use crate::account::{AccountState, AuthEvent};
use crate::custom_covers::CustomCoversState;
use crate::downloads::{DownloadProgress, DownloadsState};
use crate::home::HomeState;
use crate::library::LibraryState;
use crate::playlists::PlaylistsState;
use crate::streams::SourceChoice;
use crate::sync::SyncStatus;

#[uniffi::export(with_foreign)]
pub trait SecureStorage: Send + Sync {
    fn read(&self, key: String) -> Option<String>;
    fn write(&self, key: String, value: Option<String>);
}

#[uniffi::export(with_foreign)]
pub trait CoreListener: Send + Sync {
    fn on_library(&self, state: LibraryState, revision: u64);
    fn on_playlists(&self, state: PlaylistsState, revision: u64);
    fn on_account(&self, state: AccountState);
    fn on_account_message(&self, message: String);
    fn on_sync_status(&self, status: SyncStatus);
    fn on_api_root(&self, root: String);
    fn on_home(&self, state: HomeState);
    fn on_auth_event(&self, event: AuthEvent);
    fn on_downloads(&self, state: DownloadsState, revision: u64);
    fn on_download_progress(&self, progress: DownloadProgress);
    fn on_custom_covers(&self, state: CustomCoversState);
    fn on_source_unavailable(&self, title: String, source: SourceChoice);
}

#[cfg(test)]
#[derive(Default)]
pub(crate) struct TestListener {
    pub covers: std::sync::Mutex<Vec<CustomCoversState>>,
    pub sources: std::sync::Mutex<Vec<(String, SourceChoice)>>,
}

#[cfg(test)]
impl CoreListener for TestListener {
    fn on_library(&self, _: LibraryState, _: u64) {}
    fn on_playlists(&self, _: PlaylistsState, _: u64) {}
    fn on_account(&self, _: AccountState) {}
    fn on_account_message(&self, _: String) {}
    fn on_sync_status(&self, _: SyncStatus) {}
    fn on_api_root(&self, _: String) {}
    fn on_home(&self, _: HomeState) {}
    fn on_auth_event(&self, _: AuthEvent) {}
    fn on_downloads(&self, _: DownloadsState, _: u64) {}
    fn on_download_progress(&self, _: DownloadProgress) {}
    fn on_custom_covers(&self, state: CustomCoversState) {
        self.covers.lock().unwrap().push(state);
    }
    fn on_source_unavailable(&self, title: String, source: SourceChoice) {
        self.sources.lock().unwrap().push((title, source));
    }
}
