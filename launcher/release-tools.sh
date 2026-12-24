#!/usr/bin/env bash
set -euo pipefail

IS_WIN=0
case "$(uname -s)" in
  MINGW*|MSYS*|CYGWIN*) IS_WIN=1 ;;
esac

if [[ "$IS_WIN" -eq 1 ]]; then
  export MSYS2_ARG_CONV_EXCL='*'
  EXE=".exe"
else
  EXE=""
  if ! java -version >/dev/null 2>&1; then
    for cand in /opt/homebrew/opt/openjdk@17/bin /usr/local/opt/openjdk@17/bin; do
      if [[ -x "$cand/java" ]]; then
        export PATH="$cand:$PATH"
        break
      fi
    done
  fi
fi

SCRIPT_DIR="$(cd "$(dirname "$0")" && pwd)"
ROOT_DIR="$(cd "$SCRIPT_DIR/.." && pwd)"

resolve_sdk() {
  if [[ -n "${ANDROID_HOME:-}" && -d "${ANDROID_HOME}" ]]; then
    echo "$ANDROID_HOME"; return
  fi
  if [[ "$IS_WIN" -eq 1 && -n "${LOCALAPPDATA:-}" && -d "$LOCALAPPDATA/Android/Sdk" ]]; then
    echo "$LOCALAPPDATA/Android/Sdk"; return
  fi
  for cand in \
    "$(cd "$ROOT_DIR/.." && pwd)/.android-sdk" \
    "$HOME/Library/Android/sdk" \
    "$HOME/Android/Sdk" \
    "/opt/homebrew/share/android-commandlinetools"; do
    if [[ -d "$cand/build-tools/34.0.0" ]]; then
      echo "$cand"; return
    fi
  done
  echo "ERROR: Android SDK not found (build-tools/34.0.0). Set ANDROID_HOME." >&2
  exit 1
}

resolve_adb() {
  if [[ -n "${ADB_BIN:-}" && -x "${ADB_BIN}" ]]; then
    echo "$ADB_BIN"; return
  fi
  if [[ -x "$SDK/platform-tools/adb$EXE" ]]; then
    echo "$SDK/platform-tools/adb$EXE"; return
  fi
  if command -v adb >/dev/null 2>&1; then
    command -v adb; return
  fi
  if [[ -x "/opt/homebrew/bin/adb" ]]; then
    echo "/opt/homebrew/bin/adb"; return
  fi
  echo "adb"
}

calc_sha256() {
  if command -v sha256sum >/dev/null 2>&1; then
    sha256sum "$@"
  else
    shasum -a 256 "$@"
  fi
}

SDK="$(resolve_sdk)"
BT="$SDK/build-tools/34.0.0"
AAPT="$BT/aapt2$EXE"
APKSIGNER="$BT/lib/apksigner.jar"
ZIPALIGN="$BT/zipalign$EXE"
ADB="$(resolve_adb)"

usage() {
  cat <<EOF
Usage: bash launcher/release-tools.sh <command> [args...]
  verify-release <apk>           Verify v3 signature, zipalign, aapt2 metadata, and bundle SHA-256
  archive-release <apk> [dir]    Archive verified APK to releases/<versionName>/ with SHA256SUMS.txt & version.json
  safe-install <apk> [--allow-downgrade]  Check device versionCode, stop UML, install, verify device SHA-256
  fix-unverified                 Move mislabeled launcher/releases/0.5 to releases/unverified/was-0.5-actual-0.8/
EOF
}

read_badging_field() {
  local apk="$1" field="$2"
  "$AAPT" dump badging "$apk" | head -n 1 | grep -oE "(^| )${field}='[^']*'" | head -n 1 | sed -E "s/.*${field}='([^']*)'/\1/"
}

