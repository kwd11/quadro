//! Native core of Si: realtime voice DSP and the on-device memory database.
mod audio;
mod store;
pub use audio::*;
pub use store::*;
uniffi::setup_scaffolding!("si_core");
