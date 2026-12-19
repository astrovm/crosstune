"""Test the production JNI bridge with deterministic decoder outcomes, without a model."""
import os
import resource
import shutil
import subprocess
import sys
import tempfile
import unittest
from pathlib import Path

ROOT = Path(__file__).resolve().parents[2]
JNI = ROOT / "scripts/syncreplay/jni"


class NativeWhisperTest(unittest.TestCase):
    @classmethod
    def setUpClass(cls):
        cls.temp = tempfile.TemporaryDirectory()
        cls.addClassCleanup(cls.temp.cleanup)
        cls.out = Path(cls.temp.name)
        java_home = os.environ.get("JAVA_HOME")
        if java_home is None and sys.platform == "darwin":
            java_home = subprocess.check_output(["/usr/libexec/java_home"], text=True).strip()
        if java_home is None:
            javac = shutil.which("javac")
            if javac is None:
                raise RuntimeError("The native Whisper test needs a JDK with javac")
            java_home = Path(javac).resolve().parent.parent
        jdk = Path(java_home)
        compiler = shutil.which("g++")
        if compiler is None:
            raise RuntimeError("The native Whisper test needs a C++ compiler")
        subprocess.run([str(jdk / "bin/javac"), "-d", str(cls.out), str(JNI / "com/astrovm/crosstune/NativeWhisper.java")], check=True)
        platform_include = "darwin" if sys.platform == "darwin" else "linux"
        link = ["-dynamiclib"] if sys.platform == "darwin" else ["-shared", "-Wl,--no-undefined"]
        extension = ".dylib" if sys.platform == "darwin" else ".so"
        cls.lib = cls.out / f"libwhisper_test{extension}"
        subprocess.run([
            compiler, "-std=c++17", "-fPIC", *link,
            "-I" + str(jdk / "include"), "-I" + str(jdk / "include" / platform_include),
            "-I" + str(ROOT / "third_party/whisper.cpp/include"),
            "-I" + str(ROOT / "third_party/whisper.cpp/ggml/include"),
            str(ROOT / "app/src/main/cpp/sungwords.cpp"), str(JNI / "fake_whisper.cpp"),
            "-o", str(cls.lib),
        ], check=True)
        cls.java = str(jdk / "bin/java")

    def run_outcome(self, outcome):
        def no_core_dump():
            resource.setrlimit(resource.RLIMIT_CORE, (0, 0))

        subprocess.run([self.java, "-Xcheck:jni", "--enable-native-access=ALL-UNNAMED", "-cp", str(self.out),
                        "com.astrovm.crosstune.NativeWhisper", str(self.lib), str(outcome)],
                       cwd=self.out, preexec_fn=no_core_dump, check=True)

    def test_failure_returns_null(self):
        self.run_outcome(-1)

    def test_positive_failure_returns_null(self):
        self.run_outcome(2)

    def test_silence_returns_empty_array(self):
        self.run_outcome(0)

    def test_words_return_bytes(self):
        self.run_outcome(1)

    def test_forced_scores_use_the_encoded_sound(self):
        self.run_outcome("scores")

    def test_queued_audio_scores_without_a_transcription(self):
        self.run_outcome("scores-queued")

    def test_failed_queued_audio_does_not_score_an_old_window(self):
        for outcome in ("encode-error-44", "encode-error-45"):
            with self.subTest(outcome=outcome):
                self.run_outcome(outcome)

    def test_english_transcription_keeps_the_start_of_the_window(self):
        self.run_outcome("scores-en")

    def test_auto_language_transcription_keeps_the_start_of_the_window(self):
        self.run_outcome("scores-auto")

    def test_snapshot_allocation_failure_never_scores_the_tail(self):
        self.run_outcome("scores-snapshot-failure")

    def test_decoder_allocation_failure_returns_no_scores(self):
        self.run_outcome("allocation-during-score")

    def test_forced_alignment_returns_line_spans_and_guards_errors(self):
        self.run_outcome("align")
