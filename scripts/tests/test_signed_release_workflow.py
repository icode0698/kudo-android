"""Exercise the signed release APK workflow contract."""
import os
from pathlib import Path
import re
import shutil
import subprocess
import tempfile
import unittest


ROOT = Path(__file__).resolve().parents[2]


class SignedReleaseWorkflowTest(unittest.TestCase):
    def setUp(self):
        self.workflow = (ROOT / ".github/workflows/build-release.yml").read_text(encoding="utf-8")

    def step(self, name):
        marker = f"      - name: {name}\n"
        self.assertIn(marker, self.workflow, f"Signed release workflow must provide {name}")
        return self.workflow.split(marker, 1)[1].split("      - name:", 1)[0]

    def bash(self):
        candidates = [r"C:\Program Files\Git\bin\bash.exe", shutil.which("bash"), "/usr/bin/bash"]
        for candidate in candidates:
            if candidate and Path(candidate).is_file():
                return candidate
        self.skipTest("Bash is required for the workflow fixture")

    def test_unmodified_debug_workflow_stays_secret_free(self):
        debug = (ROOT / ".github/workflows/build-apk.yml").read_text(encoding="utf-8")
        self.assertIn("name: Android Debug APK", debug)
        for forbidden in ("secrets.", "RELEASE_", "assembleRelease"):
            with self.subTest(forbidden=forbidden):
                self.assertNotIn(forbidden, debug)
        self.assertIn(":app:assembleDebug", debug)

    def test_signed_workflow_is_manual_only(self):
        header = self.workflow.split("permissions:", 1)[0]
        self.assertNotIn("  push:", header)
        self.assertNotIn("  pull_request:", header)
        self.assertNotIn("  schedule:", header)
        self.assertIn("  workflow_dispatch:", header)
        self.assertIn("        default: '0.4.1'", header)
        self.assertIn("permissions:\n  contents: read", self.workflow)

    def test_signing_secrets_are_checked_before_any_toolchain(self):
        verify = self.step("Verify signing secrets")
        for name in ("RELEASE_KEYSTORE_BASE64", "RELEASE_STORE_PASSWORD", "RELEASE_KEY_ALIAS", "RELEASE_KEY_PASSWORD"):
            self.assertIn(f"{name}: ${{{{ secrets.{name} }}}}", verify)
            self.assertIn(name, verify)
        self.assertIn("exit 1", verify)
        self.assertLess(
            self.workflow.index("name: Verify signing secrets"),
            self.workflow.index("name: Set up JDK"),
        )
        self.assertNotIn("echo \"$", verify)

    def test_no_sentry_no_publish_job(self):
        for forbidden in ("sentryCiUpload", "SENTRY_", "gh release", "  publish:", "verifySentryBuild"):
            with self.subTest(forbidden=forbidden):
                self.assertNotIn(forbidden, self.workflow)

    def test_restore_build_verify_and_cleanup_contract(self):
        restore = self.step("Restore release keystore")
        self.assertIn('python3 scripts/prepare_release.py restore --output "$RUNNER_TEMP/kudo-signing/release.p12"', restore)
        self.assertIn("RELEASE_KEYSTORE_BASE64: ${{ secrets.RELEASE_KEYSTORE_BASE64 }}", restore)

        build = self.step("Build signed release")
        self.assertIn("RELEASE_KEYSTORE_PATH: ${{ runner.temp }}/kudo-signing/release.p12", build)
        self.assertIn("RELEASE_STORE_PASSWORD: ${{ secrets.RELEASE_STORE_PASSWORD }}", build)
        self.assertIn(":app:assembleRelease", build)
        self.assertIn('"-PversionName=$VERSION_NAME"', build)
        self.assertIn('"-PversionCode=$VERSION_CODE"', build)
        self.assertNotIn("sentryCiUpload", build)

        verify = self.step("Verify signature and version, then create checksum")
        self.assertIn("python3 scripts/prepare_release.py package", verify)
        self.assertIn("--version-name \"$VERSION_NAME\" --version-code \"$VERSION_CODE\"", verify)
        self.assertIn("--build-tools \"$ANDROID_HOME/build-tools/35.0.0\"", verify)

        cleanup = self.step("Remove temporary signing key")
        self.assertIn("if: always()", cleanup)
        self.assertIn('rm -f -- "$RUNNER_TEMP/kudo-signing/release.p12"', cleanup)
        self.assertLess(self.workflow.index("name: Build signed release"), self.workflow.index("name: Remove temporary signing key"))

    def test_version_step_maps_versions_and_rejects_invalid_input(self):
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
            for bad in ("v1.0", "1.0.0.1", "abc"):
                with self.subTest(version=bad):
                    result = subprocess.run([self.bash(), "version.sh"], cwd=root, capture_output=True, text=True,
                                            env={**os.environ, "GITHUB_OUTPUT": "out.txt", "VERSION": bad})
                    self.assertNotEqual(0, result.returncode)

    def test_artifact_contains_only_verified_files(self):
        upload = self.step("Upload signed release APK")
        self.assertIn("${{ runner.temp }}/kudo-release-dist/*.apk", upload)
        self.assertIn("${{ runner.temp }}/kudo-release-dist/*.sha256", upload)
        self.assertIn("if-no-files-found: error", upload)
        self.assertIn("retention-days: 14", upload)
        summary = self.step("Write build summary")
        self.assertIn("com.kudo.android", summary)
        self.assertIn('"$GITHUB_STEP_SUMMARY"', summary)

    def test_external_actions_are_pinned_to_commit_shas(self):
        uses = re.findall(r"uses: ([^\s]+)", self.workflow)
        self.assertTrue(uses)
        for action in uses:
            with self.subTest(action=action):
                self.assertRegex(action, r"@[0-9a-f]{40}$")


if __name__ == "__main__":
    unittest.main()
