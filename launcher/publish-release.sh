#!/usr/bin/env bash
set -euo pipefail

# Publish U39 Containers APKs to GitHub Releases and delete local APK artifacts afterward.
# Usage:
#   ./launcher/publish-release.sh <version> [notes-file]
# Example:
#   ./launcher/publish-release.sh 11.8.2 /tmp/release-notes.md

SCRIPT_DIR="$(cd "$(dirname "$0")" && pwd)"
REPO_ROOT="$(cd "$SCRIPT_DIR/.." && pwd)"
REPO_SLUG="${U39_GH_REPO:-Mike666wq/u39-changeOS}"
PROXY_URL="${U39_HTTPS_PROXY:-http://192.168.31.60:7897}"

VER_RAW="${1:-}"
NOTES_FILE="${2:-}"
if [[ -z "$VER_RAW" ]]; then
  echo "用法: $0 <version> [notes-file]  (例如: $0 11.8.2)" >&2
  exit 2
fi

VER="${VER_RAW#v}"
TAG="v${VER}"

FULL_APK="$SCRIPT_DIR/U39-Containers.apk"
EMPTY_APK="$SCRIPT_DIR/U39-Containers-empty.apk"
[[ -s "$FULL_APK" ]] || { echo "缺少或为空: $FULL_APK" >&2; exit 1; }
[[ -s "$EMPTY_APK" ]] || { echo "缺少或为空: $EMPTY_APK" >&2; exit 1; }

STAGE="$(mktemp -d "/tmp/u39-rel-${TAG}.XXXXXX")"
trap 'rm -rf "$STAGE"' EXIT

OUT_FULL="$STAGE/U39-Containers-${TAG}-arm64.apk"
OUT_EMPTY="$STAGE/U39-Containers-${TAG}-empty.apk"
SUMS_FILE="$STAGE/SHA256SUMS.txt"

cp "$FULL_APK" "$OUT_FULL"
cp "$EMPTY_APK" "$OUT_EMPTY"

calc_sha256() {
  if command -v sha256sum >/dev/null 2>&1; then
    sha256sum "$@"
  else
    shasum -a 256 "$@"
  fi
}

(
  cd "$STAGE"
  calc_sha256 "$(basename "$OUT_FULL")" "$(basename "$OUT_EMPTY")" > "$SUMS_FILE"
)

echo "=== Release 资产校验 (${TAG}) ==="
cat "$SUMS_FILE"

GH_ARGS=(
  release create "$TAG"
  "$OUT_FULL"
  "$OUT_EMPTY"
  "$SUMS_FILE"
  --repo "$REPO_SLUG"
  --title "U39 Linux ${TAG}"
  --latest
)

if [[ -n "$NOTES_FILE" ]]; then
  [[ -f "$NOTES_FILE" ]] || { echo "Release notes 文件不存在: $NOTES_FILE" >&2; exit 1; }
  GH_ARGS+=(--notes-file "$NOTES_FILE")
else
  GH_ARGS+=(--generate-notes)
fi

if [[ -n "$PROXY_URL" ]]; then
  https_proxy="$PROXY_URL" gh "${GH_ARGS[@]}"
  https_proxy="$PROXY_URL" gh release view "$TAG" -R "$REPO_SLUG" --json tagName,name,url,assets
else
  gh "${GH_ARGS[@]}"
  gh release view "$TAG" -R "$REPO_SLUG" --json tagName,name,url,assets
fi

# Clean up local APKs so no historical APKs remain on disk.
rm -f "$FULL_APK" "$EMPTY_APK"
echo "已发布 ${TAG} 并清理本地 APK：$FULL_APK, $EMPTY_APK"
if [[ -d "$REPO_ROOT/launcher/releases" ]]; then
  echo "提示：检测到 $REPO_ROOT/launcher/releases 目录，请按需清理历史 APK。"
fi
