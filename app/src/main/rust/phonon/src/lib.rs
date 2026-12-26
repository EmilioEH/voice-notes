//! Phonon for the app: load it, add voices, and speak a sentence with a voice and a pace, handing
//! over the sound as it's made. One sentence at a time; `stop` may be called from any thread.

use ptts::checkpoint::read_config;
use ptts::preprocess::Lang;
use ptts::synth::{DeviceKind, Quant, Session, SpeechOptions, Synth, SynthBuilder};
use std::collections::HashMap;
use std::path::Path;
use std::sync::Mutex;
use std::sync::atomic::{AtomicBool, Ordering};

mod android;

/// Room for the longest sentence Phonon takes in one go (its own default).
const ROOM: usize = 1024;
/// Voice and pace pairs kept ready. Each holds about 25 MB.
const KEPT: usize = 3;

struct Ready {
    voice: String,
    pace: f32,
    session: Session,
}

pub struct Phonon {
    engine: Mutex<Engine>,
    stop: AtomicBool,
    pub sample_rate: u32,
}

struct Engine {
    synth: Synth,
    pace: f32,
    ready: Vec<Ready>,
}

impl Phonon {
    /// Loads the model in `dir`: config.json, tokenizer.json and model.q8.gguf.
    pub fn open(dir: &Path) -> Result<Self, String> {
        let config = read_config(dir.join("config.json")).map_err(|e| e.to_string())?;
        let synth = SynthBuilder::new(config, dir.join("model.q8.gguf"), Lang::En)
            .tokenizer_file(dir.join("tokenizer.json"))
            .device(DeviceKind::Cpu)
            .quant(Quant::Q80)
            .build()
            .map_err(|e| e.to_string())?;
        let sample_rate = synth.sample_rate();
        Ok(Self { engine: Mutex::new(Engine { synth, pace: 0.0, ready: vec![] }), stop: AtomicBool::new(false), sample_rate })
    }

    /// Adds the voice file at `path` under `name`, once.
    pub fn add_voice(&self, name: &str, path: &Path) -> Result<(), String> {
        let mut e = self.lock();
        if e.synth.voices().iter().any(|v| v == name) {
            return Ok(());
        }
        e.synth.add_voice_file(name, path).map_err(|e| e.to_string())
    }

    /// Speaks `text`, calling `heard` with each piece of sound. `pace` runs from about -0.4 (quick) to
    /// 0.5 (slow). Returns the samples made; fewer than the whole sentence when `heard` says to stop
    /// (false) or `stop` is called.
    pub fn speak(
        &self, text: &str, voice: &str, pace: f32, temperature: f32, seed: u64, heard: &mut dyn FnMut(&[f32]) -> bool,
    ) -> Result<usize, String> {
        let mut e = self.lock();
        self.stop.store(false, Ordering::SeqCst);
        let at = e.ready(voice, pace, temperature)?;
        let mut made = 0;
        // Letting go of the stream stops the work.
        for piece in e.ready[at].session.stream_seeded(text, seed).map_err(|e| e.to_string())? {
            let piece = piece.map_err(|e| e.to_string())?;
            if self.stop.load(Ordering::SeqCst) {
                break;
            }
            made += piece.len();
            if !piece.is_empty() && !heard(&piece) {
                break;
            }
        }
        Ok(made)
    }

    /// Stops the sentence being made, if any.
    pub fn stop(&self) {
        self.stop.store(true, Ordering::SeqCst);
    }

    fn lock(&self) -> std::sync::MutexGuard<'_, Engine> {
        self.engine.lock().unwrap_or_else(std::sync::PoisonError::into_inner)
    }
}

impl Engine {
    /// The place in `ready` of this voice at this pace, listening to the voice first if it's new.
    fn ready(&mut self, voice: &str, pace: f32, temperature: f32) -> Result<usize, String> {
        if let Some(i) = self.ready.iter().position(|r| r.voice == voice && r.pace == pace) {
            let r = self.ready.remove(i);
            self.ready.push(r);
            return Ok(self.ready.len() - 1);
        }
        if self.pace != pace {
            let pace_name = HashMap::from([("duration_delta".to_string(), format!("{pace}"))]);
            self.synth.set_conditions(pace_name).map_err(|e| e.to_string())?;
            self.pace = pace;
        }
        let how = SpeechOptions::default().voice(voice).temperature(temperature);
        let session = self.synth.session(&how, ROOM).map_err(|e| e.to_string())?;
        if self.ready.len() >= KEPT {
            self.ready.remove(0);
        }
        self.ready.push(Ready { voice: voice.to_string(), pace, session });
        Ok(self.ready.len() - 1)
    }
}
