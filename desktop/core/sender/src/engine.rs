//! The casting pipeline (Windows): a capture thread feeds pictures to the encoder, a repeater
//! keeps a static screen alive, a reconnector replaces a broken connection.

use std::collections::VecDeque;
use std::sync::atomic::{AtomicBool, Ordering};
use std::sync::{Arc, Mutex};
use std::time::{Duration, Instant};

use castbay_capture::Target;
use castbay_encode::ffmpeg::{Codec, FfmpegEncoder};
use castbay_encode::scale::{bgra_to_nv12_fit, fit_size};
use castbay_encode::{Config, Encoded, VideoFormat};
use castbay_link::{Event, SendResult, Session};

use crate::rate::RateControl;
use crate::{Failure, FormatChoice, OnStatus, Options, Report, Status};

/// The encoder library inside this process when it was built in, else an FFmpeg child process.
enum Enc {
    Process(FfmpegEncoder),
    #[cfg(feature = "ffmpeg-lib")]
    Library(castbay_encode::inproc::InProcessEncoder),
}

impl Enc {
    /// Opens the chosen encoder, or with None the first that works: AMD, NVIDIA, then x264; and says which.
    fn open(config: &Config, codec: Option<Codec>) -> Result<(Enc, Codec), castbay_encode::Error> {
        match codec {
            Some(codec) => Enc::new(config, codec).map(|enc| (enc, codec)),
            None => {
                let mut last = None;
                for codec in [Codec::Amf, Codec::Nvenc, Codec::X264] {
                    match Enc::new(config, codec) {
                        Ok(enc) => return Ok((enc, codec)),
                        Err(e) => last = Some(e),
                    }
                }
                Err(last.unwrap())
            }
        }
    }

    fn new(config: &Config, codec: Codec) -> Result<Enc, castbay_encode::Error> {
        #[cfg(feature = "ffmpeg-lib")]
        if std::env::var_os("CASTBAY_FFMPEG_PROCESS").is_none() {
            return castbay_encode::inproc::InProcessEncoder::new(config, codec).map(Enc::Library);
        }
        FfmpegEncoder::new(config, codec).map(Enc::Process)
    }

    fn encode(&mut self, nv12: &[u8], pts: i64, key: bool) -> Result<Vec<Encoded>, castbay_encode::Error> {
        match self {
            // A child process cannot be told to make a key frame; it makes them on its own timer.
            Enc::Process(e) => {
                let _ = key;
                e.encode(nv12, pts)
            }
            #[cfg(feature = "ffmpeg-lib")]
            Enc::Library(e) => e.encode(nv12, pts, key).map(|u| u.into_iter().collect()),
        }
    }
}

/// The formats to offer, best first. H.265 only when it is wanted and a graphics card encoder for it opens
/// with the planned picture (the CPU encoder makes H.264 only): a hardware encoder is the only
/// one that is cheap enough to make the smaller stream worth it, and it is tried now, not after the offer.
fn wanted_formats(choice: FormatChoice, codec: Option<Codec>, h265: &Config) -> Vec<String> {
    let h264 = VideoFormat::H264.protocol_name().to_string();
    if choice == FormatChoice::H264 {
        return vec![h264];
    }
    match Enc::open(h265, codec) {
        Ok((_, used)) if used != Codec::X264 => vec![VideoFormat::H265.protocol_name().to_string(), h264],
        _ => vec![h264],
    }
}

/// The encoders that open on this computer, in the order "automatic" tries them. A hardware
/// encoder is tried with a small picture and closed again at once, so this takes a moment.
pub fn available_encoders() -> Vec<Codec> {
    let config = Config { width: 640, height: 360, fps: 30, bitrate_bps: 2_000_000, gop: 60, format: Default::default() };
    [Codec::Amf, Codec::Nvenc, Codec::X264].into_iter().filter(|codec| Enc::new(&config, *codec).is_ok()).collect()
}

/// AAC-LC encoding for the cast's audio; only the in-process encoder build has one.
trait Aac: Send {
    fn config(&self) -> Vec<u8>;
    fn frame_samples(&self) -> usize;
    fn encode(&mut self, interleaved: &[f32]) -> Option<Vec<u8>>;
}

#[cfg(feature = "ffmpeg-lib")]
impl Aac for castbay_encode::inproc::AacEncoder {
    fn config(&self) -> Vec<u8> {
        castbay_encode::inproc::AacEncoder::config(self)
    }
    fn frame_samples(&self) -> usize {
        castbay_encode::inproc::AacEncoder::frame_samples(self)
    }
    fn encode(&mut self, interleaved: &[f32]) -> Option<Vec<u8>> {
        castbay_encode::inproc::AacEncoder::encode(self, interleaved).ok().flatten()
    }
}

fn open_aac() -> Option<Box<dyn Aac>> {
    #[cfg(feature = "ffmpeg-lib")]
    {
        castbay_encode::inproc::AacEncoder::new(castbay_capture::audio::SAMPLE_RATE, castbay_capture::audio::CHANNELS, 128_000)
            .ok()
            .map(|e| Box::new(e) as Box<dyn Aac>)
    }
    #[cfg(not(feature = "ffmpeg-lib"))]
    {
        None
    }
}

