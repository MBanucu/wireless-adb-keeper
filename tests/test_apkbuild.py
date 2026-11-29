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
