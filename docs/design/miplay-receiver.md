# MiPlay audio receiver

## Scope

MiPlay is implemented as an independent Android module under `app/src/main/java/com/weenas/castbay/miplay/`. It adds music reception from compatible Xiaomi phones. It does not implement MiPlay video, screen mirroring, or the optional CoAP discovery path described in the receiver specification.

The receiver is controlled by `ReceiverSettings.miPlayEnabled` and starts with the other local receivers. It advertises DNS-SD, accepts one control peer, negotiates the protocol's legacy challenge and optional Safety encryption, then handles control messages and opens the reverse Wi-Fi Display RTSP/RTP-over-TCP audio session. AAC-LC frames are extracted from MPEG-TS and decoded by Android `MediaCodec`; decoded PCM goes through CastBay's shared `AudioRenderer`/`MusicPlayer` path at 48 kHz.

## Source ownership and admission

MiPlay reserves CastBay's one active output slot only after an authenticated `OPEN`. A second MiPlay phone is refused while that lease is held. MiPlay uses the same device approval and takeover policy as the other receiver paths; an accepted new source stops the active MiPlay session before taking over. TV Back/stop and receiver shutdown close both control and media sockets. The server checks that the WFD target address is the same IPv4 peer as the authenticated control connection.

This rule is important because CastBay has one active video/audio presentation. AirPlay, DLNA, CastBay for PC, and MiPlay must not play simultaneously. The existing app's `allowTakeover` preference decides whether another source may replace the current one.

## Protocol and defensive limits

- Control frames have a 9-byte header, a 4 MiB payload ceiling, and a persistent reader that preserves partial input across socket poll timeouts.
- Safety cipher state is per direction. Candidate decryptions are checked for CRC, padding and envelope before the IV state is committed.
- The WFD media leg validates RTP version/payload type and MPEG-TS packet alignment; its socket has no idle read timeout because pauses legitimately stop media packets. A separate watcher logs quiet periods without disconnecting.
- The MPEG-TS demuxer handles the advertised AAC-LC/ADTS stream, bounds PES and AAC frame buffers, and ignores non-audio PIDs.
- Protocol input is handled on receiver threads; AAC decoding runs on a dedicated `MediaCodec` callback thread.

## Security and privacy

The legacy challenge key is public protocol material, not a secret or proof of device identity. It only synchronizes compatible clients. Safety mutual challenge is checked when the client offers it. MiPlay does not have CastBay PIN/password input of its own; it relies on CastBay's local receiver access policy and TV approval for non-open access modes. Device approval is associated with the peer's local IP because this protocol path does not expose a stable phone identity to the receiver. A changed DHCP address may therefore require approval again, and an address reused by another device should be treated as a different peer.

Discovery, control, audio, phone name and track metadata remain on the local network/device. They are not sent to CastBay servers automatically. Optional user-submitted diagnostic reports remove phone names and track metadata before upload; local IP addresses can remain for troubleshooting, as described in the privacy policy.

## Validation

Unit tests cover documented challenge/key derivation vectors, encrypted control chaining, frame parsing across timeouts, and a synthetic PAT/PMT/PES-to-ADTS media path. Before enabling the feature for a production release, validate discovery, first connection, pause/resume, track metadata, volume, TV-side stop, access approval, and source takeover with real Xiaomi phones on at least one Android TV and one Google TV. The specification's optional CoAP path and DNS-SD behavior should be revisited if a supported sender cannot discover this receiver.
