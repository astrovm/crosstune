"""Runs emulator.py for real, with stand-ins for the Android SDK's tools that say what they were asked."""
import json
import os
import re
import stat
import subprocess
import sys
import tempfile
import time
import unittest
from pathlib import Path
from subprocess import CompletedProcess
from unittest import mock

import emulator as the_script

HERE = Path(__file__).parent

SCRIPT = HERE / "emulator.py"
ROOT = HERE.parents[1]
DECLARED = json.loads((HERE / "emulators.json").read_text())
PHONE, TV = "crosstune-phone", "crosstune-tv"
PHONE_IMAGE_DIR = "system-images/android-37.0/google_apis_playstore/x86_64"

ASK = 'echo "$(basename "$0") $*" >> "$FAKE/asked"\n'
FAKE_TOOLS = {
    "cmdline-tools/latest/bin/sdkmanager": ASK + 'mkdir -p "$ANDROID_HOME/$(echo "$2" | tr ";" "/")"\n',
    "cmdline-tools/latest/bin/avdmanager": ASK + r"""
cat > /dev/null
name=$(echo "$*" | sed 's/.*-n \([^ ]*\).*/\1/')
image=$(echo "$*" | sed 's/.*-k \([^ ]*\).*/\1/' | tr ';' '/')
mkdir -p "$ANDROID_AVD_HOME/$name.avd"
printf 'image.sysdir.1=%s/\nhw.ramSize=96\n' "$image" > "$ANDROID_AVD_HOME/$name.avd/config.ini"
echo "path=$ANDROID_AVD_HOME/$name.avd" > "$ANDROID_AVD_HOME/$name.ini"
""",
    "emulator/emulator": ASK + 'echo "emulator log: loaded the snapshot, then nothing"\ntouch "$FAKE/booted.$4"\n',
    "platform-tools/adb": ASK + r"""
case "$*" in
  devices) echo "List of devices attached"; for f in "$FAKE"/booted.*; do [ -e "$f" ] && printf 'emulator-%s\tdevice\n' "${f##*.}"; done ;;
  *"getprop sys.boot_completed"*) [ -e "$FAKE/never_boots" ] || echo 1 ;;
  *"pm path "*) pkg="${*##* }"; grep -qx "$pkg" "$FAKE/installed" 2>/dev/null && echo "package:/data/app/$pkg/base.apk" ;;
  *"dumpsys account"*) echo "  Accounts: 0"; cat "$FAKE/accounts" 2>/dev/null; echo "    ServiceInfo: AuthenticatorDescription {type=com.google}, ComponentInfo{gms}" ;;
  *"am start"*) pkg="${*##*id=}"; [ -e "$FAKE/installs_when_opened" ] && echo "$pkg" >> "$FAKE/installed" ;;
esac
exit 0
""",
}


