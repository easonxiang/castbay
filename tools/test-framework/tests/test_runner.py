import sys
import tempfile
import unittest
from pathlib import Path
from unittest.mock import Mock, patch

sys.path.insert(0, str(Path(__file__).resolve().parents[1]))
import runner


class PortAssertionTests(unittest.TestCase):
    def test_requires_tcp_listen_state(self):
        adb = Mock()
        adb.shell.return_value = (
            " sl local_address rem_address st tx_queue rx_queue tr tm->when retrnsmt uid timeout inode\n"
            " 0: 00000000:1B58 00000000:0000 0A 00000000:00000000 00:00000000 00000000 1000 0 1\n"
        )
        self.assertTrue(runner.port_listening(adb, 7000)[0])

    def test_ignores_tcp_established_state(self):
        adb = Mock()
        adb.shell.return_value = (
            " sl local_address rem_address st tx_queue rx_queue tr tm->when retrnsmt uid timeout inode\n"
            " 0: 00000000:1B58 00000000:0000 01 00000000:00000000 00:00000000 00000000 1000 0 1\n"
        )
        self.assertFalse(runner.port_listening(adb, 7000)[0])

    def test_mdns_port_must_be_listening_on_target(self):
        adb = Mock()
        discovery = (True, "receiver._airplay._tcp.local. port=52244 addresses=10.0.0.8")
        with patch.object(runner, "find_mdns", return_value=discovery), patch.object(
            runner, "port_listening", return_value=(True, "listener found")
        ) as listener:
            passed, detail = runner.find_mdns_on_listener(
                "_airplay._tcp.local.", 2, ["10.0.0.8"], adb
            )
        self.assertTrue(passed)
        self.assertIn("listener found", detail)
        listener.assert_called_once_with(adb, 52244, "tcp")


class ProcessAssertionTests(unittest.TestCase):
    def test_process_presence(self):
        adb = Mock()
        adb.shell.return_value = "1234"
        self.assertEqual((True, "pid=1234"), runner.process_alive(adb, "com.example.app"))

    def test_process_missing(self):
        adb = Mock()
        adb.shell.return_value = ""
        self.assertFalse(runner.process_alive(adb, "com.example.app")[0])


class ScreenStateTests(unittest.TestCase):
    def test_asleep_state(self):
        adb = Mock()
        adb.shell.return_value = "mWakefulness=Asleep"
        self.assertTrue(runner.screen_state(adb, "asleep")[0])

    def test_wake_state_must_match(self):
        adb = Mock()
        adb.shell.return_value = "mWakefulness=Awake"
        self.assertFalse(runner.screen_state(adb, "asleep")[0])


class WifiStateTests(unittest.TestCase):
    def test_connected(self):
        adb = Mock()
        adb.shell.return_value = 'Wifi is connected to "test-network"'
        self.assertTrue(runner.wifi_connected(adb)[0])

    def test_disconnected(self):
        adb = Mock()
        adb.shell.return_value = "Wifi is enabled\nWifi is disconnected"
        self.assertFalse(runner.wifi_connected(adb)[0])


class DiagnosticEventTests(unittest.TestCase):
    def test_filters_logcat_to_discovery_diagnostics(self):
        adb = Mock()
        adb.run.return_value = (
            "12-27 12:00:00.000 I CastBay: unrelated event\n"
            "12-27 12:00:01.000 I CastBay: AirPlay discovery multicast lock acquired"
        )
        events = runner.diagnostic_events(adb)
        self.assertIn("multicast lock acquired", events)
        self.assertNotIn("unrelated event", events)


class DeviceAddressTests(unittest.TestCase):
    def test_ignores_loopback_and_keeps_lan_address(self):
        adb = Mock()
        adb.shell.return_value = (
            "1: lo inet 127.0.0.1/8 scope host lo\n"
            "16: wlan0 inet 10.0.0.8/24 scope global wlan0\n"
        )
        self.assertEqual(["10.0.0.8"], runner.device_ipv4_addresses(adb))


class ScenarioTests(unittest.TestCase):
    def test_cases_have_supported_steps(self):
        supported_actions = {"force_stop", "launch", "home", "screen_off", "wake", "wait", "wifi_cycle"}
        supported_assertions = {"process_alive", "port", "screen_state", "wifi_connected", "mdns", "ssdp", "log_event"}
        for path in (runner.ROOT / "cases").glob("*.yaml"):
            scenario = runner.load_yaml(path)
            self.assertTrue(scenario.get("name"), path.name)
            self.assertIsInstance(scenario.get("steps"), list)
            for step in scenario["steps"]:
                if "action" in step:
                    self.assertIn(step["action"], supported_actions, path.name)
                else:
                    self.assertIn(step.get("assert"), supported_assertions, path.name)

    def test_miplay_is_not_claimed_as_separate_broadcast(self):
        readme = (runner.ROOT / "README.md").read_text(encoding="utf-8")
        self.assertIn("not a separate advertised DNS-SD service", readme)

    def test_skipped_device_has_a_machine_readable_report(self):
        with tempfile.TemporaryDirectory() as directory:
            runner.write_skipped_report(Path(directory), "tcl", "no adb serial configured")
            reports = list(Path(directory).glob("*/result.json"))
            self.assertEqual(len(reports), 1)
            self.assertEqual(runner.load_yaml(reports[0])["status"], "skipped")


if __name__ == "__main__":
    unittest.main()
