#![allow(dead_code)]

mod api;
pub mod align;
pub mod analysis;
mod cache;
mod decisions;
pub mod dsp;
pub mod features;
pub mod fft;
pub mod key;
pub mod loudness;
pub mod plan;
pub mod render;
pub mod resample;
pub mod rhythm;
pub mod serial;
mod session;
pub mod stretch;
pub mod structure;
pub mod util;

pub use api::{
    automix_fits_budget, automix_plan, automix_session, automix_should_prepare, AutomixAnalyzer, AutomixDeck, AutomixPlan, AutomixSession,
};
pub use cache::AutomixCache;
pub use decisions::{AutomixMoment, AutomixOptions, AutomixStyle};
pub use session::AutomixState;

#[cfg(test)]
pub mod sim;
#[cfg(test)]
pub mod synth;
#[cfg(test)]
mod tests;