class EmulatorScriptTest(unittest.TestCase):
    def setUp(self):
        self.dir = tempfile.TemporaryDirectory()
        self.addCleanup(self.dir.cleanup)
        base = Path(self.dir.name)
        self.sdk, self.avds, self.fake = base / "sdk", base / "avd", base / "fake"
        self.avds.mkdir()
        self.fake.mkdir()
        for path, body in FAKE_TOOLS.items():
            tool = self.sdk / path
            tool.parent.mkdir(parents=True, exist_ok=True)
            tool.write_text("#!/bin/sh\n" + body)
            tool.chmod(tool.stat().st_mode | stat.S_IEXEC)

    def run_script(self, *args, sdk=None):
        env = {k: v for k, v in os.environ.items() if not k.startswith("ANDROID_")}
        env.update(
            ANDROID_HOME=str(sdk or self.sdk), ANDROID_AVD_HOME=str(self.avds), FAKE=str(self.fake),
            EMULATOR_ABI="x86_64", EMULATOR_APP_WAIT="0",
        )
        # A start that starts an emulator returns before the fake one has run: it runs in the background, as the
        # real one does, and touches its file last. Wait for that, or a test reads its log too early.
        marker = None
        if args[:1] == ("start",) and len(args) > 1 and args[1] in DECLARED:
            marker = self.fake / f"booted.{DECLARED[args[1]]['port']}"
        was_running = marker is not None and marker.exists()
        result = subprocess.run([sys.executable, str(SCRIPT), *args], capture_output=True, text=True, env=env, timeout=60, check=False)
        if marker is not None and result.returncode == 0 and not was_running:
            deadline = time.monotonic() + 10
            while not marker.exists():
                if time.monotonic() > deadline:
                    self.fail(f"the fake emulator never booted: no {marker.name}")
                time.sleep(0.01)
        return result

    def asked(self):
        path = self.fake / "asked"
        return path.read_text().splitlines() if path.exists() else []

    def boot(self, name=PHONE):
        (self.fake / f"booted.{DECLARED[name]['port']}").touch()

    def install(self, *packages):
        (self.fake / "installed").write_text("".join(p + "\n" for p in packages))

    def everything_on_the_phone(self):
        self.install(*DECLARED[PHONE]["play_apps"].values())
        (self.fake / "accounts").write_text("Account {name=someone@example.invalid, type=com.google}\n")

    # create

    def test_create_makes_each_declared_emulator_from_its_image(self):
        result = self.run_script("create")
        self.assertEqual(result.returncode, 0, result.stderr)
        asked = self.asked()
        self.assertIn("sdkmanager --install system-images;android-37.0;google_apis_playstore;x86_64", asked)
        self.assertIn("sdkmanager --install system-images;android-36;google-tv;x86_64", asked)
        self.assertTrue(any(a.startswith("avdmanager create avd") and f"-n {PHONE}" in a and "-d pixel_8" in a for a in asked), asked)
        self.assertTrue(any(a.startswith("avdmanager create avd") and f"-n {TV}" in a and "-d tv_1080p" in a for a in asked), asked)

    def test_create_writes_the_declared_settings_over_the_defaults(self):
        self.run_script("create", PHONE)
        config = (self.avds / f"{PHONE}.avd" / "config.ini").read_text()
        self.assertIn("hw.ramSize=4096\n", config)
        self.assertIn("hw.cpu.ncore=6\n", config)
        self.assertNotIn("hw.ramSize=96", config)

    def test_create_twice_keeps_the_emulator_and_its_logins(self):
        self.run_script("create", PHONE)
        marker = self.avds / f"{PHONE}.avd" / "userdata-qemu.img"
        marker.write_text("logged in")
        result = self.run_script("create", PHONE)
        self.assertEqual(result.returncode, 0, result.stderr)
        self.assertEqual(sum(a.startswith("avdmanager") for a in self.asked()), 1)
        self.assertEqual(marker.read_text(), "logged in")

    def test_create_wont_overwrite_an_emulator_on_another_image(self):
        self.run_script("create", PHONE)
        config = self.avds / f"{PHONE}.avd" / "config.ini"
        config.write_text("image.sysdir.1=system-images/android-30/google_apis/x86_64/\n")
        result = self.run_script("create", PHONE)
        self.assertNotEqual(result.returncode, 0)
        self.assertIn("android-30", result.stdout + result.stderr)
        self.assertIn("--replace", result.stdout + result.stderr)
        self.assertEqual(sum(a.startswith("avdmanager") for a in self.asked()), 1)

    def test_replace_makes_it_again_on_the_declared_image(self):
        self.run_script("create", PHONE)
        config = self.avds / f"{PHONE}.avd" / "config.ini"
        config.write_text("image.sysdir.1=system-images/android-30/google_apis/x86_64/\n")
        result = self.run_script("create", PHONE, "--replace")
        self.assertEqual(result.returncode, 0, result.stderr)
        self.assertIn(PHONE_IMAGE_DIR, config.read_text())

    def test_an_unknown_name_says_which_there_are(self):
        result = self.run_script("create", "crosstune-tablet")
        self.assertNotEqual(result.returncode, 0)
        self.assertIn(PHONE, result.stdout + result.stderr)

    # start

    def test_start_uses_the_declared_port_and_hardware_graphics(self):
        self.run_script("create", PHONE)
        result = self.run_script("start", PHONE)
        self.assertEqual(result.returncode, 0, result.stderr)
        started = [a for a in self.asked() if a.startswith("emulator ")]
        self.assertEqual(len(started), 1, started)
        self.assertIn(f"-avd {PHONE} -port 5580", started[0])
        self.assertIn("-gpu host", started[0])
        self.assertIn("emulator-5580", result.stdout)

    def test_start_lets_the_mic_hear_the_host_even_when_it_runs_already(self):
        # Without it the emulator's mic records silence, whatever the private sink plays.
        self.run_script("create", PHONE)
        self.run_script("start", PHONE)
        self.assertIn("-s emulator-5580 emu avd hostmicon", " | ".join(self.asked()))
        (self.fake / "asked").unlink()
        self.run_script("start", PHONE)
        self.assertIn("-s emulator-5580 emu avd hostmicon", " | ".join(self.asked()))

    def test_start_hides_the_window_unless_asked_for_it(self):
        self.run_script("create", PHONE)
        self.run_script("start", PHONE)
        started = [a for a in self.asked() if a.startswith("emulator ")]
        self.assertRegex(started[0], "-qt-hide-window")
        (self.fake / "booted.5580").unlink()
        (self.fake / "asked").unlink()
        self.run_script("start", PHONE, "--window")
        started = [a for a in self.asked() if a.startswith("emulator ")]
        self.assertNotRegex(started[0], "-qt-hide-window")

    def test_start_when_it_runs_already_doesnt_start_another(self):
        self.run_script("create", PHONE)
        self.boot()
        result = self.run_script("start", PHONE)
        self.assertEqual(result.returncode, 0, result.stderr)
        self.assertFalse([a for a in self.asked() if a.startswith("emulator ")])
        self.assertIn("emulator-5580", result.stdout)

    def test_start_boots_cold_so_an_old_quick_boot_snapshot_cant_roll_the_disk_back(self):
        self.run_script("create", PHONE)
        result = self.run_script("start", PHONE)
        self.assertEqual(result.returncode, 0, result.stderr)
        started = [a for a in self.asked() if a.startswith("emulator ")]
        self.assertRegex(started[0], r"-no-snapshot( |$)")

    def test_start_never_asks_to_send_a_crash_report(self):
        # After a crash the emulator asks "send a crash report?" and waits for a tap, so start would hang.
        self.run_script("create", PHONE)
        result = self.run_script("start", PHONE)
        self.assertEqual(result.returncode, 0, result.stderr)
        started = [a for a in self.asked() if a.startswith("emulator ")]
        self.assertRegex(started[0], r"-crash-report-mode never( |$)")

    def test_start_deletes_the_stale_quick_boot_snapshot(self):
        self.run_script("create", PHONE)
        snapshot = self.avds / f"{PHONE}.avd" / "snapshots" / "default_boot"
        snapshot.mkdir(parents=True)
        (snapshot / "ram.bin").write_text("from an earlier day")
        result = self.run_script("start", PHONE)
        self.assertEqual(result.returncode, 0, result.stderr)
        self.assertFalse(snapshot.exists())

    def test_start_when_it_runs_already_leaves_its_snapshot_alone(self):
        self.run_script("create", PHONE)
        snapshot = self.avds / f"{PHONE}.avd" / "snapshots" / "default_boot"
        snapshot.mkdir(parents=True)
        self.boot()
        self.run_script("start", PHONE)
        self.assertTrue(snapshot.exists())

    def test_start_fails_with_the_log_when_the_emulator_exits_before_it_booted(self):
        self.run_script("create", PHONE)
        (self.fake / "never_boots").touch()
        result = self.run_script("start", PHONE)
        self.assertNotEqual(result.returncode, 0)
        self.assertIn("stopped while starting", result.stdout + result.stderr)
        self.assertIn("emulator log: loaded the snapshot", result.stdout + result.stderr)

    def test_start_before_create_says_so(self):
        result = self.run_script("start", PHONE)
        self.assertNotEqual(result.returncode, 0)
        self.assertIn("create", result.stdout + result.stderr)
        self.assertFalse([a for a in self.asked() if a.startswith("emulator ")])

    # apps

    def test_apps_opens_the_play_page_of_only_whats_missing(self):
        self.run_script("create", PHONE)
        self.boot()
        (self.fake / "accounts").write_text("Account {name=someone@example.invalid, type=com.google}\n")
        self.install("com.spotify.music")
        (self.fake / "installs_when_opened").touch()
        result = self.run_script("apps", PHONE)
        self.assertEqual(result.returncode, 0, result.stdout + result.stderr)
        opened = [a for a in self.asked() if "am start" in a]
        self.assertIn("market://details?id=com.qobuz.music", " ".join(opened))
        self.assertNotIn("com.spotify.music", " ".join(opened))
        self.assertEqual(len(opened), len(DECLARED[PHONE]["play_apps"]) - 1)

    def test_apps_fails_while_something_is_still_missing(self):
        self.run_script("create", PHONE)
        self.boot()
        (self.fake / "accounts").write_text("Account {name=someone@example.invalid, type=com.google}\n")
        result = self.run_script("apps", PHONE)
        self.assertNotEqual(result.returncode, 0)
        self.assertIn("Qobuz", result.stdout)

    def test_apps_asks_for_the_sign_in_first(self):
        self.run_script("create", PHONE)
        self.boot()
        result = self.run_script("apps", PHONE)
        self.assertNotEqual(result.returncode, 0)
        self.assertIn("Sign in", result.stdout + result.stderr)
        self.assertFalse([a for a in self.asked() if "am start" in a])

    def test_apps_needs_it_running(self):
        self.run_script("create", PHONE)
        result = self.run_script("apps", PHONE)
        self.assertNotEqual(result.returncode, 0)
        self.assertIn("start", result.stdout + result.stderr)

    # check

    def test_check_says_whats_missing_when_nothing_is_there(self):
        result = self.run_script("check", PHONE)
        self.assertNotEqual(result.returncode, 0)
        self.assertIn("create", result.stdout)

    def test_check_passes_with_everything_in_place(self):
        self.run_script("create", PHONE)
        self.boot()
        self.everything_on_the_phone()
        result = self.run_script("check", PHONE)
        self.assertEqual(result.returncode, 0, result.stdout + result.stderr)

    def test_check_names_a_missing_app_and_a_missing_sign_in(self):
        self.run_script("create", PHONE)
        self.boot()
        self.install("com.spotify.music")
        result = self.run_script("check", PHONE)
        self.assertNotEqual(result.returncode, 0)
        self.assertIn("Qobuz", result.stdout)
        self.assertIn("Sign in", result.stdout)

    def test_check_never_prints_the_account(self):
        self.run_script("create", PHONE)
        self.boot()
        self.everything_on_the_phone()
        result = self.run_script("check", PHONE)
        self.assertNotIn("someone@example.invalid", result.stdout + result.stderr)

    def test_check_lists_what_only_a_person_can_confirm_without_failing(self):
        self.run_script("create", PHONE)
        self.boot()
        self.everything_on_the_phone()
        result = self.run_script("check", PHONE)
        self.assertIn("Log in to Qobuz", result.stdout)
        self.assertEqual(result.returncode, 0)

    def test_check_doesnt_fail_on_an_optional_app(self):
        self.run_script("create", PHONE)
        self.boot()
        self.everything_on_the_phone()
        result = self.run_script("check", PHONE)
        self.assertIn("Morphe", result.stdout)
        self.assertEqual(result.returncode, 0)

    def test_check_without_it_running_says_the_apps_werent_looked_at(self):
        self.run_script("create", PHONE)
        result = self.run_script("check", PHONE)
        self.assertIn("start", result.stdout)
        self.assertEqual(result.returncode, 0, result.stdout)

    def test_check_points_out_an_emulator_nobody_declared(self):
        (self.avds / "old-one.ini").write_text("path=somewhere\n")
        result = self.run_script("check")
        self.assertIn("old-one", result.stdout)

    def test_check_flags_an_emulator_on_another_image(self):
        self.run_script("create", PHONE)
        (self.avds / f"{PHONE}.avd" / "config.ini").write_text("image.sysdir.1=system-images/android-30/google_apis/x86_64/\n")
        result = self.run_script("check", PHONE)
        self.assertNotEqual(result.returncode, 0)
        self.assertIn("android-30", result.stdout)

    def test_check_reads_the_image_from_a_config_the_emulator_wrote_again(self):
        # The emulator can write config.ini again with spaces around each "=", as crosstune-android8's was.
        self.run_script("create", PHONE)
        config = self.avds / f"{PHONE}.avd" / "config.ini"
        config.write_text("".join(f"{key} = {value}\n" for key, value in (line.split("=", 1) for line in config.read_text().splitlines())))
        result = self.run_script("check", PHONE)
        self.assertEqual(result.returncode, 0, result.stdout)
        config.write_text("image.sysdir.1 = system-images/android-30/google_apis/x86_64/\n")
        result = self.run_script("check", PHONE)
        self.assertNotEqual(result.returncode, 0)
        self.assertIn("runs on system-images/android-30/google_apis/x86_64,", result.stdout)
        # An image line with no value says so, and never takes the next line for the image.
        for empty in ("image.sysdir.1 =\n", "image.sysdir.1 =  \n"):
            config.write_text(f"{empty}hw.ramSize = 2048\n")
            result = self.run_script("check", PHONE)
            self.assertNotEqual(result.returncode, 0)
            self.assertIn("runs on , not", result.stdout)

    def test_create_leaves_an_emulator_the_emulator_wrote_again(self):
        self.run_script("create", PHONE)
        config = self.avds / f"{PHONE}.avd" / "config.ini"
        config.write_text("".join(f"{key} = {value}\n" for key, value in (line.split("=", 1) for line in config.read_text().splitlines())))
        result = self.run_script("create", PHONE)
        self.assertEqual(result.returncode, 0, result.stdout + result.stderr)
        self.assertEqual(sum(a.startswith("avdmanager") for a in self.asked()), 1)

    # A machine without the tools

    def test_no_sdk_says_so_instead_of_failing_with_a_traceback(self):
        result = self.run_script("check", sdk=Path(self.dir.name) / "nothing-here")
        self.assertNotEqual(result.returncode, 0)
        self.assertIn("Android SDK", result.stdout + result.stderr)
        self.assertNotIn("Traceback", result.stderr)


