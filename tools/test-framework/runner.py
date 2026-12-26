#!/usr/bin/env python3
"""Run declarative CastBay receiver checks against an Android TV over ADB."""

from __future__ import annotations

import argparse
import json
import ipaddress
import re
import socket
import subprocess
import sys
import time
from dataclasses import asdict, dataclass
from datetime import datetime, timezone
from pathlib import Path
from typing import Any, Dict, List, Optional, Tuple

import yaml
from zeroconf import ServiceBrowser, ServiceListener, Zeroconf

ROOT = Path(__file__).resolve().parent
DEFAULT_REPORTS = ROOT / "reports"
LOG_EVENT_PATTERN = re.compile(
    r"NSD|mDNS|multicast lock|Network changed|self-check|self-discovery|responder",
    re.IGNORECASE,
)


class TestFailure(RuntimeError):
    pass


@dataclass
class Check:
    name: str
    passed: bool
    detail: str
    elapsed_seconds: float


class Adb:
    def __init__(self, serial: str, timeout: int = 15) -> None:
        self.serial = serial
        self.timeout = timeout

    def run(self, *args: str, timeout: Optional[int] = None, check: bool = True) -> str:
        command = ["adb", "-s", self.serial, *args]
        result = subprocess.run(
            command, text=True, stdout=subprocess.PIPE, stderr=subprocess.STDOUT,
            timeout=timeout or self.timeout,
        )
        if check and result.returncode:
            raise TestFailure("Command failed ({}): {}".format(" ".join(command), result.stdout.strip()))
        return result.stdout.strip()

    def shell(self, command: str, timeout: Optional[int] = None, check: bool = True) -> str:
        return self.run("shell", command, timeout=timeout, check=check)


class MdnsListener(ServiceListener):
    def __init__(self) -> None:
        self.names: List[str] = []

    def add_service(self, zc: Zeroconf, service_type: str, name: str) -> None:
        self.names.append(name)

    def update_service(self, zc: Zeroconf, service_type: str, name: str) -> None:
        pass

    def remove_service(self, zc: Zeroconf, service_type: str, name: str) -> None:
        pass


def addresses(info: Any) -> List[str]:
    result = []
    for address in info.addresses:
        family = socket.AF_INET if len(address) == 4 else socket.AF_INET6
        result.append(socket.inet_ntop(family, address))
    return result


def mdns_snapshot(timeout_seconds: float = 1.5) -> Dict[str, Any]:
    services: Dict[str, List[Dict[str, Any]]] = {}
    zc = Zeroconf()
    try:
        for service_type in ("_airplay._tcp.local.", "_raop._tcp.local.", "_castbay._tcp.local."):
            listener = MdnsListener()
            browser = ServiceBrowser(zc, service_type, listener)
            time.sleep(timeout_seconds)
            found = []
            for name in sorted(set(listener.names)):
                info = zc.get_service_info(service_type, name, timeout=1200)
                if info is not None:
                    found.append({"name": name, "port": info.port, "addresses": addresses(info)})
            services[service_type] = found
            browser.cancel()
    finally:
        zc.close()
    return {"captured_at": datetime.now(timezone.utc).isoformat(), "services": services}


def find_mdns(service_type: str, expected_port: Optional[int], timeout_seconds: float,
              expected_addresses: Optional[List[str]] = None) -> Tuple[bool, str]:
    listener = MdnsListener()
    zc = Zeroconf()
    browser = ServiceBrowser(zc, service_type, listener)
    deadline = time.monotonic() + timeout_seconds
    try:
        while time.monotonic() < deadline:
            for name in sorted(set(listener.names)):
                info = zc.get_service_info(service_type, name, timeout=1200)
                if info is None:
                    continue
                seen_addresses = addresses(info)
                port_matches = expected_port is None or info.port == int(expected_port)
                address_matches = not expected_addresses or bool(set(seen_addresses) & set(expected_addresses))
                if port_matches and address_matches:
                    return True, "{} port={} addresses={}".format(name, info.port, ",".join(seen_addresses))
            time.sleep(0.2)
        return False, "No matching service observed before {:.1f}s timeout".format(timeout_seconds)
    finally:
        browser.cancel()
        zc.close()


