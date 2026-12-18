# TV File Space Preservation Record

This document records the TV-side File Space implementation as it exists at the `remote_cast` baseline `cf52f24f97e331bda4339f48d50ca4ee425577d4`. The feature is being removed from the active receiver branch while its complete source remains available in that baseline and this preservation branch for a later restoration.

This branch is an archive/reference branch. Do not merge it into `remote_cast` as part of the removal work. The implementation files are deliberately left intact in the branch parent; this document describes their responsibilities and how to recover them.

## Scope and distinction from photo transfer

TV File Space is a trusted-browser, persistent file library and playback control protocol. It uses the `castbay-file-space-v1` WebRTC data channel, stores files on the TV, exposes listing/quota/delete/expiry operations, and can open stored items on the TV.

It is separate from `castbay-photo-v1`. The photo channel is an ephemeral browser-to-TV transfer used by the receiver's photo/PDF flow. Keep the photo channel and its UI when restoring or removing File Space unless a future task explicitly says otherwise. `BrowserPhotoTransfer` supports photo and PDF payloads and remains useful independently.

## Source map at the preserved baseline

- `app/src/main/java/com/weenas/castbay/service/BrowserFileSpace.kt`
  - SQLite database `browser_file_space.db`, version 1, with a `files` table indexed by owner and expiry.
  - Private file root: `<app filesDir>/browser-file-space/<pairwise-owner>/`.
  - Owner IDs are server-derived pairwise hashes; entries are isolated by owner.
  - Per-owner quota is 200 MiB; total quota is 2 GiB; the implementation reserves a 256 MiB free-space safety margin.
  - Default item lifetime is seven days. Incomplete transfers expire after 15 minutes of inactivity. Thumbnails are limited to 8 KiB; file metadata is charged against quota.
  - Supports image, PDF, MP4, MP3, AAC, and FLAC MIME types, with content validation and SHA-256 checks in the transfer protocol.
- `app/src/main/java/com/weenas/castbay/service/BrowserFileSpaceProtocol.kt`
  - Handles ordered, acknowledged upload/download frames on the file-space data channel.
  - Upload messages include `space-start`, `space-end`, `space-thumbnail`, and `space-cancel`; download messages include `file.download`, `space-download-ack`, and cancellation.
  - Binary chunks are 16 KiB, sent/acknowledged in windows of eight. It validates transfer IDs, sequence numbers, sizes, MIME signatures, checksums, thumbnails, and hardware support for video codecs.
- `app/src/main/java/com/weenas/castbay/service/BrowserSpacePlayback.kt`
  - Main-thread-confined ExoPlayer wrapper for opening and controlling stored audio/video files.
- `app/src/main/java/com/weenas/castbay/service/BrowserCastReceiver.kt`
  - Owns the `castbay-file-space-v1` channel observer and the signaling commands `file.list`, `file.quota`, `file.show`, `file.delete`, `file.setExpiry`, `file.control`, and `file.download`.
  - File access requires an active trusted browser account and the File Space enabled preference. Trusted-account reconciliation/revocation also clears that account's stored entries in the current implementation.
  - Uses a periodic cleanup task for expiry and pending uploads. The `file.show` path shares photo/PDF display state for image/PDF entries and uses `BrowserSpacePlayback` for audio/video.
- `app/src/main/java/com/weenas/castbay/service/AirPlayManager.kt` and `app/src/main/java/com/weenas/castbay/viewmodel/AirPlayViewModel.kt`
  - Expose enablement, usage, clear, and trusted-account revocation operations to the settings UI.
- `app/src/main/java/com/weenas/castbay/ui/screen/SettingsScreen.kt`
  - Renders the File Space toggle and per-account usage/clear controls in the web-casting settings section.
- `app/src/main/res/values*/strings.xml`
  - Contains the File Space setting labels for English, Simplified Chinese, Traditional Chinese, and Japanese.
- `app/src/test/java/com/weenas/castbay/service/BrowserFileSpaceTest.kt`
  - Robolectric tests for per-owner isolation, quota accounting, abort/expiry cleanup, and clearing entries.

## Persistence and user-data note

The current implementation stores database and payload files in app-private internal storage at the paths above. Removing the feature code does not require deleting these files. A later restoration or explicit data-migration task may inspect them. Do not add an uninstall, app-data clear, or runtime recursive deletion as part of feature removal; that would destroy user data.

## Restoration guidance

To restore the previous implementation, use this branch as a source reference and selectively reintroduce the files and integration points listed above onto the then-current `remote_cast`. Reconcile `BrowserCastReceiver` against its newer signaling, approval, photo-transfer, and playback lifecycle before restoring; do not blindly replace the entire receiver file. Preserve the current `castbay-photo-v1` path and the browser-casting `cast-stopped`, first-frame, and automatic scaling behavior. Re-run unit tests and the feature-enabled TV build after restoration.
