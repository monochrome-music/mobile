use super::align::{align, Alignment};
use super::decisions::{handoff_delay, reference_window, ENGAGE_DEADLINE, ENGAGE_LEAD};
use super::plan::Plan;
use super::render::*;
use std::collections::VecDeque;

const ENGAGE_CAPTURE: f64 = 1.0;
const ENGAGE_RADIUS: f64 = 0.35;
const ENGAGE_RETRY: f64 = 0.35;
const ENGAGE_FAILED_RETRY: f64 = 0.3;
const MAX_ENGAGE_TRIES: u32 = 5;
const HANDOFF_CAPTURE: f64 = 0.5;
const HANDOFF_RADIUS: f64 = 0.15;
const HANDOFF_RETRY: f64 = 0.4;
const HANDOFF_FAILED_RETRY: f64 = 0.3;
const MAX_HANDOFF_TRIES: u32 = 6;
const HANDOVER_LEAD: f64 = 0.12;
const MIN_CORRELATION: f32 = 0.9;
const LIVE_JUMP: f64 = 0.01;
const LIVE_QUEUE: f64 = 0.5;

#[derive(Clone, Copy, Debug, PartialEq, Eq, uniffi::Enum)]
pub enum AutomixState {
    Loading,
    Armed,
    Engaging,
    Active,
    Handover,
    Handoff,
    Tail,
    Done,
    Failed,
}

impl AutomixState {
    pub fn holding(self) -> bool {
        self == Self::Armed || self.engaged()
    }

    pub fn engaged(self) -> bool {
        matches!(self, Self::Engaging | Self::Active | Self::Handover | Self::Handoff)
    }

    pub fn bridging(self) -> bool {
        matches!(self, Self::Handover | Self::Handoff | Self::Tail)
    }
}

pub struct Session {
    engine: Engine,
    plan: Plan,
    channels: usize,
    sr: f64,
    state: AutomixState,
    frame: i64,
    live_next: i64,
    live_since: i64,
    tries: u32,
    next_try: i64,
    handover_due: bool,
    handoff_ready: bool,
    queue: VecDeque<[f32; 2]>,
    queue_start: i64,
    shift: i64,
}

impl Session {
    pub fn new(sample_rate: f64, channels: usize, plan: Plan) -> Self {
        let mut engine = Engine::new(sample_rate as f32);
        engine.load_plan(plan.clone());
        Self {
            engine,
            plan,
            channels: channels.clamp(1, 2),
            sr: sample_rate,
            state: AutomixState::Loading,
            frame: 0,
            live_next: i64::MIN / 2,
            live_since: 0,
            tries: 0,
            next_try: 0,
            handover_due: false,
            handoff_ready: false,
            queue: VecDeque::new(),
            queue_start: 0,
            shift: 0,
        }
    }

    pub fn state(&self) -> AutomixState {
        self.state
    }

    pub fn idle(&self) -> bool {
        self.engine.mode() == MODE_IDLE
    }

    pub fn handover_due(&self) -> bool {
        self.handover_due && self.state == AutomixState::Active
    }

    pub fn reserve(&mut self, deck: usize, start: i64, frames: usize) {
        self.engine.deck_reserve(deck, start, frames, self.channels);
    }

    pub fn write(&mut self, deck: usize, offset: usize, pcm: &[u8]) {
        let frames = decode(pcm, self.channels);
        let left: Vec<f32> = frames.iter().map(|f| f[0]).collect();
        let right: Vec<f32> = frames.iter().map(|f| f[1]).collect();
        self.engine.deck_write(deck, offset, &[&left, &right]);
    }

    pub fn set_gains(&mut self, a: f32, b: f32) {
        self.engine.set_deck_gain(0, a);
        self.engine.set_deck_gain(1, b);
        self.engine.set_passthrough_gain(if self.state.bridging() || self.state == AutomixState::Done { b } else { a });
    }

    pub fn arm(&mut self) -> bool {
        if self.state != AutomixState::Loading || !self.engine.ready() {
            return false;
        }
        self.state = AutomixState::Armed;
        true
    }

    pub fn cancel(&mut self) {
        self.engine.abort();
        self.state = AutomixState::Failed;
    }

