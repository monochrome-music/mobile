use crate::error::{CoreError, Result};
use crate::library::LibraryState;
use crate::models::Track;
use crate::recommendations::{distinct_by, shuffled};
use crate::rt::{run, run_ok};
use crate::MonoCore;
use futures::future::join_all;
use std::collections::HashSet;
use std::sync::Arc;

const SEED_PICK: usize = 5;
const FETCH: usize = 20;

pub(crate) fn known_ids(lib: &LibraryState, queue: &[String]) -> HashSet<String> {
    lib.history.iter().chain(lib.liked.iter()).map(|s| s.track.id.clone()).chain(queue.iter().cloned()).collect()
}

pub(crate) fn pick_fresh(candidates: Vec<Track>, exclude: &HashSet<String>, limit: usize) -> Vec<Track> {
    let fresh: Vec<Track> = distinct_by(candidates.into_iter().filter(|t| t.playable && !exclude.contains(&t.id)), |t| t.id.clone());
    shuffled(fresh).into_iter().take(limit).collect()
}

#[uniffi::export]
pub fn radio_title(title: String) -> String {
    let t = title.trim();
    if t.is_empty() { "Radio".into() } else { format!("{t} Radio") }
}

#[uniffi::export]
impl MonoCore {
    pub async fn radio_batch(self: Arc<Self>, seeds: Vec<Track>, queue_ids: Vec<String>, limit: u32) -> Vec<Track> {
        let recs = self.recommendations.clone();
        let catalog = self.catalog.clone();
        let exclude = known_ids(&self.library.get(), &queue_ids);
        run_ok(async move {
            let limit = limit.max(1) as usize;
            let picks: Vec<Track> = shuffled(seeds).into_iter().take(SEED_PICK).collect();
            if picks.is_empty() {
                return vec![];
            }
            let found = recs.similar_to_inner(&picks, &exclude, FETCH, &|_| {}).await;
            let out = pick_fresh(found, &exclude, limit);
            if !out.is_empty() {
                return out;
            }
            let ids: Vec<String> = distinct_by(picks.iter().flat_map(|t| t.artists.iter().map(|a| a.id.clone())).filter(|id| !id.is_empty()), |id| id.clone());
            let pages = join_all(ids.iter().take(3).map(|id| catalog.artist_inner(id))).await;
            pick_fresh(pages.into_iter().flatten().flat_map(|p| p.top_tracks).collect(), &exclude, limit)
        })
        .await
    }

    pub async fn radio_seeds(self: Arc<Self>, kind: String, id: String) -> Result<Vec<Track>> {
        let catalog = self.catalog.clone();
        run(async move {
            let tracks = match kind.as_str() {
                "album" => catalog.album_inner(&id).await?.tracks,
                "artist" => {
                    let page = catalog.artist_inner(&id).await?;
                    let albums: Vec<String> = page.albums.iter().chain(page.singles.iter()).take(4).map(|a| a.id.clone()).collect();
                    let extra = join_all(albums.iter().map(|a| catalog.album_inner(a))).await;
                    let mut all = page.top_tracks;
                    all.extend(extra.into_iter().flatten().flat_map(|p| p.tracks));
                    all
                }
                _ => return Err(CoreError::Malformed(format!("Unsupported radio source: {kind}"))),
            };
            let tracks = distinct_by(tracks.into_iter().filter(|t| t.playable), |t| t.id.clone());
            if tracks.is_empty() {
                return Err(CoreError::Malformed("Could not start infinite radio: No tracks found".into()));
            }
            Ok(tracks)
        })
        .await
    }
}

#[cfg(test)]
mod tests {
    use super::*;
    use crate::library::SavedTrack;
    use crate::models::ArtistRef;

    fn track(id: &str) -> Track {
        Track {
            id: id.into(),
            title: format!("T{id}"),
            artists: vec![ArtistRef { id: "a".into(), name: "A".into() }],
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
        }
    }

    #[test]
    fn excludes_known_and_queued() {
        let mut lib = LibraryState::default();
        lib.history.push(SavedTrack { track: track("1"), at: 0 });
        lib.liked.push(SavedTrack { track: track("2"), at: 0 });
        let ex = known_ids(&lib, &["3".into()]);
        assert_eq!(ex.len(), 3);
        let mut locked = track("6");
        locked.playable = false;
        let cands = vec![track("1"), track("2"), track("3"), track("4"), track("4"), track("5"), locked];
        let mut got: Vec<String> = pick_fresh(cands.clone(), &ex, 10).into_iter().map(|t| t.id).collect();
        got.sort();
        assert_eq!(got, vec!["4", "5"]);
        assert_eq!(pick_fresh(cands, &ex, 1).len(), 1);
    }

    #[test]
    fn titles() {
        assert_eq!(radio_title(" Discovery ".into()), "Discovery Radio");
        assert_eq!(radio_title("".into()), "Radio");
    }
}
