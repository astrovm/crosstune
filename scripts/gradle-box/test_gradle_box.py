"""Runs gradle-box.sh for real, with a stand-in podman that says what it was asked and waits when told."""
import contextlib
import gzip
import hashlib
import json
import os
import select
import shlex
import shutil
import signal
import stat
import subprocess
import sys
import tempfile
import time
import unittest
from pathlib import Path

BOX = Path(__file__).with_name("gradle-box.sh")
RESET_SIGNALS_AND_RUN = (
    "import os, signal, sys\n"
    "for sig in (signal.SIGINT, signal.SIGTERM, signal.SIGHUP, signal.SIGPIPE):\n"
    "    signal.signal(sig, signal.SIG_DFL)\n"
    "os.execv(sys.argv[1], sys.argv[1:])"
)


def launch(command, **options):
    """Starts a script with INT, TERM and HUP at their defaults, whatever this test run ignores.

    A job that a shell starts in the background, or a run under `nohup` or `trap "" TERM`, ignores signals, and every
    process under it inherits that: a stand-in that traps TERM never hears it, and `terminate()` stops nothing. The
    launcher resets them and then becomes the script, so each test starts the same way. `preexec_fn` would do it
    between fork and exec, where a lock another thread of the test holds stays held for good.
    """
    return subprocess.Popen([sys.executable, "-c", RESET_SIGNALS_AND_RUN, *map(str, command)], **options)


FAKE_PODMAN = """#!/bin/sh
# Which Podman a call goes through, as Podman's own variables choose it. With FAKE_TRACK_BOXES each one keeps
# boxes of its own, as two Podman connections do: through another, a box is not there to remove.
via="${CONTAINER_CONNECTION:-}|${CONTAINER_HOST:-}|${CONTAINER_SSHKEY:-}"
if [ "$1" = "system" ]; then
    echo "$* $via" >> "$FAKE_DIR/system"
    if [ "$FAKE_CONNECTION_ERROR" = 1 ]; then exit 125; fi
    cat "$FAKE_DIR/connections.json" 2>/dev/null || echo "[]"
    exit 0
fi
if [ "$1" = "info" ]; then
    echo "$*" >> "$FAKE_DIR/info"
    echo "$via" >> "$FAKE_DIR/info-via"
    if [ -z "$FAKE_MACHINE" ]; then
        echo "Cannot connect to Podman" >&2
        exit 125
    fi
    echo "$FAKE_MACHINE"
    exit 0
fi
if [ "$1" = "image" ]; then
    if [ -n "$FAKE_NO_IMAGE" ]; then
        exit 1
    fi
    exit 0
fi
if [ "$1" = "rm" ]; then
    echo "$*" >> "$FAKE_DIR/removed"
    echo "$via $6" >> "$FAKE_DIR/removed-through"
    if [ -n "$FAKE_RM_FAIL" ]; then exit 125; fi
    if [ -n "$FAKE_RM_FAIL_VIA" ] && [ "$FAKE_RM_FAIL_VIA" = "$via" ]; then exit 125; fi
    if [ -n "$FAKE_TRACK_BOXES" ] && [ "$(cat "$FAKE_DIR/via/$6" 2>/dev/null)" = "$via" ]; then rm -f "$FAKE_DIR/boxes/$6"; fi
    exit 0
fi
if [ "$1" = "ps" ]; then
    if [ -e "$FAKE_DIR/hold.list.$FAKE_RUN" ]; then
        touch "$FAKE_DIR/listing.$FAKE_RUN"
        while [ -e "$FAKE_DIR/hold.list.$FAKE_RUN" ]; do sleep 0.02; done
    fi
    case "$FAKE_LIST" in
        fail) echo "Podman listing failed" >&2; exit 125;;
        hang) trap '' TERM; sleep 60; exit 125;;
    esac
    for box in "$FAKE_DIR"/boxes/*; do
        [ -f "$box" ] && [ "label=$(cat "$box")" = "$4" ] || continue
        if [ -e "$FAKE_DIR/via/${box##*/}" ] && [ "$(cat "$FAKE_DIR/via/${box##*/}")" != "$via" ]; then continue; fi
        case "${box##*/}" in "${6#name=^}"*) echo "${box##*/}";; esac
    done
    exit 0
fi
if [ "$1" = "build" ]; then
    echo "$$ $*" >> "$FAKE_DIR/asked"
    exit "${FAKE_BUILD_EXIT:-0}"
fi
echo "$$ $(printf '%s' "$*" | tr '\\n' ' ')" >> "$FAKE_DIR/asked"
if [ -n "$FAKE_TRACK_BOXES" ]; then
    for arg in "$@"; do
        case "$previous" in --name) name=$arg;; --label) label=$arg;; esac
        previous=$arg
    done
    mkdir -p "$FAKE_DIR/boxes" "$FAKE_DIR/via"
    box="$FAKE_DIR/boxes/$name"
    touch "$FAKE_DIR/launching.$FAKE_RUN"
    while [ -e "$FAKE_DIR/hold.launch.$FAKE_RUN" ]; do sleep 0.05; done
    ls "$FAKE_DIR/boxes" > "$FAKE_DIR/boxes-at-start.$FAKE_RUN"
    echo "$via" > "$FAKE_DIR/via/$name"
    printf '%s\\n' "$label" > "$box"
fi
echo "$via" > "$FAKE_DIR/run-via.$FAKE_RUN"
if [ -n "$FAKE_DOWNLOADS" ]; then
    for arg in "$@"; do
        case "$arg" in GRADLE_USER_HOME=*)
            home="${arg#GRADLE_USER_HOME=}"
            mkdir -p "$home/caches/modules-2/files-2.1" "$home/wrapper/dists"
            printf data > "$home/caches/modules-2/files-2.1/some.jar"
            touch "$home/caches/modules-2/modules-2.lock" "$home/caches/modules-2/gc.properties" "$home/wrapper/dists/gradle.zip"
        esac
    done
fi
# The remote workload holds no slot lock on the host.
exec 9>&-
touch "$FAKE_DIR/started.$FAKE_RUN"
while [ -e "$FAKE_DIR/hold.$FAKE_RUN" ]; do
    if [ -n "$FAKE_TRACK_BOXES" ] && [ ! -e "$box" ]; then break; fi
    sleep 0.05
done
if [ -n "$FAKE_TRACK_BOXES" ]; then rm -f "$box"; fi
exit "${FAKE_EXIT:-0}"
"""