/// Captures what the PC plays, encodes it and sends it on the current connection until the end.
/// A device that goes away (the default output changed) is picked up again a second later.
fn run_audio(mut enc: Box<dyn Aac>, session_ref: Arc<Mutex<Option<Session>>>, over: impl Fn() -> bool, started: Instant, counter: Arc<std::sync::atomic::AtomicU64>, process: Arc<Mutex<Option<u32>>>) {
    let samples_per_frame = enc.frame_samples();
    let frame_len = samples_per_frame * castbay_capture::audio::CHANNELS as usize;
    let frame_us = samples_per_frame as u64 * 1_000_000 / castbay_capture::audio::SAMPLE_RATE as u64;
    let base_us = started.elapsed().as_micros() as u64;
    let mut pending: Vec<f32> = Vec::with_capacity(frame_len * 4);
    let mut sent: u64 = 0;
    // Where the sound stopped and how much of the start of the next is still to be faded in: a
    // wave cut off in the middle, or started at once, is heard as a click.
    let mut last = [0f32; 2];
    let mut fade_in = 0usize;
    while !over() {
        // The sound of one window's process (changing the window changes it): the capture of the
        // sound is left and started again when it changes.
        let wanted = *process.lock().unwrap();
        let changed = || over() || *process.lock().unwrap() != wanted;
        let _ = castbay_capture::audio::run_loopback(wanted, &changed, |samples| {
            if fade_in > 0 {
                let mut faded = samples.to_vec();
                for pair in faded.chunks_exact_mut(2) {
                    let gain = 1.0 - fade_in as f32 / AUDIO_FADE as f32;
                    pair[0] *= gain;
                    pair[1] *= gain;
                    fade_in = fade_in.saturating_sub(1);
                }
                pending.extend_from_slice(&faded);
            } else {
                pending.extend_from_slice(samples);
            }
            if let Some(tail) = pending.rchunks_exact(2).next() {
                last = [tail[0], tail[1]];
            }
            // Never more than about a second behind: an encoder that cannot keep up loses sound, not time.
            if pending.len() > frame_len * 48 {
                let drop = pending.len() - frame_len * 4;
                pending.drain(..drop);
            }
            while pending.len() >= frame_len {
                let chunk: Vec<f32> = pending.drain(..frame_len).collect();
                if let Some(frame) = enc.encode(&chunk) {
                    if let Some(link) = session_ref.lock().unwrap().as_ref() {
                        link.send_audio(base_us + sent * frame_us, &frame);
                    }
                    sent += 1;
                    counter.store(sent, Ordering::Relaxed);
                }
            }
        });
        if over() {
            return;
        }
        if *process.lock().unwrap() != wanted {
            // Changed on purpose: the end of the old sound goes down to silence, the new one starts
            // at once (and fades in).
            for i in 0..AUDIO_FADE {
                let gain = 1.0 - (i + 1) as f32 / AUDIO_FADE as f32;
                pending.extend_from_slice(&[last[0] * gain, last[1] * gain]);
            }
            pending.resize(pending.len().div_ceil(frame_len) * frame_len, 0.0);
            while pending.len() >= frame_len {
                let chunk: Vec<f32> = pending.drain(..frame_len).collect();
                if let Some(frame) = enc.encode(&chunk) {
                    if let Some(link) = session_ref.lock().unwrap().as_ref() {
                        link.send_audio(base_us + sent * frame_us, &frame);
                    }
                    sent += 1;
                    counter.store(sent, Ordering::Relaxed);
                }
            }
            fade_in = AUDIO_FADE;
            continue;
        }
        for _ in 0..10 {
            if over() {
                return;
            }
            std::thread::sleep(Duration::from_millis(100));
        }
    }
}

/// How many sample pairs (about 10 ms) a change of sound is faded over.
const AUDIO_FADE: usize = 480;

struct State {
    encoder: Option<Enc>,
    /// What the encoder makes (what was agreed with the receiver).
    format: VideoFormat,
    /// Which encoder it is: amf, nvenc, x264 (empty before one opened).
    encoder_name: &'static str,
    /// When a key frame was last made or asked for ([`key_due`]).
    last_key: Option<Instant>,
    nv12: Vec<u8>,
    have_picture: bool,
    /// When a picture was last sent (as it was taken: not when the encoder was done with it).
    last: Instant,
    /// That picture was a repeat of an older one: a new picture then does not wait for its turn.
    last_was_repeat: bool,
    /// When the last new picture arrived from the capture. It is this, not the time it was sent
    /// (after its colours were converted: ten milliseconds later), that the next one is measured
    /// against: from the send time a picture 33 ms after it looks 23 ms late and was dropped.
    last_taken: Instant,
    captured: VecDeque<Instant>,
    lags_ms: Vec<f64>,
    sent: u64,
    dropped: u64,
    repeats: u64,
    /// Repeats sent one after the other, since the last new picture.
    repeats_in_a_row: u32,
    /// The usual time between new pictures from the capture (a smoothed average, at most 100 ms).
    gap: Duration,
    /// The frame rate was lowered because the screen is still (told with `Status::Still`).
    still: bool,
    bytes: u64,
    reconnects: u64,
    /// The cast cannot go on; the text says why.
    failed: Option<Failure>,
    /// The receiver ended the cast on purpose.
    ended: Option<String>,
    /// The connection broke; the reconnect thread is getting a new one.
    lost: Option<String>,
    /// The receiver asked for a key frame.
    want_key: bool,
    last_report: Option<(i64, u64, f64)>,
    /// Picks the bitrate; a change reopens the encoder (which starts with a key frame).
    rate: RateControl,
    announce_bitrate: Option<u32>,
    bitrate_changes: u32,
    simulated: bool,
    /// Pictures the capture delivered, and how many of them went to the encoder.
    frames_seen: u64,
    frames_taken: u64,
}

