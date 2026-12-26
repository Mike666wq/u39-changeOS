#!/usr/bin/env bash
set -euo pipefail
cd "$(dirname "$0")"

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
      if [[ -x "$cand/javac" ]]; then
        export PATH="$cand:$PATH"
        break
      fi
    done
  fi
fi

resolve_sdk() {
  if [[ -n "${ANDROID_HOME:-}" && -d "${ANDROID_HOME}" ]]; then
    echo "$ANDROID_HOME"; return
  fi
  if [[ "$IS_WIN" -eq 1 && -n "${LOCALAPPDATA:-}" && -d "$LOCALAPPDATA/Android/Sdk" ]]; then
    echo "$LOCALAPPDATA/Android/Sdk"; return
  fi
  for cand in \
    "$(cd ../.. && pwd)/.android-sdk" \
    "$HOME/Library/Android/sdk" \
    "$HOME/Android/Sdk" \
    "/opt/homebrew/share/android-commandlinetools"; do
    if [[ -d "$cand/build-tools/34.0.0" && -f "$cand/platforms/android-34/android.jar" ]]; then
      echo "$cand"; return
    fi
  done
  echo "未找到 Android SDK (需要 build-tools/34.0.0 与 platforms/android-34/android.jar)，请设置 ANDROID_HOME" >&2
  exit 1
}

calc_sha256() {
  if command -v sha256sum >/dev/null 2>&1; then
    sha256sum "$@"
  else
    shasum -a 256 "$@"
  fi
}

sdk="$(resolve_sdk)"
b="$sdk/build-tools/34.0.0"
lib="$sdk/platforms/android-34/android.jar"
t=$(mktemp -d ./compile.XXXXXX)
trap 'rm -rf "$t"' EXIT
if [[ "$IS_WIN" -eq 1 ]] && command -v cygpath >/dev/null 2>&1; then
  export TEMP="$(cygpath -aw "$t")" TMP="$(cygpath -aw "$t")"
fi
mkdir -p "$t/classes" "$t/dex" "$t/assets" "$t/lib/arm64-v8a"
out=U39-Containers.apk
if [[ -s "../bundle/lib/libu39pty.so" ]]; then
  cp "../bundle/lib/libu39pty.so" "$t/lib/arm64-v8a/"
fi
case "${1:-}" in
  --empty) out=U39-Containers-empty.apk ;;
  '')
    for name in libu39pty.so librouter.so libuml-4k.so libumlstub-4k.so libqemu-system-aarch64.so libslirp.so libe2fsck.so libresize2fs.so libblkid.so libuuid.so libandroid-posix-semaphore.so libeasytier.so libeasytiercli.so libhev-socks5-tunnel.so; do
      path="../bundle/lib/$name"
      [[ -s "$path" ]] || { echo "缺少或为空 $path" >&2; exit 1; }
      cp "$path" "$t/lib/arm64-v8a/"
    done
    for name in check.gz system.sq nginx.tar; do
      path="../bundle/assets/$name"
      [[ -s "$path" ]] || { echo "缺少或为空 $path" >&2; exit 1; }
      cp "$path" "$t/assets/"
    done ;;
  *) exit 2 ;;
esac
src=app/src/main
"$b/aapt2$EXE" compile --dir "$src/res" -o "$t/res.zip"
"$b/aapt2$EXE" link --min-sdk-version 30 --target-sdk-version 30 --version-code 119 --version-name 11.8.0 -I "$lib" --manifest "$src/AndroidManifest.xml" -o "$t/base.apk" "$t/res.zip"
LIB_JARS=()
LIB_CP=""
if [[ -d libs ]]; then
  for jf in libs/*.jar; do
    [[ -f "$jf" ]] || continue
    LIB_JARS+=("$jf")
    if [[ -z "$LIB_CP" ]]; then LIB_CP="$jf"; else LIB_CP="$LIB_CP:$jf"; fi
  done
fi
JAVAC_CP="$lib"
if [[ -n "$LIB_CP" ]]; then JAVAC_CP="$lib:$LIB_CP"; fi
javac -encoding UTF-8 --release 8 -classpath "$JAVAC_CP" -d "$t/classes" "$src"/java/local/u39/containers/*.java "$src"/java/hev/sockstun/*.java
jar cf "$t/classes.jar" -C "$t/classes" .
java -cp "$b/lib/d8.jar" com.android.tools.r8.D8 --min-api 30 --lib "$lib" --output "$t/dex" "$t/classes.jar" "${LIB_JARS[@]}"
jar uf "$t/base.apk" -C "$t/dex" . -C "$t" assets -C "$t" lib
"$b/zipalign$EXE" -f 4 "$t/base.apk" "$t/aligned.apk"
if [[ -n "${U39_KEYSTORE:-}" && -f "${U39_KEYSTORE}" ]]; then
  ks_args=(--ks "$U39_KEYSTORE" --ks-pass "${U39_KEYSTORE_PASS:-env:U39_KEYSTORE_PASS}")
  [[ -n "${U39_KEY_ALIAS:-}" ]] && ks_args+=(--ks-key-alias "$U39_KEY_ALIAS")
  [[ -n "${U39_KEY_PASS:-}" ]] && ks_args+=(--key-pass "$U39_KEY_PASS")
  java -jar "$b/lib/apksigner.jar" sign "${ks_args[@]}" --out "$t/signed.apk" "$t/aligned.apk"
else
  debug_ks=""
  for cand in \
    "${USERPROFILE:-}/.android/debug.keystore" \
    "$HOME/.android/debug.keystore" \
    "$(cd ../.. && pwd)/.android/debug.keystore"; do
    if [[ -n "$cand" && -f "$cand" ]]; then
      debug_ks="$cand"
      break
    fi
  done
  [[ -n "$debug_ks" ]] || { echo "未找到 debug.keystore，请设置 U39_KEYSTORE 或放置于 ~/.android/debug.keystore" >&2; exit 1; }
  java -jar "$b/lib/apksigner.jar" sign --ks "$debug_ks" --ks-pass pass:android --out "$t/signed.apk" "$t/aligned.apk"
fi
java -jar "$b/lib/apksigner.jar" verify --verbose "$t/signed.apk"
"$b/zipalign$EXE" -c 4 "$t/signed.apk"
cp "$t/signed.apk" "$out"
calc_sha256 "$out"
