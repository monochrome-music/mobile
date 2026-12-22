use super::analysis::{Analysis, Analyzer};
use super::decisions::{self, AutomixMoment, AutomixOptions};
use super::plan::{self, Plan};
use super::session::{AutomixState, Session};
use std::sync::{Arc, Mutex, MutexGuard};

#[derive(Clone, Debug, uniffi::Record)]
pub struct AutomixDeck {
    pub start: i64,
    pub frames: i64,
}

#[derive(Clone, Debug, uniffi::Record)]
pub struct AutomixPlan {
    pub technique: String,
    pub beatmatched: bool,
    pub bars: u16,
    pub duration: f64,
    pub a_start: f64,
    pub b_start: f64,
    pub handover_b: f64,
    pub deck_a: AutomixDeck,
    pub deck_b: AutomixDeck,
    pub bytes: Vec<u8>,
}

#[derive(uniffi::Object)]
pub struct AutomixAnalyzer {
    channels: usize,
    inner: Mutex<Option<Analyzer>>,
}

#[uniffi::export]
impl AutomixAnalyzer {
    #[uniffi::constructor]
    pub fn new(sample_rate: u32, channels: u32) -> Self {
        let channels = channels.clamp(1, 2) as usize;
        Self { channels, inner: Mutex::new(Some(Analyzer::new(sample_rate as f64, channels))) }
    }

    pub fn push(&self, pcm: Vec<u8>) {
        if let Some(analyzer) = lock(&self.inner).as_mut() {
            let planes: Vec<Vec<f32>> = (0..self.channels).map(|c| plane(&pcm, c, self.channels)).collect();
            analyzer.push_planar(&planes.iter().map(Vec::as_slice).collect::<Vec<_>>());
        }
    }

    pub fn finish(&self) -> Option<Vec<u8>> {
        let analyzer = lock(&self.inner).take()?;
        Some(analyzer.finish().to_bytes())
    }
}

#[uniffi::export]
pub fn automix_should_prepare(now: AutomixMoment) -> bool {
    decisions::should_prepare(&now)
}

#[uniffi::export]
pub fn automix_fits_budget(seconds: f64, sample_rate: u32, channels: u32) -> bool {
    decisions::fits_budget(seconds, sample_rate as f64, channels)
}

#[uniffi::export]
pub fn automix_plan(a: Vec<u8>, b: Vec<u8>, options: AutomixOptions, sample_rate: u32) -> Option<AutomixPlan> {
    let (a, b) = (Analysis::from_bytes(&a)?, Analysis::from_bytes(&b)?);
    let plan = plan::plan(&a, &b, &decisions::plan_options(&options));
    let rate = sample_rate as f64;
    let deck = |need, duration: f64| {
        let (start, frames) = decisions::need_window(need, rate, (duration * rate).round() as i64);
        AutomixDeck { start, frames }
    };
    Some(AutomixPlan {
        technique: plan.technique.name().into(),
        beatmatched: plan.beatmatched,
        bars: plan.bars,
        duration: plan.duration,
        a_start: plan.a_start,
        b_start: plan.b_start,
        handover_b: plan.handover_b_position(),
        deck_a: deck(plan.a_need, a.duration),
        deck_b: deck(plan.b_need, b.duration),
        bytes: plan.to_bytes(),
    })
}

#[uniffi::export]
pub fn automix_session(plan: Vec<u8>, sample_rate: u32, channels: u32) -> Option<Arc<AutomixSession>> {
    let session = Session::new(sample_rate as f64, channels as usize, Plan::from_bytes(&plan)?);
    Some(Arc::new(AutomixSession(Mutex::new(session))))
}

#[derive(uniffi::Object)]
pub struct AutomixSession(Mutex<Session>);

#[uniffi::export]
impl AutomixSession {
    pub fn reserve(&self, deck: u32, window: AutomixDeck) {
        lock(&self.0).reserve(deck as usize, window.start, window.frames.max(0) as usize);
    }

    pub fn write(&self, deck: u32, offset: u64, pcm: Vec<u8>) {
        lock(&self.0).write(deck as usize, offset as usize, &pcm);
    }

    pub fn arm(&self) -> bool {
        lock(&self.0).arm()
    }

    pub fn set_gains(&self, a: f32, b: f32) {
        lock(&self.0).set_gains(a, b);
    }

    pub fn state(&self) -> AutomixState {
        lock(&self.0).state()
    }

    pub fn idle(&self) -> bool {
        lock(&self.0).idle()
    }

    pub fn handover_due(&self) -> bool {
        lock(&self.0).handover_due()
    }

    pub fn handover(&self) -> Option<f64> {
        lock(&self.0).handover()
    }

    pub fn live_position(&self) -> f64 {
        lock(&self.0).live_b_position()
    }

    pub fn wants_live(&self) -> bool {
        lock(&self.0).wants_live()
    }

    pub fn queued(&self) -> u32 {
        lock(&self.0).queued() as u32
    }

    pub fn push_live(&self, pcm: Vec<u8>, position: i64) {
        lock(&self.0).push_live(&pcm, position);
    }

    pub fn process(&self, pcm: Vec<u8>, position: i64) -> Vec<u8> {
        lock(&self.0).process(&pcm, position)
    }

    pub fn bridge(&self, frames: u32) -> Vec<u8> {
        lock(&self.0).bridge(frames as usize)
    }

    pub fn cancel(&self) {
        lock(&self.0).cancel();
    }
}

fn plane(pcm: &[u8], channel: usize, channels: usize) -> Vec<f32> {
    pcm.chunks_exact(channels * 2)
        .map(|f| i16::from_le_bytes([f[channel * 2], f[channel * 2 + 1]]) as f32 * (1.0 / 32768.0))
        .collect()
}

fn lock<T>(value: &Mutex<T>) -> MutexGuard<'_, T> {
    value.lock().unwrap_or_else(|poisoned| poisoned.into_inner())
}
