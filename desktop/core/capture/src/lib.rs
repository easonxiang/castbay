//! Screen and window capture. Platform code lives in its own module; nothing here knows about
//! encoding or the network.

use std::fmt;
use std::time::Duration;

#[cfg(windows)]
pub mod windows;

#[cfg(target_os = "linux")]
mod linux;

// What the system plays, as 48 kHz stereo floats: one module per platform under one name.
#[cfg(windows)]
pub mod audio;
#[cfg(target_os = "linux")]
#[path = "audio_linux.rs"]
pub mod audio;

/// What to capture.
#[derive(Debug, Clone)]
pub enum Target {
    /// A monitor, by index in the platform's enumeration (0 is the primary one).
    Monitor(usize),
    /// A top-level window whose title contains the text.
    Window(String),
}

/// One captured picture, BGRA with 4 bytes per pixel and rows `stride` bytes apart.
pub struct Frame<'a> {
    pub width: u32,
    pub height: u32,
    pub stride: usize,
    pub data: &'a [u8],
    /// Time since the capture started.
    pub timestamp: Duration,
}

#[derive(Debug)]
pub enum Error {
    /// No monitor or window matches the target.
    NotFound(String),
    /// The platform refused or failed.
    Platform(String),
}

impl fmt::Display for Error {
    fn fmt(&self, f: &mut fmt::Formatter<'_>) -> fmt::Result {
        match self {
            Error::NotFound(what) => write!(f, "not found: {what}"),
            Error::Platform(what) => write!(f, "capture failed: {what}"),
        }
    }
}

impl std::error::Error for Error {}

/// Why a capture ended.
#[derive(Debug, Clone, PartialEq, Eq)]
pub enum Ended {
    /// The caller asked to stop.
    Stopped,
    /// The captured window or monitor went away.
    SourceClosed,
}

/// Retries `start` with `fallback` only when `is_border_unsupported` says the OS does not
/// support configuring the capture border (Windows 10 before build 20348). Other errors are
/// returned unchanged.
#[cfg(any(windows, test))]
pub(crate) fn start_with_border_fallback<T, E, B>(
    preferred: B,
    fallback: B,
    mut start: impl FnMut(B) -> Result<T, E>,
    is_border_unsupported: impl Fn(&E) -> bool,
) -> Result<T, E>
where
    B: Copy,
{
    match start(preferred) {
        Err(e) if is_border_unsupported(&e) => start(fallback),
        other => other,
    }
}

/// Captures `target` until `on_frame` returns false, `stop` says so, or the source closes; frames
/// are only valid inside the callback. The same call on every platform. (Both look at `stop`
/// while no picture arrives too: a window that shows nothing new can be left, and the screen
/// share the system shows on Linux stays open as long as this runs.)
pub fn run(
    target: &Target,
    stop: impl Fn() -> bool + Send + 'static,
    #[allow(unused_mut)] mut on_frame: impl FnMut(Frame<'_>) -> bool + Send + 'static,
) -> Result<Ended, Error> {
    #[cfg(windows)]
    {
        windows::run(target, stop, on_frame)
    }
    #[cfg(target_os = "linux")]
    {
        linux::run(target, stop, on_frame)
    }
    #[cfg(not(any(windows, target_os = "linux")))]
    {
        let _ = (target, stop, &mut on_frame);
        Err(Error::Platform("screen capture is not implemented on this system".into()))
    }
}

/// Where the capture may keep what it remembers between runs (on Linux the token with which the
/// system lets the same screen be shared again without asking). Nothing on Windows.
pub fn set_data_dir(dir: &std::path::Path) {
    #[cfg(target_os = "linux")]
    linux::set_data_dir(dir);
    #[cfg(not(target_os = "linux"))]
    let _ = dir;
}

