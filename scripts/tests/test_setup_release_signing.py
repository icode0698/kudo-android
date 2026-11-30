"""Verify the one-shot release signing setup never leaks private material."""
import base64
from pathlib import Path
import sys
import tempfile
import unittest
from unittest.mock import patch

ROOT = Path(__file__).resolve().parents[2]
sys.path.insert(0, str(ROOT / "scripts"))
import setup_release_signing as setup


class ReleaseSigningSetupTest(unittest.TestCase):
    def test_repository_slug_accepts_https_and_ssh_origins(self):
        for url, expected in (
            ("https://github.com/icode0698/kudo-android.git\n", "icode0698/kudo-android"),
            ("git@github.com:icode0698/kudo-android.git\n", "icode0698/kudo-android"),
            ("https://github.com/icode0698/kudo-android\n", "icode0698/kudo-android"),
        ):
            with self.subTest(url=url), patch.object(setup.subprocess, "run", return_value=type(
                "Result", (), {"returncode": 0, "stdout": url}
            )()):
                self.assertEqual(expected, setup.repository_slug(ROOT))

    def test_repository_slug_rejects_non_github_origin(self):
        with patch.object(setup.subprocess, "run", return_value=type(
            "Result", (), {"returncode": 0, "stdout": "https://example.com/x/y.git\n"}
        )()):
            with self.assertRaisesRegex(ValueError, "Cannot parse"):
                setup.repository_slug(ROOT)

    def test_release_values_read_keystore_and_credentials(self):
        with tempfile.TemporaryDirectory() as directory:
            root = Path(directory)
            (root / "signing").mkdir()
            (root / "signing" / "release.p12").write_bytes(b"private keystore bytes")
            (root / "signing.properties").write_text(
                "# comment\n"
                "release.storeFile=signing/release.p12\n"
                "release.storePassword=store secret\n"
                "release.keyAlias=kudo-release\n"
                "release.keyPassword=key secret\n"
                "release.storeType=PKCS12\n",
                encoding="ascii",
            )
            values = setup.release_values(root)
            self.assertEqual(
                {"RELEASE_KEYSTORE_BASE64", "RELEASE_STORE_PASSWORD", "RELEASE_KEY_ALIAS", "RELEASE_KEY_PASSWORD"},
                set(values),
            )
            self.assertEqual("store secret", values["RELEASE_STORE_PASSWORD"])
            self.assertEqual("kudo-release", values["RELEASE_KEY_ALIAS"])
            self.assertEqual("key secret", values["RELEASE_KEY_PASSWORD"])
            self.assertEqual("cHJpdmF0ZSBrZXlzdG9yZSBieXRlcw==", values["RELEASE_KEYSTORE_BASE64"])

    def test_missing_keystore_is_rejected(self):
        with tempfile.TemporaryDirectory() as directory:
            root = Path(directory)
            (root / "signing.properties").write_text(
                "release.storeFile=signing/missing.p12\n"
                "release.storePassword=p\nrelease.keyAlias=a\nrelease.keyPassword=k\n",
                encoding="ascii",
            )
            with self.assertRaisesRegex(ValueError, "missing"):
                setup.release_values(root)

    def test_secrets_are_encrypted_before_upload(self):
        from nacl.public import PrivateKey, SealedBox

        repository_key = PrivateKey.generate()
        calls = []

        def fake_api(repository, token, path, method="GET", payload=None):
            calls.append((path, method, payload))
            if path == "/actions/secrets/public-key":
                encoded = base64.b64encode(bytes(repository_key.public_key)).decode("ascii")
                return 200, f'{{"key":"{encoded}","key_id":"kid"}}'
            return 204, ""

        values = {name: f"value-{name}" for name in setup.SECRET_NAMES}
        with patch.object(setup, "api", side_effect=fake_api), patch.object(setup, "github_token", return_value="token"):
            setup.publish_secrets("owner/repo", values)

        self.assertEqual(5, len(calls))
        for name in setup.SECRET_NAMES:
            path, method, payload = next(call for call in calls if call[0].endswith(f"/{name}"))
            self.assertEqual("PUT", method)
            self.assertEqual("kid", payload["key_id"])
            encrypted = base64.b64decode(payload["encrypted_value"])
            self.assertNotIn(name.encode(), encrypted)
            self.assertEqual(
                f"value-{name}",
                SealedBox(repository_key).decrypt(encrypted).decode("utf-8"),
            )
            self.assertNotIn(f"value-{name}", str(payload))

    def test_workflow_is_not_modified_by_signing_setup(self):
        content = (ROOT / ".github/workflows/build-apk.yml").read_text(encoding="utf-8")
        self.assertNotIn("setup_release_signing.py", content)


if __name__ == "__main__":
    unittest.main()
