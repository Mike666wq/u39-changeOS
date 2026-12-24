#!/usr/bin/env bash
set -euo pipefail
cd "$(dirname "$0")"
export MSYS2_ARG_CONV_EXCL='*'
sdk="${ANDROID_HOME:-$LOCALAPPDATA/Android/Sdk}"
b="$sdk/build-tools/34.0.0"
lib="$sdk/platforms/android-34/android.jar"
t=$(mktemp -d ./compile.XXXXXX)
trap 'rm -rf "$t"' EXIT
export TEMP="$(cygpath -aw "$t")" TMP="$(cygpath -aw "$t")"
mkdir -p "$t/classes" "$t/dex" "$t/assets" "$t/lib/arm64-v8a"
out=U39-Containers.apk
if [[ -s "../bundle/lib/libu39pty.so" ]]; then
  cp "../bundle/lib/libu39pty.so" "$t/lib/arm64-v8a/"
fi
case "${1:-}" in
  --empty) out=U39-Containers-empty.apk ;;
  '')
    for name in libu39pty.so librouter.so libuml-4k.so libumlstub-4k.so libqemu-system-aarch64.so libslirp.so libe2fsck.so libresize2fs.so libblkid.so libuuid.so libandroid-posix-semaphore.so; do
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
"$b/aapt2.exe" link --min-sdk-version 30 --target-sdk-version 30 --version-code 76 --version-name 7.0.0-M1 -I "$lib" --manifest "$src/AndroidManifest.xml" -o "$t/base.apk"
javac -encoding UTF-8 --release 8 -classpath "$lib" -d "$t/classes" "$src"/java/local/u39/containers/*.java
jar cf "$t/classes.jar" -C "$t/classes" .
java -cp "$b/lib/d8.jar" com.android.tools.r8.D8 --min-api 30 --lib "$lib" --output "$t/dex" "$t/classes.jar"
jar uf "$t/base.apk" -C "$t/dex" classes.dex -C "$t" assets -C "$t" lib
"$b/zipalign.exe" -f 4 "$t/base.apk" "$t/aligned.apk"
if [[ -n "${U39_KEYSTORE:-}" && -f "${U39_KEYSTORE}" ]]; then
  ks_args=(--ks "$U39_KEYSTORE" --ks-pass "${U39_KEYSTORE_PASS:-env:U39_KEYSTORE_PASS}")
  [[ -n "${U39_KEY_ALIAS:-}" ]] && ks_args+=(--ks-key-alias "$U39_KEY_ALIAS")
  [[ -n "${U39_KEY_PASS:-}" ]] && ks_args+=(--key-pass "$U39_KEY_PASS")
  java -jar "$b/lib/apksigner.jar" sign "${ks_args[@]}" --out "$t/signed.apk" "$t/aligned.apk"
else
  java -jar "$b/lib/apksigner.jar" sign --ks "$USERPROFILE/.android/debug.keystore" --ks-pass pass:android --out "$t/signed.apk" "$t/aligned.apk"
fi
java -jar "$b/lib/apksigner.jar" verify --verbose "$t/signed.apk"
"$b/zipalign.exe" -c 4 "$t/signed.apk"
cp "$t/signed.apk" "$out"
sha256sum "$out"
