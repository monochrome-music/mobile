use super::plan::PlanOptions;

pub const PREPARE_REMAINING: f64 = 180.0;
pub const PREPARE_MIN_REMAINING: f64 = 26.0;
pub const PREPARE_MIN_ELAPSED: f64 = 6.0;
pub const MIN_DURATION: f64 = 45.0;
pub const PLAN_EARLIEST_LEAD: f64 = 20.0;
pub const ENGAGE_LEAD: f64 = 8.0;
pub const ENGAGE_DEADLINE: f64 = 0.5;
pub const MAX_STRETCH: f64 = 0.08;
pub const GENTLE_STRETCH: f64 = 0.02;
pub const ALLOW_ALL: u8 = 0x3f;
pub const DECODE_BUDGET_BYTES: f64 = 180.0 * 1024.0 * 1024.0;
const DECODE_BUDGET_RATE: f64 = 48_000.0;
const DOWNBEAT_CUT: u8 = 1 << 3;

#[derive(Clone, Copy, Debug, Default, PartialEq, Eq, uniffi::Enum)]
pub enum AutomixStyle {
    #[default]
    Auto,
    Smooth,
    Quick,
}

#[derive(Clone, Copy, Debug, PartialEq)]
pub struct StyleLimits {
    pub max_blend_seconds: f64,
    pub max_b_skip: f64,
    pub allow: u8,
}

impl AutomixStyle {
    pub fn limits(self) -> StyleLimits {
        match self {
            Self::Auto => StyleLimits { max_blend_seconds: 72.0, max_b_skip: 45.0, allow: ALLOW_ALL },
            Self::Smooth => StyleLimits { max_blend_seconds: 96.0, max_b_skip: 60.0, allow: ALLOW_ALL & !DOWNBEAT_CUT },
            Self::Quick => StyleLimits { max_blend_seconds: 24.0, max_b_skip: 30.0, allow: ALLOW_ALL },
        }
    }
}

#[derive(Clone, Debug, uniffi::Record)]
pub struct AutomixOptions {
    pub style: AutomixStyle,
    pub tempo_match: bool,
    pub crossfade_seconds: f64,
    pub position: f64,
    pub gain_a: f32,
    pub gain_b: f32,
}

#[derive(Clone, Debug, uniffi::Record)]
pub struct AutomixMoment {
    pub track_id: String,
    pub next_id: Option<String>,
    pub eligible: bool,
    pub next_eligible: bool,
    pub playing: bool,
    pub crossfading: bool,
    pub sleep_at_track_end: bool,
    pub speed: f32,
    pub position: f64,
    pub duration: f64,
}

pub fn gain_to_db(gain: f32) -> f32 {
    if gain > 0.0 {
        20.0 * gain.log10()
    } else {
        -60.0
    }
}

pub fn plan_options(options: &AutomixOptions) -> PlanOptions {
    let limits = options.style.limits();
    let encoded = PlanOptions {
        a_earliest: (options.position + PLAN_EARLIEST_LEAD).max(0.0),
        max_stretch: if options.tempo_match { MAX_STRETCH } else { GENTLE_STRETCH },
        crossfade_seconds: if options.crossfade_seconds > 0.0 { options.crossfade_seconds } else { 6.0 },
        a_gain_db: gain_to_db(options.gain_a),
        b_gain_db: gain_to_db(options.gain_b),
        max_b_skip: limits.max_b_skip,
        max_blend_seconds: limits.max_blend_seconds,
        allow: limits.allow,
    };
    PlanOptions::from_bytes(&encoded.to_bytes()).unwrap_or(encoded)
}

pub fn should_prepare(now: &AutomixMoment) -> bool {
    if !now.playing || now.crossfading || now.sleep_at_track_end || !now.eligible || (now.speed - 1.0).abs() > 1e-3 {
        return false;
    }
    if !now.duration.is_finite() || now.duration < MIN_DURATION {
        return false;
    }
    if now.position < PREPARE_MIN_ELAPSED && now.duration > PREPARE_REMAINING + PREPARE_MIN_ELAPSED {
        return false;
    }
    let remaining = now.duration - now.position;
    if !(PREPARE_MIN_REMAINING..=PREPARE_REMAINING).contains(&remaining) {
        return false;
    }
    now.next_eligible && now.next_id.as_ref().is_some_and(|next| *next != now.track_id)
}