def find_mdns_on_listener(service_type: str, timeout_seconds: float,
                          expected_addresses: List[str], adb: Adb) -> Tuple[bool, str]:
    deadline = time.monotonic() + timeout_seconds
    last_detail = "No matching service observed"
    while time.monotonic() < deadline:
        remaining = deadline - time.monotonic()
        passed, detail = find_mdns(service_type, None, min(1.0, remaining), expected_addresses)
        if passed:
            match = re.search(r"\bport=(\d+)\b", detail)
            if match:
                port = int(match.group(1))
                listening, listener_detail = port_listening(adb, port, "tcp")
                if listening:
                    return True, "{}; verified {}".format(detail, listener_detail)
                last_detail = "{}; advertised port has no TCP listener yet".format(detail)
        else:
            last_detail = detail
        time.sleep(min(0.2, max(0, deadline - time.monotonic())))
    return False, last_detail


def find_ssdp(target: str, timeout_seconds: float,
              expected_sources: Optional[List[str]] = None) -> Tuple[bool, str]:
    query = (
        "M-SEARCH * HTTP/1.1\r\n"
        "HOST: 239.255.255.250:1900\r\n"
        'MAN: "ssdp:discover"\r\n'
        "MX: 2\r\n"
        "ST: {}\r\n\r\n".format(target)
    ).encode("ascii")
    sock = socket.socket(socket.AF_INET, socket.SOCK_DGRAM, socket.IPPROTO_UDP)
    sock.setsockopt(socket.IPPROTO_IP, socket.IP_MULTICAST_TTL, 2)
    sock.settimeout(0.5)
    try:
        deadline = time.monotonic() + timeout_seconds
        next_search = 0.0
        while time.monotonic() < deadline:
            now = time.monotonic()
            if now >= next_search:
                sock.sendto(query, ("239.255.255.250", 1900))
                next_search = now + 1.0
            try:
                payload, address = sock.recvfrom(8192)
            except socket.timeout:
                continue
            text = payload.decode("utf-8", errors="replace")
            headers = {}
            for line in text.splitlines()[1:]:
                if ":" in line:
                    key, value = line.split(":", 1)
                    headers[key.strip().lower()] = value.strip()
            source_matches = not expected_sources or address[0] in expected_sources
            if headers.get("st", "").lower() == target.lower() and source_matches:
                return True, "{} location={}".format(address[0], headers.get("location", "unknown"))
        return False, "No SSDP response for {} before {:.1f}s timeout".format(target, timeout_seconds)
    finally:
        sock.close()


def ssdp_snapshot() -> str:
    checks = []
    for target in ("ssdp:all", "urn:schemas-upnp-org:device:MediaRenderer:1"):
        passed, detail = find_ssdp(target, 2.5)
        checks.append("{}: {} {}".format(target, "visible" if passed else "not visible", detail))
    return "\n".join(checks)


def process_alive(adb: Adb, package: str) -> Tuple[bool, str]:
    output = adb.shell("pidof {}".format(package), check=False)
    return bool(output), "pid={}".format(output or "not running")


def port_listening(adb: Adb, port: int, protocol: str = "tcp") -> Tuple[bool, str]:
    files = ["/proc/net/tcp", "/proc/net/tcp6"] if protocol.lower() == "tcp" else ["/proc/net/udp", "/proc/net/udp6"]
    expected = "{:04X}".format(int(port))
    matches = []
    for path in files:
        output = adb.shell("cat {}".format(path), check=False)
        for line in output.splitlines()[1:]:
            columns = line.split()
            if len(columns) > 3 and columns[1].rsplit(":", 1)[-1].upper() == expected:
                if protocol.lower() != "tcp" or columns[3] == "0A":
                    matches.append("{} {}".format(path, line.strip()))
    return bool(matches), "; ".join(matches) if matches else "{} port {} not listening".format(protocol.upper(), port)


