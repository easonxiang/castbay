---
layout: ../layouts/Doc.astro
lang: en
page: privacy
title: 'Privacy Policy – CastBay'
description: 'CastBay is free and requires no account or payment. It has no ads or third-party analytics SDK. Optional usage statistics and automatic error reports are off by default; automatic update checks are on by default.'
heading: 'Privacy Policy'
intro: 'Effective: December 27, 2026'
---

CastBay is an open-source casting receiver app for Android TVs, car displays and tablets. It needs no account and contains no ads or third-party analytics or tracking code.

## What we collect

CastBay has no account, payment, or subscription features and contains no ads or third-party analytics or crash-reporting SDKs. Some features contact external services described below. Anonymous usage statistics and automatic error reports are off by default. Automatic update checks are on by default and send a request containing the CastBay app version; the update service can see the request's network address. No usage statistics are counted or sent unless you turn them on.

On Android, Settings → General has one control for anonymous usage statistics and automatic error reports. Turning it off stops future automatic error reports, clears the local statistics and installation ID, and requests deletion of that ID's statistics from the service. It does not delete reports that were already uploaded. CastBay for PC keeps statistics and error-report settings separate.
## What you cast

- AirPlay, DLNA and MiPlay receive media over your local network; DLNA and AirPlay video can be fetched by the TV from the address supplied by the casting app. The service providing that content handles its own data.
- AirPlay mirroring and music are sent from your phone to the TV on your local network.
- CastBay announces its device name on the local network so senders can find it. The TV keeps a local list of devices that have connected or requested access.
## Lyrics (optional)

“Show lyrics” is off by default. When enabled for AirPlay music, CastBay first tries an exact lookup at lrclib.net using the song title, artist, album and duration when those fields are available. Fallback searches send the title and artist when available. Requests also identify the CastBay app version in the User-Agent. LRCLIB receives the network address as part of the request; its own privacy policy applies. You can turn lyrics off in Settings or the playback quick menu.
## Update check

On Android builds that support self-updating, automatic update checks are on by default. After a successful check, the result is cached for 24 hours; a manual check can run immediately, and a failed check is retried at the next app start. The first automatic check runs shortly after the receiver starts. F-Droid builds do not check for updates themselves.

The request identifies the CastBay app version in its User-Agent, but does not include the TV name or a statistics installation ID. The update service can see the request's network address. Its counter stores the date and app version, not the address, and counts checks whether usage statistics are on or off. If the website cannot be reached, the app can try its relay and then GitHub; Cloudflare and GitHub handle those requests under their own policies. You can turn automatic checks off in Settings → General.

If you turn on **Receive Test Versions** in Settings → General (off by default), CastBay also asks GitHub for the release list including test versions. GitHub can see the request's network address and app version.

Only when you choose **Download and install** on the About screen does CastBay download an update and open Android's installer, where you confirm it. CastBay does not install updates on its own.
## Problem reports

- **Manual upload on Android:** Settings → About → Upload logs builds a report and shows its contents. Nothing is sent until you confirm the upload.
- **After an Android crash:** if automatic error reports are enabled in Settings → General, CastBay sends the pending report at the next start without asking. If the setting is off, the pending crash record is cleared and no report is sent.
- **CastBay for PC:** a manual upload requires confirmation. After an unexpected exit, it asks whether to send a report when automatic reports are off. When enabled, reports are sent automatically; encoder or screen-capture failures can also be reported at most once an hour.

**What a report contains**

- The device: maker, model, Android version and build, screen size and density, whether it has a touch screen, CastBay's version, and how long the device has been on.
- The Diagnostics events shown on that screen: when CastBay started and stopped, remote and steering-wheel keys, taps, audio focus, and why the app last ended.
- CastBay's own recent log (at most about 400 KB): what the receiver did, such as connections, the video format and decoder, and errors. Android lets an app read only its own log, not other apps'.
- For a report after a crash: the error and where in CastBay's code it happened (the stack trace), and CastBay's log lines just before it.
- If CastBay's previous run ended while it was receiving, without CastBay stopping it (a crash, or Android closing it): that run's last log lines, of the same kind.

