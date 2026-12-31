#!/usr/bin/env python3
"""
Offline ECDSA-P256-SHA256 signer & verifier for Tunnel's hosting-public/downloads/latest.json.
Uses android/manifest-signing-key.pem (gitignored) and writes base64 `manifestSig`.
Never prints private key material.
"""

import argparse
import base64
import hashlib
import json
import sys
from pathlib import Path

from cryptography.hazmat.primitives import hashes, serialization
from cryptography.hazmat.primitives.asymmetric import ec


def canonical_payload(manifest: dict) -> bytes:
    version_code = int(manifest["versionCode"])
    version_name = str(manifest["versionName"]).strip()
    apk_url = str(manifest["apkUrl"]).strip()
    sha256_hex = str(manifest["sha256"]).strip().lower()
    min_supported = int(manifest.get("minSupportedVersionCode", 1))
    changelog = str(manifest.get("changelog", "")).strip()[:2000]
    changelog_hash = hashlib.sha256(changelog.encode("utf-8")).hexdigest()
    canonical = (
        f"tunnel-manifest-v1|{version_code}|{version_name}|"
        f"{apk_url}|{sha256_hex}|{min_supported}|{changelog_hash}"
    )
    return canonical.encode("utf-8")


def main() -> int:
    parser = argparse.ArgumentParser(description="Sign Tunnel latest.json update manifest")
    parser.add_argument(
        "--manifest",
        default="hosting-public/downloads/latest.json",
        help="Path to latest.json",
    )
    parser.add_argument(
        "--key",
        default="android/manifest-signing-key.pem",
        help="Path to ECDSA P-256 PKCS#8 PEM private key",
    )
    parser.add_argument(
        "--verify-only",
        action="store_true",
        help="Verify existing manifestSig without modifying latest.json",
    )
    args = parser.parse_args()

    manifest_path = Path(args.manifest)
    key_path = Path(args.key)
    if not manifest_path.is_file():
        sys.stderr.write(f"Manifest not found: {manifest_path}\n")
        return 1
    if not key_path.is_file():
        sys.stderr.write(f"Signing key not found: {key_path}\n")
        return 1

    with key_path.open("rb") as f:
        priv = serialization.load_pem_private_key(f.read(), password=None)
    if not isinstance(priv, ec.EllipticCurvePrivateKey) or not isinstance(priv.curve, ec.SECP256R1):
        sys.stderr.write("Signing key must be an ECDSA P-256 private key.\n")
        return 1

    data = json.loads(manifest_path.read_text(encoding="utf-8"))
    payload = canonical_payload(data)

    if args.verify_only:
        sig_b64 = str(data.get("manifestSig", "")).strip()
        if not sig_b64:
            sys.stderr.write("Missing manifestSig.\n")
            return 1
        sig = base64.b64decode(sig_b64, validate=True)
        priv.public_key().verify(sig, payload, ec.ECDSA(hashes.SHA256()))
        print("Manifest signature verified OK.")
        return 0

    sig = priv.sign(payload, ec.ECDSA(hashes.SHA256()))
    priv.public_key().verify(sig, payload, ec.ECDSA(hashes.SHA256()))
    data["manifestSig"] = base64.b64encode(sig).decode("ascii")
    manifest_path.write_text(json.dumps(data, indent=2) + "\n", encoding="utf-8")

    pub_bytes = priv.public_key().public_bytes(
        encoding=serialization.Encoding.X962,
        format=serialization.PublicFormat.UncompressedPoint,
    )
    pub_b64u = base64.urlsafe_b64encode(pub_bytes).rstrip(b"=").decode("ascii")
    print(f"Signed {manifest_path} (pub={pub_b64u})")
    return 0


if __name__ == "__main__":
    raise SystemExit(main())