def screen_state(adb: Adb, expected: str) -> Tuple[bool, str]:
    output = adb.shell("dumpsys power", check=False)
    matches = re.findall(r"mWakefulness=(Awake|Asleep|Dozing)", output)
    actual = matches[0].lower() if matches else "unknown"
    expected = expected.lower()
    return actual == expected, "wakefulness={} expected={}".format(actual, expected)


def wifi_connected(adb: Adb) -> Tuple[bool, str]:
    output = adb.shell("cmd wifi status", check=False)
    if not output or "Unknown command" in output:
        output = adb.shell("dumpsys wifi", check=False)
    connected = "Wifi is connected to" in output or "mWifiInfo" in output and "SSID:" in output
    first_line = next((line.strip() for line in output.splitlines() if "connected" in line.lower()), output[:160])
    return connected, first_line or "Wi-Fi connection not reported"


def diagnostic_events(adb: Adb, package: Optional[str] = None) -> str:
    raw = adb.run("logcat", "-d", "-v", "threadtime", "-t", "2000", timeout=20, check=False)
    lines = [line for line in raw.splitlines() if LOG_EVENT_PATTERN.search(line)]
    if package:
        snapshot = adb.shell("run-as {} cat shared_prefs/diagnostics.xml".format(package), check=False)
        lines.extend(line for line in snapshot.splitlines() if LOG_EVENT_PATTERN.search(line))
    return "\n".join(lines)


def device_ipv4_addresses(adb: Adb) -> List[str]:
    raw = adb.shell("ip -o -4 addr show", check=False)
    found = []
    for match in re.finditer(r"\binet\s+(\d{1,3}(?:\.\d{1,3}){3})/\d+", raw):
        value = match.group(1)
        try:
            address = ipaddress.ip_address(value)
            if not address.is_loopback and not address.is_link_local:
                found.append(value)
        except ValueError:
            continue
    return sorted(set(found))


def write_text(path: Path, value: str) -> None:
    path.parent.mkdir(parents=True, exist_ok=True)
    path.write_text(value.rstrip() + "\n", encoding="utf-8")


