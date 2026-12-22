use super::web::synth_track;
use crate::automix::analysis::analyze_planar;
use crate::automix::decisions::need_window;
use crate::automix::plan::{plan, Plan, PlanOptions};
use crate::automix::session::{AutomixState, Session};
use std::sync::OnceLock;

const SR: usize = 44100;
const STEP: usize = 1024;

struct Fixture {
    a: Vec<u8>,
    b: Vec<u8>,
    plan: Plan,
}

fn pcm([left, right]: &[Vec<f32>; 2]) -> Vec<u8> {
    let sample = |v: f32| ((v * 0.5 * 32768.0).round() as i16).to_le_bytes();
    left.iter().zip(right).flat_map(|(l, r)| [sample(*l), sample(*r)].concat()).collect()
}

fn fixture() -> &'static Fixture {
    static FIXTURE: OnceLock<Fixture> = OnceLock::new();
    FIXTURE.get_or_init(|| {
        let a = synth_track(124.0, 100, 55.0, 1);
        let b = synth_track(126.0, 100, 55.0 * 2f64.powf(7.0 / 12.0), 2);
        let analyse = |t: &[Vec<f32>; 2]| analyze_planar(&[&t[0], &t[1]], SR as f64);
        let options = PlanOptions { a_earliest: 20.0, max_blend_seconds: 24.0, max_b_skip: 30.0, ..PlanOptions::default() };
        Fixture { plan: plan(&analyse(&a), &analyse(&b), &options), a: pcm(&a), b: pcm(&b) }
    })
}

fn slice(track: &[u8], start: i64, frames: usize) -> &[u8] {
    let from = (start.max(0) as usize * 4).min(track.len());
    &track[from..(from + frames * 4).min(track.len())]
}

fn loaded(b_need: Option<(f64, f64)>) -> Session {
    let f = fixture();
    let mut session = Session::new(SR as f64, 2, f.plan.clone());
    for (deck, need, track) in [(0, f.plan.a_need, &f.a), (1, b_need.unwrap_or(f.plan.b_need), &f.b)] {
        let (start, frames) = need_window(need, SR as f64, (track.len() / 4) as i64);
        session.reserve(deck, start, frames as usize);
        assert!(!session.arm());
        for (i, chunk) in slice(track, start, frames as usize).chunks(65536).enumerate() {
            session.write(deck, i * 16384, chunk);
        }
    }
    assert!(session.arm());
    session
}

fn start_frame() -> i64 {
    ((fixture().plan.a_start - 9.0) * SR as f64) as i64
}

fn run_a(session: &mut Session, from: i64, label: i64, until: impl Fn(&Session) -> bool) -> (i64, Vec<u8>) {
    let (mut at, mut out) = (from, vec![]);
    while !until(session) {
        let chunk = slice(&fixture().a, at, STEP);
        assert!(!chunk.is_empty(), "ran past the end in {:?}", session.state());
        out.extend(session.process(chunk, at + label));
        at += STEP as i64;
    }
    (at, out)
}

fn run_b(session: &mut Session, seek: f64, label: i64, late_steps: usize) -> (i64, Vec<u8>) {
    let (mut at, mut out) = ((seek * SR as f64) as i64, vec![]);
    for step in 0..4000 {
        if step >= late_steps {
            while session.wants_live() {
                session.push_live(slice(&fixture().b, at, STEP), at + label);
                at += STEP as i64;
            }
        }
        out.extend(session.bridge(STEP));
        if session.state() == AutomixState::Done {
            return (at, out);
        }
    }
    panic!("never finished, stuck in {:?}", session.state());
}

fn samples(pcm: &[u8]) -> Vec<f32> {
    pcm.chunks_exact(4).map(|f| i16::from_le_bytes([f[0], f[1]]) as f32 / 32768.0).collect()
}

fn roughest_step(pcm: &[u8]) -> f32 {
    samples(pcm).windows(3).map(|w| (w[2] - 2.0 * w[1] + w[0]).abs()).fold(0.0, f32::max)
}

