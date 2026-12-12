# Local UxPlay compatibility patches

These patches target the pinned `third_party/UxPlay` revision and are applied during CMake configure
only to copies under `CMAKE_CURRENT_BINARY_DIR/uxplay`. The Android native build compiles those
patched copies; it does not modify the submodule checkout.

## `uxplay-high-fd-poll.patch`

- Target UxPlay commit: `e3599e8c40ff1abe62146ba8a3e51c937bcf2524`
- Replaces `select()`/`FD_SET()` in the Android-built RAOP RTP, mirroring, and HTTP server paths
  with `poll()`. This avoids the `FD_SETSIZE` limit that caused Android to abort when a socket
  descriptor reached 1024 or higher.
- Also keeps every audio and subtitle language of an AirPlay video
  (`lib/airplay_video.c`): when no language is set, `select_master_playlist_language()` no longer
  deletes the HLS renditions in other languages, so the player can offer the original audio as
  well as dubs. The UxPlay program always sets a language, so its behaviour does not change.

## `httpd-stop-wakeup.patch`

- Adds an `eventfd` wake-up to the HTTP listener so stopping the receiver does not wait for the
  listener's poll timeout.
- This patch depends on the poll-based `lib/httpd.c` produced by
  `uxplay-high-fd-poll.patch`. CMake applies the high-fd/HLS patch first, then applies this patch to
  the same build-local `httpd.c` copy.

When updating the UxPlay submodule, review and retarget both patches against the new pinned commit
before changing the submodule revision. Keep the patch target revision documented here and in each
patch file.