class ScenarioRunner:
    def __init__(self, alias: str, device: Dict[str, Any], scenario_path: Path,
                 report_root: Path, seed: Optional[int], inject_process_kill: bool) -> None:
        self.alias = alias
        self.device = device
        self.adb = Adb(str(device["serial"]))
        self.package = str(device.get("package", "com.weenas.castbay"))
        self.scenario_path = scenario_path
        self.scenario = yaml.safe_load(scenario_path.read_text(encoding="utf-8"))
        self.report_dir = report_root / "{}-{}-{}".format(
            alias, scenario_path.stem, datetime.now().strftime("%Y%m%d-%H%M%S")
        )
        self.seed = seed
        self.inject_process_kill = inject_process_kill
        self.injected = False
        self.checks: List[Check] = []
        self.failure: Optional[str] = None
        self.device_addresses: List[str] = []
        self.launch_started_monotonic: Optional[float] = None
        self.started_at = datetime.now(timezone.utc).isoformat()

    def check(self, name: str, operation: Any) -> bool:
        started = time.monotonic()
        try:
            passed, detail = operation()
        except Exception as error:
            passed, detail = False, "{}: {}".format(type(error).__name__, error)
        elapsed = time.monotonic() - started
        self.checks.append(Check(name, bool(passed), str(detail), round(elapsed, 3)))
        print("  {} {} ({:.1f}s) {}".format("PASS" if passed else "FAIL", name, elapsed, detail))
        return bool(passed)

    def run(self) -> bool:
        print("\n[{}] {}".format(self.alias, self.scenario.get("name", self.scenario_path.stem)))
        try:
            self.device_addresses = device_ipv4_addresses(self.adb)
            if not self.device_addresses and ":" in self.adb.serial:
                self.device_addresses = [self.adb.serial.rsplit(":", 1)[0]]
            print("  target addresses {}".format(", ".join(self.device_addresses) or "unknown"))
            for index, step in enumerate(self.scenario.get("steps", []), 1):
                if "action" in step:
                    self.action(step["action"], step)
                elif "assert" in step:
                    kind = step["assert"]
                    if self.inject_process_kill and not self.injected and kind == "process_alive":
                        self.adb.shell("am force-stop {}".format(self.package))
                        self.injected = True
                        print("  INJECTED process stop to verify failure evidence collection")
                    if not self.check("{}#{}".format(kind, index), self.assertion(kind, step)):
                        raise TestFailure("Assertion failed: {} at step {}".format(kind, index))
                else:
                    raise TestFailure("Step {} must declare action or assert".format(index))
        except Exception as error:
            self.failure = str(error)
            self.collect_failure_evidence()
            print("  FAIL scenario: {}".format(self.failure))
        finally:
            if self.injected:
                self.adb.shell("monkey -p {} 1".format(self.package), check=False)
            self.write_report()
        return self.failure is None

    def action(self, action: str, step: Dict[str, Any]) -> None:
        print("  action {}".format(action))
        if action == "force_stop":
            self.adb.shell("am force-stop {}".format(self.package))
        elif action == "launch":
            self.launch_started_monotonic = time.monotonic()
            self.adb.shell("monkey -p {} 1".format(self.package))
        elif action == "home":
            self.adb.shell("input keyevent KEYCODE_HOME")
        elif action == "screen_off":
            self.adb.shell("input keyevent KEYCODE_SLEEP")
        elif action == "wake":
            self.adb.shell("input keyevent KEYCODE_WAKEUP")
        elif action == "wait":
            seconds = int(step.get("seconds", 0))
            print("  waiting {} seconds".format(seconds))
            time.sleep(seconds)
        elif action == "wifi_cycle":
            if not self.scenario.get("requires", {}).get("confirm_disconnect"):
                raise TestFailure("Wi-Fi cycle requires explicit confirm_disconnect in the scenario")
            if ":" not in self.adb.serial or self.adb.serial.rsplit(":", 1)[0] not in self.device_addresses:
                raise TestFailure("Wi-Fi cycle requires an ADB-over-Wi-Fi serial matching the device address")
            connected, detail = wifi_connected(self.adb)
            if not connected:
                raise TestFailure("Wi-Fi is not confirmed connected before the cycle: {}".format(detail))
            delay = int(step.get("recovery_delay_seconds", 25))
            self.adb.shell(
                "nohup sh -c 'sleep {}; svc wifi enable' >/dev/null 2>&1 </dev/null &".format(delay),
                timeout=10,
            )
            self.adb.shell("svc wifi disable", timeout=10, check=False)
            deadline = time.monotonic() + int(step.get("reconnect_timeout_seconds", 90))
            last_error = "ADB target not yet reachable"
            while time.monotonic() < deadline:
                try:
                    subprocess.run(["adb", "connect", self.adb.serial], timeout=5, capture_output=True, text=True)
                    self.adb.shell("svc wifi enable", timeout=8, check=False)
                    print("  ADB target reconnected after Wi-Fi recovery timer")
                    return
                except Exception as error:
                    last_error = str(error)
                    time.sleep(3)
            raise TestFailure("Wi-Fi recovery did not reconnect ADB: {}".format(last_error))
        else:
            raise TestFailure("Unsupported action: {}".format(action))

    def assertion(self, kind: str, step: Dict[str, Any]) -> Any:
        timeout = float(step.get("timeout_seconds", 5))
        launch_limit = step.get("within_seconds_after_launch")
        if launch_limit is not None:
            if self.launch_started_monotonic is None:
                return lambda: (False, "No launch action was recorded for the deadline assertion")
            timeout = min(timeout, float(launch_limit) - (time.monotonic() - self.launch_started_monotonic))
            if timeout <= 0:
                return lambda: (False, "Launch-to-discovery deadline expired")
        if kind == "process_alive":
            return lambda: process_alive(self.adb, self.package)
        if kind == "port":
            return lambda: port_listening(self.adb, int(step["port"]), str(step.get("protocol", "tcp")))
        if kind == "screen_state":
            return lambda: screen_state(self.adb, str(step["state"]))
        if kind == "wifi_connected":
            return lambda: wifi_connected(self.adb)
        if kind == "mdns":
            if not self.device_addresses:
                return lambda: (False, "Cannot isolate target device: no IPv4 address found through ADB")
            port = step.get("port")
            if port == "listening":
                return lambda: find_mdns_on_listener(
                    str(step["service"]), timeout, self.device_addresses, self.adb
                )
            return lambda: find_mdns(str(step["service"]), port, timeout, self.device_addresses)
        if kind == "ssdp":
            if not self.device_addresses:
                return lambda: (False, "Cannot isolate target device: no IPv4 address found through ADB")
            return lambda: find_ssdp(str(step["target"]), timeout, self.device_addresses)
        if kind == "log_event":
            pattern = re.compile(str(step["pattern"]), re.IGNORECASE)
            return lambda: self._match_log_event(pattern)
        raise TestFailure("Unsupported assertion: {}".format(kind))

    def _match_log_event(self, pattern: re.Pattern) -> Tuple[bool, str]:
        events = diagnostic_events(self.adb, self.package)
        match = next((line for line in events.splitlines() if pattern.search(line)), None)
        return match is not None, match or "No matching diagnostic event in logcat"

    def collect_failure_evidence(self) -> None:
        self.report_dir.mkdir(parents=True, exist_ok=True)
        def safe_shell(command: str) -> str:
            try:
                return self.adb.shell(command, check=False)
            except Exception as error:
                return "Unavailable: {}: {}".format(type(error).__name__, error)

        def safe_run(*command: str) -> str:
            try:
                return self.adb.run(*command, timeout=25, check=False)
            except Exception as error:
                return "Unavailable: {}: {}".format(type(error).__name__, error)

        commands = {
            "device-properties.txt": [
                "getprop ro.product.model", "getprop ro.product.device",
                "getprop ro.build.version.release", "getprop ro.build.fingerprint",
                "ip -brief address", "ip route",
            ],
            "process-and-services.txt": [
                "pidof {}".format(self.package), "dumpsys activity services {}".format(self.package),
            ],
        }
        for filename, shell_commands in commands.items():
            chunks = ["$ {}\n{}".format(command, safe_shell(command)) for command in shell_commands]
            write_text(self.report_dir / filename, "\n\n".join(chunks))
        write_text(
            self.report_dir / "logcat.txt",
            safe_run("logcat", "-d", "-v", "threadtime", "-t", "5000"),
        )
        try:
            events = diagnostic_events(self.adb, self.package)
        except Exception as error:
            events = "Unavailable: {}: {}".format(type(error).__name__, error)
        write_text(self.report_dir / "diagnostic-events.txt", events)
        # The on-device event snapshot is local-only. Debug builds may allow run-as; release
        # builds can deny shell access, which is recorded instead of bypassed.
        diagnostic = safe_shell("run-as {} cat shared_prefs/diagnostics.xml".format(self.package))
        write_text(self.report_dir / "diagnostics-private-snapshot.txt", diagnostic or "Unavailable through run-as")
        try:
            write_text(self.report_dir / "mdns-snapshot.json", json.dumps(mdns_snapshot(), indent=2))
        except Exception as error:
            write_text(self.report_dir / "mdns-snapshot.json", "Snapshot failed: {}".format(error))
        write_text(self.report_dir / "ssdp-snapshot.txt", ssdp_snapshot())

    def write_report(self) -> None:
        self.report_dir.mkdir(parents=True, exist_ok=True)
        result = {
            "scenario": self.scenario.get("name", self.scenario_path.stem),
            "scenario_file": self.scenario_path.name,
            "device_alias": self.alias,
            "device_label": self.device.get("label", self.alias),
            "package": self.package,
            "seed": self.seed,
            "started_at": self.started_at,
            "status": "failed" if self.failure else "passed",
            "failure": self.failure,
            "checks": [asdict(item) for item in self.checks],
        }
        (self.report_dir / "result.json").write_text(json.dumps(result, indent=2), encoding="utf-8")
        lines = [
            "# {}".format(result["scenario"]), "",
            "- Status: {}".format(result["status"]),
            "- Device: {} ({})".format(result["device_label"], self.alias),
            "- Package: {}".format(self.package),
            "- Seed: {}".format(self.seed if self.seed is not None else "not set"),
            "- Failure: {}".format(self.failure or "none"), "",
            "| Check | Result | Time | Detail |",
            "| --- | --- | ---: | --- |",
        ]
        lines.extend(
            "| {} | {} | {:.3f}s | {} |".format(
                item.name, "PASS" if item.passed else "FAIL", item.elapsed_seconds, item.detail.replace("|", "\\|")
            ) for item in self.checks
        )
        (self.report_dir / "result.md").write_text("\n".join(lines) + "\n", encoding="utf-8")
        print("  report {}".format(self.report_dir / "result.md"))