    pub fn handover(&mut self) -> Option<f64> {
        if self.state != AutomixState::Active {
            return None;
        }
        self.state = AutomixState::Handover;
        self.engine.set_passthrough_gain(self.gain_b());
        self.tries = 0;
        self.next_try = self.frame;
        self.live_since = self.frame;
        Some((self.wanted() as f64 / self.sr + HANDOVER_LEAD).max(0.0))
    }

    pub fn live_b_position(&self) -> f64 {
        self.wanted() as f64 / self.sr
    }

    pub fn wants_live(&self) -> bool {
        (self.queue.len() as f64) < LIVE_QUEUE * self.sr
    }

    pub fn queued(&self) -> usize {
        self.queue.len()
    }

    pub fn push_live(&mut self, pcm: &[u8], position: i64) {
        let end = self.queue_start + self.queue.len() as i64;
        if self.queue.is_empty() || (position - end).abs() as f64 > LIVE_JUMP * self.sr {
            self.queue.clear();
            self.queue_start = position;
        }
        self.queue.extend(decode(pcm, self.channels));
        if self.state == AutomixState::Handover {
            self.state = AutomixState::Handoff;
        }
    }

    pub fn process(&mut self, pcm: &[u8], position: i64) -> Vec<u8> {
        if (position - self.live_next).abs() as f64 > LIVE_JUMP * self.sr {
            self.live_next = position;
            self.live_since = self.frame;
        }
        let mut out = Vec::with_capacity(pcm.len());
        for block in decode(pcm, self.channels).chunks(MAX_BLOCK) {
            for (i, f) in block.iter().enumerate() {
                self.engine.io[0][i] = f[0];
                self.engine.io[1][i] = f[1];
            }
            self.live_next += block.len() as i64;
            self.render(block.len(), &mut out);
        }
        if self.state == AutomixState::Armed {
            self.try_engage();
        }
        out
    }

    pub fn bridge(&mut self, frames: usize) -> Vec<u8> {
        let mut out = Vec::with_capacity(frames * self.channels * 2);
        let mut left = frames;
        while left > 0 {
            let mut n = left.min(MAX_BLOCK);
            if self.idle() {
                n = n.min(self.queue.len());
                if n == 0 {
                    break;
                }
            }
            let start = self.next_live();
            let skip = (start - self.queue_start).clamp(0, self.queue.len() as i64);
            self.queue.drain(..skip as usize);
            self.queue_start += skip;
            if self.queue.len() < n || self.queue_start != start || skip > 0 {
                self.live_since = self.frame + n as i64;
            }
            let mut popped = 0;
            for i in 0..n {
                let early = start + (i as i64) < self.queue_start;
                let f = if early { None } else { self.queue.pop_front() };
                popped += f.is_some() as i64;
                let f = f.unwrap_or_default();
                self.engine.io[0][i] = f[0];
                self.engine.io[1][i] = f[1];
            }
            self.queue_start += popped;
            self.render(n, &mut out);
            left -= n;
        }
        if self.state == AutomixState::Handoff {
            self.try_handoff();
        }
        out
    }

    fn gain_b(&self) -> f32 {
        self.engine.deck_gain(1)
    }

    fn wanted(&self) -> i64 {
        let clock = self.engine.clock();
        if self.engine.b_identity() {
            clock + self.engine.b_offset()
        } else {
            (self.plan.live_b_position(clock as f64 / self.sr) * self.sr).round() as i64
        }
    }

    fn next_live(&self) -> i64 {
        if self.engine.mode() == MODE_ACTIVE {
            self.wanted() + self.shift
        } else {
            self.queue_start
        }
    }

    fn render(&mut self, n: usize, out: &mut Vec<u8>) {
        self.engine.process(n, self.frame);
        self.frame += n as i64;
        for i in 0..n {
            let (l, r) = (self.engine.io[2][i], self.engine.io[3][i]);
            if self.channels == 1 {
                out.extend_from_slice(&encode(0.5 * (l + r)));
            } else {
                out.extend_from_slice(&encode(l));
                out.extend_from_slice(&encode(r));
            }
        }
        let events = self.engine.take_events();
        if events != 0 {
            self.on_events(events);
        }
    }

