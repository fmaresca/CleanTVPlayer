#!/usr/bin/env python3
"""
DaoTV GitHub Releases-Only Helper (dry-run by default).

Enforces PAUSE GATE 2 publish order:
  1. Compute SHA-256 and sizeBytes of the signed APK.
  2. Upload APK release asset FIRST (`gh release create ...`).
  3. Verify the release asset URL returns HTTP 200.
  4. ONLY THEN write/commit `update.json` with matching versionCode/sha256/sizeBytes/whatsNew.

Never pushes source code. Never embeds secrets or API keys.
"""

import argparse
import hashlib
import json
import os
import subprocess
import sys
import urllib.request
from datetime import date


def sha256_file(path: str) -> str:
    h = hashlib.sha256()
    with open(path, "rb") as f:
        for chunk in iter(lambda: f.read(65536), b""):
            h.update(chunk)
    return h.hexdigest().lower()


def main() -> int:
    parser = argparse.ArgumentParser(description="Publish DaoTV APK to a public releases-only GitHub repo.")
    parser.add_argument("--apk", required=True, help="Path to signed release APK")
    parser.add_argument("--repo", default="fmaresca/daotv-releases", help="<OWNER>/<REPO>")
    parser.add_argument("--version-name", required=True, help="e.g. 1.49.36")
    parser.add_argument("--version-code", required=True, type=int, help="e.g. 95")
    parser.add_argument("--notes-file", default="whatsnew.txt", help="Path to release notes text file")
    parser.add_argument("--downloader-code", default="", help="Optional Downloader shortcode")
    parser.add_argument("--mandatory", action="store_true", help="Mark update mandatory")
    parser.add_argument("--min-supported", type=int, default=0, help="minSupportedVersionCode")
    parser.add_argument("--output-manifest", default="update.json", help="Output update.json path")
    parser.add_argument("--execute", action="store_true", help="Actually run gh commands (default: dry-run)")
    args = parser.parse_args()

    if not os.path.isfile(args.apk):
        print(f"ERROR: APK not found: {args.apk}", file=sys.stderr)
        return 1

    apk_name = os.path.basename(args.apk)
    tag = f"v{args.version_name}-vc{args.version_code}"
    sha = sha256_file(args.apk)
    size_bytes = os.path.getsize(args.apk)
    apk_url = f"https://github.com/{args.repo}/releases/download/{tag}/{apk_name}"

    whats_new = []
    if os.path.isfile(args.notes_file):
        with open(args.notes_file, "r", encoding="utf-8") as f:
            whats_new = [line.strip() for line in f if line.strip()]

    manifest = {
        "schema": 1,
        "versionCode": args.version_code,
        "versionName": args.version_name,
        "apkUrl": apk_url,
        "sha256": sha,
        "sizeBytes": size_bytes,
        "minSupportedVersionCode": args.min_supported,
        "mandatory": args.mandatory,
        "publishedAt": date.today().isoformat(),
        "downloaderCode": args.downloader_code,
        "whatsNew": whats_new,
    }

    gh_cmd = [
        "gh", "release", "create", tag, args.apk,
        "--repo", args.repo,
        "--title", f"DaoTV v{args.version_name}",
        "--notes-file", args.notes_file,
    ]

    print("=== Step 1: Computed APK Metadata ===")
    print(f"sha256sum {apk_name} -> {sha}")
    print(f"sizeBytes            -> {size_bytes}")
    print()
    print("=== Step 2 (PAUSE GATE 2): Upload Release Asset FIRST ===")
    print(" ".join(gh_cmd))
    print()
    print("=== Step 3: Verify Download URL returns HTTP 200 ===")
    print(f"HEAD {apk_url}")
    print()
    print("=== Step 4: Generated update.json (commit ONLY AFTER Step 3 returns 200) ===")
    print(json.dumps(manifest, indent=2))

    raw_manifest_url = f"https://raw.githubusercontent.com/{args.repo}/main/update.json"
    print(f"=== Step 5: After committing update.json, verify raw manifest URL HTTP 200 ===")
    print(f"HEAD {raw_manifest_url}")
    if not args.execute:
        print("\n[DRY RUN] No commands executed. Re-run with --execute after confirming repo & notes.")
        return 0

    subprocess.check_call(gh_cmd)
    req = urllib.request.Request(apk_url, method="HEAD")
    with urllib.request.urlopen(req, timeout=15) as resp:
        if resp.status != 200:
            print(f"ERROR: Asset URL returned HTTP {resp.status}; NOT writing update.json", file=sys.stderr)
            return 2

    with open(args.output_manifest, "w", encoding="utf-8") as f:
        json.dump(manifest, f, indent=2)
        f.write("\n")
    print(f"\nVerified asset HTTP 200. Wrote {args.output_manifest} — commit & push to main of {args.repo}, then verify HEAD {raw_manifest_url} returns HTTP 200.")
    return 0


if __name__ == "__main__":
    raise SystemExit(main())
