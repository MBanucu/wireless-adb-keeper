"""The bootstrap build is the shared tool, vendored and pinned.

``build.sh`` used to carry its own aapt/javac/d8/package/sign pipeline. That
pipeline now lives in termux-apkbuild, so this checks the two things a copy
makes easy to get wrong: that the vendored files are exactly the pinned release,
and that no build step grew back into ``build.sh``. The APK contract itself
(output name, versionCode, minSdk) is checked by building on CI.
"""

from __future__ import annotations

import hashlib
import re
import subprocess
import unittest
import zipfile
from pathlib import Path

ROOT = Path(__file__).resolve().parents[1]
VENDOR = ROOT / "third_party" / "termux-apkbuild"
SCRIPT = ROOT / "build.sh"
MANIFEST = ROOT / "AndroidManifest.xml"
WORKFLOW = ROOT / ".github" / "workflows" / "build.yml"


class VendoredToolTests(unittest.TestCase):
    def test_the_copy_reports_the_version_it_records(self):
        version = (VENDOR / "VERSION").read_text(encoding="utf-8").strip()
        self.assertTrue(version.startswith("termux-apkbuild "), version)
        reported = subprocess.run(
            [str(VENDOR / "bin" / "apkbuild"), "version"],
            capture_output=True, text=True, check=True).stdout.strip()
        self.assertEqual("apkbuild " + version.split()[-1], reported)

    def test_the_library_carries_the_same_version(self):
        version = (VENDOR / "VERSION").read_text(encoding="utf-8").strip()
        library = (VENDOR / "lib" / "apkbuild.sh").read_text(encoding="utf-8")
        match = re.search(r"(?m)^APKBUILD_VERSION=(\S+)$", library)
        self.assertIsNotNone(match, "APKBUILD_VERSION is gone from the library")
        self.assertEqual("termux-apkbuild " + match.group(1), version)

    def test_the_checksums_match_the_two_files(self):
        sums = (VENDOR / "SHA256SUMS").read_text(encoding="utf-8").splitlines()
        self.assertEqual(2, len(sums), sums)
        for line in sums:
            digest, name = line.split()
            path = VENDOR / name
            self.assertTrue(path.is_file(), f"{name} is missing")
            self.assertEqual(digest,
                             hashlib.sha256(path.read_bytes()).hexdigest(),
                             f"{name} does not match its checksum")

    def test_the_copy_is_the_tag_and_not_a_local_edit(self):
        # A consumer must be able to restore the release: the two files are
        # byte-identical to what `apkbuild-vendor` writes from the tag, and the
        # only extra files are the pin records.
        present = sorted(path.relative_to(VENDOR).as_posix()
                         for path in VENDOR.rglob("*") if path.is_file())
        self.assertEqual(["SHA256SUMS", "VERSION", "bin/apkbuild",
                          "lib/apkbuild.sh"], present)