def main(argv: Optional[List[str]] = None) -> int:
    parser = argparse.ArgumentParser(description=__doc__)
    parser.add_argument("--device", required=True, help="Device alias from devices.local.yaml")
    parser.add_argument("--scenario", default="all", help="Scenario filename stem or all")
    parser.add_argument("--config", type=Path, default=ROOT / "devices.local.yaml")
    parser.add_argument("--reports", type=Path, default=DEFAULT_REPORTS)
    parser.add_argument("--seed", type=int, help="Reserved and recorded for future randomized suites")
    parser.add_argument("--inject-process-kill", action="store_true", help="Deliberately stop the app to test failure evidence")
    args = parser.parse_args(argv)
    if not args.config.exists():
        print("Device config not found. Copy devices.example.yaml to devices.local.yaml and set adb serials.", file=sys.stderr)
        return 2
    devices = load_yaml(args.config).get("devices", {})
    device = devices.get(args.device)
    if not device or not str(device.get("serial", "")).strip():
        reason = "no adb serial configured"
        print("SKIP {}: {}".format(args.device, reason))
        write_skipped_report(args.reports, args.device, reason)
        return 0
    try:
        connected = subprocess.run(["adb", "devices"], capture_output=True, text=True, timeout=8).stdout
    except Exception as error:
        print("ADB unavailable: {}".format(error), file=sys.stderr)
        return 2
    if str(device["serial"]) not in connected:
        reason = "configured ADB device is not connected"
        print("SKIP {}: {}".format(args.device, reason))
        write_skipped_report(args.reports, args.device, reason)
        return 0
    scenarios = sorted((ROOT / "cases").glob("*.yaml"))
    if args.scenario != "all":
        scenarios = [path for path in scenarios if path.stem == args.scenario]
    if not scenarios:
        print("No scenario found for {}".format(args.scenario), file=sys.stderr)
        return 2
    results = []
    for path in scenarios:
        results.append(ScenarioRunner(args.device, device, path, args.reports, args.seed,
                                      args.inject_process_kill).run())
    print("\nSummary: {}/{} scenarios passed".format(sum(results), len(results)))
    return 0 if all(results) else 1


def load_yaml(path: Path) -> Dict[str, Any]:
    return yaml.safe_load(path.read_text(encoding="utf-8")) or {}


def write_skipped_report(report_root: Path, alias: str, reason: str) -> None:
    target = report_root / "{}-skipped-{}".format(alias, datetime.now().strftime("%Y%m%d-%H%M%S"))
    target.mkdir(parents=True, exist_ok=True)
    data = {
        "device_alias": alias,
        "status": "skipped",
        "reason": reason,
        "at": datetime.now(timezone.utc).isoformat(),
    }
    (target / "result.json").write_text(json.dumps(data, indent=2), encoding="utf-8")
    (target / "result.md").write_text(
        "# Skipped: {}\n\nReason: {}\n".format(alias, reason), encoding="utf-8"
    )


if __name__ == "__main__":
    sys.exit(main())