/// Makes the next capture on Linux show the system's dialog even if a choice is remembered (to change
/// what is cast while casting). Nothing elsewhere.
pub fn ask_again() {
    #[cfg(target_os = "linux")]
    linux::ask_again();
}

/// The process that owns the window a `Target::Window(title)` names (Windows only: the sound of
/// just that window can be taken from it).
pub fn window_process(title: &str) -> Option<u32> {
    #[cfg(windows)]
    {
        windows::window_process(title)
    }
    #[cfg(not(windows))]
    {
        let _ = title;
        None
    }
}

/// Names of the monitors, for a picker (empty where the system does its own picking).
pub fn monitors() -> Result<Vec<String>, Error> {
    #[cfg(windows)]
    {
        windows::monitors()
    }
    #[cfg(not(windows))]
    {
        Ok(Vec::new())
    }
}

/// Titles of the windows that can be captured, for a picker (empty where the system does its own picking).
pub fn window_titles() -> Result<Vec<String>, Error> {
    #[cfg(windows)]
    {
        windows::windows()
    }
    #[cfg(not(windows))]
    {
        Ok(Vec::new())
    }
}

#[cfg(test)]
mod tests {
    use super::*;

    #[derive(Debug, Clone, Copy, PartialEq, Eq)]
    enum FakeBorder {
        WithoutBorder,
        Default,
    }

    #[derive(Debug, PartialEq, Eq)]
    enum FakeErr {
        BorderUnsupported,
        Other(&'static str),
    }

    #[test]
    fn border_unsupported_retries_with_default_border() {
        let mut attempts = Vec::new();
        let res = start_with_border_fallback(
            FakeBorder::WithoutBorder,
            FakeBorder::Default,
            |border| {
                attempts.push(border);
                match border {
                    FakeBorder::WithoutBorder => Err(FakeErr::BorderUnsupported),
                    FakeBorder::Default => Ok("started"),
                }
            },
            |e| matches!(e, FakeErr::BorderUnsupported),
        );
        assert_eq!(res, Ok("started"));
        assert_eq!(attempts, vec![FakeBorder::WithoutBorder, FakeBorder::Default]);
    }

    #[test]
    fn other_errors_do_not_retry_border_fallback() {
        let mut attempts = Vec::new();
        let res = start_with_border_fallback(
            FakeBorder::WithoutBorder,
            FakeBorder::Default,
            |border| {
                attempts.push(border);
                Err::<&str, _>(FakeErr::Other("access denied"))
            },
            |e| matches!(e, FakeErr::BorderUnsupported),
        );
        assert_eq!(res, Err(FakeErr::Other("access denied")));
        assert_eq!(attempts, vec![FakeBorder::WithoutBorder]);
    }

    #[test]
    fn border_fallback_error_is_returned_without_further_retries() {
        let mut attempts = Vec::new();
        let res: Result<&str, FakeErr> = start_with_border_fallback(
            FakeBorder::WithoutBorder,
            FakeBorder::Default,
            |border| {
                attempts.push(border);
                match border {
                    FakeBorder::WithoutBorder => Err(FakeErr::BorderUnsupported),
                    FakeBorder::Default => Err(FakeErr::Other("device lost")),
                }
            },
            |e| matches!(e, FakeErr::BorderUnsupported),
        );
        assert_eq!(res, Err(FakeErr::Other("device lost")));
        assert_eq!(attempts, vec![FakeBorder::WithoutBorder, FakeBorder::Default]);
    }

    #[test]
    fn preferred_border_success_does_not_retry() {
        let mut attempts = Vec::new();
        let res = start_with_border_fallback(
            FakeBorder::WithoutBorder,
            FakeBorder::Default,
            |border| {
                attempts.push(border);
                Ok::<_, FakeErr>("started")
            },
            |e| matches!(e, FakeErr::BorderUnsupported),
        );
        assert_eq!(res, Ok("started"));
        assert_eq!(attempts, vec![FakeBorder::WithoutBorder]);
    }
}
