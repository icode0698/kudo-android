"""Exercise the manual signed APK workflow's dispatch, signing and artifact contract."""
import os
from pathlib import Path
import re
import shutil
import subprocess
import tempfile
import unittest


ROOT = Path(__file__).resolve().parents[2]


class ManualReleaseWorkflowTest(unittest.TestCase):
    def setUp(self):
        self.workflow = (ROOT / ".github/workflows/build-apk.yml").read_text(encoding="utf-8")
        self.release = (ROOT / ".github/workflows/release.yml").read_text(encoding="utf-8")

    def step(self, name):
        marker = f"      - name: {name}\n"
        self.assertIn(marker, self.workflow, f"Manual build must provide {name}")
        return self.workflow.split(marker, 1)[1].split("      - name:", 1)[0]

    def shell(self, name):
        step = self.step(name)
        self.assertIn("        run: |\n", step)
        return "\n".join(line[10:] for line in step.split("        run: |\n", 1)[1].splitlines())

    def bash(self):
        candidates = [
            r"C:\Program Files\Git\bin\bash.exe",
            shutil.which("bash"),
            "/usr/bin/bash",
        ]
        for candidate in candidates:
            if candidate and Path(candidate).is_file():
                return candidate
        self.skipTest("Bash is required for the workflow fixture")

    def test_workflow_is_manual_only_and_has_no_publish_job(self):
        header = self.workflow.split("permissions:", 1)[0]
        self.assertIn("  workflow_dispatch:", header)
        for trigger in ("  push:", "  pull_request:", "  schedule:", "    tags:"):
            self.assertNotIn(trigger, header)
        self.assertIn("      version_tag:", header)
        self.assertIn("      run_checks:", header)
        self.assertNotIn("  publish:\n", self.workflow)
        self.assertNotIn("gh release", self.workflow)

    def test_signing_secrets_are_checked_before_toolchain_setup(self):
        self.assertLess(self.workflow.index("name: Check release signing secrets"),
                        self.workflow.index("name: Set up JDK"))
        shell = self.shell("Check release signing secrets")
        names = ("RELEASE_KEYSTORE_BASE64", "RELEASE_STORE_PASSWORD", "RELEASE_KEY_ALIAS", "RELEASE_KEY_PASSWORD")
        for name in names:
            self.assertIn(name, shell)
            self.assertIn(f"${{{{ secrets.{name} }}}}", self.step("Check release signing secrets"))
        secret = "fixture-secret-never-print"
        with tempfile.TemporaryDirectory() as temporary:
            root = Path(temporary)
            (root / "check.sh").write_text("set -euo pipefail\n" + shell + "\n", encoding="utf-8", newline="\n")
            scenarios = [(None, None)] + [(name, value) for name in names for value in (None, "", "   ")]
            for missing, replacement in scenarios:
                with self.subTest(missing=missing, replacement=replacement):
                    values = {name: secret for name in names}
                    if missing:
                        if replacement is None:
                            values.pop(missing)
                        else:
                            values[missing] = replacement
                    environment = {key: value for key, value in os.environ.items() if not key.startswith("RELEASE_")}
                    environment.update(values)
                    result = subprocess.run([self.bash(), "check.sh"], cwd=root, capture_output=True, text=True, env=environment)
                    output = result.stdout + result.stderr
                    self.assertNotIn(secret, output)
                    if missing:
                        self.assertNotEqual(0, result.returncode)
                        self.assertIn(missing, output)
                    else:
                        self.assertEqual(0, result.returncode, output)

    def test_version_comes_from_validated_tag_and_reaches_gradle(self):
        validate = self.step("Validate version tag")
        self.assertIn("python3 scripts/release_version.py", validate)
        self.assertIn("${{ inputs.version_tag }}", validate)
        build = self.step("Build signed release")
        for entry in ("VERSION_NAME: ${{ steps.version.outputs.version_name }}",
                      "VERSION_CODE: ${{ steps.version.outputs.version_code }}",
                      '"-PversionName=$VERSION_NAME"', '"-PversionCode=$VERSION_CODE"'):
            self.assertIn(entry, build)
        package = self.step("Verify signature and package APK")
        self.assertIn("--tag \"$RELEASE_TAG\"", package)
        self.assertIn("RELEASE_TAG: ${{ inputs.version_tag }}", package)
        self.assertIn("scripts/prepare_release.py package", package)

    def test_manual_build_never_enables_sentry_upload(self):
        self.assertNotIn("sentryCiUpload", self.workflow)
        for name in ("SENTRY_AUTH_TOKEN", "SENTRY_ORG", "SENTRY_PROJECT"):
            self.assertNotIn(name, self.workflow)
        build = self.shell("Build signed release")
        secret = "fixture-secret-never-print"
        with tempfile.TemporaryDirectory() as temporary:
            root = Path(temporary)
            (root / "build.sh").write_text("set -euo pipefail\n" + build + "\n", encoding="utf-8", newline="\n")
            (root / "gradlew").write_text("printf '%s\\n' \"$@\" > gradle-calls.txt\n", encoding="ascii", newline="\n")
            environment = {key: value for key, value in os.environ.items() if not key.startswith("RELEASE_")}
            environment.update({name: secret for name in ("RELEASE_STORE_PASSWORD", "RELEASE_KEY_PASSWORD")},
                               RELEASE_KEY_ALIAS="fixture-alias", RELEASE_KEYSTORE_PATH="fixture.p12",
                               VERSION_NAME="0.4.1", VERSION_CODE="4002")
            result = subprocess.run([self.bash(), "build.sh"], cwd=root, capture_output=True, text=True, env=environment)
            self.assertEqual(0, result.returncode, result.stderr)
            self.assertNotIn(secret, result.stdout + result.stderr)
            arguments = (root / "gradle-calls.txt").read_text(encoding="ascii").splitlines()
            for argument in (":app:assembleRelease", "-PversionName=0.4.1", "-PversionCode=4002"):
                self.assertIn(argument, arguments)

    def test_native_toolchain_matches_the_release_build(self):
        setup = self.step("Set up Android SDK")
        packages = re.search(r"packages: '([^']+)'", setup).group(1).split()
        builder = (ROOT / "scripts/build_doh.py").read_text(encoding="utf-8")
        ndk = re.search(r'add_argument\("--ndk", default="([^"]+)"\)', builder).group(1)
        for package in (f"ndk;{ndk}", "cmake;3.22.1", "platforms;android-36", "build-tools;35.0.0"):
            self.assertIn(package, packages)
        rust = self.shell("Set up Rust")
        self.assertIn("rustup toolchain install \"$RUST_VERSION\" --profile minimal --target aarch64-linux-android", rust)

    def test_caches_are_shared_but_only_main_dispatch_saves_dependencies(self):
        restore = self.step("Restore dependency cache")
        save = self.step("Save dependency cache")
        self.assertIn("if: success() && github.ref == 'refs/heads/main' &&", save)
        self.assertIn("steps.dependency-cache.outputs.cache-hit != 'true'", save)
        key = re.search(r"          key: ([^\n]+)", restore).group(1)
        for variable in ("github.ref", "github.sha", "inputs.version_tag"):
            self.assertNotIn(variable, key)
        self.assertIn("release-deps-v2-", key)
        self.assertIn("release-deps-v1-", restore)
        self.assertIn("hashFiles(", restore)
        for source in ("native/doh/Cargo.lock", "**/*.gradle.kts", "gradle/wrapper/gradle-wrapper.properties", "package.json"):
            self.assertIn(source, restore)
        self.assertEqual(re.search(r"          key: ([^\n]+)", self.step("Restore native toolchain cache")).group(1),
                         re.search(r"          key: ([^\n]+)", self.release.split("      - name: Restore native toolchain cache\n", 1)[1].split("      - name:", 1)[0]).group(1))
        self.assertLess(self.workflow.index("name: Remove temporary signing key"),
                        self.workflow.index("name: Save dependency cache"))

    def test_artifact_contains_only_verified_apk_and_checksum(self):
        upload = self.step("Upload manual release APK")
        self.assertIn("retention-days: 14", upload)
        self.assertIn("if-no-files-found: error", upload)
        self.assertIn("*.apk", upload)
        self.assertIn("*.sha256", upload)
        self.assertNotIn("mapping", upload)
        self.assertNotIn("signing", upload)
        self.assertIn("if: always()", self.step("Remove temporary signing key"))
        self.assertIn("${{ steps.version.outputs.apk_name }}", self.step("Write build summary"))

    def test_optional_checks_are_explicitly_opt_in(self):
        checks = self.step("Run optional checks")
        self.assertIn("if: ${{ inputs.run_checks }}", checks)
        for command in ("python3 -m unittest discover -s scripts/tests -v", "npm run verify-notes",
                        "cargo test --locked --manifest-path native/doh/Cargo.toml --lib",
                        ":app:testDebugUnitTest :app:lintDebug"):
            self.assertIn(command, checks)


if __name__ == "__main__":
    unittest.main()