pub fn fits_budget(seconds: f64, sample_rate: f64, channels: u32) -> bool {
    seconds.is_finite()
        && seconds > 0.0
        && seconds * sample_rate.min(DECODE_BUDGET_RATE) * channels.max(1) as f64 * 4.0 <= DECODE_BUDGET_BYTES
}

pub fn need_window(need: (f64, f64), sample_rate: f64, total_frames: i64) -> (i64, i64) {
    let start = ((need.0 * sample_rate).floor() as i64).max(0);
    let end = ((need.1 * sample_rate).ceil() as i64).min(total_frames).max(start);
    (start, end - start)
}

#[derive(Debug, PartialEq)]
pub struct ReferenceWindow {
    pub start: i64,
    pub frames: usize,
    pub expected: f64,
}

pub fn reference_window(base: i64, frames: usize, expected: f64, len: usize, radius: usize) -> Option<ReferenceWindow> {
    let start = base.max(expected.round() as i64 - radius as i64);
    let local = (start - base) as usize;
    if local >= frames {
        return None;
    }
    let end = frames.min(local + len + 2 * radius + 1);
    if end - local < len + 1 {
        return None;
    }
    Some(ReferenceWindow { start, frames: end - local, expected: expected - start as f64 })
}

pub fn handoff_delay(match_sample: f64, from: i64, clock: i64, capture_end: i64, b_offset: i64) -> i64 {
    (match_sample - from as f64 - (clock - capture_end) as f64 - b_offset as f64).round() as i64
}

pub fn cache_key(track: &str, version: u16) -> String {
    format!("{track}:{version}")
}

#[cfg(test)]
mod tests {
    use super::*;

    fn options() -> AutomixOptions {
        AutomixOptions {
            style: AutomixStyle::Auto,
            tempo_match: true,
            crossfade_seconds: 5.0,
            position: 60.0,
            gain_a: 1.0,
            gain_b: 1.0,
        }
    }

    fn moment() -> AutomixMoment {
        AutomixMoment {
            track_id: "a".into(),
            next_id: Some("b".into()),
            eligible: true,
            next_eligible: true,
            playing: true,
            crossfading: false,
            sleep_at_track_end: false,
            speed: 1.0,
            position: 60.0,
            duration: 200.0,
        }
    }

    #[test]
    fn plan_options_keep_the_49_byte_layout() {
        let bytes = PlanOptions {
            a_earliest: 123.5,
            max_stretch: 0.05,
            crossfade_seconds: 8.0,
            a_gain_db: -3.5,
            b_gain_db: 1.25,
            max_b_skip: AutomixStyle::Quick.limits().max_b_skip,
            max_blend_seconds: AutomixStyle::Quick.limits().max_blend_seconds,
            allow: AutomixStyle::Quick.limits().allow,
        }
        .to_bytes();
        assert_eq!(bytes.len(), 49);
        let double = |at: usize| f64::from_le_bytes(bytes[at..at + 8].try_into().unwrap());
        let single = |at: usize| f32::from_le_bytes(bytes[at..at + 4].try_into().unwrap());
        assert_eq!((double(0), double(8), double(16)), (123.5, 0.05, 8.0));
        assert_eq!((single(24), single(28)), (-3.5, 1.25));
        assert_eq!((double(32), double(40), bytes[48]), (30.0, 24.0, 0x3f));
    }