/// What the capture does with each picture: made again for each run of the capture (see the loop
/// that starts it), as a run ends with its closure.
fn capture_callback<O: Fn() -> bool + Send + 'static>(
    over: O,
    state: Arc<Mutex<State>>,
    session_ref: Arc<Mutex<Option<castbay_link::Session>>>,
    capture_status: OnStatus,
    (width, height, interval, started, encoder_config, codec): (u32, u32, Duration, Instant, Config, Option<Codec>),
) -> impl FnMut(castbay_capture::Frame<'_>) -> bool + Send + 'static {
    move |frame| {
        if over() {
            return false;
        }
        let mut st = state.lock().unwrap();
        if st.failed.is_some() || st.ended.is_some() {
            return false;
        }
        st.frames_seen += 1;
        let arrived = Instant::now();
        // A new picture is taken when its turn has come (three quarters of an interval after the last
        // one, so that a screen that changes faster than the cast does not set the pace) and at once
        // after a repeat: a repeat only stands in where nothing new came, and must not make the new
        // picture that follows it wait (that was the case: most new pictures were dropped, and
        // old ones repeated in their place).
        if takes_new_picture(st.have_picture, st.last_was_repeat, arrived.duration_since(st.last_taken), interval) {
            if frame.width >= 2 && frame.height >= 2 {
                // The usual gap follows the screen: a gap longer than 100 ms is a pause, not the pace.
                let gap = arrived.duration_since(st.last_taken).min(STILL_REPEAT);
                st.gap = (st.gap * 3 + gap) / 4;
                st.last_taken = arrived;
                st.repeats_in_a_row = 0;
                if st.still {
                    st.still = false;
                    capture_status(Status::Still(false));
                }
                let mut nv12 = std::mem::take(&mut st.nv12);
                bgra_to_nv12_fit(frame.data, frame.stride, frame.width as usize, frame.height as usize, width as usize, height as usize, &mut nv12);
                st.nv12 = nv12;
                st.have_picture = true;
                st.frames_taken += 1;
                if let Some(link) = session_ref.lock().unwrap().as_ref() {
                    push(&mut st, link, Instant::now(), started, &encoder_config, codec, false);
                    if let Some(bps) = st.announce_bitrate.take() {
                        capture_status(Status::Bitrate(bps));
                    }
                }
            }
        }
        true
    }
}

/// Repeats at the full rate after a new picture, so that the encoder can bring a still picture to its
/// best (a picture is sharper after a few passes), then the rate is lowered.
const REFINE_REPEATS: u32 = 8;
/// Repeats in a row (about a second, at ten a second) before the person is told the screen is still:
/// a screen that changes a couple of times a second would otherwise make the note blink.
const STILL_NOTE_AFTER: u32 = REFINE_REPEATS + 10;
/// How often the picture is repeated on a still screen: only to keep the stream alive.
const STILL_REPEAT: Duration = Duration::from_millis(100);

/// How long to wait before repeating the last picture, with `in_a_row` repeats since the last new one
/// and `gap` the usual time between new pictures (the screen's own pace):
/// - the first repeat comes when a picture is overdue: one and a half of the usual gap, and not before an
///   interval of the asked-for rate. A screen that changes 30 times a second needs no repeats in a cast
///   of 60, and one that changes 60 times needs none at all: the cast follows the screen;
/// - a few more repeats at the asked-for rate, so that the encoder can bring a still picture to its best
///   (it is sharper after a few passes);
/// - then ten a second, only to keep the stream alive (never faster than the asked-for rate: a cast of
///   5 pictures a second stays at 5).
/// A new picture is sent as soon as it comes, whatever this says, so a screen that moves again is not delayed.
fn repeat_wait(interval: Duration, in_a_row: u32, gap: Duration) -> Duration {
    if in_a_row == 0 {
        interval.max(gap + gap / 2)
    } else if in_a_row < REFINE_REPEATS {
        interval
    } else {
        interval.max(STILL_REPEAT)
    }
}

/// Whether a picture that has just come from the capture is sent. A screen that changes faster than
/// the cast does not set the pace (not before three quarters of an interval since the last one was
/// taken), and a picture is always taken after a repeat, which only stood in where nothing new came.
fn takes_new_picture(have_picture: bool, last_was_repeat: bool, since_last_taken: Duration, interval: Duration) -> bool {
    !have_picture || last_was_repeat || since_last_taken + interval / 4 >= interval
}

/// The AMD encoder ignores its own key frame interval (a measured cast sent one key frame in two
/// minutes), so a picture damaged on the way would never be made whole: the sender asks for one at
/// the interval the others keep by themselves (FFmpeg 8 and later make a key frame when asked).
const AMF_KEY_INTERVAL: Duration = Duration::from_secs(2);

fn key_due(encoder: &str, since_key: Option<Duration>) -> bool {
    encoder == "amf" && since_key.map_or(false, |d| d >= AMF_KEY_INTERVAL)
}

/// Pushes the current picture into the encoder and sends what came out.
fn push(st: &mut State, link: &Session, captured: Instant, started: Instant, config: &Config, codec: Option<Codec>, repeat: bool) {
    if st.lost.is_some() {
        return;
    }
    if st.encoder.is_none() {
        let config = Config { bitrate_bps: st.rate.current(), format: st.format, ..config.clone() };
        match Enc::open(&config, codec) {
            Ok((e, used)) => {
                st.encoder = Some(e);
                st.encoder_name = match used {
                    Codec::Amf => "amf",
                    Codec::Nvenc => "nvenc",
                    Codec::Qsv => "qsv",
                    Codec::X264 => "x264",
                };
                // A new encoder starts with a key frame: the interval above counts from here.
                st.last_key = Some(Instant::now());
            }
            Err(e) => {
                st.failed = Some(Failure::new("encoder", e.to_string()));
                return;
            }
        }
    }
    let pts = captured.duration_since(started).as_micros() as i64;
    let nv12 = std::mem::take(&mut st.nv12);
    let key = link.wants_key_frame() || st.want_key || key_due(st.encoder_name, st.last_key.map(|t| t.elapsed()));
    if key {
        st.last_key = Some(Instant::now());
    }
    let result = st.encoder.as_mut().unwrap().encode(&nv12, pts, key);
    st.want_key = false;
    st.nv12 = nv12;
    st.captured.push_back(captured);
    st.last = captured;
    st.last_was_repeat = repeat;
    if repeat {
        st.repeats += 1;
    }
    match result {
        Ok(units) => {
            for unit in units {
                if let Some(at) = st.captured.pop_front() {
                    st.lags_ms.push(at.elapsed().as_secs_f64() * 1000.0);
                }
                st.bytes += unit.data.len() as u64;
                match link.send_video(unit.pts_us as u64, unit.key, &unit.data) {
                    SendResult::Sent => st.sent += 1,
                    SendResult::Dropped => {
                        st.dropped += 1;
                        st.rate.dropped(Instant::now());
                    }
                    SendResult::Closed => {
                        st.lost.get_or_insert_with(|| "connection lost".into());
                    }
                }
            }
        }
        Err(e) => st.failed = Some(Failure::new("encoder", e.to_string())),
    }
    // For trying the response without a bad network: a burst of drops five seconds in.
    if !st.simulated && std::env::var_os("CASTBAY_SIMULATE_CONGESTION").is_some() && started.elapsed() > Duration::from_secs(5) {
        st.simulated = true;
        for _ in 0..8 {
            st.rate.dropped(Instant::now());
        }
    }
    if let Some(bps) = st.rate.adjust(Instant::now()) {
        st.encoder = None;
        st.want_key = true;
        st.announce_bitrate = Some(bps);
        st.bitrate_changes += 1;
    }
}

/// Runs the cast and delivers its result through `done`. The thread that calls this ends up
/// running the capture itself (the capture library wants to own its thread's message loop), so
/// a supervisor thread watches for the end and reports it.
pub fn run(options: Options, on_status: OnStatus, code: Box<dyn FnMut(&str) -> Option<String> + Send>, stop: Arc<AtomicBool>, switch: Arc<Mutex<Option<Target>>>, done: std::sync::mpsc::Sender<Result<Report, Failure>>) {
    if let Err(e) = setup_and_run(options, on_status, code, stop, switch, done.clone()) {
        let _ = done.send(Err(e));
    }
}

#[derive(Debug, Clone, PartialEq, Eq)]
enum FirstFrame {
    Size(u32, u32),
    Failed(String),
    Ended,
}

fn wait_for_first_frame(
    result: &Mutex<Option<FirstFrame>>,
    max_size: (u32, u32),
    stop: &AtomicBool,
    timeout: Duration,
) -> Result<(u32, u32), Failure> {
    let waited = Instant::now();
    loop {
        if let Some(outcome) = result.lock().unwrap().clone() {
            return match outcome {
                FirstFrame::Size(w, h) => Ok(fit_size(w, h, max_size.0, max_size.1)),
                FirstFrame::Failed(err) => Err(Failure::new("capture", err)),
                FirstFrame::Ended => Err(Failure::new("no_picture", "no picture from the screen (is it locked, or the window gone?)")),
            };
        }
        if stop.load(Ordering::SeqCst) {
            return Err(Failure::new("stopped", "stopped"));
        }
        if waited.elapsed() > timeout {
            return Err(Failure::new("no_picture", "no picture from the screen (is it locked, or the window gone?)"));
        }
        std::thread::sleep(Duration::from_millis(50));
    }
}

fn setup_and_run(options: Options, on_status: OnStatus, code: Box<dyn FnMut(&str) -> Option<String> + Send>, stop: Arc<AtomicBool>, switch: Arc<Mutex<Option<Target>>>, done: std::sync::mpsc::Sender<Result<Report, Failure>>) -> Result<(), Failure> {
    let Options { addr, receiver_id, name, password, target, fps, bitrate_bps, codec, video_format, audio, max_size, data_dir, max_duration } = options;
    castbay_capture::set_data_dir(&data_dir);
    on_status(Status::Connecting);
    let runtime = tokio::runtime::Runtime::new().map_err(|e| Failure::new("other", e.to_string()))?;

    // The first picture fixes the size, so the offer waits for it.
    let first = Arc::new(Mutex::new(None::<FirstFrame>));
    {
        let (first, target) = (first.clone(), target.clone());
        std::thread::spawn(move || {
            let outcome = castbay_capture::run(&target, || false, {
                let first = first.clone();
                move |frame| {
                    *first.lock().unwrap() = Some(FirstFrame::Size(frame.width & !1, frame.height & !1));
                    false
                }
            });
            let mut slot = first.lock().unwrap();
            if slot.is_none() {
                *slot = Some(match outcome {
                    Ok(_) => FirstFrame::Ended,
                    Err(e) => FirstFrame::Failed(e.to_string()),
                });
            }
        });
    }
    let (width, height) = wait_for_first_frame(&first, max_size, &stop, Duration::from_secs(10))?;

    let identity = castbay_link::Identity::load_or_create(&data_dir).map_err(Failure::from)?;
    let mut pins = castbay_link::Pins::load(&data_dir);
    let aac = if audio { open_aac() } else { None };
    let audio_offer = aac.as_ref().map(|enc| castbay_link::AudioOffer {
        sample_rate: castbay_capture::audio::SAMPLE_RATE,
        channels: castbay_capture::audio::CHANNELS,
        config_hex: enc.config().iter().map(|b| format!("{b:02x}")).collect(),
    });
    // H.265 is offered only if a graphics card can encode it here: tried now, so that the offer is not
    // one the encoder then cannot keep.
    let formats = wanted_formats(video_format, codec, &Config { width, height, fps, bitrate_bps, gop: fps * 2, format: VideoFormat::H265 });
    let link_config = castbay_link::Config {
        formats,
        name,
        password,
        width,
        height,
        fps,
        bitrate_bps,
        source: if matches!(target, Target::Window(_)) { "window" } else { "screen" }.into(),
        audio: audio_offer,
    };
    let mut ask = {
        let (on_status, mut code) = (on_status.clone(), code);
        move |expected: &str| -> Option<String> {
            on_status(Status::NeedsCode);
            code(expected)
        }
    };
    let session = runtime
        .block_on(castbay_link::connect(addr, &identity, &mut pins, receiver_id.as_deref(), &link_config, &mut ask))
        .map_err(Failure::from)?;
    let format = VideoFormat::from_protocol_name(&session.format).unwrap_or_default();
    on_status(Status::Casting { receiver: session.receiver_name.clone(), width, height, format: format.protocol_name() });
    // Awake for as long as this thread (which ends up running the capture) casts.
    let _awake = crate::power::Awake::new();
    let audio_accepted = session.audio_accepted;
    on_status(Status::Bitrate(bitrate_bps));

    let started = Instant::now();
    let interval = Duration::from_micros(1_000_000 / fps as u64);
    let encoder_config = Config { width, height, fps, bitrate_bps, gop: fps * 2, format };
    let finish = Arc::new(AtomicBool::new(false));
    let over = {
        let (stop, finish) = (stop.clone(), finish.clone());
        move || stop.load(Ordering::SeqCst) || finish.load(Ordering::SeqCst) || max_duration.is_some_and(|d| started.elapsed() > d)
    };
    let session_ref = Arc::new(Mutex::new(Some(session)));
    let state = Arc::new(Mutex::new(State {
        encoder: None,
        format,
        encoder_name: "",
        last_key: None,
        nv12: vec![0; (width * height * 3 / 2) as usize],
        have_picture: false,
        last: Instant::now(),
        last_was_repeat: false,
        last_taken: Instant::now(),
        captured: VecDeque::new(),
        lags_ms: Vec::new(),
        sent: 0,
        dropped: 0,
        repeats: 0,
        repeats_in_a_row: 0,
        gap: interval,
        still: false,
        bytes: 0,
        reconnects: 0,
        failed: None,
        ended: None,
        lost: None,
        want_key: false,
        last_report: None,
        rate: RateControl::new(bitrate_bps, Instant::now()),
        announce_bitrate: None,
        bitrate_changes: 0,
        simulated: false,
        frames_seen: 0,
        frames_taken: 0,
    }));

    let audio_frames = Arc::new(std::sync::atomic::AtomicU64::new(0));
    // Whose sound is sent: that of the window being cast (on Windows), else the whole output's.
    let audio_process: Arc<Mutex<Option<u32>>> = Arc::new(Mutex::new(None));
    let audio_thread = match aac {
        Some(enc) if audio_accepted => {
            let (session_ref, over, counter, process) = (session_ref.clone(), over.clone(), audio_frames.clone(), audio_process.clone());
            Some(std::thread::spawn(move || run_audio(enc, session_ref, over, started, counter, process)))
        }
        _ => None,
    };

    // Tells the window when the screen gets locked or unlocked.
    let lock_watcher = {
        let (over, on_status) = (over.clone(), on_status.clone());
        std::thread::spawn(move || {
            let mut locked = false;
            while !over() {
                let now = crate::power::screen_locked();
                if now != locked {
                    locked = now;
                    on_status(Status::ScreenLocked(locked));
                }
                std::thread::sleep(Duration::from_millis(500));
            }
        })
    };

    // Reads what the receiver says, and repeats the last picture on a static screen so the
    // stream stays alive.
    let repeater = {
        let (state, session_ref, config, over, on_status) = (state.clone(), session_ref.clone(), encoder_config.clone(), over.clone(), on_status.clone());
        std::thread::spawn(move || loop {
            // Sleeps until the repeat is due (or a quarter interval, to hear the receiver and the end in
            // time): a fixed sleep of a quarter interval is rounded up to a whole millisecond or more, and
            // 60 repeats a second came out as 50.
            let due = {
                let st = state.lock().unwrap();
                if st.have_picture { repeat_wait(interval, st.repeats_in_a_row, st.gap).saturating_sub(st.last.elapsed()) } else { interval / 4 }
            };
            std::thread::sleep(due.clamp(Duration::from_millis(1), interval.max(STILL_REPEAT).min(Duration::from_millis(100))));
            let mut st = state.lock().unwrap();
            if over() || st.failed.is_some() || st.ended.is_some() {
                return;
            }
            let mut guard = session_ref.lock().unwrap();
            let Some(link) = guard.as_mut() else { continue };
            while let Some(event) = link.next_event() {
                match event {
                    Event::Closed(reason) if matches!(reason.as_str(), "stopped_by_receiver" | "replaced" | "receiver_stopped") => st.ended = Some(reason),
                    Event::Closed(reason) => {
                        st.lost.get_or_insert(reason);
                    }
                    Event::Stats { decode_ms, dropped, fps } => {
                        st.last_report = Some((decode_ms, dropped, fps));
                        on_status(Status::Receiver { decode_ms, dropped, fps });
                    }
                    Event::KeyFrameRequested => st.want_key = true,
                }
            }
            // A repeat stands in where nothing new came for as long as `repeat_wait` says.
            if st.have_picture && st.last.elapsed() >= repeat_wait(interval, st.repeats_in_a_row, st.gap) {
                push(&mut st, link, Instant::now(), started, &config, codec, true);
                st.repeats_in_a_row = st.repeats_in_a_row.saturating_add(1);
                if st.repeats_in_a_row >= STILL_NOTE_AFTER && !st.still && interval < STILL_REPEAT {
                    st.still = true;
                    on_status(Status::Still(true));
                }
                if let Some(bps) = st.announce_bitrate.take() {
                    on_status(Status::Bitrate(bps));
                }
            }
        })
    };

    // A broken connection is replaced by a new one (the pairing is remembered, so no code is
    // needed); the encoder starts over, which begins the new stream with a key frame.
    let reconnector = {
        let (state, session_ref, handle, over, on_status) = (state.clone(), session_ref.clone(), runtime.handle().clone(), over.clone(), on_status.clone());
        std::thread::spawn(move || {
            let mut pins = pins;
            loop {
                std::thread::sleep(Duration::from_millis(200));
                let reason = {
                    let st = state.lock().unwrap();
                    if over() || st.failed.is_some() || st.ended.is_some() {
                        return;
                    }
                    match &st.lost {
                        Some(reason) => reason.clone(),
                        None => continue,
                    }
                };
                if let Some(old) = session_ref.lock().unwrap().take() {
                    handle.block_on(old.close());
                }
                on_status(Status::Reconnecting(reason));
                let mut none = |_: &str| -> Option<String> { None };
                let mut renewed = None;
                for wait in [1u64, 2, 3, 5, 5, 5, 5, 5, 5, 5] {
                    for _ in 0..wait * 10 {
                        if over() {
                            return;
                        }
                        std::thread::sleep(Duration::from_millis(100));
                    }
                    match handle.block_on(castbay_link::connect(addr, &identity, &mut pins, receiver_id.as_deref(), &link_config, &mut none)) {
                        Ok(session) => {
                            renewed = Some(session);
                            break;
                        }
                        Err(_) => {}
                    }
                }
                let mut st = state.lock().unwrap();
                match renewed {
                    Some(session) => {
                        // The same receiver, so the same format; but it is what was agreed, not what was assumed.
                        st.format = VideoFormat::from_protocol_name(&session.format).unwrap_or_default();
                        *session_ref.lock().unwrap() = Some(session);
                        st.encoder = None;
                        st.captured.clear();
                        st.lost = None;
                        st.want_key = true;
                        st.reconnects += 1;
                        on_status(Status::Reconnected);
                    }
                    None => st.failed = Some(Failure::new("network", "the receiver could not be reached again")),
                }
            }
        })
    };

    // A supervisor waits for the end, tears down and reports; this thread runs the capture.
    let capture_done = Arc::new(AtomicBool::new(false));
    let supervisor = {
        let (state, session_ref, over, capture_done, finish, on_status, stop) = (state.clone(), session_ref.clone(), over.clone(), capture_done.clone(), finish.clone(), on_status.clone(), stop.clone());
        std::thread::spawn(move || {
            loop {
                std::thread::sleep(Duration::from_millis(100));
                let st = state.lock().unwrap();
                if over() || st.failed.is_some() || st.ended.is_some() || capture_done.load(Ordering::SeqCst) {
                    break;
                }
            }
            finish.store(true, Ordering::SeqCst);
            let _ = repeater.join();
            let _ = reconnector.join();
            if let Some(thread) = audio_thread {
                let _ = thread.join();
            }
            let _ = lock_watcher.join();
            // The capture ends with its next picture; a screen that delivers none is left behind.
            for _ in 0..30 {
                if capture_done.load(Ordering::SeqCst) {
                    break;
                }
                std::thread::sleep(Duration::from_millis(100));
            }
            if let Some(link) = session_ref.lock().unwrap().take() {
                runtime.block_on(link.close());
            }
            let _ = done.send(report(&state, started, &stop, &on_status, audio_frames.load(Ordering::Relaxed)));
        })
    };
    let result = {
        // What is captured can be changed while the cast runs (`switch`): the capture is left and
        // started again on the new target, the connection and the encoder stay, and the picture
        // keeps its size (a different shape gets black bars). On Windows a window that is closed
        // does not end the cast either: the last picture stays and the cast waits for a new target.
        enum Mode {
            Run(Target),
            Wait,
        }
        let mut mode = Mode::Run(target.clone());
        // Where to go back to if the target just asked for cannot be captured.
        let mut fallback: Option<Target> = None;
        let mut switched = false;
        loop {
            match mode {
                Mode::Wait => {
                    let next = loop {
                        if over() {
                            break None;
                        }
                        if let Some(next) = switch.lock().unwrap().take() {
                            break Some(next);
                        }
                        std::thread::sleep(Duration::from_millis(100));
                    };
                    match next {
                        Some(next) => {
                            on_status(Status::Switched);
                            state.lock().unwrap().want_key = true;
                            fallback = None;
                            switched = true;
                            mode = Mode::Run(next);
                        }
                        None => break Ok(castbay_capture::Ended::Stopped),
                    }
                }
                Mode::Run(ref current) => {
                    let current = current.clone();
                    *audio_process.lock().unwrap() = match &current {
                        Target::Window(title) => castbay_capture::window_process(title),
                        Target::Monitor(_) => None,
                    };
                    let seen = state.lock().unwrap().frames_seen;
                    let stop_when = {
                        let (over, switch) = (over.clone(), switch.clone());
                        move || over() || switch.lock().unwrap().is_some()
                    };
                    let callback = capture_callback(over.clone(), state.clone(), session_ref.clone(), on_status.clone(), (width, height, interval, started, encoder_config.clone(), codec));
                    let outcome = castbay_capture::run(&current, stop_when, callback);
                    let requested = switch.lock().unwrap().take();
                    let got_picture = state.lock().unwrap().frames_seen > seen;
                    match outcome {
                        Ok(castbay_capture::Ended::Stopped) if requested.is_some() && !over() => {
                            on_status(Status::Switched);
                            state.lock().unwrap().want_key = true;
                            fallback = Some(current);
                            switched = true;
                            mode = Mode::Run(requested.unwrap());
                        }
                        Ok(castbay_capture::Ended::SourceClosed) if cfg!(windows) && !over() => {
                            on_status(Status::SourceLost);
                            fallback = None;
                            mode = Mode::Wait;
                        }
                        // The target just asked for gave no picture at all: back to what was there.
                        Err(e) if switched && !got_picture => {
                            on_status(Status::SwitchFailed(e.to_string()));
                            mode = match fallback.take() {
                                Some(old) => Mode::Run(old),
                                None => Mode::Wait,
                            };
                            switched = false;
                        }
                        other => break other,
                    }
                }
            }
        }
    };
    match result {
        Ok(castbay_capture::Ended::SourceClosed) => {
            state.lock().unwrap().ended.get_or_insert_with(|| "the captured window or screen went away".into());
        }
        Err(e) => {
            state.lock().unwrap().failed.get_or_insert_with(|| Failure::new("capture", e.to_string()));
        }
        Ok(_) => {}
    }
    capture_done.store(true, Ordering::SeqCst);
    let _ = supervisor.join();
    Ok(())
}

/// Builds the report of a finished cast and announces its end.
fn report(state: &Arc<Mutex<State>>, started: Instant, stop: &Arc<AtomicBool>, on_status: &OnStatus, audio_frames: u64) -> Result<Report, Failure> {
    let mut st = state.lock().unwrap();
    let ended = if let Some(failure) = st.failed.clone() {
        failure.detail
    } else if let Some(reason) = st.ended.clone() {
        reason
    } else if stop.load(Ordering::SeqCst) {
        "stopped".into()
    } else {
        "finished".into()
    };
    on_status(Status::Ended(ended.clone()));
    let mut lags = std::mem::take(&mut st.lags_ms);
    lags.sort_by(|a, b| a.partial_cmp(b).unwrap());
    let report = Report {
        units_sent: st.sent,
        units_dropped: st.dropped,
        repeated_pictures: st.repeats,
        reconnects: st.reconnects,
        bytes: st.bytes,
        seconds: started.elapsed().as_secs_f64(),
        lags_ms: lags,
        last_receiver_report: st.last_report,
        pictures_seen: st.frames_seen,
        pictures_taken: st.frames_taken,
        audio_frames,
        final_bitrate_bps: st.rate.current(),
        bitrate_changes: st.bitrate_changes,
        encoder: st.encoder_name.to_string(),
        ended: ended.clone(),
    };
    match &st.failed {
        Some(reason) => Err(reason.clone()),
        None => Ok(report),
    }
}

#[cfg(test)]
mod tests {
    use super::*;

    #[test]
    fn the_cast_follows_the_screen_then_repeats_for_a_while_then_slows_down() {
        let ms = Duration::from_millis;
        let sixty = Duration::from_micros(16_667);
        // A screen that changes 30 times a second, a cast of 60: the first repeat is overdue only after 50 ms.
        assert_eq!(repeat_wait(sixty, 0, ms(33)), ms(33) + ms(33) / 2);
        // A screen that changes 60 times a second: after an interval, not before.
        assert_eq!(repeat_wait(sixty, 0, sixty), sixty + sixty / 2);
        // A screen with no pace of its own yet: the asked-for rate.
        assert_eq!(repeat_wait(sixty, 0, Duration::ZERO), sixty);
        // A few repeats at the asked-for rate, then ten a second.
        assert_eq!(repeat_wait(sixty, 1, ms(33)), sixty);
        assert_eq!(repeat_wait(sixty, REFINE_REPEATS - 1, ms(33)), sixty);
        assert_eq!(repeat_wait(sixty, REFINE_REPEATS, ms(33)), ms(100));
        // A cast slower than that stays as slow as it was asked to be.
        assert_eq!(repeat_wait(ms(200), 1000, ms(33)), ms(200));
    }

    #[test]
    fn a_new_picture_is_taken_at_its_turn_not_early_and_always_after_a_repeat() {
        let interval = Duration::from_micros(33_333);
        let ms = Duration::from_millis;
        assert!(takes_new_picture(false, false, ms(1), interval), "the first picture");
        assert!(takes_new_picture(true, false, ms(33), interval), "a picture a frame after the last: 30 pictures a second stay 30");
        assert!(takes_new_picture(true, false, ms(26), interval));
        assert!(!takes_new_picture(true, false, ms(16), interval), "a screen at 60 Hz sends every other one");
        assert!(takes_new_picture(true, true, ms(2), interval), "after a repeat");
    }

    #[test]
    fn the_amd_encoder_is_asked_for_a_key_frame_every_two_seconds() {
        assert!(!key_due("amf", None));
        assert!(!key_due("amf", Some(Duration::from_secs(1))));
        assert!(key_due("amf", Some(AMF_KEY_INTERVAL)));
        for other in ["nvenc", "x264", "", "qsv"] {
            assert!(!key_due(other, Some(Duration::from_secs(60))), "{other}");
        }
    }

    #[test]
    fn first_frame_probe_propagates_capture_error_immediately() {
        let slot = Mutex::new(Some(FirstFrame::Failed("capture failed: border config unsupported".into())));
        let stop = AtomicBool::new(false);
        let started = Instant::now();
        let err = wait_for_first_frame(&slot, (1920, 1080), &stop, Duration::from_secs(10)).unwrap_err();
        assert_eq!(err.code, "capture");
        assert!(err.detail.contains("border config unsupported"), "unexpected detail: {}", err.detail);
        assert!(started.elapsed() < Duration::from_secs(1));
    }

    #[test]
    fn first_frame_probe_reports_no_picture_when_ended_without_frame() {
        let slot = Mutex::new(Some(FirstFrame::Ended));
        let stop = AtomicBool::new(false);
        let err = wait_for_first_frame(&slot, (1920, 1080), &stop, Duration::from_secs(10)).unwrap_err();
        assert_eq!(err.code, "no_picture");
    }

    #[test]
    fn first_frame_probe_reports_no_picture_on_timeout() {
        let slot = Mutex::new(None);
        let stop = AtomicBool::new(false);
        let err = wait_for_first_frame(&slot, (1920, 1080), &stop, Duration::from_millis(20)).unwrap_err();
        assert_eq!(err.code, "no_picture");
    }

    #[test]
    fn first_frame_probe_returns_fitted_size() {
        let slot = Mutex::new(Some(FirstFrame::Size(3840, 2160)));
        let stop = AtomicBool::new(false);
        let size = wait_for_first_frame(&slot, (1920, 1080), &stop, Duration::from_secs(10)).unwrap();
        assert_eq!(size, (1920, 1080));
    }
}
