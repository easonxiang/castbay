# Usage statistics and problem reports

Status: all three are built: problem reports (manual upload), error reports after a crash,
and anonymous usage statistics (D1 database castbay-stats, schema in web/migrations/). The privacy policy describes only what the
released app does; each part's section is added to it when that part ships.

## Principles

- Anonymous usage statistics and automatic error reports are off by default; automatic update
  checks are on by default and are described separately in the privacy policy. The current app
  has no first-run consent card. On Android, Settings → General controls statistics and automatic
  error reports together; CastBay for PC keeps them separate.
- Nothing that identifies the person or what they watched: no account, no device name, no
  sender names, no titles or links, no Wi-Fi name, no location, no hardware addresses.
- What is sent is described on the privacy page, field by field, and visible in this
  repository (the app's code and `web/worker/index.js`, which receives it).
- Our own Cloudflare Worker on castbay.weenas.com receives it; no third-party analytics SDK.

## Settings → General → Anonymous statistics and automatic error reports

| Control | Default | What it does |
| --- | --- | --- |
| Anonymous usage statistics and automatic error reports | Off | A single Android control enables both. Statistics are sent as daily summaries; pending crash reports are sent at the next start while automatic reports are enabled. |

Turning this control off stops future automatic reports, clears local statistics and the
installation ID, and requests deletion of the matching server statistics. It does not delete
reports that were already uploaded. CastBay for PC keeps the two controls separate.

## 1. Problem reports (built)

About → Diagnostics → Upload log, confirmed on a screen that says what is sent. Contents and
scrubbing are implemented in `app/.../util/LogReport.kt`. Reports are stored in private R2. The
Worker source comments describe a 90-day lifecycle, but the active R2 lifecycle rule is configured
outside this repository and its live setting is not verified here; the privacy policy therefore
points to the configured lifecycle without promising a specific expiry period.

## 2. Error reports after a crash (built)

- Detected at the next start from Android's record of the last exit (ApplicationExitInfo,
  Android 11+: crash, native crash, not responding), or from CastBay's own record of an
  uncaught exception (all versions).
- With the switch on: uploaded as a problem report marked "crash", including the stack trace.
- With it off: the pending crash record is cleared at the next app start; Android does not show
  an ask-to-send prompt and does not upload a report.
- Started at boot without the app being opened (a car), the service sends it if the switch
  is on. `tools/sim crash` makes the debug build crash, to test this.

## 3. Anonymous usage statistics (built)

### Sent (once a day, one small JSON request)

| Field | Example | Why |
| --- | --- | --- |
| Installation ID | random UUID | Count devices without knowing whose; made when the switch is turned on, deleted when it is turned off |
| App version | 1.1.0 | Which versions are in use |
| Android version | 12 (API 32) | Which versions to support |
| Device maker and model | Xiaomi MiTV4 | Which devices to test |
| Screen class and kind | 1080p, TV / car / tablet, touch | Layout decisions |
| System language | zh | Translations |
| Casts that day, by protocol and kind | AirPlay mirroring 3, DLNA video 1 | What people use |
| Cast length, in bands | under 1 min / 1–10 min / over 10 min | Not exact times |
| Mirroring resolution and codec | 1080p H.264, hardware decoder | Decoder support |
| Failures, by kind | connection failed 1, decoder error 0 | Where it breaks |
| Settings in use | verification: PIN; lyrics on; start on boot: on/off | Which options matter |

### Never sent

Device or sender names, titles, artists, links, IP addresses (the Worker does not store the
request's address), Wi-Fi names, MAC addresses, location, exact times of casts, anything
typed (passwords, PINs).

### Storage

Cloudflare D1 (SQL) on the same Worker: one row per installation per day; rows older than
a year deleted. Read only by the developer (`wrangler d1 execute`).

### Implementation

- App: `util/UsageStats.kt` counts per local day in SharedPreferences (only while an ID
  exists), hooked into AirPlayManager's state changes (start/end), the first mirrored frame
  (resolution class, codec) and failures (native receiver, video decoder, video playback).
  The receiver service and the 15-minute network job send finished days (a week at most).
  `tools/sim stats` logs what is kept and sends it now, today's too.
- Worker: `POST /api/stats` accepts only whitelisted counters (`COUNTER`) and settings
  (`SETTINGS`), validates every field, and upserts by (id, day); unknown top-level fields are
  dropped. `POST /api/stats/delete` deletes an ID's rows. A daily cron deletes rows over a
  year old. The schema is applied by hand: `npx wrangler d1 migrations apply castbay-stats --remote`.
- Reading it, e.g. devices in use last week:

  ```
  npx wrangler d1 execute castbay-stats --remote --command \
    "SELECT maker, model, android, count(DISTINCT id) AS n FROM daily WHERE day >= date('now','-7 days') GROUP BY 1,2,3 ORDER BY n DESC"
  ```
