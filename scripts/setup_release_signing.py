"""Generate a fresh release identity and publish the four signing secrets to GitHub.

One-shot setup: creates signing/ and signing.properties locally (both gitignored),
then writes RELEASE_KEYSTORE_BASE64 / RELEASE_STORE_PASSWORD / RELEASE_KEY_ALIAS /
RELEASE_KEY_PASSWORD to a repository with the GitHub API. Secrets are encrypted
with the repository public key; private keys and passwords are never printed.
"""

import argparse
import base64
import json
import os
from pathlib import Path
import re
import subprocess
import sys
import urllib.error
import urllib.request

sys.path.insert(0, str(Path(__file__).resolve().parent))
from generate_signing import generate

SECRET_NAMES = (
    "RELEASE_KEYSTORE_BASE64",
    "RELEASE_STORE_PASSWORD",
    "RELEASE_KEY_ALIAS",
    "RELEASE_KEY_PASSWORD",
)


def repository_slug(root: Path) -> str:
    result = subprocess.run(
        ["git", "-C", str(root), "remote", "get-url", "origin"],
        capture_output=True, text=True, check=False,
    )
    url = result.stdout.strip()
    if result.returncode or not url:
        raise ValueError("Could not read git origin; pass --repo owner/name.")
    match = re.search(r"(?:github\.com[:/])([^/]+/[^/]+?)(?:\.git)?/?$", url)
    if not match:
        raise ValueError(f"Cannot parse a GitHub owner/name from origin: {url}")
    return match.group(1)


def github_token() -> str:
    result = subprocess.run(
        ["git", "credential", "fill"],
        input="protocol=https\nhost=github.com\n\n",
        capture_output=True, text=True, check=False,
    )
    token = next(
        (line.split("=", 1)[1] for line in result.stdout.splitlines() if line.startswith("password=")),
        "",
    )
    if result.returncode or not token:
        raise ValueError("No GitHub credential found. Authenticate git to github.com first.")
    return token


def api(repository: str, token: str, path: str, method: str = "GET", payload: dict | None = None) -> tuple[int, str]:
    body = json.dumps(payload).encode("utf-8") if payload is not None else None
    request = urllib.request.Request(
        f"https://api.github.com/repos/{repository}{path}",
        data=body, method=method,
        headers={
            "Authorization": f"Bearer {token}",
            "Accept": "application/vnd.github+json",
            "X-GitHub-Api-Version": "2022-11-28",
            "User-Agent": "kudo-release-signing-setup",
        },
    )
    with urllib.request.urlopen(request, timeout=30) as response:
        return response.status, response.read().decode("utf-8")


def release_values(root: Path) -> dict[str, str]:
    properties: dict[str, str] = {}
    for line in (root / "signing.properties").read_text(encoding="ascii").splitlines():
        if "=" in line and not line.startswith("#"):
            name, value = line.split("=", 1)
            properties[name.strip()] = value.strip()
    store_file = properties["release.storeFile"]
    keystore = (root / store_file).resolve()
    if not keystore.is_file():
        raise ValueError(f"Release keystore is missing: {store_file}")
    return {
        "RELEASE_KEYSTORE_BASE64": base64.b64encode(keystore.read_bytes()).decode("ascii"),
        "RELEASE_STORE_PASSWORD": properties["release.storePassword"],
        "RELEASE_KEY_ALIAS": properties["release.keyAlias"],
        "RELEASE_KEY_PASSWORD": properties["release.keyPassword"],
    }


def publish_secrets(repository: str, values: dict[str, str]) -> None:
    try:
        from nacl.public import PublicKey, SealedBox
    except ImportError:
        raise ValueError("PyNaCl is required to encrypt GitHub secrets. Install it with: python -m pip install pynacl") from None
    token = github_token()
    _, key_json = api(repository, token, "/actions/secrets/public-key")
    key_data = json.loads(key_json)
    public_key = PublicKey(base64.b64decode(key_data["key"]))
    key_id = key_data["key_id"]
    for name in SECRET_NAMES:
        encrypted = base64.b64encode(SealedBox(public_key).encrypt(values[name].encode("utf-8"))).decode("ascii")
        status, _ = api(repository, token, f"/actions/secrets/{name}", "PUT", {
            "encrypted_value": encrypted, "key_id": key_id,
        })
        if status not in (200, 201, 204):
            raise ValueError(f"GitHub rejected {name}: HTTP {status}")
        print(f"{name}: stored")


def main() -> None:
    parser = argparse.ArgumentParser(description=__doc__)
    parser.add_argument("--root", type=Path, default=Path(__file__).resolve().parents[1], help="Repository root")
    parser.add_argument("--repo", help="Target GitHub repository as owner/name (default: git origin)")
    parser.add_argument("--dry-run", action="store_true", help="Generate keys and print the fingerprint without publishing secrets")
    arguments = parser.parse_args()
    try:
        if os.name == "nt" and not os.environ.get("JAVA_HOME"):
            print("Note: JAVA_HOME is unset; using keytool from PATH.", file=sys.stderr)
        certificates = generate(arguments.root)
        release = next(item for item in certificates if item["variant"] == "release")
        print(f"New release certificate SHA256: {release['sha256']}")
        print("Created signing/ and signing.properties. Keep a private backup; do not commit them.")
        if arguments.dry_run:
            print("Dry run: secrets were not published.")
            return
        repository = arguments.repo or repository_slug(arguments.root)
        print(f"Publishing four secrets to {repository} ...")
        publish_secrets(repository, release_values(arguments.root))
        print("Done. Re-run the build workflow to produce a signed release APK.")
    except (ValueError, OSError, urllib.error.URLError, subprocess.CalledProcessError, StopIteration) as error:
        parser.exit(1, f"{error}\n")


if __name__ == "__main__":
    main()