class DeclarationTest(unittest.TestCase):
    def test_every_app_the_phone_can_open_songs_in_is_on_the_emulator(self):
        source = (ROOT / "app/src/main/java/com/astrovm/crosstune/MusicService.kt").read_text()
        packages = re.findall(r'R\.drawable\.ic_service_\w+, "([\w.]+)", (?:true|false),', source)
        self.assertGreater(len(packages), 5, "MusicService.kt changed shape, so this finds nothing to check")
        declared = DECLARED[PHONE]["play_apps"].values()
        self.assertEqual([p for p in packages if p not in declared], [])

    def test_every_phone_emulator_has_the_play_store(self):
        for name, emulator in DECLARED.items():
            # An engine emulator only runs what a script pushes over adb, with no apps or sign-in to get from Play.
            if "tv" not in name and emulator.get("kind") != "engine":
                self.assertIn("playstore", emulator["image"], name)
                # avdmanager writes "no" even on a Play image.
                self.assertEqual(emulator["config"].get("PlayStore.enabled"), "yes", name)

    def test_an_engine_emulator_has_no_apps_and_no_sign_in(self):
        engines = {name: e for name, e in DECLARED.items() if e.get("kind") == "engine"}
        self.assertEqual(list(engines), ["crosstune-android8"])
        for name, emulator in engines.items():
            self.assertEqual((emulator["play_apps"], emulator["optional_apps"], emulator["sign_in"], emulator["by_hand"]), ({}, {}, False, []), name)

    def test_no_two_emulators_share_a_port(self):
        ports = [e["port"] for e in DECLARED.values()]
        self.assertEqual(len(ports), len(set(ports)))

    def test_ports_are_the_even_ones_the_emulator_accepts(self):
        for name, emulator in DECLARED.items():
            self.assertTrue(5554 <= emulator["port"] <= 5682 and emulator["port"] % 2 == 0, name)

    def test_every_image_works_on_any_machine(self):
        for name, emulator in DECLARED.items():
            self.assertIn("{abi}", emulator["image"], name)

    def test_this_public_repo_names_no_account(self):
        self.assertNotIn("@", (HERE / "emulators.json").read_text())


