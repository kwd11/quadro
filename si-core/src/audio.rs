//! Voice activity detection on 16 kHz mic audio, plus barge-in detection against
//! the 24 kHz audio Si itself is playing.
//!
//! `Dsp` holds only fixed-size state, so processing a frame never allocates.
use std::sync::Mutex;

/// 20 ms at 16 kHz.
pub const FRAME: usize = 320;
/// Playback energy history, one slot per 20 ms. Covers ~320 ms of speaker-to-mic delay.
const ECHO_SLOTS: usize = 16;

#[derive(Debug, Clone, Copy, PartialEq, Eq, uniffi::Enum)]
pub enum VoiceEvent {
    None,
    SpeechStart,
    SpeechEnd,
    BargeIn,
}

#[derive(Debug, Clone, Copy, uniffi::Record)]
pub struct FrameResult {
    pub event: VoiceEvent,
    /// 0..1, for driving the orb.
    pub level: f32,
    pub noise_floor: f32,
}

struct Dsp {
    noise: f32,
    speaking: bool,
    voiced_run: u32,
    silent_run: u32,
    barge_run: u32,
    barged: bool,
    warmup: u32,
    dc_x: f32,
    dc_y: f32,
    echo: [f32; ECHO_SLOTS],
    echo_pos: usize,
    /// Learned ratio of mic echo to playback energy.
    coupling: f32,
    end_silence_frames: u32,
}

impl Dsp {
    const fn new(end_silence_frames: u32) -> Self {
        Dsp {
            noise: 0.006, speaking: false, voiced_run: 0, silent_run: 0, barge_run: 0,
            barged: false, warmup: 0, dc_x: 0.0, dc_y: 0.0, echo: [0.0; ECHO_SLOTS],
            echo_pos: 0, coupling: 0.25, end_silence_frames,
        }
    }

    fn reset(&mut self) {
        self.speaking = false;
        self.voiced_run = 0;
        self.silent_run = 0;
        self.barge_run = 0;
        self.barged = false;
    }

    /// RMS after a DC-blocking high-pass, which removes rumble and mic offset.
    fn rms_highpass(&mut self, pcm: impl Iterator<Item = i16>) -> f32 {
        let (mut sum, mut n) = (0.0f32, 0u32);
        for s in pcm {
            let x = s as f32 / 32768.0;
            let y = x - self.dc_x + 0.96 * self.dc_y;
            self.dc_x = x;
            self.dc_y = y;
            sum += y * y;
            n += 1;
        }
        if n == 0 { 0.0 } else { (sum / n as f32).sqrt() }
    }

    fn push_playback(&mut self, rms: f32) {
        self.echo_pos = (self.echo_pos + 1) % ECHO_SLOTS;
        self.echo[self.echo_pos] = rms;
    }

    fn process(&mut self, rms: f32, playing: bool) -> FrameResult {
        let mut event = VoiceEvent::None;
        if playing {
            let peak = self.echo.iter().fold(0.0f32, |a, b| a.max(*b));
            let expected = peak * self.coupling;
            let threshold = (expected * 2.2 + self.noise * 2.0).max(0.02);
            if rms > threshold {
                self.barge_run += 1;
            } else {
                self.barge_run = self.barge_run.saturating_sub(1);
                if peak > 0.01 {
                    // Rise fast and fall slowly, so a loud speaker is never mistaken for a person.
                    let ratio = (rms / peak).clamp(0.02, 2.0);
                    let k = if ratio > self.coupling { 0.2 } else { 0.02 };
                    self.coupling += (ratio - self.coupling) * k;
                }
            }
            // 160 ms of sustained speech over the echo.
            if self.barge_run >= 8 && !self.barged {
                self.barged = true;
                self.speaking = true;
                self.silent_run = 0;
                event = VoiceEvent::BargeIn;
            }
        } else {
            self.barge_run = 0;
            self.barged = false;
            if self.warmup < 10 {
                self.warmup += 1;
                self.noise += (rms.min(0.03) - self.noise) * 0.3;
            }
            let on = (self.noise * 3.0).max(0.010);
            let off = (self.noise * 1.9).max(0.007);
            let voiced = rms > if self.speaking { off } else { on };
            if voiced {
                self.voiced_run += 1;
                self.silent_run = 0;
                if self.speaking {
                    // Creep up so a new steady noise (fan, engine) cannot hold a turn open forever.
                    self.noise += (rms - self.noise) * 0.001;
                }
            } else {
                self.silent_run += 1;
                self.voiced_run = 0;
                let k = if rms < self.noise { 0.2 } else { 0.04 };
                self.noise = (self.noise + (rms - self.noise) * k).clamp(0.0005, 0.08);
            }
            if !self.speaking && self.voiced_run >= 4 {
                self.speaking = true;
                event = VoiceEvent::SpeechStart;
            } else if self.speaking && self.silent_run >= self.end_silence_frames {
                self.speaking = false;
                event = VoiceEvent::SpeechEnd;
            }
        }
        FrameResult { event, level: (rms * 9.0).min(1.0), noise_floor: self.noise }
    }
}

