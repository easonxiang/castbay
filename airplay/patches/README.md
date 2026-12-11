# Local UxPlay compatibility patches

These patches are applied to the pinned `third_party/UxPlay` submodule before
the Android native build. Keep the upstream submodule unchanged so upstream
syncs remain straightforward.

## `uxplay-high-fd-poll.patch`

- Target UxPlay commit: `e3599e8c40ff1abe62146ba8a3e51c937bcf2524`
- Replaces `select()`/`FD_SET()` in the Android-built RAOP RTP, mirroring, and
  HTTP server paths with `poll()`. This avoids the `FD_SETSIZE` limit that
  caused Android to abort when a socket descriptor reached 1024 or higher.
- Also keeps every audio and subtitle language of an AirPlay video
  (`lib/airplay_video.c`): when no language is set, `select_master_playlist_language()`
  no longer deletes the HLS renditions in other languages, so the player can
  offer the original audio as well as dubs. The UxPlay program always sets a
  language, so its behaviour does not change.
- Applied by `tools/apply-uxplay-patches.py`, which is wired into the Android
  library's `preBuild` task.

When updating the UxPlay submodule, review and retarget this patch against the
new pinned commit before changing the submodule revision.
