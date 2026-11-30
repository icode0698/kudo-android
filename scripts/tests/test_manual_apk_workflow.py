"""Exercise the secret-free debug APK workflow contract."""
import os
from pathlib import Path
import re
import shutil
import subprocess
import tempfile
import unittest


ROOT = Path(__file__).resolve().parents[2]


class ManualApkWorkflowTest(unittest.TestCase):
    def setUp(self):
        self.workflow = (ROOT / ".github/workflows/build-apk.yml").read_text(encoding="utf-8")

    def step(self, name):
        marker = f"      - name: {name}\n"
        self.assertIn(marker, self.workflow, f"APK workflow must provide {name}")
        return self.workflow.split(marker, 1)[1].split("      - name:", 1)[0]

    def bash(self):
        candidates = [r"C:\Program Files\Git\bin\bash.exe", shutil.which("bash"), "/usr/bin/bash"]
        for candidate in candidates:
            if candidate and Path(candidate).is_file():
                return candidate
        self.skipTest("Bash is required for the workflow fixture")

    def test_workflow_runs_on_main_push_and_manual_dispatch_only(self):
        header = self.workflow.split("permissions:", 1)[0]
        self.assertRegex(header, r"  push:\n    branches: \[main\]")
        self.assertIn("  workflow_dispatch:", header)
        for trigger in ("    tags:", "  pull_request:", "  schedule:"):
            self.assertNotIn(trigger, header)
        self.assertIn("      version:", header)
        self.assertIn("        default: '1.0'", header)

    def test_workflow_never_reads_secrets_or_uploads_symbols(self):
        for forbidden in ("secrets.", "SENTRY_", "sentryCiUpload", "RELEASE_", "prepare_release",
                          "gh release", "  publish:", "verifySentryBuild"):
            with self.subTest(forbidden=forbidden):
                self.assertNotIn(forbidden, self.workflow)
        self.assertIn("permissions:\n  contents: read", self.workflow)
        self.assertIn("persist-credentials: false", self.step("Checkout"))

    def test_version_defaults_to_1_0_and_drives_debug_build(self):
        calculate = self.step("Calculate version")
        self.assertIn("${{ inputs.version || '1.0' }}", calculate)
        build = self.step("Build debug APK")
        self.assertIn("VERSION_NAME: ${{ steps.version.outputs.version_name }}", build)
        self.assertIn("VERSION_CODE: ${{ steps.version.outputs.version_code }}", build)
        self.assertIn(":app:assembleDebug", build)
        self.assertIn('"-PversionName=$VERSION_NAME"', build)
        self.assertIn('"-PversionCode=$VERSION_CODE"', build)
        self.assertNotIn("assembleRelease", build)
        self.assertNotIn("release_version.py", self.workflow)
        self.assertNotIn("v0.4.1", self.workflow)

    def test_version_step_maps_1_0_and_three_component_versions(self):
        step = self.step("Calculate version")
        shell = "\n".join(line[10:] for line in step.split("        run: |\n", 1)[1].splitlines())
        with tempfile.TemporaryDirectory() as temporary:
            root = Path(temporary)
            (root / "version.sh").write_text("set -euo pipefail\n" + shell + "\n", encoding="utf-8", newline="\n")
            expected = {"1.0": "1000001", "0.4.1": "4002", "2.3.4": "2003005"}
            for name, code in expected.items():
                with self.subTest(version=name):
                    result = subprocess.run([self.bash(), "version.sh"], cwd=root, capture_output=True, text=True,
                                            env={**os.environ, "GITHUB_OUTPUT": "out.txt", "VERSION": name})
                    self.assertEqual(0, result.returncode, result.stderr)
                    output = (root / "out.txt").read_text(encoding="utf-8")
                    self.assertIn(f"version_name={name}\n", output)
                    self.assertIn(f"version_code={code}\n", output)
                    (root / "out.txt").unlink()

    def test_native_toolchain_is_installed_before_build(self):
        setup = self.step("Set up Android SDK")
        packages = re.search(r"packages: '([^']+)'", setup).group(1).split()
        builder = (ROOT / "scripts/build_doh.py").read_text(encoding="utf-8")
        ndk = re.search(r'add_argument\("--ndk", default="([^"]+)"\)', builder).group(1)
        for package in (f"ndk;{ndk}", "cmake;3.22.1", "platforms;android-36", "build-tools;35.0.0"):
            self.assertIn(package, packages)
        rust = self.step("Set up Rust")
        self.assertIn("--target aarch64-linux-android", rust)
        for name in ("Set up Android SDK", "Set up Rust"):
            self.assertLess(self.workflow.index(f"name: {name}"), self.workflow.index("name: Build debug APK"))

    def test_build_uses_only_default_debug_signing(self):
        build = self.step("Build debug APK")
        for name in ("RELEASE_KEYSTORE_PATH", "DEBUG_KEYSTORE_PATH", "keyPassword", "storeFile", "signingConfig"):
            self.assertNotIn(name, build)
        shell = "\n".join(line[10:] for line in build.split("        run: |\n", 1)[1].splitlines())
        with tempfile.TemporaryDirectory() as temporary:
            root = Path(temporary)
            (root / "build.sh").write_text("set -euo pipefail\n" + shell + "\n", encoding="utf-8", newline="\n")
            (root / "gradlew").write_text("printf '%s\\n' \"$@\" > gradle-calls.txt\n", encoding="ascii", newline="\n")
            result = subprocess.run([self.bash(), "build.sh"], cwd=root, capture_output=True, text=True,
                                    env={**os.environ, "VERSION_NAME": "0.4.1", "VERSION_CODE": "4002"})
            self.assertEqual(0, result.returncode, result.stderr)
            arguments = (root / "gradle-calls.txt").read_text(encoding="ascii").splitlines()
            self.assertEqual([
                ":app:assembleDebug", "-PversionName=0.4.1", "-PversionCode=4002",
                "--no-daemon", "--console=plain",
            ], arguments)

    def test_artifact_is_the_debug_apk_with_checksum_summary(self):
        upload = self.step("Upload debug APK")
        self.assertIn("path: app/build/outputs/apk/debug/app-debug.apk", upload)
        self.assertIn("if-no-files-found: error", upload)
        self.assertIn("retention-days: 14", upload)
        summary = self.step("Write build summary")
        self.assertIn("sha256sum app/build/outputs/apk/debug/app-debug.apk", summary)
        self.assertIn("com.kudo.android.debug", summary)
        self.assertIn('"$GITHUB_STEP_SUMMARY"', summary)

    def test_external_actions_are_pinned_to_commit_shas(self):
        uses = re.findall(r"uses: ([^\s]+)", self.workflow)
        self.assertTrue(uses)
        for action in uses:
            with self.subTest(action=action):
                self.assertRegex(action, r"@[0-9a-f]{40}$")


if __name__ == "__main__":
    unittest.main()
