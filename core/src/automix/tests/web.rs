use crate::automix::align::align;
use crate::automix::analysis::{Analysis, Analyzer};
use crate::automix::decisions::reference_window;
use crate::automix::plan::{plan, PlanOptions, Technique};
use std::f64::consts::PI;

const SR: usize = 44100;

fn seeded(seed: u32) -> impl FnMut() -> f64 {
    let mut s = seed;
    move || {
        s = s.wrapping_mul(1664525).wrapping_add(1013904223);
        s as f64 / 4294967296.0 - 0.5
    }
}

pub fn synth_track(bpm: f64, seconds: usize, root: f64, seed: u32) -> [Vec<f32>; 2] {
    let n = seconds * SR;
    let sr = SR as f64;
    let (mut left, mut right) = (vec![0f32; n], vec![0f32; n]);
    let mut rand = seeded(seed);
    let beat = 60.0 / bpm * sr;
    for b in 0..(n as f64 / beat) as usize {
        let start = (b as f64 * beat).round() as usize;
        let accent = if b % 4 == 0 { 1.0 } else { 0.75 };
        for i in 0..(0.18 * sr) as usize {
            if start + i >= n {
                break;
            }
            let t = i as f64 / sr;
            let f = 50.0 + 70.0 * (-t * 30.0).exp();
            let v = (accent * 0.8 * (2.0 * PI * f * t).sin() * (-t * 18.0).exp()) as f32;
            left[start + i] += v;
            right[start + i] += v;
        }
        let hat = (start as f64 + beat / 2.0).round() as usize;
        for i in 0..(0.04 * sr) as usize {
            if hat + i >= n {
                break;
            }
            let v = (0.18 * rand() * (-(i as f64) / sr * 90.0).exp()) as f32;
            left[hat + i] += v;
            right[hat + i] -= v;
        }
    }
    for i in 0..n {
        let semis = [0.0, 5.0, 7.0, 3.0][(i as f64 / (beat * 4.0)) as usize % 4];
        let f = root * 2f64.powf(semis / 12.0);
        let t = i as f64 / sr;
        let pad = 0.06 * ((2.0 * PI * f * 2.0 * t).sin() + (2.0 * PI * f * 2.52 * t).sin());
        let bass = 0.2 * (2.0 * PI * f * t).sin();
        left[i] += (pad + bass) as f32;
        right[i] += (pad * 0.9 + bass) as f32;
    }
    [left, right]
}

fn analyse([left, right]: &[Vec<f32>; 2]) -> Analysis {
    let mut analyzer = Analyzer::new(SR as f64, 2);
    for (l, r) in left.chunks(8 * SR).zip(right.chunks(8 * SR)) {
        analyzer.push_planar(&[l, r]);
    }
    analyzer.finish()
}

#[test]
fn finds_a_known_lag() {
    let mut rand = seeded(7);
    let reference: Vec<f32> = (0..20_000).map(|_| rand() as f32).collect();
    let live: Vec<f32> = (0..4000).map(|i| reference[1234 + i] * 0.7 + rand() as f32 * 0.02).collect();
    let found = align(&live, &reference, 1180.0, 300).unwrap();
    assert!((found.offset - 1234.0).abs() < 0.005);
    assert!(found.correlation > 0.95);
}

#[test]
fn analyses_plans_and_evaluates_a_beatmatched_transition() {
    let a = analyse(&synth_track(124.0, 100, 55.0, 1));
    let b = analyse(&synth_track(126.0, 100, 55.0 * 2f64.powf(7.0 / 12.0), 2));
    assert!((a.bpm - 124.0).abs() < 0.5);
    assert!((b.bpm - 126.0).abs() < 0.5);
    assert!((a.duration - 100.0).abs() < 0.05);

    let options = PlanOptions { a_earliest: 20.0, crossfade_seconds: 6.0, ..PlanOptions::default() };
    let found = plan(&a, &b, &options);
    assert!(found.beatmatched);
    assert!(found.a_start >= 20.0 && found.a_end <= 100.5 && found.duration > 4.0);
    assert!(found.a_need.0 < found.a_start && found.b_need.1 > found.b_position(found.duration));
    assert!((found.tempo_ratio * 126.0 - 124.0).abs() < 1.0 || (found.tempo_ratio * 124.0 - 126.0).abs() < 1.0);

    let late = found.identity_time() + 2.0;
    assert!((found.live_b_position(late) - found.b_position(late)).abs() < 5e-4);
    assert!((found.b_rate(late) - 1.0).abs() < 5e-4);

    let strict = PlanOptions { max_stretch: 0.001, allow: Technique::Crossfade.bit(), ..options };
    assert!(!plan(&a, &b, &strict).beatmatched);
}

#[test]
fn aligns_reference_windows_from_decoded_audio() {
    let [left, right] = synth_track(128.0, 12, 61.7, 4);
    let mono: Vec<f32> = left.iter().zip(&right).map(|(l, r)| 0.5 * (l + r)).collect();
    let (len, radius) = (SR / 2, (0.15 * SR as f64) as usize);
    let truth = 4 * SR + 321;
    let window = reference_window(SR as i64, 8 * SR, (truth - 2000) as f64, len, radius).unwrap();
    let start = window.start as usize;
    let found = align(&mono[truth..truth + len], &mono[start..start + window.frames], window.expected, radius).unwrap();
    assert!((start as f64 + found.offset - truth as f64).abs() < 0.005);
}
