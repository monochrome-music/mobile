use super::analysis::ANALYSIS_VERSION;
use super::decisions::cache_key;
use std::fs;
use std::path::PathBuf;
use std::time::SystemTime;

const MAX_ENTRIES: usize = 1500;

#[derive(uniffi::Object)]
pub struct AutomixCache {
    dir: PathBuf,
    max_entries: usize,
    version: u16,
}

#[uniffi::export]
impl AutomixCache {
    #[uniffi::constructor]
    pub fn new(dir: String) -> Self {
        Self::with_limits(dir.into(), MAX_ENTRIES, ANALYSIS_VERSION)
    }

    pub fn get(&self, track: String) -> Option<Vec<u8>> {
        fs::read(self.file(&track)).ok()
    }

    pub fn put(&self, track: String, analysis: Vec<u8>) {
        let file = self.file(&track);
        let partial = file.with_extension("partial");
        if fs::create_dir_all(&self.dir).is_ok() && fs::write(&partial, analysis).is_ok() {
            fs::rename(partial, file).ok();
        }
        self.prune();
    }
}

impl AutomixCache {
    fn with_limits(dir: PathBuf, max_entries: usize, version: u16) -> Self {
        Self { dir, max_entries, version }
    }

    fn file(&self, track: &str) -> PathBuf {
        let key: String = cache_key(track, self.version).bytes().map(|b| format!("{b:02x}")).collect();
        self.dir.join(key)
    }

    fn prune(&self) {
        let Ok(entries) = fs::read_dir(&self.dir) else { return };
        let mut files: Vec<(SystemTime, PathBuf)> = entries
            .flatten()
            .filter_map(|entry| Some((entry.metadata().ok()?.modified().ok()?, entry.path())))
            .collect();
        if files.len() <= self.max_entries {
            return;
        }
        files.sort();
        for (_, file) in &files[..files.len() - self.max_entries] {
            fs::remove_file(file).ok();
        }
    }
}

#[cfg(test)]
mod tests {
    use super::*;
    use std::time::Duration;

    fn cache(max_entries: usize, version: u16) -> AutomixCache {
        let dir = std::env::temp_dir().join(format!("automix-{}", uuid::Uuid::new_v4()));
        AutomixCache::with_limits(dir, max_entries, version)
    }

    #[test]
    fn round_trips_analysis_bytes() {
        let cache = cache(10, 3);
        cache.put("t1".into(), vec![1, 2, 3]);
        assert_eq!(cache.get("t1".into()), Some(vec![1, 2, 3]));
        fs::remove_dir_all(&cache.dir).ok();
    }

    #[test]
    fn keys_entries_by_version() {
        let first = cache(10, 3);
        first.put("t1".into(), vec![1]);
        let second = AutomixCache::with_limits(first.dir.clone(), 10, 4);
        assert_eq!(second.get("t1".into()), None);
        assert_eq!(first.get("t2".into()), None);
        fs::remove_dir_all(&first.dir).ok();
    }

    #[test]
    fn prunes_the_oldest_entries() {
        let cache = cache(3, 1);
        for i in 0..5u8 {
            cache.put(format!("t{i}"), vec![i]);
            std::thread::sleep(Duration::from_millis(5));
        }
        assert_eq!(fs::read_dir(&cache.dir).unwrap().count(), 3);
        assert_eq!(cache.get("t0".into()), None);
        assert_eq!(cache.get("t4".into()), Some(vec![4]));
        fs::remove_dir_all(&cache.dir).ok();
    }
}