class GradleBoxTest(unittest.TestCase):
    def setUp(self):
        temp = tempfile.TemporaryDirectory()
        self.addCleanup(temp.cleanup)
        self.dir = Path(temp.name).resolve()
        (self.dir / "bin").mkdir()
        podman = self.dir / "bin" / "podman"
        podman.write_text(FAKE_PODMAN)
        podman.chmod(podman.stat().st_mode | stat.S_IXUSR)
        self.home = self.dir / "home"
        self.sdk = self.home / "Android" / "Sdk"
        self.sdk.mkdir(parents=True)
        self.pressure = self.dir / "pressure"
        self.meminfo = self.dir / "meminfo"
        self.meminfo.write_text("MemTotal:       67108864 kB\nMemFree:         1000000 kB\n")
        self.stall(lately=0, total_s=0)
        self.cgroup = self.dir / "cgroup"
        self.cgroup.mkdir()
        self.checkouts = {}

    def checkout(self, name):
        if name not in self.checkouts:
            root = self.dir / ("checkout " + name)
            root.mkdir()
            subprocess.run(["git", "init", "--quiet", str(root)], check=True,
                           env={**os.environ, "HOME": str(self.home)})
            # Not Python's own cache: tests of this folder that run beside these write it meanwhile.
            shutil.copytree(BOX.parent, root / "scripts" / "gradle-box", ignore=shutil.ignore_patterns("__pycache__"))
            self.checkouts[name] = root
        return self.checkouts[name]

    def start(self, run, *args, slots="1", checkout=None, owned_jobs=None, stderr=subprocess.STDOUT, **env):
        root = self.checkout(checkout or run)
        process = launch(
            [root / "scripts" / "gradle-box" / BOX.name, *args],
            stdout=subprocess.PIPE,
            stderr=stderr,
            text=True,
            start_new_session=owned_jobs is not None,
            env={name: value for name, value in {
                "PATH": f"{self.dir / 'bin'}:{os.environ['PATH']}",
                "HOME": str(self.home),
                "ANDROID_HOME": str(self.sdk),
                "GRADLE_BOX_DIR": str(self.dir / "state"),
                "GRADLE_BOX_SLOTS": slots,
                # 1 GiB a build, so the slots asked for fit on any machine the tests run on.
                "GRADLE_BOX_MEMORY": "1",
                # The machine running the tests may be short of memory; these builds don't care.
                "GRADLE_BOX_PRESSURE": str(self.pressure),
                # The machine's memory, as Linux tells it, on a Mac too: 64 GiB.
                "GRADLE_BOX_MEMINFO": str(self.meminfo),
                # The box's own memory, in a folder the test writes, not the machine running the tests.
                "GRADLE_BOX_CGROUP": str(self.cgroup),
                "FAKE_DIR": str(self.dir),
                "FAKE_RUN": run,
                **env,
            }.items() if value is not None},
        )
        if owned_jobs is None:
            self.addCleanup(self.stop, process)
        else:
            owned_jobs.append(process)
        return process

    @staticmethod
    def stop(process):
        if process.poll() is None:
            process.terminate()
        process.communicate(timeout=20)

    def tool(self, name, script):
        """A stand-in for one of the machine's tools, ahead of the real one."""
        path = self.dir / "bin" / name
        path.write_text("#!/bin/sh\n" + script)
        path.chmod(path.stat().st_mode | stat.S_IXUSR)

    def only_a_macs_tools(self):
        """cp, du and mv that take no GNU option, and no flock at all, as on a Mac."""
        for name, option in (("du", "-sB1"), ("mv", "-T")):
            real = shutil.which(name)
            self.tool(name, f'for arg in "$@"; do case "$arg" in {option}) echo "{name}: illegal option" >&2; exit 64;; esac; done\nexec {real} "$@"\n')
        # A Mac's cp shares blocks with -c, which GNU's doesn't know, so it is taken off on the way.
        self.tool(
            "cp",
            'for arg in "$@"; do case "$arg" in --*) echo "cp: illegal option" >&2; exit 64;; esac; done\n'
            'for arg in "$@"; do shift; [ "$arg" = -c ] && touch "$FAKE_DIR/cp-shared" || set -- "$@" "$arg"; done\n'
            f'exec {shutil.which("cp")} "$@"\n',
        )
        self.tool("flock", f'touch "{self.dir}/flock-asked"\necho "flock: command not found" >&2\nexit 127\n')

    def stall(self, lately, total_s):
        """Linux's memory pressure as /proc/pressure/memory says it: how much every task waited on memory."""
        self.pressure.write_text(
            f"some avg10={lately + 1}.00 avg60=0.00 avg300=0.00 total={total_s * 2_000_000}\n"
            f"full avg10={lately}.25 avg60=0.00 avg300=0.00 total={total_s * 1_000_000}\n"
        )

    def image(self):
        digest = hashlib.sha256((BOX.parent / "Containerfile").read_bytes()).hexdigest()
        return f"localhost/crosstune-gradle-box:{digest}"

    def asked(self):
        path = self.dir / "asked"
        return path.read_text().splitlines() if path.exists() else []

    def wait_for(self, name, process=None):
        deadline = time.monotonic() + 20
        while not (self.dir / name).exists():
            if process is not None and process.poll() is not None:
                if (self.dir / name).exists():
                    return
                output, _ = process.communicate(timeout=20)
                self.fail(f"{name} never showed up: exit {process.returncode}\n{output}")
            self.assertLess(time.monotonic(), deadline, f"{name} never showed up")
            time.sleep(0.02)

    def said(self, process, words):
        """Reads what a build says until it says `words`. A build says it waits before it waits, so it waits from here.

        A wait of a fixed time instead lets a build on a busy machine come too late to wait at all. Read from the pipe
        itself, so communicate() later gets the rest.
        """
        heard = b""
        deadline = time.monotonic() + 20
        while words.encode() not in heard:
            ready, _, _ = select.select([process.stdout], [], [], max(deadline - time.monotonic(), 0))
            self.assertTrue(ready, f"never said {words!r}, only: {heard.decode(errors='replace')}")
            more = os.read(process.stdout.fileno(), 4096)
            self.assertTrue(more, f"ended without saying {words!r}, only: {heard.decode(errors='replace')}")
            heard += more
        # A read can end inside a character that takes several bytes.
        return heard.decode(errors="replace")

    def hold(self, run):
        (self.dir / f"hold.{run}").touch()
        self.addCleanup(lambda: (self.dir / f"hold.{run}").unlink(missing_ok=True))

    def release(self, run):
        (self.dir / f"hold.{run}").unlink()

    def test_a_chosen_replay_folder_is_mounted_and_named_in_the_box(self):
        kept = self.dir / "replay-cache"
        kept.mkdir()
        box = self.start("replay", ":app:testDebugUnitTest", SYNCREPLAY_DIR=str(kept))
        output, _ = box.communicate(timeout=20)
        self.assertEqual(box.returncode, 0, output)
        self.assertIn(f"-v {kept}:{kept}", self.asked()[0])
        self.assertIn(f"-e SYNCREPLAY_DIR={kept}", self.asked()[0])

    def test_replay_opt_in_is_passed_only_when_requested(self):
        box = self.start("replay", ":app:testDebugUnitTest", SYNCREPLAY_ACTIVE="1")
        output, _ = box.communicate(timeout=20)
        self.assertEqual(box.returncode, 0, output)
        self.assertIn("-e SYNCREPLAY_ACTIVE=1", self.asked()[0])

    def box_that_runs(self):
        """A podman that runs what the box is asked in its working folder, with a gradlew that says where it ran."""
        podman = self.dir / "bin" / "podman"
        podman.write_text(f"""#!{sys.executable}
import os, subprocess, sys, time
from pathlib import Path
args = sys.argv[1:]
folder = Path(os.environ["FAKE_DIR"])
if args[:1] == ["system"]:
    print("[]")
if args[:1] == ["info"]:
    print(os.environ["FAKE_MACHINE"])
if args[:1] == ["rm"] and (folder / "hold.removal").exists():
    (folder / "removing").touch()
    while (folder / "hold.removal").exists():
        time.sleep(0.02)
if args[:1] != ["run"]:
    sys.exit(0)
with open(os.path.join(os.environ["FAKE_DIR"], "asked"), "a") as asked:
    asked.write(" ".join(args).replace("\\n", " ") + "\\n")
if os.environ["FAKE_RUN"] == "late":
    # The request reached the remote end, which holds no lock on the host.
    os.close(9)
    (folder / "received").touch()
    while (folder / "hold.launch").exists():
        time.sleep(0.02)
    (folder / "delivered").touch()
at = next(i for i, arg in enumerate(args) if arg.startswith("localhost/crosstune-gradle-box:"))
command = args[at + 1:]
for i, option in enumerate(args[:at]):
    if option == "-e":
        key, value = args[i + 1].split("=", 1)
        os.environ[key] = value
# The script the box runs, with this gradlew for the checkout's own.
for i, arg in enumerate(command):
    if arg.endswith("each-checkout.sh"):
        copy = os.path.join(os.environ["FAKE_DIR"], "each-checkout.sh")
        with open(arg) as real, open(copy, "w") as fake:
            fake.write(real.read().replace("./gradlew", os.environ["FAKE_GRADLEW"]))
        command[i] = copy
    elif arg == "./gradlew":
        command[i] = os.environ["FAKE_GRADLEW"]
status = subprocess.call(command, cwd=args[args.index("-w") + 1])
(folder / ("exit." + os.environ["FAKE_RUN"])).write_text(str(status))
sys.exit(status)
""")
        gradlew = self.dir / "gradlew"
        gradlew.write_text('#!/bin/sh\necho "$PWD $*" >> "$FAKE_DIR/ran"\n[ "$PWD" = "$FAKE_FAIL_IN" ] && exit 3\n[ "$PWD" = "$FAKE_FAIL_TOO" ] && exit 5\nexit 0\n')
        gradlew.chmod(gradlew.stat().st_mode | stat.S_IXUSR)
        return gradlew

    def test_also_runs_gradle_in_each_other_checkout_in_the_same_box_and_fails_with_the_first_failure(self):
        gradlew = self.box_that_runs()
        others = [self.dir / "base", self.dir / "other"]
        for other in others:
            other.mkdir()
        box = self.start("also", *(f"--also={other}" for other in others), ":app:songCheck", "-Pa=b c", FAKE_GRADLEW=str(gradlew))
        output, _ = box.communicate(timeout=20)
        self.assertEqual(box.returncode, 0, output)
        # One box, which sees each checkout, and Gradle in each in turn with the same arguments.
        self.assertEqual(1, len(self.asked()))
        for other in others:
            self.assertIn(f"-v {other}:{other}", self.asked()[0])
        ran = (self.dir / "ran").read_text().splitlines()
        self.assertEqual([f"{where} --no-daemon :app:songCheck -Pa=b c" for where in (self.checkout("also"), *others)], ran)
        # A failure in one still runs the rest, and the first one is the exit code.
        (self.dir / "ran").unlink()
        box = self.start("also", *(f"--also={other}" for other in others), "help", FAKE_GRADLEW=str(gradlew), FAKE_FAIL_IN=str(others[0]), FAKE_FAIL_TOO=str(others[1]))
        output, _ = box.communicate(timeout=20)
        self.assertEqual(3, box.returncode, output)
        self.assertEqual(3, len((self.dir / "ran").read_text().splitlines()))

    def test_repeated_also_paths_run_and_mount_each_checkout_once(self):
        gradlew = self.box_that_runs()
        root, other = self.checkout("also"), self.checkout("other")
        box = self.start("also", f"--also={root}", f"--also={other}", f"--also={other}", "help", FAKE_GRADLEW=str(gradlew))
        output, _ = box.communicate(timeout=20)
        self.assertEqual(0, box.returncode, output)
        self.assertEqual([f"{where} --no-daemon help" for where in (root, other)],
                         (self.dir / "ran").read_text().splitlines())
        command = self.asked()[0]
        self.assertEqual(1, command.count(f"-v {root}:{root}"))
        self.assertEqual(1, command.count(f"-v {other}:{other}"))

    def test_also_a_folder_that_is_not_there_stops_before_the_box(self):
        box = self.start("missing", f"--also={self.dir / 'nowhere'}", "help")
        output, _ = box.communicate(timeout=20)
        self.assertEqual(1, box.returncode, output)
        self.assertIn("--also: no folder at", output)
        self.assertEqual([], self.asked())
    def test_a_chosen_matcher_replay_folder_is_mounted_and_named_with_its_label(self):
        kept = self.dir / "matchcheck"
        kept.mkdir()
        box = self.start("matchcheck", ":app:testDebugUnitTest", MATCHCHECK_DIR=str(kept), MATCHCHECK_LABEL="main", MATCHCHECK_APPLE_DOWN="1", MATCHCHECK_BOTH="1", MATCHCHECK_REQUIRE_PROOFS="1", MATCHCHECK_PROBE="1")
        output, _ = box.communicate(timeout=20)
        self.assertEqual(box.returncode, 0, output)
        self.assertIn(f"-v {kept}:{kept}", self.asked()[0])
        self.assertIn(f"-e MATCHCHECK_DIR={kept}", self.asked()[0])
        self.assertIn("-e MATCHCHECK_LABEL=main", self.asked()[0])
        self.assertIn("-e MATCHCHECK_APPLE_DOWN=1", self.asked()[0])
        self.assertIn("-e MATCHCHECK_BOTH=1", self.asked()[0])
        self.assertIn("-e MATCHCHECK_REQUIRE_PROOFS=1", self.asked()[0])
        self.assertIn("-e MATCHCHECK_PROBE=1", self.asked()[0])

    def test_a_matcher_replay_with_no_label_is_head(self):
        kept = self.dir / "matchcheck"
        kept.mkdir()
        box = self.start("matchcheck", ":app:testDebugUnitTest", MATCHCHECK_DIR=str(kept))
        output, _ = box.communicate(timeout=20)
        self.assertEqual(box.returncode, 0, output)
        self.assertIn("-e MATCHCHECK_LABEL=head", self.asked()[0])

    def test_no_replay_folder_is_mounted_unless_chosen(self):
        box = self.start("plain", ":app:assembleDebug")
        output, _ = box.communicate(timeout=20)
        self.assertEqual(box.returncode, 0, output)
        self.assertNotIn("SYNCREPLAY_DIR", self.asked()[0])
        self.assertNotIn("SYNCREPLAY_ACTIVE", self.asked()[0])
        self.assertNotIn("MATCHCHECK", self.asked()[0])

    def test_runs_gradle_in_the_container_with_only_what_it_needs(self):
        self.intel_mac()
        box = self.start("a", ":app:assembleDebug", "--stacktrace")
        output, _ = box.communicate(timeout=20)
        self.assertEqual(box.returncode, 0, output)
        command = self.asked()[0]
        self.assertTrue(command.split(" ", 2)[2].startswith("--rm "), command)
        self.assertIn(f"-v {self.sdk}:{self.sdk}:ro", command)
        self.assertIn(f"-v {self.checkout('a')}:{self.checkout('a')}", command)
        self.assertIn(f"-w {self.checkout('a')}", command)
        self.assertIn("--memory-swap", command)
        self.assertIn(self.image(), command)
        self.assertNotIn("/usr/bin/git", command)
        self.assertNotIn("GRADLE_BOX_AMD64_ON_ARM", command)
        self.assertNotIn("MALLOC_ARENA_MAX", command)
        self.assertNotIn("MALLOC_MMAP_THRESHOLD_", command)
        self.assertNotIn("MALLOC_TRIM_THRESHOLD_", command)
        self.assertTrue(command.endswith(
            f"{self.checkout('a')}/scripts/gradle-box/in-box.sh ./gradlew --no-daemon :app:assembleDebug --stacktrace"), command)
        mounted = [part.split(":")[0] for part in command.split() if part.startswith("/") and ":" in part]
        self.assertNotIn(str(self.home), mounted)
        self.assertEqual([line for line in self.asked() if line.split()[1] == "build"], [])

    def test_builds_the_image_when_it_is_missing(self):
        box = self.start("a", "help", FAKE_NO_IMAGE="1")
        output, _ = box.communicate(timeout=20)
        self.assertEqual(box.returncode, 0, output)
        build, run = self.asked()
        self.assertIn("build", build.split())
        self.assertIn(self.image(), build)
        self.assertIn(str(self.checkout("a") / "scripts" / "gradle-box" / "Containerfile"), build)
        self.assertIn(self.image(), run)
        self.assertNotIn("/usr/bin/git", run)
        self.assertIn("image built in", output)

    def test_a_failed_image_build_does_not_start_gradle(self):
        box = self.start("a", "help", FAKE_NO_IMAGE="1", FAKE_BUILD_EXIT="1")
        output, _ = box.communicate(timeout=20)
        self.assertNotEqual(box.returncode, 0, output)
        self.assertEqual(len(self.asked()), 1)
        self.assertIn("build", self.asked()[0].split())
        self.assertNotIn("gradlew", output)

    def test_the_real_debug_key_goes_in_read_only_when_there_is_one(self):
        key = self.home / ".android" / "debug.keystore"
        box = self.start("a", "help")
        box.communicate(timeout=20)
        self.assertNotIn("debug.keystore", self.asked()[0])
        key.parent.mkdir()
        key.touch()
        box = self.start("a", "help")
        box.communicate(timeout=20)
        self.assertIn(f"-v {key}:/root/.android/debug.keystore:ro", self.asked()[1])

    def test_debug_key_can_be_replaced_or_left_out(self):
        default_key = self.home / ".android" / "debug.keystore"
        default_key.parent.mkdir()
        default_key.touch()
        key = self.dir / "separate debug.keystore"
        key.touch()
        box = self.start("a", "help", GRADLE_BOX_KEYSTORE=str(key))
        box.communicate(timeout=20)
        self.assertIn(f"-v {key}:/root/.android/debug.keystore:ro", self.asked()[0])
        self.assertNotIn(str(default_key), self.asked()[0])
        box = self.start("a", "help", GRADLE_BOX_KEYSTORE="")
        box.communicate(timeout=20)
        self.assertNotIn("debug.keystore", self.asked()[1])

    def test_gives_back_gradles_exit_code(self):
        box = self.start("a", "help", FAKE_EXIT="3")
        box.communicate(timeout=20)
        self.assertEqual(box.returncode, 3)

    def test_says_so_when_there_is_no_sdk(self):
        box = self.start("a", "help", ANDROID_HOME=str(self.dir / "nowhere"))
        output, _ = box.communicate(timeout=20)
        self.assertNotEqual(box.returncode, 0)
        self.assertIn("no Android SDK", output)
        self.assertEqual(self.asked(), [])

    def test_a_second_build_waits_and_says_how_many_are_ahead(self):
        self.hold("first")
        first = self.start("first", "help")
        self.wait_for("started.first")
        second = self.start("second", "help")
        self.said(second, "waiting, 1 ahead of you")
        self.assertFalse((self.dir / "started.second").exists())
        self.release("first")
        first.communicate(timeout=20)
        output, _ = second.communicate(timeout=20)
        self.assertEqual(second.returncode, 0, output)
        self.assertTrue((self.dir / "started.second").exists())

    def test_builds_start_in_the_order_they_asked(self):
        self.hold("first")
        first = self.start("first", "help")
        self.wait_for("started.first")
        second = self.start("second", "second")
        self.said(second, "waiting, 1 ahead of you")
        third = self.start("third", "third")
        self.said(third, "waiting, 2 ahead of you")
        self.release("first")
        for box in (first, second, third):
            box.communicate(timeout=20)
        self.assertTrue(self.asked()[1].endswith(" second"), self.asked())
        self.assertTrue(self.asked()[2].endswith(" third"), self.asked())

    def test_a_later_build_cannot_overtake_a_waiting_single_slot_build(self):
        self.hold("first")
        self.hold("second")
        first = self.start("first", "help", slots="1")
        self.wait_for("started.first")
        second = self.start("second", "help", slots="1")
        queue = self.dir / "state" / "queue"
        deadline = time.monotonic() + 20
        while len(list(queue.iterdir())) < 2 and time.monotonic() < deadline:
            time.sleep(0.02)
        self.assertEqual(2, len(list(queue.iterdir())))
        third = self.start("third", "help", slots="3")
        try:
            time.sleep(1)
            self.assertFalse((self.dir / "started.third").exists())
            self.release("first")
            self.wait_for("started.second")
            time.sleep(1)
            self.assertFalse((self.dir / "started.third").exists())
        finally:
            (self.dir / "hold.first").unlink(missing_ok=True)
            (self.dir / "hold.second").unlink(missing_ok=True)
            for box in (first, second, third):
                box.communicate(timeout=20)
        self.assertTrue((self.dir / "started.third").exists())

    def test_a_build_from_an_older_checkout_is_not_overtaken(self):
        self.hold("first")
        first = self.start("first", "help", slots="2")
        self.wait_for("started.first")
        (self.dir / "state" / "started" / str(first.pid)).unlink()
        second = self.start("second", "help", slots="2")
        try:
            time.sleep(1)
            self.assertFalse((self.dir / "started.second").exists())
        finally:
            self.release("first")
            first.communicate(timeout=20)
            second.communicate(timeout=20)
        self.assertTrue((self.dir / "started.second").exists())

    def test_same_checkout_waits_even_when_memory_and_slots_fit(self):
        self.hold("first")
        first = self.start("first", "help", slots="2", checkout="shared")
        self.wait_for("started.first")
        second = self.start("second", "help", slots="2", checkout="shared")
        self.said(second, "checkout is already in use")
        self.assertFalse((self.dir / "started.second").exists())
        self.release("first")
        first.communicate(timeout=20)
        output, _ = second.communicate(timeout=20)
        self.assertEqual(0, second.returncode, output)

    def test_a_build_cannot_overtake_a_ticket_before_it_is_published(self):
        publish = self.dir / "hold-publish"
        publish.touch()
        self.addCleanup(lambda: publish.unlink(missing_ok=True))
        self.tool("mv", '\n'.join([
            'if [ "$FAKE_RUN" = first ]; then',
            'case "$2" in */queue/*)',
            'touch "$FAKE_DIR/publishing.first"',
            'while [ -e "$FAKE_DIR/hold-publish" ]; do sleep 0.02; done',
            ';; esac; fi',
            'exec ' + shlex.quote(shutil.which("mv")) + ' "$@"',
        ]))
        self.hold("first")
        first = self.start("first", "help", slots="2", checkout="shared")
        try:
            self.wait_for("publishing.first")
            second = self.start("second", "help", slots="2", checkout="shared")
            time.sleep(0.5)
            self.assertFalse((self.dir / "started.second").exists())
            publish.unlink()
            self.wait_for("started.first")
            self.assertFalse((self.dir / "started.second").exists())
        finally:
            publish.unlink(missing_ok=True)
            (self.dir / "hold.first").unlink(missing_ok=True)
        first.communicate(timeout=20)
        output, _ = second.communicate(timeout=20)
        self.assertEqual(0, second.returncode, output)

    def test_a_running_build_keeps_its_script_when_the_file_is_edited(self):
        self.hold("first")
        first = self.start("first", "help")
        self.wait_for("started.first")
        script = self.checkout("first") / "scripts" / "gradle-box" / BOX.name
        # Move every later byte offset while the stand-in build is held.
        script.write_text("exit 99\n" * 8_192 + script.read_text())
        self.release("first")
        output, _ = first.communicate(timeout=20)
        self.assertEqual(0, first.returncode, output)
        self.assertEqual(1, len(self.asked()))

    def test_a_backward_or_unchanged_clock_cannot_overtake_a_running_build(self):
        self.tool("date", 'if [ "$1" = +%s%N ]; then echo "$FAKE_NOW"; else exec ' +
                  shlex.quote(shutil.which("date")) + ' "$@"; fi\n')
        for second_time in ("1000000000000000000", "2000000000000000000"):
            with self.subTest(second_time=second_time):
                self.hold("first")
                self.hold("second")
                first = self.start("first", "help", slots="2", checkout="shared", FAKE_NOW="2000000000000000000")
                self.wait_for("started.first")
                second = self.start("second", "help", slots="2", checkout="shared", FAKE_NOW=second_time)
                try:
                    queue = self.dir / "state/queue"
                    deadline = time.monotonic() + 20
                    while len(list(queue.iterdir())) < 2:
                        self.assertLess(time.monotonic(), deadline, "second ticket was not published")
                        time.sleep(0.02)
                    self.assertFalse((self.dir / "started.second").exists())
                    stamps = {int(p.name.rsplit(".", 1)[1]): int(p.name.rsplit(".", 1)[0]) for p in queue.iterdir()}
                    self.assertGreater(stamps[second.pid], stamps[first.pid])
                finally:
                    self.release("first")
                    self.release("second")
                    first.communicate(timeout=20)
                    output, _ = second.communicate(timeout=20)
                    for name in ("started.first", "started.second"):
                        (self.dir / name).unlink(missing_ok=True)
                self.assertEqual(0, second.returncode, output)

    def test_an_also_build_keeps_its_helper_when_the_file_is_edited(self):
        gradlew = self.box_that_runs()
        gradlew.write_text('#!/bin/sh\necho "$PWD $*" >> "$FAKE_DIR/ran"\n'
                           'touch "$FAKE_DIR/started.first"\n'
                           'while [ -e "$FAKE_DIR/hold.first" ]; do sleep 0.02; done\nexit 0\n')
        self.hold("first")
        other = self.checkout("other")
        box = self.start("first", f"--also={other}", "help", FAKE_GRADLEW=str(gradlew))
        self.wait_for("started.first")
        # box_that_runs copies the helper to stand in for the container's mounted file.
        script = self.dir / "each-checkout.sh"
        script.write_text("exit 99\n" * 8_192 + script.read_text())
        self.release("first")
        output, _ = box.communicate(timeout=20)
        self.assertEqual(0, box.returncode, output)
        self.assertEqual([f"{root} --no-daemon help" for root in (self.checkout("first"), other)],
                         (self.dir / "ran").read_text().splitlines())

    def start_script(self, script, *args, interruptible=False, **extra):
        process = launch([script, *args], stdout=subprocess.PIPE, stderr=subprocess.STDOUT, text=True,
                         start_new_session=interruptible,
                         env={**os.environ, "PATH": f"{self.dir / 'bin'}:{os.environ['PATH']}",
                              "HOME": str(self.home), "FAKE_DIR": str(self.dir), **extra})
        self.addCleanup(self.stop, process)
        return process

    def test_replay_setup_finishes_all_installs_after_an_in_place_edit(self):
        self.tool("uv", 'echo "$*" >> "$FAKE_DIR/installs"\n'
                  'if [ "$1" = venv ]; then\n'
                  'for folder in "$@"; do :; done; mkdir -p "$folder/bin"; touch "$folder/bin/python"; chmod +x "$folder/bin/python"\n'
                  'touch "$FAKE_DIR/started.first"\n'
                  'while [ -e "$FAKE_DIR/hold.first" ]; do /bin/sleep 0.02; done\nfi\n')
        for tool in ("ffmpeg", "yt-dlp", "cmake"):
            self.tool(tool, 'exit 0\n')
        self.tool("uname", 'case "$1" in -s) echo Linux;; -m) echo x86_64;; esac\n')
        for rocm, count in (("0", 4), ("1", 7)):
            with self.subTest(rocm=rocm):
                script = self.dir / "setup.sh"
                shutil.copy2(BOX.parent.parent / "syncreplay/setup.sh", script)
                self.hold("first")
                job = self.start_script(script, REPLAY_CACHE=str(self.dir / ("replay" + rocm)), REPLAY_ROCM=rocm)
                try:
                    self.wait_for("started.first", job)
                    script.write_text("exit 99\n" * 8_192 + script.read_text())
                finally:
                    self.release("first")
                    output, _ = job.communicate(timeout=20)
                    (self.dir / "started.first").unlink(missing_ok=True)
                    installs = self.dir / "installs"
                    calls = installs.read_text().splitlines() if installs.exists() else []
                    installs.unlink(missing_ok=True)
                self.assertEqual(0, job.returncode, output)
                self.assertEqual(count, len(calls), calls)
                self.assertIn("openai-whisper" if rocm == "0" else "triton-rocm==3.8.0", calls[-1])

    def test_recording_help_keeps_only_the_user_instructions(self):
        for name, heading in (("record.sh", "Records the emulator"), ("emulator.sh", "Gets an emulator ready")):
            with self.subTest(name=name):
                script = BOX.parent.parent / "record" / name
                job = self.start_script(script)
                output, _ = job.communicate(timeout=20)
                self.assertEqual(2, job.returncode, output)
                self.assertIn(heading, output)
                self.assertNotIn("Parse the", output)

    def icon_writer(self):
        folder = self.dir / "extension"
        (folder / "scripts").mkdir(parents=True)
        (folder / "icons").mkdir()
        script = folder / "scripts/icons.sh"
        shutil.copy2(BOX.parent.parent.parent / "extension/scripts/icons.sh", script)
        tool = self.dir / "bin/magick"
        tool.write_text(f'''#!{sys.executable}
import os, sys, time
from pathlib import Path
root = Path(os.environ["FAKE_DIR"])
run = os.environ["FAKE_RUN"]
args = sys.argv[1:]
if "-extent" in args:
    source = Path(args[0]).resolve()
    (root / (run + ".input")).write_text(str(source))
    (root / ("started." + run)).touch()
    while (root / ("hold." + run)).exists(): time.sleep(0.02)
    if os.environ.get("FAIL_MAGICK"): sys.exit(7)
    if source.read_text() != run:
        print("another run replaced the temporary image", file=sys.stderr)
        sys.exit(23)
Path(args[-1].removeprefix("PNG32:")).write_text(run)
''')
        tool.chmod(0o755)
        return script

    def test_icon_writers_keep_separate_images_when_they_run_together(self):
        script = self.icon_writer()
        self.hold("a")
        self.hold("b")
        first = self.start_script("/bin/sh", str(script), FAKE_RUN="a")
        self.wait_for("started.a", first)
        second = self.start_script("/bin/sh", str(script), FAKE_RUN="b")
        try:
            self.wait_for("started.b", second)
            a = Path((self.dir / "a.input").read_text())
            b = Path((self.dir / "b.input").read_text())
            self.assertNotEqual(a, b)
        finally:
            self.release("a")
            self.release("b")
            first_output, _ = first.communicate(timeout=20)
            second_output, _ = second.communicate(timeout=20)
        self.assertEqual(0, first.returncode, first_output)
        self.assertEqual(0, second.returncode, second_output)
        self.assertFalse(a.exists())
        self.assertFalse(b.exists())

    def test_an_icon_writer_removes_its_image_when_conversion_fails(self):
        script = self.icon_writer()
        job = self.start_script("/bin/sh", str(script), FAKE_RUN="failed", FAIL_MAGICK="1")
        output, _ = job.communicate(timeout=20)
        self.assertEqual(7, job.returncode, output)
        temporary = Path((self.dir / "failed.input").read_text())
        try:
            self.assertFalse(temporary.exists())
        finally:
            temporary.unlink(missing_ok=True)

    def test_an_interrupted_icon_writer_cleans_up_and_keeps_the_signal_status(self):
        script = self.icon_writer()
        for sig in (signal.SIGINT, signal.SIGTERM, signal.SIGHUP):
            for group in (True, False):
                with self.subTest(signal=sig, group=group):
                    run = f"signal-{int(sig)}-{group}"
                    self.hold(run)
                    job = self.start_script("/bin/sh", str(script), interruptible=True, FAKE_RUN=run)
                    try:
                        self.wait_for("started." + run, job)
                        temporary = Path((self.dir / (run + ".input")).read_text())
                        if group:
                            os.killpg(job.pid, sig)
                        else:
                            job.send_signal(sig)
                    finally:
                        self.release(run)
                        try:
                            output, _ = job.communicate(timeout=20)
                        except subprocess.TimeoutExpired:
                            os.killpg(job.pid, signal.SIGKILL)
                            job.communicate(timeout=20)
                            raise
                    self.assertFalse(temporary.exists())
                    self.assertEqual(-int(sig), job.returncode, output)

    def test_interrupting_icon_generation_stops_a_calling_shell(self):
        script = self.icon_writer()
        caller = self.dir / "caller.sh"
        caller.write_text('#!/bin/bash\n/bin/sh "$1"\necho continued > "$FAKE_DIR/continued"\n')
        self.hold("caller")
        job = self.start_script("/bin/bash", str(caller), str(script), interruptible=True, FAKE_RUN="caller")
        try:
            self.wait_for("started.caller", job)
            temporary = Path((self.dir / "caller.input").read_text())
            os.killpg(job.pid, signal.SIGINT)
        finally:
            self.release("caller")
            try:
                output, _ = job.communicate(timeout=20)
            except subprocess.TimeoutExpired:
                os.killpg(job.pid, signal.SIGKILL)
                job.communicate(timeout=20)
                raise
        self.assertFalse((self.dir / "continued").exists(), output)
        self.assertNotEqual(0, job.returncode, output)
        self.assertFalse(temporary.exists())

    def test_golden_writers_finish_and_remove_their_tree_after_an_in_place_edit(self):
        writer = self.dir / "writer"
        writer.write_text('#!/bin/sh\nmkdir -p app/build\nprintf "fake row\\n" > "app/build/$FAKE_TABLE-golden.tsv"\n'
                          'touch "$FAKE_DIR/started.first"\n'
                          'while [ -e "$FAKE_DIR/hold.first" ]; do sleep 0.02; done\nexit 0\n')
        writer.chmod(0o755)
        self.tool("git", 'case "$4" in\nadd)\n'
                  'mkdir -p "$6/scripts/gradle-box" "$6/app/src/test/java/com/astrovm/crosstune"\n'
                  'cp "$FAKE_WRITER" "$6/scripts/gradle-box/gradle-box.sh";;\n'
                  'remove) rm -rf "$6";;\nesac\n')
        for table, source, helper in (("names", "NamePairs.kt", "NamesGoldenWriter.kt"),
                                      ("play", "PlayScenes.kt", "PlayGoldenWriter.kt")):
            with self.subTest(table=table):
                root = self.checkout(table)
                here = root / "scripts" / (table + "check")
                here.mkdir()
                script = root / "scripts" / "main-golden.sh"
                shutil.copy2(BOX.parent.parent / "main-golden.sh", script)
                (here / helper).touch()
                tests = root / "app/src/test/java/com/astrovm/crosstune"
                tests.mkdir(parents=True)
                (tests / source).touch()
                resources = root / "app/src/test/resources"
                resources.mkdir()
                self.hold("first")
                job = self.start_script(script, table, "fake-sha", FAKE_WRITER=str(writer), FAKE_TABLE=table)
                try:
                    self.wait_for("started.first")
                    script.write_text("exit 99\n" * 8_192 + script.read_text())
                finally:
                    self.release("first")
                    output, _ = job.communicate(timeout=20)
                    (self.dir / "started.first").unlink(missing_ok=True)
                self.assertEqual(0, job.returncode, output)
                self.assertEqual("fake row\n", gzip.decompress((resources / (table + "-golden.tsv.gz")).read_bytes()).decode())
                self.assertFalse((self.home / ".cache/agent-cache" / ("crosstune-" + table + "check-fake-sha")).exists())

    def test_a_recording_finishes_and_restores_animation_after_an_in_place_edit(self):
        script = self.dir / "record.sh"
        shutil.copy2(BOX.parent.parent / "record/record.sh", script)
        self.tool("adb", 'echo "$*" >> "$FAKE_DIR/settings"\n')
        self.tool("sleep", 'case "$1" in 1|1.5) exit 0;; esac\nexec ' + shlex.quote(shutil.which("sleep")) + ' "$@"\n')
        self.tool("scrcpy", 'echo "$$" > "$FAKE_DIR/recorder.pid"\ntrap \'exit 0\' TERM\nwhile :; do sleep 0.02; done\n')
        self.tool("ffprobe", 'echo 1.0\n')
        self.tool("ffmpeg", 'case "$*" in *mpdecimate*) printf "pts_time:0.00\\npts_time:0.016\\npts_time:0.032\\n" >&2;;\n'
                  '*) for last in "$@"; do :; done; touch "$last";; esac\n')
        command = self.dir / "drive"
        command.write_text('#!/bin/sh\ntouch "$FAKE_DIR/started.first"\n'
                           'while [ -e "$FAKE_DIR/hold.first" ]; do sleep 0.02; done\n')
        command.chmod(0o755)
        self.hold("first")
        target = self.dir / "take.mp4"
        job = self.start_script(script, str(target), str(command))
        self.wait_for("started.first")
        script.write_text("exit 99\n" * 8_192 + script.read_text())
        self.release("first")
        output, _ = job.communicate(timeout=20)
        self.assertEqual(0, job.returncode, output)
        self.assertTrue(target.exists())
        self.assertIn("2 moving frames, 0 late", output)
        settings = (self.dir / "settings").read_text().splitlines()
        self.assertEqual([f"shell settings put global {name} 1" for name in
                          ("window_animation_scale", "transition_animation_scale", "animator_duration_scale")], settings[-3:])
        # A failed driving command must restore settings and reap its recorder too.
        shutil.copy2(BOX.parent.parent / "record/record.sh", script)
        command.write_text('#!/bin/sh\nwhile [ ! -f "$FAKE_DIR/recorder.pid" ]; do sleep 0.02; done\nexit 3\n')
        (self.dir / "recorder.pid").unlink()
        job = self.start_script(script, str(target), str(command))
        output, _ = job.communicate(timeout=20)
        self.assertEqual(3, job.returncode, output)
        self.assertEqual(settings[-3:], (self.dir / "settings").read_text().splitlines()[-3:])
        self.wait_for("recorder.pid")
        recorder = int((self.dir / "recorder.pid").read_text())
        try:
            with self.assertRaises(ProcessLookupError):
                os.kill(recorder, 0)
        finally:
            with contextlib.suppress(ProcessLookupError):
                os.kill(recorder, signal.SIGTERM)

    def test_memory_tickets_stay_readable_to_older_checkouts(self):
        self.hold("first")
        first = self.start("first", "help", GRADLE_BOX_MEMORY="7")
        self.wait_for("started.first")
        tickets = list((self.dir / "state" / "queue").iterdir())
        self.assertEqual(1, len(tickets))
        self.assertEqual(7, int(tickets[0].read_text()))
        self.release("first")
        first.communicate(timeout=20)
        self.assertEqual([], list((self.dir / "state" / "checkouts").iterdir()))

    def test_an_intermediate_multi_line_ticket_still_protects_its_checkout(self):
        root = self.checkout("shared")
        queue = self.dir / "state" / "queue"
        queue.mkdir(parents=True)
        old = queue / f"1.{os.getpid()}"
        old.write_text(f"1\n{root}\n")
        box = self.start("second", "help", slots="2", checkout="shared")
        try:
            self.said(box, "checkout is already in use")
            self.assertFalse((self.dir / "started.second").exists())
        finally:
            old.unlink(missing_ok=True)
        output, _ = box.communicate(timeout=20)
        self.assertEqual(0, box.returncode, output)

    def test_also_checkout_overlap_waits_in_both_directions(self):
        for first_also in (True, False):
            shared = self.checkout("shared")
            first_args = [f"--also={shared}"] if first_also else []
            second_args = [] if first_also else [f"--also={shared}"]
            first_name, second_name = str(first_also) + "first", str(first_also) + "second"
            self.hold(first_name)
            first = self.start(first_name, *first_args, "help", slots="2", checkout="other" if first_also else "shared")
            self.wait_for("started." + first_name)
            second = self.start(second_name, *second_args, "help", slots="2", checkout="shared" if first_also else "other")
            self.said(second, "checkout is already in use")
            self.assertFalse((self.dir / ("started." + second_name)).exists())
            self.release(first_name)
            first.communicate(timeout=20)
            output, _ = second.communicate(timeout=20)
            self.assertEqual(0, second.returncode, output)

    def test_two_slots_build_at_once_each_with_its_own_gradle_home(self):
        self.hold("first")
        self.hold("second")
        first = self.start("first", "help", slots="2")
        self.wait_for("started.first")
        second = self.start("second", "help", slots="2")
        self.wait_for("started.second")
        self.release("first")
        self.release("second")
        first.communicate(timeout=20)
        second.communicate(timeout=20)
        homes = {part for command in self.asked() for part in command.split() if part.startswith("GRADLE_USER_HOME=")}
        self.assertEqual(len(homes), 2, self.asked())

    def test_half_the_hosts_ram_limits_the_box_even_when_it_runs_alone(self):
        for i, (kib, request, limit) in enumerate((
            (32765976, None, "15999m"),  # A little under 32 GiB. Rounding first would allow 16 GiB.
            (64 * 2**20, "999999999", "32768m"),
            (64 * 2**20, "32", "32g"),
            (64 * 2**20, None, "16g"),
            (2**20, "1", "512m"),
        )):
            with self.subTest(kib=kib, request=request):
                self.meminfo.write_text(f"MemTotal: {kib} kB\n")
                box = self.start(str(i), "help", GRADLE_BOX_MEMORY=request)
                output, _ = box.communicate(timeout=20)
                self.assertEqual(box.returncode, 0, output)
                self.assertIn(f"--memory {limit} --memory-swap {limit}", self.asked()[-1])

    def mac_memory(self, gib):
        self.tool("sysctl", f'case "$2" in hw.memsize) echo {gib * 2**30};; kern.bootsessionuuid) echo mac-test;; *) exit 1;; esac\n')

    def test_a_capped_box_runs_alone_even_when_the_next_vm_is_larger(self):
        self.mac_memory(8)
        self.hold("first")
        env = dict(slots=None, GRADLE_BOX_MEMINFO=str(self.dir / "none"))
        first = self.start("first", "help", **env, FAKE_MACHINE="3865470566 3", GRADLE_BOX_MEMORY="16")
        self.wait_for("started.first")
        self.assertEqual((self.dir / "state" / "started" / str(first.pid)).read_text().strip(), "1")
        second = self.start("second", "help", **env, FAKE_MACHINE="4294967296 4", GRADLE_BOX_MEMORY="1")
        self.said(second, "waiting, 1 ahead of you")
        self.assertFalse((self.dir / "started.second").exists())
        self.release("first")
        for box in (first, second):
            output, _ = box.communicate(timeout=20)
            self.assertEqual(box.returncode, 0, output)
        self.assertTrue((self.dir / "started.second").exists())

    def test_a_large_podman_machine_still_reserves_half_the_macs_ram(self):
        self.tool("uname", "echo Darwin\n")
        self.mac_memory(8)
        box = self.start("mac", "help", GRADLE_BOX_MEMINFO=str(self.dir / "none"),
                         FAKE_MACHINE=f"{6 * 2**30} 4", GRADLE_BOX_MEMORY=None)
        output, _ = box.communicate(timeout=20)
        self.assertEqual(box.returncode, 0, output)
        self.assertIn("--memory 4096m --memory-swap 4096m", self.asked()[0])

    def test_invalid_memory_cannot_start_an_unlimited_box(self):
        for i, request in enumerate(("0", "-1", "1+1", "08", "1000000000", "99999999999999999999")):
            with self.subTest(request=request):
                box = self.start(str(i), "help", GRADLE_BOX_MEMORY=request)
                output, _ = box.communicate(timeout=20)
                self.assertNotEqual(box.returncode, 0, output)
                self.assertIn("GRADLE_BOX_MEMORY", output)
        self.assertEqual(self.asked(), [])

    def test_a_missing_ram_reading_stops_before_launch(self):
        self.meminfo.write_text("MemFree: 1000000 kB\n")
        box = self.start("unknown", "help")
        output, _ = box.communicate(timeout=20)
        self.assertNotEqual(box.returncode, 0, output)
        self.assertIn("memory budget", output)
        self.assertEqual(self.asked(), [])

    def test_asking_for_more_slots_than_fit_in_memory_still_waits(self):
        self.hold("first")
        first = self.start("first", "help", slots="2", GRADLE_BOX_MEMORY="100000")
        self.wait_for("started.first")
        second = self.start("second", "help", slots="2", GRADLE_BOX_MEMORY="100000")
        self.said(second, "waiting, 1 ahead of you")
        self.assertFalse((self.dir / "started.second").exists())
        self.release("first")
        first.communicate(timeout=20)
        second.communicate(timeout=20)
        self.assertTrue((self.dir / "started.second").exists())

    def test_builds_run_side_by_side_while_what_they_ask_for_fits(self):
        # Half of 64 GiB holds two 16 GiB builds. A third must wait even if another slot is free.
        for run in ("first", "second", "third"):
            self.hold(run)
        first = self.start("first", "help", slots=None, GRADLE_BOX_MEMORY="16")
        self.wait_for("started.first")
        second = self.start("second", "help", slots=None, GRADLE_BOX_MEMORY="16")
        self.wait_for("started.second")
        third = self.start("third", "help", slots=None, GRADLE_BOX_MEMORY="16")
        self.said(third, "waiting, 2 ahead of you")
        self.assertFalse((self.dir / "started.third").exists())
        self.release("first")
        first.communicate(timeout=20)
        self.wait_for("started.third")
        self.release("second")
        self.release("third")
        second.communicate(timeout=20)
        third.communicate(timeout=20)

    def test_a_small_build_waits_behind_a_big_one_that_asked_first(self):
        for run in ("first", "big", "small"):
            self.hold(run)
        first = self.start("first", "help", slots=None, GRADLE_BOX_MEMORY="24")
        self.wait_for("started.first")
        big = self.start("big", "help", slots=None, GRADLE_BOX_MEMORY="24")
        self.said(big, "waiting, 1 ahead of you")
        small = self.start("small", "help", slots=None, GRADLE_BOX_MEMORY="8")
        self.said(small, "waiting, 2 ahead of you")
        # It would fit beside the first, and then the big one would never get its turn.
        self.assertFalse((self.dir / "started.small").exists())
        self.assertFalse((self.dir / "started.big").exists())
        self.release("first")
        first.communicate(timeout=20)
        self.wait_for("started.big")
        self.wait_for("started.small")
        self.release("big")
        self.release("small")
        big.communicate(timeout=20)
        small.communicate(timeout=20)

    def test_a_build_asking_for_more_than_the_machine_has_runs_alone(self):
        box = self.start("a", "help", slots=None, GRADLE_BOX_MEMORY="100000")
        box.communicate(timeout=20)
        self.assertEqual(box.returncode, 0)
        self.assertTrue((self.dir / "started.a").exists())

    def test_a_build_gets_the_share_of_the_cpus_that_its_memory_is(self):
        # nproc can honour a container's CPU limit while os.cpu_count() counts the whole host.
        self.tool("nproc", "echo 12\n")
        half = self.start("half", "help", slots=None, GRADLE_BOX_MEMORY="16")
        half.communicate(timeout=20)
        whole = self.start("whole", "help", slots=None, GRADLE_BOX_MEMORY="32")
        whole.communicate(timeout=20)
        alone = self.start("alone", "help", slots="1", GRADLE_BOX_MEMORY="16")
        alone.communicate(timeout=20)
        asked = [command.split() for command in self.asked()]
        self.assertEqual([command[command.index("--cpus") + 1] for command in asked], ["6", "12", "12"])

    def test_a_ticket_from_an_older_script_counts_as_the_most_it_asks_for(self):
        # An empty memory ticket still counts as 16 GiB when its owner is running.
        queue = self.dir / "state" / "queue"
        queue.mkdir(parents=True)
        old = queue / f"1.{os.getpid()}"
        old.touch()
        started = self.dir / "state" / "started"
        started.mkdir()
        (started / str(os.getpid())).write_text("3\n")
        fits = self.start("fits", "help", slots=None, GRADLE_BOX_MEMORY="16")
        fits.communicate(timeout=20)
        self.assertTrue((self.dir / "started.fits").exists())
        waits = self.start("waits", "help", slots=None, GRADLE_BOX_MEMORY="17")
        self.said(waits, "waiting, 1 ahead of you")
        self.assertFalse((self.dir / "started.waits").exists())
        old.unlink()
        waits.communicate(timeout=20)
        self.assertTrue((self.dir / "started.waits").exists())

    def box_memory(self, waited_s, full=0, killed=0):
        """The box's cgroup as Linux tells it: how long some task in it waited on memory, and its memory events."""
        (self.cgroup / "memory.pressure").write_text(
            f"some avg10=0.00 avg60=0.00 avg300=0.00 total={waited_s * 1_000_000}\n"
            f"full avg10=0.00 avg60=0.00 avg300=0.00 total={waited_s * 500_000}\n")
        (self.cgroup / "memory.events").write_text(
            f"low 0\nhigh 0\nmax {full}\noom {killed}\noom_kill {killed}\noom_group_kill 0\n")

    def in_box(self, build, *args):
        """in-box.sh running a build that does `build` in the shell, with the box's cgroup in the test's folder."""
        return self.start_script(BOX.with_name("in-box.sh"), "sh", "-c", build, "build", *args,
                                 GRADLE_BOX_CGROUP=str(self.cgroup))

    def squeezed(self, waited_us, full):
        """A build that waits on memory for `waited_us` microseconds, at the box's limit `full` times, and exits 4."""
        return (f'printf "some avg10=40.00 avg60=0.00 avg300=0.00 total=%s\\n" {100_000_000 + waited_us} > "$1/memory.pressure"; '
                f'printf "low 0\\nhigh 0\\nmax {full}\\noom 0\\noom_kill 0\\n" > "$1/memory.events"; exit 4')

    def test_in_the_box_a_build_that_waited_at_the_limit_says_how_long_and_to_ask_for_more(self):
        self.box_memory(waited_s=100)
        box = self.in_box(self.squeezed(12_400_000, full=3021), str(self.cgroup))
        output, _ = box.communicate(timeout=20)
        self.assertEqual(4, box.returncode, output)
        self.assertIn("this build waited on memory for 12 s, at the box's limit 3021 times", output)
        self.assertIn("Ask for more with GRADLE_BOX_MEMORY", output)

    def test_in_the_box_a_build_that_waited_under_the_limit_points_at_the_machine(self):
        self.box_memory(waited_s=100)
        box = self.in_box(self.squeezed(12_400_000, full=0), str(self.cgroup))
        output, _ = box.communicate(timeout=20)
        self.assertEqual(4, box.returncode, output)
        self.assertIn("this build waited on memory for 12 s, under the box's limit, so the machine was short of memory", output)
        self.assertNotIn("GRADLE_BOX_MEMORY ", output)

    def test_in_the_box_a_wait_of_5_s_is_told_and_one_under_it_is_not(self):
        for waited_us, told in ((4_900_000, False), (5_000_000, True)):
            with self.subTest(waited_us=waited_us):
                self.box_memory(waited_s=100)
                box = self.in_box(self.squeezed(waited_us, full=1), str(self.cgroup))
                output, _ = box.communicate(timeout=20)
                self.assertEqual(4, box.returncode, output)
                self.assertEqual(told, "waited on memory for 5 s" in output, output)
                self.assertEqual(told, bool(output), output)

    def test_in_the_box_a_build_that_barely_waited_says_nothing(self):
        self.box_memory(waited_s=100)
        box = self.in_box("echo built")
        output, _ = box.communicate(timeout=20)
        self.assertEqual(0, box.returncode, output)
        self.assertEqual("built\n", output)

    def test_in_the_box_processes_killed_for_memory_are_told(self):
        self.box_memory(waited_s=0, full=40, killed=1)
        box = self.in_box("exit 137")
        output, _ = box.communicate(timeout=20)
        self.assertEqual(137, box.returncode, output)
        self.assertIn("the box ran out of memory and 1 processes in it were killed", output)

    def test_in_the_box_without_its_cgroup_the_build_runs_as_ever(self):
        box = self.in_box("echo built; exit 3")
        output, _ = box.communicate(timeout=20)
        self.assertEqual(3, box.returncode, output)
        self.assertEqual("built\n", output)

    def test_in_the_box_an_amd64_box_on_apple_silicon_says_when_it_runs_through_qemu(self):
        cpuinfo = self.dir / "cpuinfo"
        for processor, on_arm, told in (("VirtualApple", "1", False), ("Intel(R) Xeon(R)", "1", True), ("Intel(R) Xeon(R)", None, False)):
            with self.subTest(processor=processor, on_arm=on_arm):
                cpuinfo.write_text(f"processor\t: 0\nmodel name\t: {processor} @ 2.50GHz\n")
                extra = {"GRADLE_BOX_CPUINFO": str(cpuinfo), "GRADLE_BOX_CGROUP": str(self.cgroup)}
                if on_arm:
                    extra["GRADLE_BOX_AMD64_ON_ARM"] = on_arm
                box = self.start_script(BOX.with_name("in-box.sh"), "sh", "-c", "echo built; exit 3", **extra)
                output, _ = box.communicate(timeout=20)
                self.assertEqual(3, box.returncode, output)
                self.assertTrue(output.endswith("built\n"), output)
                self.assertEqual(told, "runs this amd64 box through qemu, about 4 times slower than through Rosetta" in output, output)
                self.assertEqual(told, "rosetta = true under [machine] in containers.conf" in output, output)

    def test_in_the_box_a_stop_reaches_the_build(self):
        self.box_memory(waited_s=0)
        # The build takes a moment to stop, and stops well: its own 0, not the stop's 143.
        box = self.in_box(f'trap \'touch "{self.dir}/stopped"; sleep 0.3; exit 0\' TERM; touch "{self.dir}/started"; '
                          'while :; do sleep 0.02; done')
        self.wait_for("started", box)
        box.terminate()
        output, _ = box.communicate(timeout=20)
        self.assertEqual(0, box.returncode, output)
        self.assertTrue((self.dir / "stopped").exists())

    def test_waits_to_start_while_the_machine_is_out_of_memory(self):
        self.stall(lately=40, total_s=0)
        box = self.start("a", "help")
        time.sleep(1.5)
        self.assertFalse((self.dir / "started.a").exists())
        self.stall(lately=0, total_s=0)
        output, _ = box.communicate(timeout=20)
        self.assertEqual(box.returncode, 0, output)
        self.assertEqual(output.count("waiting, the machine is out of memory, stalled 40% of the last 10 s"), 1, output)
        self.assertTrue((self.dir / "started.a").exists())

    def test_starts_at_once_with_some_memory_pressure_under_the_limit(self):
        self.stall(lately=10, total_s=0)
        box = self.start("a", "help")
        output, _ = box.communicate(timeout=20)
        self.assertEqual(box.returncode, 0, output)
        self.assertNotIn("waiting", output)

    def test_the_limit_on_memory_pressure_can_be_changed(self):
        self.stall(lately=10, total_s=0)
        box = self.start("a", "help", GRADLE_BOX_STALL_LIMIT="5")
        time.sleep(1.5)
        self.assertFalse((self.dir / "started.a").exists())
        self.stall(lately=0, total_s=0)
        output, _ = box.communicate(timeout=20)
        self.assertIn("stalled 10% of the last 10 s", output)

    def test_says_when_the_machine_ran_out_of_memory_during_the_build(self):
        self.stall(lately=0, total_s=100)
        self.hold("a")
        box = self.start("a", "help", FAKE_EXIT="1")
        self.wait_for("started.a")
        self.stall(lately=0, total_s=112)
        self.release("a")
        output, _ = box.communicate(timeout=20)
        self.assertEqual(box.returncode, 1, output)
        self.assertIn("gradle-box: the machine was out of memory for 12 s of this build.", output)

    def test_says_nothing_of_memory_when_the_build_barely_waited_on_it(self):
        self.stall(lately=0, total_s=100)
        self.hold("a")
        box = self.start("a", "help")
        self.wait_for("started.a")
        self.stall(lately=0, total_s=104)
        self.release("a")
        output, _ = box.communicate(timeout=20)
        self.assertNotIn("out of memory", output)

    def test_a_machine_that_does_not_tell_its_memory_pressure_builds_as_before(self):
        box = self.start("a", "help", GRADLE_BOX_PRESSURE=str(self.dir / "none"))
        output, _ = box.communicate(timeout=20)
        self.assertEqual(box.returncode, 0, output)
        self.assertNotIn("memory", output)

    def test_off_linux_the_box_gets_no_more_than_podmans_machine_has(self):
        self.mac_memory(64)
        box = self.start("a", "help", GRADLE_BOX_MEMINFO=str(self.dir / "none"), GRADLE_BOX_MEMORY="16", FAKE_MACHINE="3221225472 3")
        output, _ = box.communicate(timeout=20)
        self.assertEqual(box.returncode, 0, output)
        self.assertIn("limiting the build to 3072 MiB (requested 16 GiB)", output)
        command = self.asked()[0]
        self.assertIn("--cpus 3 ", command)
        self.assertIn("--memory 3072m --memory-swap 3072m", command)

    def test_off_linux_the_box_never_gets_more_than_a_machine_between_whole_gib(self):
        self.mac_memory(64)
        for run, machine, memory, limit in (("most", "3865470566 3", "16", 3686), ("least", "536870912 1", "1", 512)):
            box = self.start(run, "help", GRADLE_BOX_MEMINFO=str(self.dir / "none"), GRADLE_BOX_MEMORY=memory, FAKE_MACHINE=machine)
            output, _ = box.communicate(timeout=20)
            self.assertEqual(box.returncode, 0, output)
            self.assertIn(f"limiting the build to {limit} MiB", output)
            self.assertIn(f"--memory {limit}m --memory-swap {limit}m", self.asked()[-1])

    def test_off_linux_a_box_that_fits_podmans_machine_is_told_nothing(self):
        self.mac_memory(64)
        # The Mac's own count isn't the machine's.
        self.tool("nproc", "echo 99\n")
        box = self.start("a", "help", GRADLE_BOX_MEMINFO=str(self.dir / "none"), FAKE_MACHINE="17179869184 8")
        output, _ = box.communicate(timeout=20)
        self.assertEqual(box.returncode, 0, output)
        self.assertNotIn("machine", output)
        self.assertTrue((self.dir / "info").exists())
        self.assertIn("--cpus 8 ", self.asked()[0])
        self.assertIn("--memory 1g", self.asked()[0])

    def test_off_linux_says_so_when_podmans_machine_is_off(self):
        box = self.start("a", "help", GRADLE_BOX_MEMINFO=str(self.dir / "none"))
        output, _ = box.communicate(timeout=20)
        self.assertNotEqual(box.returncode, 0)
        self.assertIn("podman machine start", output)
        self.assertEqual(self.asked(), [])

    def test_on_linux_podman_is_not_asked_about_a_machine(self):
        box = self.start("a", "help")
        output, _ = box.communicate(timeout=20)
        self.assertEqual(box.returncode, 0, output)
        self.assertFalse((self.dir / "info").exists())

    def test_the_sdk_is_found_where_a_mac_keeps_it(self):
        sdk = self.home / "Library" / "Android" / "sdk"
        sdk.mkdir(parents=True)
        self.sdk.rmdir()
        box = self.start("a", "help", ANDROID_HOME=None)
        output, _ = box.communicate(timeout=20)
        self.assertEqual(box.returncode, 0, output)
        self.assertIn(f"-v {sdk}:{sdk}:ro", self.asked()[0])

    def test_apple_silicon_builds_and_runs_amd64_with_the_separate_linux_sdk(self):
        self.tool("uname", 'case "$1" in -s) echo Darwin;; -m) echo x86_64;; esac\n')
        self.tool("sysctl", 'case "$2" in hw.optional.arm64) echo 1;; kern.bootsessionuuid) echo mac-test;; *) exit 1;; esac\n')
        linux_sdk = self.dir / "Linux SDK"
        tool = linux_sdk / "build-tools" / "36.0.0" / "aapt2"
        tool.parent.mkdir(parents=True)
        tool.write_bytes(b"\x7fELF")
        box = self.start("a", "help", GRADLE_BOX_ANDROID_HOME=str(linux_sdk), FAKE_NO_IMAGE="1")
        output, _ = box.communicate(timeout=20)
        self.assertEqual(box.returncode, 0, output)
        image, run = self.asked()
        self.assertIn("build --platform linux/amd64", image)
        self.assertIn("--platform linux/amd64", run)
        self.assertIn(f"{self.image()}-amd64", image)
        self.assertIn(f"{self.image()}-amd64", run)
        self.assertIn(f"-v {linux_sdk}:{linux_sdk}:ro", run)
        self.assertIn(f"ANDROID_HOME={linux_sdk}", run)
        self.assertNotIn(f"-v {self.sdk}:", run)
        self.assertIn("-e GRADLE_BOX_AMD64_ON_ARM=1", run)
        self.assertIn("-e MALLOC_ARENA_MAX=2", run)
        self.assertIn("-e MALLOC_MMAP_THRESHOLD_=131072", run)
        self.assertIn("-e MALLOC_TRIM_THRESHOLD_=131072", run)
        name = run.split(" --name ")[1].split()[0]
        self.assertRegex(name, fr"^{self.box_prefix('mac-test')}{box.pid}-\w+_\d{{2}}_\d{{2}}\d{{4}}-[0-9a-f]{{32}}$")

    def intel_mac(self):
        self.tool("uname", 'case "$1" in -s) echo Darwin;; -m) echo x86_64;; esac\n')
        # An Intel Mac's sysctl knows no such name.
        self.tool("sysctl", 'test "$2" = kern.bootsessionuuid && echo mac-test\n')

    def test_an_intel_mac_runs_the_box_as_it_is_with_nothing_of_apple_silicons(self):
        self.intel_mac()
        box = self.start("a", "help", FAKE_NO_IMAGE="1")
        output, _ = box.communicate(timeout=20)
        self.assertEqual(box.returncode, 0, output)
        image, run = self.asked()
        for command in (image, run):
            self.assertNotIn("--platform", command)
            self.assertNotIn("-amd64", command)
        self.assertNotIn("GRADLE_BOX_AMD64_ON_ARM", run)
        self.assertNotIn("MALLOC_ARENA_MAX", run)
        self.assertNotIn("MALLOC_MMAP_THRESHOLD_", run)
        self.assertNotIn("MALLOC_TRIM_THRESHOLD_", run)

    def small_mac(self):
        self.tool("uname", "echo Darwin\n")
        self.tool("sysctl", 'case "$2" in hw.optional.arm64) echo 1;; hw.memsize) echo 34359738368;; kern.bootsessionuuid) echo mac-test;; esac\n')
        return dict(FAKE_GRADLEW=str(self.box_that_runs()), GRADLE_BOX_MEMINFO=str(self.dir / "none"),
                    FAKE_MACHINE=f"{7900 * 1024**2} 8", GRADLE_BOX_MEMORY="16")

    def test_small_mac_ci_uses_fresh_gradle_processes_in_one_box_then_runs_the_full_gate(self):
        env = self.small_mac()
        gradlew = Path(env["FAKE_GRADLEW"])
        gradlew.write_text('#!/bin/sh\necho "$PWD $*" >> "$FAKE_DIR/ran"\necho "${GRADLE_OPTS:-}" >> "$FAKE_DIR/gradle_opts"\nexit 0\n')
        build_jvm = "-Dorg.gradle.jvmargs=-Xmx2048m -XX:+UseSerialGC -XX:MaxHeapFreeRatio=20 -XX:MinHeapFreeRatio=10 -XX:ReservedCodeCacheSize=64m -Dfile.encoding=UTF-8"
        test_jvm = "-Dorg.gradle.jvmargs=-Xmx768m -XX:+UseSerialGC -XX:MaxHeapFreeRatio=20 -XX:MinHeapFreeRatio=10 -XX:-ShrinkHeapInSteps -XX:TrimNativeHeapInterval=5000 -XX:ReservedCodeCacheSize=48m -XX:TieredStopAtLevel=1 -Dfile.encoding=UTF-8"
        build_tasks = ("compileDebugKotlin", "compileDebugUnitTestKotlin",
                       "lintAnalyzeDebug", "lintAnalyzeDebugAndroidTest", "lintAnalyzeDebugUnitTest", "lintDebug",
                       "assembleDebug", "compileReleaseKotlin", "assembleRelease")
        test_tasks = ("testDebugUnitTest", "growthTests")
        for i, args in enumerate(((":app:ci",), ("--max-workers=2", ":app:ci", "--stacktrace"),
                                  (":app:ci", "--max-workers", "1"),
                                  ("--info", "--offline", "--no-daemon", "--build-cache", ":app:ci"),
                                  ("--no-build-cache", ":app:ci", "--console=plain"))):
            with self.subTest(args=args):
                if i:
                    env["GRADLE_BOX_MEMORY"] = "11"
                    env["FAKE_MACHINE"] = f"{16 * 1024**3} 8"
                box = self.start("small", *args, **env)
                output, _ = box.communicate(timeout=20)
                self.assertEqual(box.returncode, 0, output)
                self.assertIn("building :app:lintAnalyzeDebug separately", output)
                self.assertIn("building :app:testDebugUnitTest separately", output)
                self.assertEqual(len(self.asked()), i + 1)
                ran = (self.dir / "ran").read_text().splitlines()
                opts = (self.dir / "gradle_opts").read_text().splitlines()
                (self.dir / "ran").unlink()
                (self.dir / "gradle_opts").unlink()
                root = self.checkout("small")
                init = root / "scripts" / "gradle-box" / "small-mac-tests.init.gradle"
                self.assertTrue(init.is_file())
                tail = f"--no-watch-fs {' '.join(args)}"
                expected = [f"{root} --no-daemon {build_jvm} {tail.replace(':app:ci', f':app:{task}')}" for task in build_tasks]
                expected += [f"{root} --no-daemon --init-script {init} {test_jvm} {tail.replace(':app:ci', f':app:{task}')}" for task in test_tasks]
                expected.append(f"{root} --no-daemon --init-script {init} {test_jvm} {tail}")
                self.assertEqual(ran, expected)
                self.assertEqual(opts, ["-XX:+UseSerialGC -XX:TieredStopAtLevel=1 -XX:ReservedCodeCacheSize=32m"] * len(expected))

    def test_small_mac_ci_stops_on_failure_in_build_test_or_final_gate_and_still_builds_other_checkout(self):
        for stage, expected_count in ((":app:compileDebugKotlin", 1), (":app:testDebugUnitTest", 10), (":app:ci", 12)):
            with self.subTest(stage=stage):
                env = self.small_mac()
                first = self.checkout("small")
                other = self.checkout("other")
                gradlew = Path(env["FAKE_GRADLEW"])
                gradlew.write_text(
                    '#!/bin/sh\necho "$PWD $*" >> "$FAKE_DIR/ran"\n'
                    f'if [ "$PWD" = "{first}" ]; then for a in "$@"; do [ "$a" = "{stage}" ] && exit 3; done; fi\n'
                    'exit 0\n'
                )
                box = self.start("small", f"--also={other}", ":app:ci", **env)
                output, _ = box.communicate(timeout=20)
                self.assertEqual(box.returncode, 3, output)
                ran = (self.dir / "ran").read_text().splitlines()
                (self.dir / "ran").unlink()
                self.assertEqual(sum(line.startswith(str(first)) for line in ran), expected_count)
                self.assertEqual(sum(line.startswith(str(other)) for line in ran), 12)
                self.assertTrue(ran[-1].startswith(f"{other} --no-daemon --init-script {first}/scripts/gradle-box/small-mac-tests.init.gradle "), ran[-1])
                self.assertTrue(ran[-1].endswith(" --no-watch-fs :app:ci"), ran[-1])

    def test_the_box_leaves_other_gradle_commands_and_larger_machines_alone(self):
        env = self.small_mac()
        gradlew = Path(env["FAKE_GRADLEW"])
        gradlew.write_text('#!/bin/sh\necho "$PWD $*" >> "$FAKE_DIR/ran"\necho "${GRADLE_OPTS:-}" >> "$FAKE_DIR/gradle_opts"\nexit 0\n')
        for args in (("help",), (":app:ci", "anotherTask"), ("--dry-run", ":app:ci"),
                     ("--rerun-tasks", ":app:ci"), ("-Pvalue=a b", ":app:ci"),
                     ("-x", ":app:ci"), (":app:ci", "--continue"), (":app:ci", ":app:ci"),
                     ("--max-workers=0", ":app:ci"), (":app:ci", "--max-workers"),
                     ("--max-workers", "0", ":app:ci"), ("--max-workers", "-1", ":app:ci"),
                     ("--offline",), (":app:ci",)):
            with self.subTest(args=args):
                if args == (":app:ci",):
                    env["FAKE_MACHINE"] = f"{12 * 1024**3} 8"
                box = self.start("plain", *args, **env)
                output, _ = box.communicate(timeout=20)
                self.assertEqual(box.returncode, 0, output)
                self.assertEqual((self.dir / "ran").read_text().splitlines(),
                                 [f"{self.checkout('plain')} --no-daemon {' '.join(args)}"])
                self.assertEqual((self.dir / "gradle_opts").read_text().splitlines(), [""])
                (self.dir / "ran").unlink()
                (self.dir / "gradle_opts").unlink()

    def test_a_small_intel_mac_runs_ci_once(self):
        env = self.small_mac()
        self.mac_memory(8)
        box = self.start("intel", ":app:ci", **env)
        output, _ = box.communicate(timeout=20)
        self.assertEqual(box.returncode, 0, output)
        self.assertEqual((self.dir / "ran").read_text().splitlines(),
                         [f"{self.checkout('intel')} --no-daemon :app:ci"])

    def test_split_ci_does_not_build_in_the_wrong_folder_if_an_extra_checkout_disappears(self):
        env = self.small_mac()
        other = self.checkout("gone")
        gradlew = Path(env["FAKE_GRADLEW"])
        gradlew.write_text(f'#!/bin/sh\necho "$PWD" >> "$FAKE_DIR/ran"\n'
                           f'if [ -d "{other}" ]; then mv "{other}" "{other}.moved"; fi\n')
        box = self.start("first", f"--also={other}", ":app:ci", **env)
        output, _ = box.communicate(timeout=20)
        self.assertNotEqual(box.returncode, 0, output)
        self.assertIn(str(other), output)
        self.assertEqual((self.dir / "ran").read_text().splitlines(), [str(self.checkout("first"))] * 12)

    def test_small_mac_test_init_script_caps_test_workers_without_changing_growth_tests(self):
        script = (BOX.parent / "small-mac-tests.init.gradle").read_text()
        # A Test task's doFirst runs in the Gradle daemon before it forks a worker.
        guard = 'if (t.name != "growthTests") { t.doFirst { System.gc() }'
        _, found, remaining = " ".join(script.split()).partition(guard)
        self.assertEqual(found, guard)
        self.assertEqual(script.count("System.gc()"), 1)
        # The worker assignments and jvmArgs call must all precede the guard's closing brace.
        guarded, closing, _ = remaining.partition("}")
        self.assertEqual(closing, "}")
        for expected in (
            't.maxHeapSize = "1024m"',
            't.maxParallelForks = 1',
            't.forkEvery = 3L',
            '"-XX:+UseSerialGC"',
            '"-XX:MaxHeapFreeRatio=20"',
            '"-XX:MinHeapFreeRatio=10"',
            '"-XX:-ShrinkHeapInSteps"',
            '"-XX:TrimNativeHeapInterval=5000"',
            '"-XX:TieredStopAtLevel=1"',
            '"-XX:ReservedCodeCacheSize=64m"',
        ):
            self.assertIn(expected, guarded)
            self.assertEqual(script.count(expected), 1)

    def test_the_sdk_override_applies_when_each_checkout_names_a_host_sdk(self):
        roots = (self.checkout("a"), self.checkout("b"))
        properties = b"sdk.dir=/host/sdk\ncmake.dir=/host/cmake\n"
        for root in roots:
            (root / "local.properties").write_bytes(properties)
        box = self.start("a", f"--also={roots[1]}", "help", GRADLE_BOX_ANDROID_HOME=str(self.sdk))
        output, _ = box.communicate(timeout=20)
        self.assertEqual(box.returncode, 0, output)
        command = self.asked()[0]
        for root in roots:
            self.assertIn(f":{root}/local.properties:ro", command)
            self.assertEqual((root / "local.properties").read_bytes(), properties)
        self.assertEqual(list((self.dir / "state").glob("local-properties.*")), [])

    def test_a_missing_override_names_the_variable_that_selected_it(self):
        box = self.start("a", "help", GRADLE_BOX_ANDROID_HOME=str(self.dir / "missing"))
        output, _ = box.communicate(timeout=20)
        self.assertNotEqual(box.returncode, 0, output)
        self.assertIn("GRADLE_BOX_ANDROID_HOME", output)
        self.assertEqual(self.asked(), [])

    def test_the_mac_reports_a_native_sdk_before_starting_a_box(self):
        self.tool("uname", 'case "$1" in -s) echo Darwin;; -m) echo x86_64;; esac\n')
        self.tool("sysctl", 'test "$*" = "-n hw.optional.arm64" && echo 1\n')
        tool = self.sdk / "cmake" / "4.1.2" / "bin" / "cmake"
        tool.parent.mkdir(parents=True)
        tool.write_bytes(b"\xcf\xfa\xed\xfe")
        box = self.start("a", ":app:ci")
        output, _ = box.communicate(timeout=20)
        self.assertEqual(box.returncode, 1, output)
        self.assertIn("Linux Android SDK", output)
        self.assertIn("GRADLE_BOX_ANDROID_HOME", output)
        self.assertEqual(self.asked(), [])

    def test_a_second_build_waits_with_only_a_macs_tools(self):
        self.only_a_macs_tools()
        self.hold("first")
        first = self.start("first", "help")
        self.wait_for("started.first")
        second = self.start("second", "help")
        self.said(second, "waiting, 1 ahead of you")
        self.assertFalse((self.dir / "started.second").exists())
        self.release("first")
        output, _ = first.communicate(timeout=20)
        self.assertEqual(first.returncode, 0, output)
        output, _ = second.communicate(timeout=20)
        self.assertEqual(second.returncode, 0, output)
        self.assertTrue((self.dir / "started.second").exists())
        self.assertFalse((self.dir / "flock-asked").exists())

    def test_a_slot_another_holds_is_waited_for_with_only_a_macs_tools(self):
        import fcntl
        self.only_a_macs_tools()
        state = self.dir / "state"
        state.mkdir()
        # Held as a build holds it, with no ticket in the queue: only the lock keeps the next out.
        with (state / "slot-1.lock").open("w") as lock:
            fcntl.flock(lock, fcntl.LOCK_EX)
            box = self.start("a", "help")
            time.sleep(1.5)
            self.assertFalse((self.dir / "started.a").exists())
        output, _ = box.communicate(timeout=20)
        self.assertEqual(box.returncode, 0, output)
        self.assertTrue((self.dir / "started.a").exists())
        self.assertFalse((self.dir / "flock-asked").exists())

    def test_downloads_are_kept_and_read_with_only_a_macs_tools(self):
        self.only_a_macs_tools()
        box = self.start("a", "help", FAKE_DOWNLOADS="1")
        output, _ = box.communicate(timeout=20)
        self.assertEqual(box.returncode, 0, output)
        self.assertNotIn("illegal option", output)
        self.assertTrue((self.seed() / "modules-2" / "files-2.1" / "some.jar").exists())
        self.assertEqual([path.name for path in (self.dir / "state").glob("seed.*")], [])
        (self.dir / "state" / "gradle-1" / "wrapper" / "dists" / "gradle.zip").unlink()
        shutil.rmtree(self.dir / "state" / "gradle-1" / "wrapper")
        again = self.start("b", "help")
        output, _ = again.communicate(timeout=20)
        self.assertEqual(again.returncode, 0, output)
        self.assertNotIn("illegal option", output)
        self.assertTrue((self.dir / "state" / "gradle-1" / "wrapper" / "dists" / "gradle.zip").exists())
        self.assertFalse((self.dir / "state" / "gradle-1" / "wrapper" / "wrapper").exists())
        self.assertTrue((self.dir / "cp-shared").exists())

    def test_fewer_cpus_can_be_asked_for_never_more(self):
        box = self.start("fewer", "help", GRADLE_BOX_CPUS="0.5")
        box.communicate(timeout=20)
        more = self.start("more", "help", GRADLE_BOX_CPUS="100000")
        more.communicate(timeout=20)
        fewer_command, more_command = self.asked()
        self.assertIn("--cpus 0.5 ", fewer_command)
        self.assertNotIn("--cpus 100000 ", more_command)

    def test_a_memory_level_to_slow_down_at_is_set_only_when_asked(self):
        box = self.start("slowed", "help", GRADLE_BOX_MEMORY_HIGH="1.5")
        box.communicate(timeout=20)
        plain = self.start("plain", "help")
        plain.communicate(timeout=20)
        slowed_command, plain_command = self.asked()
        self.assertIn(f"--cgroup-conf memory.high={3 * 2**29}", slowed_command)
        self.assertNotIn("memory.high", plain_command)

    def test_a_build_that_died_holds_nobody_up(self):
        queue = self.dir / "state" / "queue"
        queue.mkdir(parents=True)
        dead = subprocess.Popen(["true"])
        dead.wait()
        (queue / f"1.{dead.pid}").touch()
        box = self.start("a", "help")
        output, _ = box.communicate(timeout=20)
        self.assertEqual(box.returncode, 0, output)
        self.assertNotIn("ahead of you", output)
        self.assertEqual(list(queue.iterdir()), [])

    def seed(self):
        return self.dir / "state" / "seed"

    def test_the_first_build_keeps_its_downloads_for_every_other_slot(self):
        box = self.start("a", "help", FAKE_DOWNLOADS="1")
        output, _ = box.communicate(timeout=20)
        self.assertEqual(box.returncode, 0, output)
        self.assertTrue((self.seed() / "modules-2" / "files-2.1" / "some.jar").exists())
        self.assertTrue((self.seed() / "wrapper" / "dists" / "gradle.zip").exists())
        # Gradle refuses a read-only cache with these in it.
        self.assertFalse((self.seed() / "modules-2" / "modules-2.lock").exists())
        self.assertFalse((self.seed() / "modules-2" / "gc.properties").exists())
        self.assertEqual([path.name for path in (self.dir / "state").glob("seed.*")], [])

    def test_a_failed_build_keeps_nothing(self):
        box = self.start("a", "help", FAKE_DOWNLOADS="1", FAKE_EXIT="1")
        box.communicate(timeout=20)
        self.assertFalse(self.seed().exists())

    def test_a_new_slot_reads_the_kept_downloads_and_downloads_nothing_again(self):
        (self.seed() / "modules-2").mkdir(parents=True)
        (self.seed() / "wrapper").mkdir()
        (self.seed() / "wrapper" / "gradle.zip").touch()
        box = self.start("a", "help")
        box.communicate(timeout=20)
        command = self.asked()[0]
        self.assertIn(f"-v {self.seed()}:{self.seed()}:ro", command)
        self.assertIn(f"GRADLE_RO_DEP_CACHE={self.seed()}", command)
        self.assertTrue((self.dir / "state" / "gradle-1" / "wrapper" / "gradle.zip").exists())

    def test_kept_downloads_stay_as_they_are_once_there(self):
        (self.seed() / "modules-2").mkdir(parents=True)
        box = self.start("a", "help", FAKE_DOWNLOADS="1")
        box.communicate(timeout=20)
        self.assertEqual(list((self.seed() / "modules-2").iterdir()), [])

    def test_does_not_create_a_seed_over_the_limit(self):
        box = self.start("a", "help", FAKE_DOWNLOADS="1", GRADLE_BOX_CACHE_BYTES="1")
        output, _ = box.communicate(timeout=20)
        self.assertEqual(box.returncode, 0, output)
        self.assertTrue((self.dir / "state" / "gradle-1" / "caches" / "modules-2").exists())
        self.assertFalse(self.seed().exists())

    def test_without_kept_downloads_there_is_nothing_to_read(self):
        box = self.start("a", "help")
        box.communicate(timeout=20)
        self.assertNotIn("GRADLE_RO_DEP_CACHE", self.asked()[0])

    def test_cleanup_removes_oldest_idle_home_only_when_over_limit(self):
        state = self.dir / "state"
        for slot, age in ((2, 100), (3, 200)):
            home = state / f"gradle-{slot}"
            home.mkdir(parents=True)
            (home / "data").write_bytes(b"x" * 1048576)
            os.utime(home, (age, age))
        (self.seed() / "modules-2").mkdir(parents=True)
        def allocated(path):
            return sum(p.lstat().st_blocks * 512 for p in path.rglob("*"))

        # Leave room for queue and lock metadata on filesystems with different block sizes.
        limit = allocated(state) - allocated(state / "gradle-2") // 2
        box = self.start("a", "help", GRADLE_BOX_CACHE_BYTES=str(limit))
        output, _ = box.communicate(timeout=20)
        self.assertEqual(box.returncode, 0, output)
        self.assertFalse((state / "gradle-2").exists())
        self.assertTrue((state / "gradle-3" / "data").exists())
        self.assertTrue(self.seed().exists())
        self.assertIn("gradle-2", output)

    def test_seed_and_old_style_locked_home_are_kept_until_all_slots_are_free(self):
        import fcntl
        state = self.dir / "state"
        home = state / "gradle-2"
        home.mkdir(parents=True)
        (home / "data").write_bytes(b"x" * 8192)
        (self.seed() / "modules-2").mkdir(parents=True)
        (self.seed() / "modules-2" / "data").write_bytes(b"x" * 8192)
        with (state / "slot-2.lock").open("w") as lock:
            fcntl.flock(lock, fcntl.LOCK_EX)
            box = self.start("first", "help", GRADLE_BOX_CACHE_BYTES="1")
            output, _ = box.communicate(timeout=20)
            self.assertEqual(box.returncode, 0, output)
            self.assertTrue((home / "data").exists())
            self.assertTrue((self.seed() / "modules-2" / "data").exists())
            self.assertIn("above", output)
        box = self.start("second", "help", GRADLE_BOX_CACHE_BYTES="1")
        output, _ = box.communicate(timeout=20)
        self.assertEqual(box.returncode, 0, output)
        self.assertFalse(home.exists())
        self.assertTrue((self.seed() / "modules-2" / "data").exists())
        self.assertIn("above", output)

    def test_cleanup_leaves_cache_under_limit(self):
        home = self.dir / "state" / "gradle-2"
        home.mkdir(parents=True)
        (home / "data").write_bytes(b"x" * 8192)
        box = self.start("a", "help", GRADLE_BOX_CACHE_BYTES="1000000")
        output, _ = box.communicate(timeout=20)
        self.assertEqual(box.returncode, 0, output)
        self.assertTrue((home / "data").exists())
        self.assertNotIn("deleted", output)

    def test_cleanup_never_removes_a_running_slots_home(self):
        self.hold("first")
        first = self.start("first", "help", slots="2")
        self.wait_for("started.first")
        home = self.dir / "state" / "gradle-1"
        (home / "data").write_bytes(b"x" * 8192)
        second = self.start("second", "help", slots="2", GRADLE_BOX_CACHE_BYTES="1")
        output, _ = second.communicate(timeout=20)
        self.assertEqual(second.returncode, 0, output)
        self.assertTrue((home / "data").exists())
        self.release("first")
        first.communicate(timeout=20)

    def test_stopping_it_stops_the_build(self):
        self.hold("first")
        first = self.start("first", "help")
        self.wait_for("started.first")
        pid = int(self.asked()[0].split(" ", 1)[0])
        first.terminate()
        first.communicate(timeout=20)
        with self.assertRaises(ProcessLookupError):
            os.kill(pid, 0)


    def box_scope(self, view=None):
        """The scope for this test's queue and process view, not any other build's."""
        if view is None:
            if sys.platform == "linux":
                boot = Path("/proc/sys/kernel/random/boot_id").read_text().strip()
                view = f"{boot}:{os.readlink('/proc/self/ns/pid')}"
            else:
                view = subprocess.check_output(["sysctl", "-n", "kern.bootsessionuuid"], text=True).strip()
        return hashlib.sha256(f"{view}:{os.getuid()}:{(self.dir / 'state').resolve()}".encode()).hexdigest()

    def box_prefix(self, view=None):
        return f"gradle-box-v2-{self.box_scope(view)}-"

    def box_names(self):
        args = [line.split() for line in self.asked()]
        return [parts[parts.index("--name") + 1] for parts in args]

    def removed(self):
        path = self.dir / "removed"
        return path.read_text().splitlines() if path.exists() else []

    def test_a_mac_without_ps_in_its_path_still_tracks_the_owner_when_ps_recovers(self):
        self.intel_mac()
        self.tool("ps", "exit 1\n")
        self.hold("a")
        first = self.start("a", "help", slots="2", FAKE_TRACK_BOXES="1")
        self.wait_for("started.a", first)
        self.assertIn("--label", self.asked()[0])
        name, = self.box_names()
        owner, = (self.dir / "state" / "owners").glob(f"*/*.{first.pid}")
        self.assertEqual(owner.read_text().splitlines()[0], name)
        (self.dir / "bin" / "ps").unlink()
        second = self.start("b", "help", slots="2", FAKE_TRACK_BOXES="1")
        output, _ = second.communicate(timeout=10)
        self.assertEqual(second.returncode, 0, output)
        self.assertEqual(self.removed(), [])
        self.assertTrue(owner.exists())
        self.release("a")
        output, _ = first.communicate(timeout=10)
        self.assertEqual(first.returncode, 0, output)
        self.assertFalse(owner.exists())

    def test_a_mac_without_any_process_start_time_never_submits_a_box(self):
        self.intel_mac()
        # Have both the ordinary lookup and the system lookup report no start time.
        env = self.dir / "unavailable"
        env.write_text("ps() { return 1; }\n")
        first = self.start("first", "help", BASH_ENV=str(env))
        output, _ = first.communicate(timeout=10)
        self.assertNotEqual(first.returncode, 0, output)
        self.assertIn("cannot read the launcher's start time", output)
        self.assertEqual(self.asked(), [])
        self.assertFalse(list((self.dir / "state" / "queue").glob("*")))
        second = self.start("second", "help")
        output, _ = second.communicate(timeout=10)
        self.assertEqual(second.returncode, 0, output)
        self.assertTrue((self.dir / "started.second").exists())

    def delayed_mac_request(self, during_removal=False, older=False):
        self.intel_mac()
        gradlew = self.box_that_runs()
        self.hold("launch")
        if during_removal:
            self.hold("removal")
        first = self.start("late", "help", FAKE_GRADLEW=str(gradlew))
        try:
            self.wait_for("received", first)
            # The entry script at this path may have changed by the time the remote request arrives.
            entry = self.checkout("late") / "scripts" / "gradle-box" / "in-box.sh"
            entry.write_text('#!/bin/bash\nexec "$@"\n')
            if older:
                # Older scripts can ignore owners when ps fails. Simulate a waiter that never saw this one.
                owner, = (self.dir / "state" / "owners").glob(f"*/*.{first.pid}")
                owner.unlink()
                self.tool("ps", "echo unknown\n")
            first.kill()
            first.wait(timeout=10)
            second = self.start("second", "help", FAKE_GRADLEW=str(gradlew))
            self.wait_for("removing" if during_removal else "ran", second)
            self.release("launch")
            self.wait_for("delivered")
            first.communicate(timeout=15)
        finally:
            for gate in ("launch", "removal"):
                (self.dir / f"hold.{gate}").unlink(missing_ok=True)
        output, _ = second.communicate(timeout=10)
        self.assertEqual(second.returncode, 0, output)
        self.assertEqual((self.dir / "ran").read_text().splitlines(), [f"{self.checkout('second')} --no-daemon help"])
        self.assertEqual((self.dir / "exit.late").read_text(), "125")
        self.assertFalse(list((self.dir / "state" / "gradle-1").glob(".gradle-box-*")))

    def test_a_mac_request_delivered_after_slot_reuse_cannot_run_gradle(self):
        self.delayed_mac_request()

    def test_a_mac_request_delivered_during_removal_cannot_run_gradle(self):
        self.delayed_mac_request(during_removal=True)

    def test_a_mac_request_an_older_waiter_never_swept_cannot_run_gradle(self):
        self.delayed_mac_request(older=True)

    def test_the_previous_owner_dies_between_a_waiters_sweep_and_its_slot_lock(self):
        self.intel_mac()
        self.slot_reused_after_exit(reap=True)

    @unittest.skipUnless(hasattr(os, "WNOWAIT"), "needs waitid to leave a zombie")
    def test_a_zombie_mac_launcher_does_not_keep_its_box_running_after_slot_reuse(self):
        self.intel_mac()
        self.slot_reused_after_exit(reap=False)

    @unittest.skipUnless(hasattr(os, "WNOWAIT") and Path("/proc/self/stat").exists(), "needs Linux procfs")
    def test_a_zombie_linux_launcher_does_not_keep_its_box_running_after_slot_reuse(self):
        self.slot_reused_after_exit(reap=False)

    def slot_reused_after_exit(self, reap):
        self.hold("late")
        self.hold("list.next")
        late = self.start("late", "help", slots="2", FAKE_TRACK_BOXES="1")
        try:
            self.wait_for("started.late", late)
            name, = self.box_names()
            other = self.start("next", "help", slots="2", FAKE_TRACK_BOXES="1", FAKE_LIST="fail")
            self.wait_for("listing.next", other)
            late.kill()
            if reap:
                late.wait(timeout=10)
            else:
                # The launcher has exited and closed its lock, but kill -0 still succeeds.
                os.waitid(os.P_PID, late.pid, os.WEXITED | os.WNOWAIT)
                os.kill(late.pid, 0)
            # The launcher's last sleep may still hold the file open briefly.
            import fcntl
            with (self.dir / "state" / "slot-1.lock").open() as lock:
                fcntl.flock(lock, fcntl.LOCK_EX)
            self.release("list.next")
            output, _ = other.communicate(timeout=10)
            self.assertEqual(other.returncode, 0, output)
            self.assertIn("GRADLE_USER_HOME=" + str(self.dir / "state" / "gradle-1"), self.asked()[1])
            self.assertFalse((self.dir / "boxes" / name).exists())
            self.assertEqual(self.removed(), [f"rm --force --time 0 --ignore {name}"])
        finally:
            self.release("late")
            late.communicate(timeout=10)

    def test_the_box_handles_term_after_approval_before_running_gradle(self):
        self.intel_mac()
        gradlew = self.box_that_runs()
        # Stop the shell inside the box just when it accepts its launcher's reply.
        env = self.dir / "cancel"
        # Bash 3.2 sets $0 to the command name only after reading BASH_ENV.
        env.write_text('rm() { if [[ $0 == gradle-box ]]; then kill -TERM "$$"; else command rm "$@"; fi; }\n')
        self.check_cancel_before_build(gradlew, env)

    def test_term_while_reading_initial_memory_pressure_prevents_gradle_from_starting(self):
        self.intel_mac()
        gradlew = self.box_that_runs()
        env = self.dir / "cancel"
        # A signal to the shell running in-box.sh, before it starts its child.
        env.write_text('awk() { if [[ $* == *memory.pressure* ]]; then kill -TERM "$$"; fi; command awk "$@"; }\n')
        self.check_cancel_before_build(gradlew, env)

    def check_cancel_before_build(self, gradlew, env):
        box = self.start("stop", "help", FAKE_GRADLEW=str(gradlew), BASH_ENV=str(env))
        output, _ = box.communicate(timeout=20)
        # A shell without the trap returns -15 here. As PID 1 it could ignore TERM altogether.
        self.assertEqual((self.dir / "exit.stop").read_text(), "143", output)
        self.assertEqual(box.returncode, 143, output)
        self.assertFalse((self.dir / "ran").exists())
        self.assertFalse(list((self.dir / "state" / "gradle-1").glob(".gradle-box-*")))

    def test_the_next_user_of_a_slot_clears_leftover_requests_after_a_forced_stop(self):
        home = self.dir / "state" / "gradle-1"
        home.mkdir(parents=True)
        for name in (".gradle-box-old.request", ".gradle-box-other.request.go", ".gradle-box-keep"):
            (home / name).touch()
        box = self.start("first", "help")
        output, _ = box.communicate(timeout=20)
        self.assertEqual(box.returncode, 0, output)
        self.assertEqual([path.name for path in home.glob(".gradle-box-*")], [".gradle-box-keep"])

    def test_hanging_up_while_a_mac_box_runs_stops_the_build_and_cleans_up(self):
        self.intel_mac()
        self.hold("late")
        late = self.start("late", "help", FAKE_TRACK_BOXES="1")
        try:
            self.wait_for("started.late", late)
            name, = self.box_names()
            late.send_signal(signal.SIGHUP)
            self.assertEqual(late.wait(timeout=10), 143)
            self.assertEqual(self.removed(), [f"rm --force --time 0 --ignore {name}"])
        finally:
            self.release("late")
            late.communicate(timeout=10)
        self.assertFalse((self.dir / "boxes" / name).exists())

    def test_cancelling_the_group_during_the_request_wait_still_cleans_up(self):
        self.intel_mac()
        # Deliver the signal to the shell, the client and the polling sleep together.
        env = self.dir / "sleeping"
        env.write_text('sleep() { if [[ $1 == 0.05 ]]; then touch "$FAKE_DIR/sleep.$FAKE_RUN"; command sleep 8; else command sleep "$@"; fi; }\n')
        for sig in (signal.SIGHUP, signal.SIGTERM, signal.SIGINT):
            run = str(int(sig))
            with self.subTest(signal=sig):
                self.hold(run)
                first = self.start(run, "help", owned_jobs=[], BASH_ENV=str(env), FAKE_TRACK_BOXES="1")
                try:
                    self.wait_for("started." + run, first)
                    self.wait_for("sleep." + run, first)
                    name = self.box_names()[-1]
                    os.killpg(first.pid, sig)
                    output, _ = first.communicate(timeout=15)
                    self.assertIn(f"rm --force --time 0 --ignore {name}", self.removed(), output)
                    self.assertFalse((self.dir / "boxes" / name).exists(), output)
                finally:
                    self.release(run)
                    self.stop(first)

    def test_failed_request_cleanup_preserves_the_client_failure_and_removes_the_box(self):
        rm = shlex.quote(shutil.which("rm"))
        self.tool("rm", 'case "$*" in *.request.go) test ! -f "$FAKE_DIR/asked" || exit 1;; esac\nexec ' + rm + ' "$@"\n')
        first = self.start("first", "help", FAKE_EXIT="125")
        output, _ = first.communicate(timeout=10)
        self.assertEqual(first.returncode, 125, output)
        name, = self.box_names()
        self.assertEqual(self.removed(), [f"rm --force --time 0 --ignore {name}"])
        self.assertIn("request files", output)

    def test_a_hung_up_terminal_cannot_prevent_removal_of_a_failed_box(self):
        # Disconnect stderr when request cleanup fails, after the client has exited.
        env = self.dir / "disconnect"
        env.write_text(
            'rm() {\n'
            '    if [[ $* == *.request.go && -f $FAKE_DIR/asked ]]; then\n'
            '        exec 2>&-\n'
            '        kill -HUP "$$"\n'
            '        return 1\n'
            '    fi\n'
            '    command rm "$@"\n'
            '}\n'
        )
        self.stall(lately=0, total_s=100)
        self.hold("failed")
        first = self.start("failed", "help", BASH_ENV=str(env), FAKE_EXIT="125")
        self.wait_for("started.failed", first)
        self.stall(lately=0, total_s=112)
        self.release("failed")
        output, _ = first.communicate(timeout=10)
        self.assertEqual(first.returncode, 125, output)
        name, = self.box_names()
        self.assertEqual(self.removed(), [f"rm --force --time 0 --ignore {name}"])

    def test_a_closed_log_pipe_cannot_stop_cleanup_or_mask_the_client_status(self):
        # Lose the log reader before all three warnings. A broken pipe sends SIGPIPE,
        # unlike a terminal that just returns an error when written to.
        rm = shlex.quote(shutil.which("rm"))
        self.tool("rm", 'case "$*" in *.request.go) test ! -f "$FAKE_DIR/asked" || exit 1;; esac\nexec ' + rm + ' "$@"\n')
        self.stall(lately=0, total_s=100)
        self.hold("failed")
        reader, writer = os.pipe()
        with os.fdopen(reader, "rb"), os.fdopen(writer, "wb") as log:
            client = self.start("failed", "help", stderr=log, FAKE_EXIT="125", FAKE_RM_FAIL="1")
            self.wait_for("started.failed", client)
        self.stall(lately=0, total_s=112)
        self.release("failed")
        output, _ = client.communicate(timeout=10)
        self.assertEqual(client.returncode, 125, output)
        name, = self.box_names()
        self.assertEqual(self.removed(), [f"rm --force --time 0 --ignore {name}"])
        owner, = (self.dir / "state" / "owners").glob(f"*/*.{client.pid}")
        self.assertEqual(owner.read_text().splitlines()[0], name)

    def test_failed_client_and_removal_leave_the_name_even_if_listing_fails(self):
        first = self.start("first", "help", FAKE_EXIT="125", FAKE_RM_FAIL="1")
        output, _ = first.communicate(timeout=10)
        self.assertEqual(first.returncode, 125, output)
        name, = self.box_names()
        stored = list((self.dir / "state" / "owners").glob(f"*/*.{first.pid}"))
        self.assertEqual(len(stored), 1)
        owner, = stored
        self.assertEqual(owner.read_text().splitlines()[0], name)
        other = self.start("other", "help", FAKE_LIST="fail")
        output, _ = other.communicate(timeout=10)
        self.assertEqual(other.returncode, 0, output)
        self.assertEqual(self.removed(), [f"rm --force --time 0 --ignore {name}"] * 2)
        self.assertFalse(owner.exists())

    def test_each_box_has_a_unique_name_and_never_replaces_another_box(self):
        self.hold("a")
        box = self.start("a", "help", slots="2")
        self.wait_for("started.a", box)
        other = self.start("b", "help", slots="2")
        output, _ = other.communicate(timeout=20)
        self.release("a")
        self.assertEqual(other.returncode, 0, output)
        output, _ = box.communicate(timeout=20)
        self.assertEqual(box.returncode, 0, output)
        a, b = self.box_names()
        for job, name in ((box, a), (other, b)):
            self.assertRegex(name, fr"^{self.box_prefix()}{job.pid}-[A-Za-z0-9_]+-[0-9a-f]{{32}}$")
        self.assertNotEqual(a.rsplit("-", 1)[1], b.rsplit("-", 1)[1])
        self.assertNotIn("--replace", "\n".join(self.asked()))

    def test_a_reused_pid_neither_protects_its_old_box_nor_holds_up_the_queue(self):
        state = self.dir / "state"
        (state / "queue").mkdir(parents=True)
        owners = state / "owners" / self.box_scope()
        owners.mkdir(parents=True)
        pid = os.getpid()
        ticket = f"1.{pid}"
        old = f"{self.box_prefix()}{pid}-0-{'a' * 32}"
        foreign = f"{self.box_prefix('foreign view')}{pid}-0-{'b' * 32}"
        (state / "queue" / ticket).write_text("1\n")
        (owners / ticket).write_text(old + "\n")
        elsewhere = state / "owners" / self.box_scope("foreign view")
        elsewhere.mkdir()
        (elsewhere / f"2.{pid}").write_text(foreign + "\n")
        box = self.start("a", "help")
        output, _ = box.communicate(timeout=5)
        self.assertEqual(box.returncode, 0, output)
        self.assertEqual(self.removed(), [f"rm --force --time 0 --ignore {old}"])
        self.assertFalse((state / "queue" / ticket).exists())
        self.assertFalse((owners / ticket).exists())
        self.assertTrue((elsewhere / f"2.{pid}").exists())

    def test_a_waiting_build_removes_the_box_even_if_an_older_checkout_took_its_ticket(self):
        self.hold("killed")
        killed = self.start("killed", "help", slots="2")
        self.wait_for("started.killed", killed)
        name, = self.box_names()
        ticket, = (self.dir / "state" / "queue").glob(f"*.{killed.pid}")
        # The first sweep has seen a live owner. An old waiter can now delete its ticket before
        # this script counts it, and the next build would fit in the other slot.
        self.hold("count")
        self.tool("head", '\n'.join([
            f'if [ "$3" = {shlex.quote(str(ticket))} ]; then',
            'touch "$FAKE_DIR/counting"',
            'while [ -e "$FAKE_DIR/hold.count" ]; do sleep 0.02; done',
            'fi',
            'exec ' + shlex.quote(shutil.which("head")) + ' "$@"',
        ]))
        second = self.start("second", "help", slots="2")
        try:
            self.wait_for("counting", second)
            self.assertEqual(self.removed(), [])
            killed.kill()
            killed.wait(timeout=20)
            ticket.unlink()
        finally:
            self.release("count")
            self.release("killed")
        killed.communicate(timeout=20)
        output, _ = second.communicate(timeout=20)
        self.assertEqual(second.returncode, 0, output)
        self.assertEqual(self.removed(), [f"rm --force --time 0 --ignore {name}"])

    def test_a_failed_or_hung_box_listing_does_not_stop_a_build(self):
        for listing in ("fail", "hang"):
            with self.subTest(listing=listing):
                jobs = []
                build = self.start(listing, "help", owned_jobs=jobs, FAKE_LIST=listing)
                try:
                    output, _ = build.communicate(timeout=5)
                except subprocess.TimeoutExpired:
                    self.fail("build did not get past its orphan listing within 5 s")
                finally:
                    if build.poll() is None:
                        os.killpg(build.pid, signal.SIGKILL)
                        build.communicate(timeout=5)
                self.assertEqual(build.returncode, 0, output)
                self.assertEqual(output.count("gradle-box: skipping the late box sweep"), 1, output)
                self.assertTrue((self.dir / f"started.{listing}").exists())

    @unittest.skipUnless(sys.platform == "linux", "Linux parent-death signal")
    def test_a_killed_launcher_cannot_create_a_box_after_a_waiter_takes_the_spare_slot(self):
        self.hold("launch.killed")
        self.hold("killed")
        self.hold("second")
        killed = self.start("killed", "help", slots="2", FAKE_TRACK_BOXES="1")
        try:
            self.wait_for("launching.killed", killed)
            name, = self.box_names()
            owner, = (self.dir / "state" / "owners" / self.box_scope()).glob(f"*.{killed.pid}")
            box = self.dir / "boxes" / name
            killed.kill()
            killed.wait(timeout=20)
            second = self.start("second", "help", slots="2", FAKE_TRACK_BOXES="1")
            self.wait_for("started.second", second)
            self.assertFalse(owner.exists())
            self.assertFalse(box.exists())

            self.release("launch.killed")
            try:
                killed.communicate(timeout=5)
            except subprocess.TimeoutExpired:
                self.fail(f"launch client still alive after 5 s, late box exists: {box.exists()}")
            self.assertFalse((self.dir / "started.killed").exists())
            self.assertFalse(box.exists())
        finally:
            for gate in ("launch.killed", "killed", "second"):
                (self.dir / f"hold.{gate}").unlink(missing_ok=True)

    @unittest.skipUnless(sys.platform == "linux", "Linux parent-death signal")
    def test_a_system_that_refuses_the_parent_death_signal_still_builds(self):
        # As a seccomp policy that denies prctl does: the call fails with EPERM.
        refused = "libc.prctl(PR_SET_PDEATHSIG, ctypes.c_ulong(signal.SIGKILL), 0, 0, 0) != 0"
        shim = (
            f"import sys; source = sys.argv.pop(1); "
            f"assert {refused!r} in source or 'PR_SET_PDEATHSIG' not in source; "
            f"exec(source.replace({refused!r}, 'ctypes.set_errno(1) is not None'))"
        )
        self.tool("python3", f'if [ "$1" = -c ]; then\n'
                  f'    shift\n    exec {shlex.quote(sys.executable)} -c {shlex.quote(shim)} "$@"\n'
                  f'fi\nexec {shlex.quote(sys.executable)} "$@"\n')
        build = self.start("a", "help")
        output, _ = build.communicate(timeout=20)
        self.assertEqual(build.returncode, 0, output)
        refusal = "gradle-box: Podman runs without a parent-death signal: Operation not permitted"
        self.assertEqual(output.count(refusal), 1, output)
        self.assertTrue((self.dir / "started.a").exists())

    @unittest.skipUnless(sys.platform == "linux", "Linux parent-death signal")
    def test_a_refused_parent_death_signal_still_starts_no_box_for_a_dead_shell(self):
        # The shell died before the launch line ran: its parent is no longer the shell.
        refused = "libc.prctl(PR_SET_PDEATHSIG, ctypes.c_ulong(signal.SIGKILL), 0, 0, 0) != 0"
        parent = "os.getppid() != int(sys.argv[1])"
        shim = (
            f"import sys; source = sys.argv.pop(1); "
            f"assert 'PR_SET_PDEATHSIG' not in source or ({refused!r} in source and {parent!r} in source); "
            f"exec(source.replace({refused!r}, 'ctypes.set_errno(1) is not None')"
            f".replace({parent!r}, 'True'))"
        )
        self.tool("python3", f'if [ "$1" = -c ]; then\n'
                  f'    shift\n    exec {shlex.quote(sys.executable)} -c {shlex.quote(shim)} "$@"\n'
                  f'fi\nexec {shlex.quote(sys.executable)} "$@"\n')
        build = self.start("a", "help")
        output, _ = build.communicate(timeout=20)
        self.assertNotEqual(build.returncode, 0, output)
        refusal = "gradle-box: Podman runs without a parent-death signal: Operation not permitted"
        self.assertEqual(output.count(refusal), 1, output)
        self.assertFalse((self.dir / "started.a").exists())
        self.assertEqual(self.box_names(), [])

    def test_reaps_a_box_created_after_the_dead_owners_record_was_removed(self):
        # A remote Podman service can still create a box after its local client dies.
        self.hold("killed")
        killed = self.start("killed", "help", FAKE_TRACK_BOXES="1")
        try:
            self.wait_for("started.killed", killed)
            name, = self.box_names()
            box = self.dir / "boxes" / name
            owner, = (self.dir / "state" / "owners" / self.box_scope()).glob(f"*.{killed.pid}")
            removal = f"rm --force --time 0 --ignore {name}"
            killed.kill()
            killed.wait(timeout=20)
            # The late box can put the machine under pressure. Reap it even if we can't start yet.
            self.stall(lately=20, total_s=0)
            second = self.start("second", "help", FAKE_TRACK_BOXES="1")
            self.said(second, "the machine is out of memory, stalled 20%")
            self.assertEqual(self.removed(), [removal])
            self.assertFalse(owner.exists())
            killed.communicate(timeout=5)

            box.write_text(f"io.github.astrovm.crosstune.gradle-box.scope={self.box_scope()}\n")
            deadline = time.monotonic() + 5
            while box.exists():
                self.assertLess(time.monotonic(), deadline, "the late box was not reaped within 5 s")
                time.sleep(0.02)
            self.assertIsNone(second.poll(), "the next build should still wait for memory")
            self.stall(lately=0, total_s=0)
            output, _ = second.communicate(timeout=20)
            self.assertEqual(second.returncode, 0, output)
            self.assertEqual(self.removed(), [removal, removal])
        finally:
            self.release("killed")

    @unittest.skipUnless(sys.platform == "linux", "Linux procfs PID namespaces")
    def test_a_mismatched_proc_view_still_builds_without_reaping(self):
        # In a procfs mounted from a parent namespace, NSpid lists both PID views.
        # Use equal numbers to exercise the case where comparing just the PID is not enough.
        proc_status = 'Path("/proc/self/status").read_text()'
        ancestor_status = 'f"NSpid:\\t{os.getpid()}\\t{os.getpid()}\\n"'
        shim = (
            f"import sys; source = sys.argv.pop(1).replace({proc_status!r}, {ancestor_status!r}); "
            "exec(source)"
        )
        self.tool("python3", f'if [ "$1" = -c ]; then\n'
                  f'    shift\n    exec {shlex.quote(sys.executable)} -c {shlex.quote(shim)} "$@"\n'
                  f'fi\nexec {shlex.quote(sys.executable)} "$@"\n')

        # A different start time in the mounted procfs does not prove the owner is dead.
        owners = self.dir / "state" / "owners" / self.box_scope()
        owners.mkdir(parents=True)
        owner = owners / f"1.{os.getpid()}"
        owner.write_text(f"{self.box_prefix()}{os.getpid()}-0-{'a' * 32}\n")
        build = self.start("a", "help")
        output, _ = build.communicate(timeout=5)
        self.assertEqual(build.returncode, 0, output)
        self.assertEqual(self.removed(), [], "a start time from the wrong procfs cannot prove the owner is dead")
        self.assertTrue(owner.exists())
        self.assertEqual(len(self.box_names()), 1)

    A_URI = "ssh://core@127.0.0.1:50001/run/user/501/podman/podman.sock"
    B_URI = "ssh://root@127.0.0.1:50001/run/podman/podman.sock"

    def connections(self, default="a", **uris):
        """Podman's connections, as `podman system connection list --format json` tells them."""
        uris = uris or {"a": self.A_URI, "b": self.B_URI}
        (self.dir / "connections.json").write_text(json.dumps([
            {"Name": name, "URI": uri, "Identity": "/keys/machine", "IsMachine": True, "Default": name == default,
             "ReadWrite": True} for name, uri in uris.items()]))

    def on_a_mac(self):
        """Podman in a machine of its own, as on a Mac: the variables for start()."""
        self.mac_memory(64)
        return {"GRADLE_BOX_MEMINFO": str(self.dir / "none"), "FAKE_MACHINE": f"{8 * 2**30} 4"}

    def removed_through(self):
        """Each removal as the connection, host and key it went through, then the box's name."""
        path = self.dir / "removed-through"
        return path.read_text().splitlines() if path.exists() else []

    def killed_through(self, connection, env, run="killed"):
        """Issue #1658: a build through `connection` whose launcher a SIGKILL ended, while its box goes on building."""
        self.hold(run)
        killed = self.start(run, "help", FAKE_TRACK_BOXES="1", CONTAINER_CONNECTION=connection, **env)
        self.wait_for(f"started.{run}", killed)
        name, = self.box_names()
        owner, = Path(env.get("GRADLE_BOX_DIR", self.dir / "state")).glob(f"owners/*/*.{killed.pid}")
        killed.kill()
        killed.wait(timeout=20)
        self.assertTrue((self.dir / "boxes" / name).exists(), "the box goes on building without its launcher")
        return name, owner

    def test_a_waiter_on_another_connection_removes_a_dead_builds_box_through_the_one_that_ran_it(self):
        env = self.on_a_mac()
        self.connections()
        # A box of something else in the same Podman, which only its own name could remove.
        (self.dir / "boxes").mkdir()
        (self.dir / "via").mkdir()
        (self.dir / "boxes" / "unrelated").write_text("label=someone else\n")
        (self.dir / "via" / "unrelated").write_text("a||\n")
        name, owner = self.killed_through("a", env)
        record = owner.read_text().splitlines()
        second = self.start("second", "help", FAKE_TRACK_BOXES="1", CONTAINER_CONNECTION="b", **env)
        output, _ = second.communicate(timeout=20)
        self.assertEqual(second.returncode, 0, output)
        # Through b, podman finds no such box, and --ignore calls that done: only a can say it's gone.
        self.assertEqual((self.dir / "boxes-at-start.second").read_text().split(), ["unrelated"])
        self.assertEqual(self.removed_through(), [f"a|| {name}"])
        self.assertEqual((self.dir / "run-via.second").read_text().strip(), "b||")
        self.assertFalse(owner.exists())
        self.assertEqual(record, [name, "connection=a", "host=", "sshkey=", f"uri={self.A_URI}"])

    def test_a_waiter_frees_nothing_while_the_connection_that_ran_the_box_cannot_remove_it(self):
        env = self.on_a_mac()
        self.connections()
        name, owner = self.killed_through("a", env)
        second = self.start("second", "help", FAKE_TRACK_BOXES="1", CONTAINER_CONNECTION="b", FAKE_RM_FAIL_VIA="a||",
                            **env)
        output, _ = second.communicate(timeout=20)
        self.assertEqual(second.returncode, 1, output)
        self.assertIn(f"gradle-box: cannot remove the orphaned box {name}\n", output)
        self.assertIn(f"gradle-box: the box ran through Podman at a. Start that machine, or delete {owner} once that "
                      "box is gone (Issue #1658).", output)
        self.assertFalse((self.dir / "started.second").exists())
        self.assertTrue(owner.exists())
        self.assertTrue((self.dir / "boxes" / name).exists())
        # Once a answers, the next build removes the box through it and runs.
        third = self.start("third", "help", FAKE_TRACK_BOXES="1", CONTAINER_CONNECTION="b", **env)
        output, _ = third.communicate(timeout=20)
        self.assertEqual(third.returncode, 0, output)
        self.assertEqual(self.removed_through(), [f"a|| {name}"] * 2)
        self.assertEqual((self.dir / "boxes-at-start.third").read_text().split(), [])

    def test_a_connection_that_now_leads_elsewhere_cannot_vouch_for_a_dead_builds_box(self):
        env = self.on_a_mac()
        for change, uris in (("moved", {"a": self.B_URI, "b": self.B_URI}), ("gone", {"b": self.B_URI})):
            with self.subTest(change=change):
                self.connections()
                for leftover in ("removed-through", "asked"):
                    (self.dir / leftover).unlink(missing_ok=True)
                name, owner = self.killed_through("a", {**env, "GRADLE_BOX_DIR": str(self.dir / "state" / change)},
                                                  run=f"killed-{change}")
                self.connections(default="b", **uris)
                second = self.start(f"second-{change}", "help", FAKE_TRACK_BOXES="1", CONTAINER_CONNECTION="b",
                                    GRADLE_BOX_DIR=str(self.dir / "state" / change), **env)
                output, _ = second.communicate(timeout=20)
                self.assertEqual(second.returncode, 1, output)
                self.assertIn(f"gradle-box: the box {name} ran through the Podman connection a, which is not at "
                              f"{self.A_URI} any more. Delete {owner} once that box is gone (Issue #1658).", output)
                self.assertEqual(self.removed_through(), [])
                self.assertFalse((self.dir / f"started.second-{change}").exists())
                self.assertTrue(owner.exists())
                self.assertTrue((self.dir / "boxes" / name).exists())
                # The box ends, and its orphaned client lets go of the killed launcher's output.
                self.release(f"killed-{change}")

    def test_a_build_keeps_the_default_connection_it_started_with(self):
        env = self.on_a_mac()
        self.connections(default="a")
        self.hold("first")
        first = self.start("first", "help", FAKE_EXIT="125", **env)
        self.wait_for("started.first", first)
        name, = self.box_names()
        owner, = (self.dir / "state" / "owners").glob(f"*/*.{first.pid}")
        self.assertEqual(owner.read_text().splitlines()[1:], ["connection=a", "host=", "sshkey=", f"uri={self.A_URI}"])
        # The default changes while it builds. Its box, and so its cleanup, stay with a.
        self.connections(default="b")
        self.release("first")
        output, _ = first.communicate(timeout=20)
        self.assertEqual(first.returncode, 125, output)
        self.assertEqual(self.removed_through(), [f"a|| {name}"])
        self.assertEqual((self.dir / "info-via").read_text().splitlines(), ["a||"])
        self.assertEqual((self.dir / "run-via.first").read_text().strip(), "a||")

    def test_switching_connections_between_builds_removes_nothing(self):
        env = self.on_a_mac()
        self.connections(default="b")
        for run, connection, via in (("a1", "a", "a||"), ("b1", None, "b||"), ("a2", "a", "a||"),
                                     ("far", None, "|ssh://far/run/podman.sock|")):
            far = {"CONTAINER_HOST": "ssh://far/run/podman.sock"} if run == "far" else {}
            box = self.start(run, "help", FAKE_TRACK_BOXES="1", CONTAINER_CONNECTION=connection, **far, **env)
            output, _ = box.communicate(timeout=20)
            self.assertEqual(box.returncode, 0, output)
            self.assertEqual((self.dir / f"run-via.{run}").read_text().strip(), via)
        self.assertEqual(self.removed(), [])
        self.assertEqual(list((self.dir / "state" / "owners").glob("*/*")), [])

    def test_a_connection_podman_does_not_know_starts_no_box(self):
        for listing, text in (("unknown", None), ("unreadable", "Error: no connections file\n"), ("none", "null\n"),
                              ("nameless", '[{"URI": "ssh://c"}]'), ("addressless", '[{"Name": "c"}]'),
                              ("null-entry", "[null]"), ("blank-address", '[{"Name": "c", "URI": " "}]'),
                              ("empty-address", '[{"Name": "c", "URI": ""}]'), ("null-address", '[{"Name": "c", "URI": null}]'),
                              ("multiline", json.dumps([{"Name": "c", "URI": self.A_URI + "\nhost=elsewhere"}]))):
            with self.subTest(listing=listing):
                if text is None:
                    self.connections()
                else:
                    (self.dir / "connections.json").write_text(text)
                box = self.start(listing, "help", CONTAINER_CONNECTION="c")
                output, _ = box.communicate(timeout=20)
                self.assertEqual(box.returncode, 1, output)
                self.assertEqual(output, "gradle-box: podman has no connection named c\n")
                self.assertEqual(self.asked(), [])

    def test_an_unreadable_default_cannot_leave_a_build_without_a_connection_record(self):
        env = self.on_a_mac()
        for name, listing in (("failed", None), ("garbled", "Error: unavailable"), ("wrong", "{}"),
                              ("ambiguous", '[{"Default": true, "Name": "a"}, {"Default": true, "Name": "b"}]'),
                              ("missing-name", '[{"Default": true}]'), ("empty-name", '[{"Default": true, "Name": ""}]')):
            with self.subTest(name=name):
                if listing is not None:
                    (self.dir / "connections.json").write_text(listing)
                box = self.start(name, "help", FAKE_CONNECTION_ERROR="1" if listing is None else "0", **env)
                output, _ = box.communicate(timeout=20)
                self.assertEqual(box.returncode, 1, output)
                self.assertIn("cannot read the default Podman connection", output)
                self.assertFalse((self.dir / f"started.{name}").exists())

    def test_off_linux_with_no_default_connection_the_box_goes_where_podman_sends_it(self):
        env = self.on_a_mac()
        self.connections(default=None)
        box = self.start("a", "help", **env)
        output, _ = box.communicate(timeout=20)
        self.assertEqual(box.returncode, 0, output)
        self.assertEqual((self.dir / "run-via.a").read_text().strip(), "||")

    def test_on_linux_a_build_asks_podman_of_no_connection_and_keeps_the_variables_it_ran_with(self):
        self.hold("a")
        box = self.start("a", "help", CONTAINER_HOST="ssh://far/run/podman.sock", CONTAINER_SSHKEY="/keys/far")
        self.wait_for("started.a", box)
        owner, = (self.dir / "state" / "owners").glob(f"*/*.{box.pid}")
        self.assertEqual(owner.read_text().splitlines()[1:],
                         ["connection=", "host=ssh://far/run/podman.sock", "sshkey=/keys/far", "uri="])
        self.release("a")
        output, _ = box.communicate(timeout=20)
        self.assertEqual(box.returncode, 0, output)
        # Linux's own podman takes no connection unless asked, so none is pinned, even with a default.
        self.connections()
        local = self.start("local", "help")
        output, _ = local.communicate(timeout=20)
        self.assertEqual(local.returncode, 0, output)
        self.assertEqual((self.dir / "run-via.local").read_text().strip(), "||")
        self.assertFalse((self.dir / "system").exists())

    def test_a_dead_builds_box_is_removed_through_the_podman_variables_it_ran_with(self):
        state = self.dir / "state"
        (state / "queue").mkdir(parents=True)
        owners = state / "owners" / self.box_scope()
        owners.mkdir(parents=True)
        pid = os.getpid()
        names = {}
        for order, record in enumerate((
                # Read by name, in any order.
                ["sshkey=/keys/far", "host=ssh://far/run/podman.sock", "connection="],
                ["connection=", "host=", "sshkey=", "uri="],
                # From an older script, which named only its box.
                []), start=1):
            names[order] = f"{self.box_prefix()}{pid}-0-{str(order) * 32}"
            (state / "queue" / f"{order}.{pid}").write_text("1\n")
            (owners / f"{order}.{pid}").write_text("\n".join([names[order], *record]) + "\n")
        self.connections()
        box = self.start("a", "help", CONTAINER_CONNECTION="b", CONTAINER_HOST="ssh://near/run/podman.sock",
                         CONTAINER_SSHKEY="/keys/near")
        output, _ = box.communicate(timeout=20)
        self.assertEqual(box.returncode, 0, output)
        near = "b|ssh://near/run/podman.sock|/keys/near"
        self.assertEqual(self.removed_through(), [
            f"|ssh://far/run/podman.sock|/keys/far {names[1]}",
            f"|| {names[2]}",
            f"{near} {names[3]}",
        ])
        self.assertEqual(list(owners.glob("*")), [])
        self.assertEqual((self.dir / "run-via.a").read_text().strip(), near)

    def test_a_failed_removal_names_the_podman_its_box_ran_through(self):
        pid = os.getpid()
        for kind, record, via, where in (
                ("far", ["host=ssh://far/run/podman.sock", "sshkey=/keys/far", "connection="],
                 "|ssh://far/run/podman.sock|/keys/far", "ssh://far/run/podman.sock"),
                ("local", ["connection=", "host=", "sshkey=", "uri="], "||", "its default")):
            with self.subTest(kind=kind):
                state = self.dir / "state"
                (state / "queue").mkdir(parents=True)
                owners = state / "owners" / self.box_scope()
                owners.mkdir(parents=True)
                (state / "queue" / f"1.{pid}").write_text("1\n")
                owner = owners / f"1.{pid}"
                owner.write_text("\n".join([f"{self.box_prefix()}{pid}-0-{'a' * 32}", *record]) + "\n")
                box = self.start(kind, "help", CONTAINER_HOST="ssh://near/run/podman.sock", FAKE_RM_FAIL_VIA=via)
                output, _ = box.communicate(timeout=20)
                self.assertEqual(box.returncode, 1, output)
                self.assertIn(f"gradle-box: the box ran through Podman at {where}. Start that machine, or delete {owner} "
                              "once that box is gone (Issue #1658).", output)
                self.assertTrue(owner.exists())
                self.assertFalse((self.dir / f"started.{kind}").exists())
                shutil.rmtree(state)

    def killed_then_another(self, slots):
        """Issue #1408 in a real podman: a script killed with SIGKILL runs no trap, so its box goes on building.

        Returns the box's name, the test boxes running when the next build started, and any test boxes left.
        """
        podman = shutil.which("podman")
        if podman is None or sys.platform != "linux":
            self.skipTest("needs podman on Linux")
        # A box with only a shell and sleep in it, for the build's image, which is big and not needed here.
        rootfs = self.dir / "rootfs"
        for tool in (shutil.which("sh"), shutil.which("sleep")):
            libraries = subprocess.run(["ldd", tool], capture_output=True, text=True, check=True).stdout
            for path in [tool, *(word for word in libraries.split() if word.startswith("/"))]:
                (rootfs / path.lstrip("/")).parent.mkdir(parents=True, exist_ok=True)
                shutil.copy(path, rootfs / path.lstrip("/"))
        running = self.dir / "running"
        prefix = self.box_prefix()
        name_filter = f"name=^{prefix}"
        label_filter = f"label=io.github.astrovm.crosstune.gradle-box.scope={self.box_scope()}"
        (self.dir / "bin" / "podman").write_text(f"""#!{sys.executable}
import os, subprocess, sys
args = sys.argv[1:]
os.environ["HOME"] = os.environ["PODMAN_HOME"]
if args[:2] == ["image", "exists"]:
    sys.exit(0)
if args[0] == "run":
    if not args[args.index("--name") + 1].startswith({prefix!r}):
        sys.exit("not this test's container name")
    at = next(i for i, arg in enumerate(args) if arg.startswith("localhost/crosstune-gradle-box:"))
    root = args[args.index("-w") + 1]
    # The build that comes first ignores a stop, as a build that takes long to stop, and beats while it runs.
    if os.environ["FAKE_RUN"] == "killed":
        work = 'trap "" TERM; while :; do echo beat >> "$1/beat"; sleep 0.1; done'
    else:
        with open({str(running)!r}, "w") as names:
            subprocess.run([{podman!r}, "ps", "--filter", {name_filter!r}, "--format", "{{{{.Names}}}}"],
                           stdout=names, check=True)
        work = "exit 0"
    args = [*args[:at], "--rootfs", {str(rootfs)!r}, "sh", "-c", work, "sh", root]
elif args[0] == "ps":
    if args != ["ps", "--all", "--filter", {label_filter!r}, "--filter", {name_filter!r}, "--format", "{{{{.Names}}}}"]:
        sys.exit("not a listing scoped to this test's containers")
elif args[:5] != ["rm", "--force", "--time", "0", "--ignore"] or len(args) != 6 or not args[5].startswith({prefix!r}):
    sys.exit("not an operation on this test's containers")
os.execv({podman!r}, [{podman!r}, *args])
""")

        def boxes(*options):
            names = subprocess.run([podman, "ps", "--filter", name_filter, "--format", "{{.Names}}", *options],
                                   capture_output=True, text=True, check=True).stdout.split()
            self.assertTrue(all(name.startswith(prefix) for name in names), names)
            return names

        jobs = []

        def clean_up():
            # The test's box ignores TERM. Stop its launchers and remove only containers in this test's scope.
            for job in jobs:
                if job.poll() is None:
                    with contextlib.suppress(ProcessLookupError):
                        os.killpg(job.pid, signal.SIGKILL)
            for name in boxes("--all"):
                subprocess.run([podman, "rm", "--force", "--time", "0", "--ignore", name], check=True)
            for job in jobs:
                job.communicate(timeout=20)

        self.addCleanup(clean_up)

        env = {"PODMAN_HOME": os.environ.get("HOME"), "XDG_RUNTIME_DIR": os.environ.get("XDG_RUNTIME_DIR")}
        self.assertEqual([], boxes("--all"))
        killed = self.start("killed", "help", slots=slots, owned_jobs=jobs, **env)
        beat = self.checkout("killed") / "beat"
        deadline = time.monotonic() + 60
        while not beat.exists():
            self.assertIsNone(killed.poll(), "the box never started")
            self.assertLess(time.monotonic(), deadline, "the box never started")
            time.sleep(0.1)
        [box] = boxes()
        self.assertEqual([box], boxes("--all", "--filter", label_filter))
        killed.kill()
        killed.wait(timeout=20)
        beats = len(beat.read_text().splitlines())
        time.sleep(1)
        self.assertGreater(len(beat.read_text().splitlines()), beats, "the box stopped with its script")
        if slots == "1":
            # An older checkout can clear the ticket before this waiter gets to it.
            ticket, = (self.dir / "state" / "queue").glob(f"*.{killed.pid}")
            ticket.unlink()
        second = self.start("second", "help", slots=slots, owned_jobs=jobs, **env)
        output, _ = second.communicate(timeout=60)
        self.assertEqual(second.returncode, 0, output)
        beats = len(beat.read_text().splitlines())
        time.sleep(0.5)
        self.assertEqual(len(beat.read_text().splitlines()), beats, "the box still beats")
        return box, running.read_text().split(), boxes("--all")

    def test_the_next_build_removes_the_box_of_one_killed_with_sigkill(self):
        box, running, left = self.killed_then_another(slots="2")
        # Gone before the next build started, so the line never ran it beside a box it no longer counted.
        self.assertNotIn(box, running)
        self.assertEqual([], left)

    def test_the_next_build_takes_the_slot_a_build_killed_with_sigkill_held(self):
        # The orphaned podman holds the slot's lock, so with one slot the next build waited for good.
        box, running, left = self.killed_then_another(slots="1")
        self.assertNotIn(box, running)
        self.assertEqual([], left)

if __name__ == "__main__":
    unittest.main()