#[derive(uniffi::Object)]
pub struct VoiceDsp {
    inner: Mutex<Dsp>,
}

#[uniffi::export]
impl VoiceDsp {
    #[uniffi::constructor]
    pub fn new(end_silence_ms: u32) -> Self {
        VoiceDsp { inner: Mutex::new(Dsp::new((end_silence_ms / 20).max(10))) }
    }

    /// Little-endian 16-bit mono mic audio at 16 kHz, 20 ms per call.
    pub fn process(&self, pcm: &[u8], playing: bool) -> FrameResult {
        let mut d = self.inner.lock().unwrap_or_else(|e| e.into_inner());
        let rms = d.rms_highpass(pcm.chunks_exact(2).map(|b| i16::from_le_bytes([b[0], b[1]])));
        d.process(rms, playing)
    }

    /// Tell the detector what is coming out of the speaker (16-bit mono, 24 kHz).
    pub fn playback(&self, pcm: &[u8]) -> f32 {
        let mut d = self.inner.lock().unwrap_or_else(|e| e.into_inner());
        let mut last = 0.0;
        for chunk in pcm.chunks(960) {
            let (mut sum, mut n) = (0.0f32, 0u32);
            for b in chunk.chunks_exact(2) {
                let x = i16::from_le_bytes([b[0], b[1]]) as f32 / 32768.0;
                sum += x * x;
                n += 1;
            }
            last = if n == 0 { 0.0 } else { (sum / n as f32).sqrt() };
            d.push_playback(last);
        }
        (last * 6.0).min(1.0)
    }

    pub fn reset(&self) {
        self.inner.lock().unwrap_or_else(|e| e.into_inner()).reset();
    }
}

#[cfg(test)]
mod tests {
    use super::*;

    fn tone(amp: f32, n: usize, seed: &mut u32) -> Vec<u8> {
        let mut v = Vec::with_capacity(n * 2);
        for i in 0..n {
            *seed = seed.wrapping_mul(1664525).wrapping_add(1013904223);
            let noise = (*seed >> 16) as f32 / 32768.0 - 1.0;
            let s = (i as f32 * 0.12).sin() * 0.5 + noise * 0.5;
            v.extend_from_slice(&((s * amp * 32767.0) as i16).to_le_bytes());
        }
        v
    }

    fn run(d: &VoiceDsp, amp: f32, frames: usize, playing: Option<f32>, seed: &mut u32) -> Vec<VoiceEvent> {
        (0..frames).filter_map(|_| {
            if let Some(p) = playing { d.playback(&tone(p, 480, seed)); }
            let e = d.process(&tone(amp, FRAME, seed), playing.is_some()).event;
            (e != VoiceEvent::None).then_some(e)
        }).collect()
    }

    #[test]
    fn one_utterance_gives_one_start_and_one_end() {
        let (d, mut s) = (VoiceDsp::new(700), 7);
        assert!(run(&d, 0.004, 100, None, &mut s).is_empty());
        assert_eq!(run(&d, 0.25, 60, None, &mut s), [VoiceEvent::SpeechStart]);
        assert!(run(&d, 0.004, 20, None, &mut s).is_empty(), "a short pause must not end the turn");
        assert!(run(&d, 0.25, 20, None, &mut s).is_empty());
        assert_eq!(run(&d, 0.004, 60, None, &mut s), [VoiceEvent::SpeechEnd]);
    }

    #[test]
    fn adapts_to_a_noisy_room() {
        let (d, mut s) = (VoiceDsp::new(700), 9);
        run(&d, 0.03, 300, None, &mut s);
        assert!(run(&d, 0.03, 200, None, &mut s).is_empty(), "steady noise is not speech");
        assert_eq!(run(&d, 0.4, 30, None, &mut s), [VoiceEvent::SpeechStart]);
    }

    #[test]
    fn echo_is_ignored_but_a_person_interrupts() {
        let (d, mut s) = (VoiceDsp::new(700), 11);
        run(&d, 0.004, 50, None, &mut s);
        assert!(run(&d, 0.10, 300, Some(0.4), &mut s).is_empty(), "own voice must not interrupt");
        assert_eq!(run(&d, 0.5, 30, Some(0.4), &mut s), [VoiceEvent::BargeIn]);
    }

    #[test]
    fn click_is_not_speech() {
        let (d, mut s) = (VoiceDsp::new(700), 3);
        run(&d, 0.004, 50, None, &mut s);
        assert!(run(&d, 0.6, 2, None, &mut s).is_empty());
    }
}
