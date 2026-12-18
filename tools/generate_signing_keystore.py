#!/usr/bin/env python3
"""Generate a persistent PKCS#12 Android release signing keystore for GitHub Actions.

Outputs a single-line Base64 payload ready to paste into the repository's
SIGNING_KEYSTORE_BASE64 Actions secret so every future Release APK shares the
same signing certificate and supports in-place Android upgrades.
"""

from __future__ import annotations

import argparse
import base64
import hashlib
import shutil
import subprocess
import sys
import tempfile
from dataclasses import dataclass
from pathlib import Path

REPOSITORY_ROOT = Path(__file__).resolve().parents[1]


@dataclass(frozen=True)
class GeneratedKeystore:
    alias: str
    store_password: str
    certificate_sha256: str
    keystore_bytes: bytes
    keystore_base64: str


def generate_pkcs12_keystore(
    *,
    alias: str = "release",
    store_password: str = "android",
    validity_days: int = 10000,
    common_name: str = "TS3 Mobile Personal Release",
) -> GeneratedKeystore:
    if not alias or any(ch.isspace() for ch in alias):
        raise ValueError("Key alias must be non-empty and contain no whitespace.")
    if len(store_password) < 6:
        raise ValueError("PKCS#12 store password must be at least 6 characters.")
    if validity_days < 365:
        raise ValueError("validity_days must be at least 365.")

    with tempfile.TemporaryDirectory(prefix="ts3-signing-") as tmp:
        tmp_dir = Path(tmp)
        p12_path = tmp_dir / "release-signing.p12"
        cert_der_path = tmp_dir / "cert.der"

        if shutil.which("openssl"):
            key_pem = tmp_dir / "private-key.pem"
            cert_pem = tmp_dir / "certificate.pem"
            subprocess.run(
                [
                    "openssl",
                    "req",
                    "-x509",
                    "-newkey",
                    "rsa:2048",
                    "-nodes",
                    "-keyout",
                    str(key_pem),
                    "-out",
                    str(cert_pem),
                    "-sha256",
                    "-days",
                    str(validity_days),
                    "-subj",
                    f"/CN={common_name}/O=Personal Fork/C=CN",
                ],
                check=True,
                capture_output=True,
                text=True,
            )
            subprocess.run(
                [
                    "openssl",
                    "pkcs12",
                    "-export",
                    "-keypbe",
                    "AES-256-CBC",
                    "-certpbe",
                    "AES-256-CBC",
                    "-macalg",
                    "sha256",
                    "-inkey",
                    str(key_pem),
                    "-in",
                    str(cert_pem),
                    "-name",
                    alias,
                    "-passout",
                    f"pass:{store_password}",
                    "-out",
                    str(p12_path),
                ],
                check=True,
                capture_output=True,
                text=True,
            )
            der_bytes = subprocess.check_output(
                ["openssl", "x509", "-in", str(cert_pem), "-outform", "DER"],
            )
        elif shutil.which("keytool"):
            subprocess.run(
                [
                    "keytool",
                    "-genkeypair",
                    "-storetype",
                    "PKCS12",
                    "-keystore",
                    str(p12_path),
                    "-storepass",
                    store_password,
                    "-alias",
                    alias,
                    "-keypass",
                    store_password,
                    "-keyalg",
                    "RSA",
                    "-keysize",
                    "2048",
                    "-validity",
                    str(validity_days),
                    "-dname",
                    f"CN={common_name}, O=Personal Fork, C=CN",
                ],
                check=True,
                capture_output=True,
                text=True,
            )
            subprocess.run(
                [
                    "keytool",
                    "-exportcert",
                    "-keystore",
                    str(p12_path),
                    "-storepass",
                    store_password,
                    "-alias",
                    alias,
                    "-file",
                    str(cert_der_path),
                ],
                check=True,
                capture_output=True,
                text=True,
            )
            der_bytes = cert_der_path.read_bytes()
        else:
            raise RuntimeError("Neither 'openssl' nor 'keytool' was found on PATH.")

        keystore_bytes = p12_path.read_bytes()
        certificate_sha256 = hashlib.sha256(der_bytes).hexdigest()
        keystore_base64 = base64.b64encode(keystore_bytes).decode("ascii")
        return GeneratedKeystore(
            alias=alias,
            store_password=store_password,
            certificate_sha256=certificate_sha256,
            keystore_bytes=keystore_bytes,
            keystore_base64=keystore_base64,
        )


def _is_inside_repository(target: Path, repo_root: Path = REPOSITORY_ROOT) -> bool:
    resolved_target = target.expanduser().resolve()
    resolved_root = repo_root.resolve()
    return resolved_target == resolved_root or resolved_root in resolved_target.parents


def main(argv: list[str] | None = None) -> int:
    parser = argparse.ArgumentParser(
        description="Generate a persistent PKCS#12 release signing keystore and print SIGNING_KEYSTORE_BASE64.",
    )
    parser.add_argument("--alias", default="release", help="Key alias (default: release)")
    parser.add_argument(
        "--password",
        default="android",
        help="Keystore password (default: android, auto-recognized by release.yml without extra secrets)",
    )
    parser.add_argument(
        "--output-p12",
        type=Path,
        default=None,
        help="Optional path OUTSIDE the git repository to save a backup .p12 file",
    )
    parser.add_argument(
        "--allow-repo-path",
        action="store_true",
        help="Allow --output-p12 inside the repository directory (not recommended; never commit keystores)",
    )
    args = parser.parse_args(argv)

    if args.output_p12 is not None and not args.allow_repo_path and _is_inside_repository(args.output_p12):
        print(
            "Refusing to write a .p12 keystore inside the git repository tree. "
            "Choose a backup folder outside the repo (for example ~/ts3-release-signing.p12).",
            file=sys.stderr,
        )
        return 2

    generated = generate_pkcs12_keystore(alias=args.alias, store_password=args.password)

    if args.output_p12 is not None:
        output_path = args.output_p12.expanduser().resolve()
        output_path.parent.mkdir(parents=True, exist_ok=True)
        output_path.write_bytes(generated.keystore_bytes)
        print(f"Saved backup PKCS#12 keystore to: {output_path}", file=sys.stderr)

    print(f"Alias: {generated.alias}", file=sys.stderr)
    print(f"Certificate SHA-256: {generated.certificate_sha256}", file=sys.stderr)
    print(
        "Paste the single line below into GitHub Settings -> Secrets and variables -> Actions -> "
        "SIGNING_KEYSTORE_BASE64:",
        file=sys.stderr,
    )
    print(generated.keystore_base64)
    return 0


if __name__ == "__main__":
    raise SystemExit(main())
