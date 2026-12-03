#!/usr/bin/env bash
# Run with locally installed JADX 1.5.3 and apktool. Output is for inspection, NOT compilation.
set -euo pipefail
out="${1:?Usage: scripts/recover-reference.sh /absolute/output-directory}"
mkdir -p "$out"
sha256sum -c docs/APK-SHA256.txt
jadx --export-gradle -d "$out/jadx" OpenCode-Mobile-0.8.0-release.apk || echo 'JADX reported recovery gaps; inspect its warnings.'
apktool d -f OpenCode-Mobile-0.8.0-release.apk -o "$out/apktool"