    fn on_events(&mut self, events: u32) {
        use AutomixState::*;
        if events & EV_ENGAGED != 0 && self.state == Engaging {
            self.state = Active;
        }
        if events & EV_ENGAGE_FAILED != 0 && self.state == Engaging {
            self.state = Armed;
            self.retry_engage(ENGAGE_FAILED_RETRY);
        }
        if events & EV_HANDOVER_DUE != 0 {
            self.handover_due = true;
        }
        if events & EV_HANDOFF_READY != 0 {
            self.handoff_ready = true;
        }
        if events & EV_HANDOFF_FAILED != 0 {
            self.next_try = self.frame + self.frames(HANDOFF_FAILED_RETRY);
        }
        if events & (EV_HANDOFF_DONE | EV_FORCED_SPLICE) != 0 {
            self.state = Tail;
        }
        if events & (EV_ABORTED | EV_STARVED) != 0 && self.state != Tail {
            self.state = if matches!(self.state, Handover | Handoff) { Tail } else { Failed };
        }
        if events & EV_IDLE != 0 && matches!(self.state, Tail | Handover | Handoff) {
            self.state = Done;
        }
    }

    fn frames(&self, seconds: f64) -> i64 {
        (seconds * self.sr).round() as i64
    }

    fn retry_engage(&mut self, seconds: f64) {
        self.next_try = self.frame + self.frames(seconds);
        if self.tries >= MAX_ENGAGE_TRIES {
            self.state = AutomixState::Failed;
        }
    }

    fn locate(&self, deck: usize, from: i64, expected: f64, len: i64, radius: i64) -> Option<(i64, Alignment)> {
        let mut live = vec![0.0; len as usize];
        if self.engine.capture(from, &mut live) < live.len() {
            return None;
        }
        let pcm = self.engine.deck_pcm(deck);
        let window = reference_window(pcm.start, pcm.filled, expected, live.len(), radius as usize)?;
        let reference: Vec<f32> = (window.start..window.start + window.frames as i64)
            .map(|s| 0.5 * (pcm.get(0, s) + pcm.get(1, s)))
            .collect();
        let found = align(&live, &reference, window.expected, radius as usize)?;
        (found.correlation >= MIN_CORRELATION).then_some((window.start, found))
    }

    fn try_engage(&mut self) {
        let now = self.live_next as f64 / self.sr;
        if now >= self.plan.a_start - ENGAGE_DEADLINE {
            self.state = AutomixState::Failed;
            return;
        }
        let len = self.frames(ENGAGE_CAPTURE);
        if now < self.plan.a_start - ENGAGE_LEAD || self.frame < self.next_try || self.frame - self.live_since < len {
            return;
        }
        self.tries += 1;
        let from = self.frame - len;
        let found = self.locate(0, from, (self.live_next - len) as f64, len, self.frames(ENGAGE_RADIUS));
        if let Some((start, found)) = found {
            if self.engine.engage(from, start as f64 + found.offset) {
                self.state = AutomixState::Engaging;
                return;
            }
        }
        self.retry_engage(ENGAGE_RETRY);
    }

    fn try_handoff(&mut self) {
        let len = self.frames(HANDOFF_CAPTURE);
        let ready = self.handoff_ready && self.engine.mode() == MODE_ACTIVE;
        if !ready || self.frame < self.next_try || self.frame - self.live_since < len {
            return;
        }
        self.tries += 1;
        if self.tries > MAX_HANDOFF_TRIES {
            self.engine.force_splice(0);
            return;
        }
        let from = self.frame - len;
        let clock = self.engine.clock();
        let offset = self.engine.b_offset();
        let expected = (clock + offset - len) as f64;
        let Some((start, found)) = self.locate(1, from, expected, len, self.frames(HANDOFF_RADIUS)) else {
            self.next_try = self.frame + self.frames(HANDOFF_RETRY);
            return;
        };
        let delay = handoff_delay(start as f64 + found.offset, from, clock, self.frame, offset);
        if delay == 0 {
            if !self.engine.handoff(0) {
                self.next_try = self.frame + self.frames(HANDOFF_FAILED_RETRY);
            }
        } else {
            self.shift -= delay;
            self.live_since = self.frame;
        }
    }
}

fn decode(pcm: &[u8], channels: usize) -> Vec<[f32; 2]> {
    let sample = |b: &[u8]| i16::from_le_bytes([b[0], b[1]]) as f32 * (1.0 / 32768.0);
    pcm.chunks_exact(channels * 2).map(|f| [sample(f), sample(&f[channels * 2 - 2..])]).collect()
}

fn encode(value: f32) -> [u8; 2] {
    ((value * 32768.0).round().clamp(-32768.0, 32767.0) as i16).to_le_bytes()
}