    #[test]
    fn plan_options_follow_the_settings() {
        let auto = plan_options(&options());
        assert_eq!((auto.a_earliest, auto.max_stretch, auto.crossfade_seconds), (80.0, 0.08, 5.0));
        assert_eq!((auto.max_b_skip, auto.max_blend_seconds, auto.allow), (45.0, 72.0, 0x3f));
        let smooth = plan_options(&AutomixOptions { style: AutomixStyle::Smooth, tempo_match: false, ..options() });
        assert_eq!((smooth.max_stretch, smooth.max_b_skip, smooth.max_blend_seconds), (0.02, 60.0, 96.0));
    }

    #[test]
    fn smooth_style_has_no_hard_cuts() {
        assert_eq!(AutomixStyle::Smooth.limits().allow & DOWNBEAT_CUT, 0);
        assert_ne!(AutomixStyle::Auto.limits().allow & DOWNBEAT_CUT, 0);
        assert_eq!(AutomixStyle::default(), AutomixStyle::Auto);
    }

    #[test]
    fn gain_converts_to_decibels() {
        assert_eq!(gain_to_db(1.0), 0.0);
        assert_eq!(gain_to_db(0.0), -60.0);
        assert!((gain_to_db(0.5) + 6.0206).abs() < 1e-3);
    }

    #[test]
    fn handoff_delay_matches_the_engine_definition() {
        assert_eq!(handoff_delay(50_000.0, 10_000, 41_000, 34_000, 30_000), 3000);
    }

    #[test]
    fn reference_windows_stay_inside_the_reference() {
        let found = reference_window(1000, 10_000, 5000.0, 2000, 500).unwrap();
        assert_eq!(found, ReferenceWindow { start: 4500, frames: 3001, expected: 500.0 });
        let clamped = reference_window(1000, 10_000, 1100.0, 2000, 500).unwrap();
        assert_eq!((clamped.start, clamped.expected), (1000, 100.0));
        assert_eq!(reference_window(1000, 10_000, 10_800.0, 2000, 500), None);
        assert_eq!(reference_window(1000, 10_000, 50_000.0, 2000, 500), None);
    }

    #[test]
    fn need_windows_clamp_to_the_track() {
        assert_eq!(need_window((-2.0, 10.0), 100.0, 5000), (0, 1000));
        assert_eq!(need_window((40.0, 80.0), 100.0, 5000), (4000, 1000));
    }

    #[test]
    fn decode_budget_rejects_long_tracks() {
        assert!(fits_budget(300.0, 48_000.0, 2));
        assert!(fits_budget(300.0, 192_000.0, 2));
        assert!(!fits_budget(900.0, 48_000.0, 2));
        assert!(!fits_budget(f64::NAN, 48_000.0, 2));
    }

    #[test]
    fn cache_keys_carry_the_version() {
        assert_eq!(cache_key("42", 3), "42:3");
    }

    #[test]
    fn prepares_only_inside_the_window() {
        assert!(should_prepare(&moment()));
        assert!(!should_prepare(&AutomixMoment { position: 10.0, ..moment() }));
        assert!(!should_prepare(&AutomixMoment { position: 175.0, ..moment() }));
        assert!(!should_prepare(&AutomixMoment { duration: 40.0, position: 10.0, ..moment() }));
        assert!(!should_prepare(&AutomixMoment { duration: f64::NAN, ..moment() }));
        assert!(!should_prepare(&AutomixMoment { duration: 190.0, position: 5.0, ..moment() }));
        assert!(should_prepare(&AutomixMoment { duration: 120.0, position: 1.0, ..moment() }));
    }

    #[test]
    fn prepares_only_for_a_playable_pair() {
        let blocked = [
            AutomixMoment { eligible: false, ..moment() },
            AutomixMoment { next_eligible: false, ..moment() },
            AutomixMoment { next_id: None, ..moment() },
            AutomixMoment { next_id: Some("a".into()), ..moment() },
            AutomixMoment { playing: false, ..moment() },
            AutomixMoment { crossfading: true, ..moment() },
            AutomixMoment { sleep_at_track_end: true, ..moment() },
            AutomixMoment { speed: 1.25, ..moment() },
        ];
        assert!(blocked.iter().all(|now| !should_prepare(now)));
    }
}