**What is taken out on the device, before sending**

- Song and video titles, artists and albums, and the names of phones and computers that cast (for example "Alex's iPhone").
- Links (the addresses of what was played), PINs and passwords, email addresses and hardware (MAC) addresses.
- Internet addresses. Local network addresses (such as 192.168.1.5) are kept, as they help find network problems; they say nothing about where you are.

**Where it goes and how deletion works**

Reports are sent over HTTPS to CastBay's Cloudflare-hosted service (cast.weenas.com, with castbay.app and legacy castbay.weenas.com as fallbacks) and stored in private Cloudflare R2. The report record includes the app version, report type and receipt time. The source IP is used for upload rate limiting and is not included in the stored report object. Automated report expiry is controlled by the R2 lifecycle configuration; the app repository does not control that setting. To request earlier deletion, open a GitHub issue with the report ID. The ID is not otherwise linked to an account.

## CastBay for PC (the computer program)

CastBay for PC has no account, payment or subscription feature and no third-party analytics SDK. It checks for updates at startup and, while running, at most once an hour when its window regains focus. The update service or GitHub receives the request and can see the network address and app version; those services' own policies apply. The program downloads an installer only when you choose Update.

The one thing it can send of its own kind is a **problem report**, in these cases only:

- **You upload one**: Settings → About → **Diagnostics** shows what would be sent, and nothing leaves the computer until you press **Upload log** and confirm.
- **After it ended badly** (a crash, or it was closed from outside during a cast): the next time it starts, the home screen asks whether to send a report about it, and sends one only if you press Send.
- **If you turn on Send error reports** (Settings, off by default): such a report is sent without asking, and so is one when a cast fails because of the encoder or the screen capture (at most one an hour). Turn it off to stop that.

The report holds:

- This computer's operating system and architecture, the web view's version, which video encoders (graphics card or CPU) open on it, and CastBay for PC's settings (frame rate, bitrate, encoder, sound on or off, language) and the number of receivers paired. No names.
- The program's own recent log (at most about 400 KB): casts started and ended, the encoder used, errors.
- For a report after a crash: the error and where in CastBay's code it happened (the call stack). For a failed cast: the kind of failure and its message.

Taken out on the computer before sending: every network address, the names of receivers, and your user folder in file paths. Window titles are not written to the log at all.

CastBay for PC reports use the same private Cloudflare service and lifecycle configuration described above.

## Usage statistics (only if you turn them on)

On Android, the combined statistics and automatic error-report control is in Settings → General and is off by default. CastBay counts usage locally only while statistics are enabled. It sends finished daily summaries when the receiver service runs; the previous day's summary is sent once it is available. CastBay for PC has a separate statistics setting, also off by default.

| Sent | Example |
| --- | --- |
| The random installation ID and the day | 3f2a…, 2026-10-02 |
| CastBay's version | 1.2.0 |
| Android version, and the device's maker and model | 12, Xiaomi MiTV4 |
| Screen class, kind of device, touch screen or not | 1080p, TV, no |
| The system's language | zh |
| Casts that day by protocol and kind | AirPlay mirroring 3, DLNA video 1 |
| How long casts lasted, in three bands | under 1 minute 2, 1–10 minutes 1, over 10 minutes 1 |
| Mirroring resolution class and codec | 1080p H.264: 3 |
| Failures, by kind | receiver 0, video decoder 1, video playback 0 |
| Settings in use | casting verification: PIN; DLNA on; lyrics off; resolution: Auto; start on boot: on |

