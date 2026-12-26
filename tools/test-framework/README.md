# CastBay receiver test framework

This first-stage runner drives a real Android receiver with ADB and checks discovery from the
Mac running the tests. Scenarios are YAML files containing ordered actions, assertions, and
timeouts. Reports are local artifacts; this tool does not upload logs or diagnostics.

## Setup

    cd tools/test-framework
    python3 -m venv .venv
    source .venv/bin/activate
    python -m pip install -r requirements.txt
    cp devices.example.yaml devices.local.yaml

Set the serial for each available alias to its ADB serial (USB or host:port). Keep
devices.local.yaml private; it is ignored by Git. An empty serial is reported as skipped.

## Run

    python runner.py --device google_tv --scenario cold-start
    python runner.py --device sony --scenario all --seed 537

The seed is recorded in reports as a reserved reproducibility input. This stage does not run
random actions. The all scenario runs every YAML case, including the 10-minute background and
screen-off cases and the Wi-Fi disconnect/reconnect case. The Wi-Fi case schedules an on-device
Wi-Fi re-enable before disabling Wi-Fi, then reconnects ADB; only run it on a test receiver.

To verify failure evidence collection, deliberately stop CastBay at its first process assertion:

    python runner.py --device google_tv --scenario cold-start --inject-process-kill

The expected result is a failed scenario and a report directory containing logcat.txt,
diagnostic-events.txt, mdns-snapshot.json, ssdp-snapshot.txt, device/service state, and the
best-effort on-device diagnostics snapshot. The runner then launches CastBay again.

## Discovery coverage

- DNS-SD/mDNS: _airplay._tcp.local. and _raop._tcp.local. on the port each target TV advertises,
  verified against that TV's TCP listener table; _castbay._tcp.local. for CastBay Link.
- DLNA: SSDP M-SEARCH for the MediaRenderer device type on UDP port 1900. This is not mDNS.
- MiPlay: the app accepts MiPlay-compatible audio through the AirPlay/miconnect listener; it is
  not a separate advertised DNS-SD service, so discovery assertions do not invent a MiPlay record.
- Additional YAML assertions can check process lifetime, /proc/net/tcp* or /proc/net/udp*
  listener state, and matching diagnostic events in logcat.

Reports can include LAN addresses and device identifiers. Keep reports/ local and review/redact
artifacts before sharing them.

## Tests

    python -m unittest discover -s tests -v