class VendoredAatTests(unittest.TestCase):
    """The Diag journal's TerminalView is one published artifact, pinned twice.

    Gradle resolves the AAR from Maven Central; build.sh has no resolution, so
    it reads the byte-identical classes.jar from third_party/aat-libs. These
    checks keep the version, the bytes and the wiring together.
    """

    VENDOR = ROOT / "third_party" / "aat-libs"
    CATALOG = ROOT / "gradle" / "libs.versions.toml"
    ACTIVITY = ROOT / "src" / "io" / "github" / "mbanucu" / "wirelessadbkeeper" / "MainActivity.java"

    def test_the_catalog_pins_the_same_release(self):
        version = (self.VENDOR / "VERSION").read_text(encoding="utf-8").strip()
        self.assertEqual("0.3.0", version)
        catalog = self.CATALOG.read_text(encoding="utf-8")
        self.assertIn(
            f'android-accessible-terminal = "{version}"', catalog)
        self.assertIn(
            'module = "io.github.mbanucu:android-accessible-terminal"', catalog)

    def test_the_classes_jar_is_the_published_entry(self):
        version = (self.VENDOR / "VERSION").read_text(encoding="utf-8").strip()
        classes = self.VENDOR / f"android-accessible-terminal-{version}-classes.jar"
        self.assertTrue(classes.is_file())
        sums = (self.VENDOR / "SHA256SUMS").read_text(encoding="utf-8").splitlines()
        self.assertEqual(1, len(sums), sums)
        digest, name = sums[0].split()
        self.assertEqual(classes.name, name)
        self.assertEqual(digest, hashlib.sha256(classes.read_bytes()).hexdigest())
        # The AAR itself is the published 0.3.0 artifact; the vendored file is
        # its classes.jar entry, not a rebuilt or shaded jar. The AAR digest is
        # the same one gradle/verification-metadata.xml carries.
        metadata = (ROOT / "gradle" / "verification-metadata.xml").read_text(encoding="utf-8")
        self.assertIn(
            "8ae54590a8b2ad6b45ec1fcfd124d6915e72215762380a745c6627806455621a",
            metadata)
        with zipfile.ZipFile(classes) as jar:
            self.assertIn(
                "io/github/mbanucu/terminal/TerminalView.class", jar.namelist())
            self.assertFalse(
                any(name.startswith("android/") or name.startswith("androidx/")
                    for name in jar.namelist()))

    def test_bootstrap_unpacks_and_dexes_the_pin(self):
        script = SCRIPT.read_text(encoding="utf-8")
        self.assertIn("third_party/aat-libs", script)
        self.assertIn('jar xf "$aat_classes"', script)
        self.assertIn('--include "$vendor_bundle"', script)
        self.assertIn("--release 8", script)

    def test_the_activity_uses_read_only_terminal_views(self):
        activity = self.ACTIVITY.read_text(encoding="utf-8")
        self.assertIn("private TerminalView diagJournal;", activity)
        self.assertIn("private TerminalView diagPrevious;", activity)
        self.assertIn("setReadOnly(true)", activity)
        self.assertIn(".appendLine(", activity)
        self.assertNotIn("diagJournal.setText", activity)
        self.assertNotIn("diagPrevious.setText", activity)
        self.assertNotIn("diagJournal.setTextIsSelectable", activity)
        self.assertNotIn("diagPrevious.setTextIsSelectable", activity)


class BuildScriptTests(unittest.TestCase):
    def setUp(self):
        self.script = SCRIPT.read_text(encoding="utf-8")
        # Comments may name the steps the wrapper does not run; only executable
        # lines can grow a build step back.
        self.code = "\n".join(line for line in self.script.splitlines()
                              if not line.lstrip().startswith("#"))

    def test_it_runs_the_vendored_tool(self):
        self.assertIn("third_party/termux-apkbuild/bin/apkbuild", self.code)
        self.assertIn('"$apkbuild" apk', self.code)
        self.assertIn('"$apkbuild" version', self.code)

    def test_no_build_step_of_its_own_came_back(self):
        for command in ("aapt package", "aapt2 link", "d8 --", "zipalign",
                        "apksigner sign", "javac -"):
            self.assertNotIn(command, self.code,
                             f"build.sh runs {command!r} again instead of the tool")

    def test_the_output_is_still_wifidebug_apk(self):
        self.assertIn('--out "$PWD/wifidebug.apk"', self.code)
        self.assertIn("$PWD/wifidebug.apk", self.code)

    def test_the_min_sdk_still_comes_from_the_manifest(self):
        # Passing --min-sdk here would let the dex and aapt2 disagree with the
        # manifest, which is the one file both of them read.
        self.assertNotIn("--min-sdk", self.code)
        self.assertRegex(MANIFEST.read_text(encoding="utf-8"),
                         r'android:minSdkVersion="[0-9]+"')
        library = (VENDOR / "lib" / "apkbuild.sh").read_text(encoding="utf-8")
        self.assertIn("apkbuild_manifest_min_sdk", library)

    def test_the_java_level_is_still_8(self):
        self.assertIn("--release 8", self.code)
        self.assertNotIn("--release 17", self.code)

    def test_it_is_portable_off_the_phone(self):
        # The Termux shebang stays valid on Termux; env also lets a Linux
        # runner in CI execute the same file.
        first = self.script.splitlines()[0]
        self.assertEqual("#!/usr/bin/env bash", first)

    def test_ci_checks_the_pin_before_it_builds(self):
        workflow = WORKFLOW.read_text(encoding="utf-8")
        self.assertLess(workflow.index("sha256sum -c"),
                        workflow.index("run: bash build.sh"),
                        "the vendored checksums are checked after the build")
        self.assertIn("runs-on: ubuntu-24.04", workflow)


if __name__ == "__main__":
    unittest.main()