Never sent in the statistics request body: device or sender names, song or video titles, links, network or hardware addresses, Wi-Fi names, location, exact casting times, passwords or PINs. The request reaches Cloudflare, which can see its network address and uses it for rate limiting; the app's statistics row does not store that address. The service stores one row per installation and day in Cloudflare D1 and deletes rows older than 365 days. Turning statistics off clears the local ID and counts and requests deletion of the matching server rows.

We may aggregate enabled statistics by device model (without installation IDs, device names, or any personal identifiers, and grouping models with fewer than 3 devices under "Other") to publish device compatibility information on our website.

In addition, we may extract de-identified device model, OS version, and decoder capability details (excluding report IDs, IP addresses, device names, or log contents) from uploaded diagnostics reports and combine them with aggregated statistics to publish model-level compatibility on our website; models below the 3-sample threshold are likewise grouped under "Other".

**CastBay for PC** has a separate **Send anonymous usage statistics** setting (off by default). When enabled, it sends a daily summary with a random installation ID, app version, operating system, screen class, available encoders, aggregate casting counts, failures, and settings. Turning it off clears the local ID and counts and requests deletion of the matching server rows. The server retains statistics for up to 365 days.

| Sent | Example |
| --- | --- |
| The random installation ID and the day (UTC) | 3f2a…, 2026-10-29 |
| CastBay for PC's version | 0.1.4 |
| The operating system (Windows build number, or Linux distribution and version), processor type, and on Linux whether the session is Wayland or X11 | 10.0.19045; ubuntu 26.04, x86_64, wayland |
| The class of the biggest screen, and the program's language | 1080p, zh |
| Which video encoders open on the computer | NVIDIA, CPU |
| Casts that day: whole screen or one window, how long in three bands, the encoder used, frame rate, bitrate in three bands, sound or not | screen 2, 1–10 minutes 1, NVIDIA 2, 30 fps 2, 6–11 Mbit/s 2, with sound 2 |
| Failures, by kind, and updates installed from the program | encoder 1, update installed 1 |
| Settings in use | encoder: automatic; language: automatic; update check on; error reports off |

Never sent: the computer's or receivers' names, window titles or screen contents, network or hardware addresses, your location, exact times or lengths of casts. It goes to cast.weenas.com (hosted by Cloudflare) and is kept as the TV app's statistics are.


## Settings and data on the TV

Settings such as the device name and casting password stay on the TV. Android removes on-device app data when CastBay is uninstalled. If Android device backup is enabled, the backup service may keep a separate copy; backup and restore are controlled by Android and the device provider. The locally stored device list can include device IDs, names, models and allow/block status for AirPlay, DLNA, MiPlay and other supported senders; PIN-paired device keys are also kept locally when applicable. You can remove known devices in Settings.

The Diagnostics screen keeps up to 120 recent events and device details locally. CastBay also keeps recent app and receiver logs locally so a report can include context before a failure. These leave the TV only in a report that is uploaded, and the report is scrubbed on the device first.
## Permissions

- Network, Wi-Fi state and multicast access: receive AirPlay, DLNA and MiPlay traffic, discover senders and play content on the local network.
- Location: requested only if you ask CastBay to show the Wi-Fi name. Android requires this permission to read that name; CastBay does not read or use your location.
- Boot and foreground-service permissions: start the receiver when configured and keep playback available in the background.
- Display over other apps: optional and used only if you enable Open When Casting.
- Notification listener access: optional. On some TVs it lets Android rebind the receiver after standby; CastBay uses it to restore the service and does not read notification content.
## Children's privacy

CastBay does not ask for children's personal information. A diagnostic report can contain device and log details; before upload, the app removes recognized titles, names, links, credentials, email addresses, hardware addresses and public IP addresses. Local network addresses may remain.

## Changes and contact

If this policy changes, we will update this page and its effective date. The service is operated by Chengdu Yingwan Technology Co., Ltd. (成都映湾科技有限公司). For privacy questions, contact [hello@castbay.app](mailto:hello@castbay.app), or open an issue on [GitHub](https://github.com/weenas/castbay/issues).