cmd_verify_release() {
  local apk="${1:-$SCRIPT_DIR/U39-Containers.apk}"
  [ -f "$apk" ] || { echo "ERROR: APK not found: $apk" >&2; exit 1; }
  echo "=== verify-release: $apk ==="
  local pkg vc vn
  pkg=$(read_badging_field "$apk" "name")
  vc=$(read_badging_field "$apk" "versionCode")
  vn=$(read_badging_field "$apk" "versionName")
  [ -n "$pkg" ] && [ -n "$vc" ] && [ -n "$vn" ] || { echo "ERROR: Failed to parse aapt2 badging" >&2; exit 1; }
  echo "Metadata: package=$pkg versionCode=$vc versionName=$vn"
  "$ZIPALIGN" -c 4 "$apk"
  echo "zipalign -c 4: OK"
  java -jar "$APKSIGNER" verify --verbose "$apk" | grep -E 'Verifies|Scheme v3|Number of signers'
  calc_sha256 "$apk"
  echo "=== bundle/ SHA-256 ==="
  (cd "$ROOT_DIR" && calc_sha256 bundle/lib/* bundle/assets/*)
}

cmd_archive_release() {
  local apk="${1:-$SCRIPT_DIR/U39-Containers.apk}"
  cmd_verify_release "$apk"
  local pkg vc vn dest apk_sha built_at git_rev
  pkg=$(read_badging_field "$apk" "name")
  vc=$(read_badging_field "$apk" "versionCode")
  vn=$(read_badging_field "$apk" "versionName")
  dest="${2:-$ROOT_DIR/releases/$vn}"
  mkdir -p "$dest"
  if [ "$(cd "$(dirname "$apk")" && pwd)/$(basename "$apk")" != "$(cd "$dest" && pwd)/U39-Containers.apk" ]; then
    cp -f "$apk" "$dest/U39-Containers.apk"
  fi
  apk_sha=$(calc_sha256 "$dest/U39-Containers.apk" | awk '{print $1}')
  built_at=$(date -u +"%Y-%m-%dT%H:%M:%SZ")
  git_rev=$( (cd "$ROOT_DIR" && git rev-parse --short HEAD 2>/dev/null) || echo "no-git")

  (
    cd "$dest"
    calc_sha256 U39-Containers.apk > SHA256SUMS.txt
  )

  {
    echo "{"
    echo "  \"package\": \"$pkg\","
    echo "  \"versionCode\": $vc,"
    echo "  \"versionName\": \"$vn\","
    echo "  \"apkSha256\": \"$apk_sha\","
    echo "  \"archivedAtUtc\": \"$built_at\","
    echo "  \"gitCommit\": \"$git_rev\","
    echo "  \"bundleSha256\": {"
    local first=1
    for f in "$ROOT_DIR"/bundle/lib/* "$ROOT_DIR"/bundle/assets/*; do
      [ -f "$f" ] || continue
      local rel sha
      rel="${f#$ROOT_DIR/}"
      sha=$(calc_sha256 "$f" | awk '{print $1}')
      if [ "$first" -eq 0 ]; then echo ","; fi
      printf '    "%s": "%s"' "$rel" "$sha"
      first=0
    done
    echo ""
    echo "  }"
    echo "}"
  } > "$dest/version.json"

  echo "Archived verified release $vn (versionCode=$vc) -> $dest"
}

cmd_safe_install() {
  local apk="${1:-$SCRIPT_DIR/U39-Containers.apk}"
  local allow_downgrade=0
  if [ "${2:-}" = "--allow-downgrade" ]; then allow_downgrade=1; fi
  cmd_verify_release "$apk"

  local new_vc new_vn dev_vc
  new_vc=$(read_badging_field "$apk" "versionCode")
  new_vn=$(read_badging_field "$apk" "versionName")
  dev_vc=$("$ADB" shell dumpsys package local.u39.containers 2>/dev/null | grep -m1 'versionCode=' | sed -n 's/.*versionCode=\([0-9]*\).*/\1/p' | tr -d '\r' || true)
  dev_vc="${dev_vc:-0}"
  echo "Device versionCode=$dev_vc, New APK versionCode=$new_vc ($new_vn)"

  if [ "$new_vc" -lt "$dev_vc" ] && [ "$allow_downgrade" -eq 0 ]; then
    echo "ERROR: Refusing silent downgrade ($dev_vc -> $new_vc). Pass --allow-downgrade to override." >&2
    exit 2
  fi

  # Ensure UML is stopped before installing
  if "$ADB" shell 'ps -ef | grep -E "libuml-4k|librouter" | grep -v grep' >/dev/null 2>&1; then
    echo "Stopping running U39 Linux before install..."
    "$ADB" shell am startservice -a local.u39.containers.STOP -n local.u39.containers/.GuestService >/dev/null 2>&1 || true
    for i in $(seq 1 15); do
      sleep 1
      if ! "$ADB" shell 'ps -ef | grep -E "libuml-4k|librouter" | grep -v grep' >/dev/null 2>&1; then break; fi
    done
  fi
  "$ADB" shell am force-stop local.u39.containers || true
  sleep 1

  if [ "$new_vc" -lt "$dev_vc" ]; then
    "$ADB" install -r -d "$apk"
  else
    "$ADB" install -r "$apk"
  fi

  local apk_path pc_sha dev_sha
  apk_path=$("$ADB" shell pm path local.u39.containers | sed 's/^package://' | tr -d '\r')
  dev_sha=$("$ADB" shell "sha256sum $apk_path" | awk '{print $1}' | tr -d '\r')
  pc_sha=$(calc_sha256 "$apk" | awk '{print $1}')
  echo "PC  SHA-256: $pc_sha"
  echo "DEV SHA-256: $dev_sha"
  [ "$pc_sha" = "$dev_sha" ] || { echo "ERROR: Installed APK SHA-256 mismatch!" >&2; exit 3; }
  echo "safe-install: VERIFIED OK"
}

cmd_fix_unverified() {
  local bad="$SCRIPT_DIR/releases/0.5"
  local dst="$ROOT_DIR/releases/unverified/was-0.5-actual-0.8"
  if [ -d "$bad" ]; then
    mkdir -p "$ROOT_DIR/releases/unverified"
    mv "$bad" "$dst"
    cat > "$dst/NOTICE.txt" <<EOF
此目录原位于 launcher/releases/0.5，经 aapt2 dump badging 核验其实际元数据为：
versionCode=8, versionName=0.8 (SHA-256: 5ffb93b5d9cde8fae764d23f7911cd6564ea85b5400daeca4d0d18725a1e37d6)。
已按 1.2 版本归档规范移至 releases/unverified/，不再伪称为 0.5。
EOF
    echo "Moved mislabeled launcher/releases/0.5 -> $dst"
  else
    echo "launcher/releases/0.5 already cleaned up."
  fi
}

case "${1:-}" in
  verify-release) shift; cmd_verify_release "$@" ;;
  archive-release) shift; cmd_archive_release "$@" ;;
  safe-install) shift; cmd_safe_install "$@" ;;
  fix-unverified) cmd_fix_unverified ;;
  *) usage; exit 1 ;;
esac