class SoundOptionsTest(unittest.TestCase):
    """The private sound sink, with `pactl` stood in for."""

    def options(self, listed, made):
        asked = []

        def pactl(command, **kwargs):
            asked.append(command[1])
            return listed if command[1] == "list" else made

        with mock.patch.object(the_script.platform, "system", return_value="Linux"), \
                mock.patch.object(the_script.shutil, "which", return_value="/usr/bin/pactl"), \
                mock.patch.object(the_script.subprocess, "run", side_effect=pactl):
            return the_script.sound_options(False), asked

    def test_a_sink_that_is_there_is_used_and_not_made_again(self):
        (options, env), asked = self.options(CompletedProcess([], 0, "1\tcrosstune_quiet\n"), None)
        self.assertEqual(["list"], asked)
        self.assertEqual("crosstune_quiet", env["PULSE_SINK"])
        self.assertIn("pa", options)

    def test_a_sink_that_is_missing_is_made(self):
        (_, env), asked = self.options(CompletedProcess([], 0, ""), CompletedProcess([], 0, "7\n", ""))
        self.assertEqual(["list", "load-module"], asked)
        self.assertEqual("crosstune_quiet.monitor", env["PULSE_SOURCE"])

    def test_only_the_exact_sink_name_prevents_creation(self):
        for listed in ("1\tcrosstune_quiet_old\tmodule-null-sink.c\n", "1\tother\tcrosstune_quiet\n"):
            with self.subTest(listed=listed):
                (_, env), asked = self.options(CompletedProcess([], 0, listed), CompletedProcess([], 0, "7\n", ""))
                self.assertEqual(["list", "load-module"], asked)
                self.assertEqual("crosstune_quiet", env["PULSE_SINK"])

    def test_a_sink_that_cant_be_made_stops_the_start_rather_than_playing_out_loud(self):
        with self.assertRaises(SystemExit), mock.patch("sys.stderr") as said:
            self.options(CompletedProcess([], 1, ""), CompletedProcess([], 1, "", "Connection refused\n"))
        self.assertIn("Connection refused", "".join(call.args[0] for call in said.write.call_args_list))


if __name__ == "__main__":
    unittest.main()