#[test]
fn hands_over_from_live_a_to_live_b() {
    for (label_a, label_b, late) in [(0, 0, 0), (900, -700, 20), (-2000, 1500, 60)] {
        let mut session = loaded(None);
        let (at, head) = run_a(&mut session, start_frame(), label_a, |s| s.state() == AutomixState::Engaging);
        let first = slice(&fixture().a, start_frame(), head.len() / 4);
        assert_eq!(head, first);
        let (_, mix) = run_a(&mut session, at, label_a, |s| s.handover_due());
        assert_eq!(session.state(), AutomixState::Active);
        let seek = session.handover().unwrap();
        assert_eq!(session.handover(), None);
        let (_, tail) = run_b(&mut session, seek, label_b, late);
        assert!(session.idle());
        let rest = session.bridge(STEP);
        assert!(!rest.is_empty());
        let joined = [mix, tail, rest.clone()].concat();
        let limit = roughest_step(&fixture().a).max(roughest_step(&fixture().b)) * 1.6;
        assert!(roughest_step(&joined) < limit, "click of {} over {limit}", roughest_step(&joined));
        let b = &fixture().b;
        assert!(b.chunks_exact(4).collect::<Vec<_>>().windows(64).any(|w| w.concat() == rest[..256]));
    }
}

#[test]
fn passes_live_audio_through_untouched_while_armed() {
    let mut session = loaded(None);
    let chunk = slice(&fixture().a, 1000, 5000);
    assert_eq!(session.process(chunk, 1000), chunk);
    assert_eq!(session.state(), AutomixState::Armed);
    assert!(session.state().holding() && !session.state().engaged());
}

#[test]
fn engages_after_retrying_on_unrelated_audio_and_gives_up_after_five() {
    let mut session = loaded(None);
    let mut at = start_frame() + SR as i64;
    while session.state() == AutomixState::Armed {
        session.process(slice(&fixture().b, at - SR as i64 * 3 - 777, STEP), at);
        at += STEP as i64;
    }
    assert_eq!(session.state(), AutomixState::Failed);
    let spent = (at - start_frame() - SR as i64) as f64 / SR as f64;
    assert!((2.0..4.0).contains(&spent), "{spent}");
    assert!(!session.state().holding());
}

#[test]
fn fails_when_the_mix_in_point_has_passed() {
    let mut session = loaded(None);
    let at = ((fixture().plan.a_start - 0.3) * SR as f64) as i64;
    session.process(slice(&fixture().a, at, STEP), at);
    assert_eq!(session.state(), AutomixState::Failed);
}

#[test]
fn cancelling_mid_blend_returns_to_live_a() {
    let mut session = loaded(None);
    let (at, _) = run_a(&mut session, start_frame(), 0, |s| s.state() == AutomixState::Active);
    let (at, _) = run_a(&mut session, at, 0, |s| s.live_b_position() > fixture().plan.b_start + 3.0);
    session.cancel();
    assert_eq!(session.state(), AutomixState::Failed);
    session.process(slice(&fixture().a, at, STEP), at);
    assert!(session.idle());
    let next = slice(&fixture().a, at + STEP as i64, STEP);
    assert_eq!(session.process(next, at + STEP as i64), next);
    assert_eq!(session.handover(), None);
}

#[test]
fn a_dry_deck_falls_back_to_live_a() {
    let f = fixture();
    let mut session = loaded(Some((f.plan.b_need.0, f.plan.b_start + 2.0)));
    let (at, _) = run_a(&mut session, start_frame(), 0, |s| s.state() == AutomixState::Failed);
    session.process(slice(&f.a, at, STEP), at);
    assert!(session.idle());
}

#[test]
fn finishes_when_live_b_never_arrives() {
    let mut session = loaded(None);
    run_a(&mut session, start_frame(), 0, |s| s.handover_due());
    session.handover().unwrap();
    for _ in 0..4000 {
        session.bridge(STEP);
        if session.state() == AutomixState::Done {
            return;
        }
    }
    panic!("stuck in {:?}", session.state());
}

#[test]
fn an_early_handover_still_completes() {
    let mut session = loaded(None);
    let (at, _) = run_a(&mut session, start_frame(), 0, |s| s.state() == AutomixState::Active);
    let halfway = fixture().plan.b_start + 0.5 * (fixture().plan.handover_b_position() - fixture().plan.b_start);
    run_a(&mut session, at, 0, |s| s.live_b_position() > halfway);
    let seek = session.handover().unwrap();
    run_b(&mut session, seek, 0, 10);
    assert!(session.idle());
}

#[test]
fn scales_live_audio_by_the_replay_gain_of_the_current_track() {
    let mut session = loaded(None);
    session.set_gains(0.5, 0.25);
    let silence = vec![0u8; SR * 4];
    session.process(&silence, 0);
    let loud: Vec<u8> = std::iter::repeat(8000i16.to_le_bytes()).take(4000).flatten().collect();
    let out = session.process(&loud, SR as i64);
    assert!((samples(&out)[1000] * 32768.0 - 4000.0).abs() < 2.0);
}
