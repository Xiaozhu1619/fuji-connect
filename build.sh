#!/usr/bin/env bash
# Builds the APK with the Android command-line tools only (no Gradle, no AndroidX).
set -euo pipefail

ROOT="$(cd "$(dirname "$0")" && pwd)"
SDK="${ANDROID_SDK_ROOT:-$ROOT/../.tools/sdk}"
BT="$SDK/build-tools/35.0.0"
PLATFORM="$SDK/platforms/android-35/android.jar"
OUT="$ROOT/build/apk"
VERSION_NAME="1.8.7"
VERSION_CODE="29"

if [ ! -f "$PLATFORM" ]; then
  echo "Android SDK not found at $SDK (need platforms/android-35 and build-tools/35.0.0)" >&2
  exit 1
fi

python - "$OUT" <<'PY'
import os, shutil, sys
out = sys.argv[1]
if os.path.isdir(out):
    shutil.rmtree(out)
for sub in ("gen", "classes", "dex", "res"):
    os.makedirs(os.path.join(out, sub), exist_ok=True)
PY

echo "[1/6] aapt2 compile + link"
"$BT/aapt2.exe" compile --dir "$ROOT/app/src/main/res" -o "$OUT/res.zip"
"$BT/aapt2.exe" link -o "$OUT/base.apk" \
  -I "$PLATFORM" \
  --manifest "$ROOT/app/src/main/AndroidManifest.xml" \
  --java "$OUT/gen" \
  --min-sdk-version 29 --target-sdk-version 35 \
  --version-code "$VERSION_CODE" --version-name "$VERSION_NAME" \
  --auto-add-overlay \
  "$OUT/res.zip"

echo "[2/6] javac"
(
  cd "$ROOT"
  find app/src/main/java build/apk/gen -name "*.java" > build/apk/sources.txt
  mkdir -p build/apk/classes
  javac -encoding UTF-8 --release 11 -classpath "$PLATFORM" -d build/apk/classes @build/apk/sources.txt
)

echo "[3/6] d8"
mkdir -p "$OUT/dex"
(
  cd "$OUT/classes"
  java -cp "$BT/lib/d8.jar" com.android.tools.r8.D8 --release --lib "$PLATFORM" --min-api 29 \
    --output "$OUT/dex" $(find . -name "*.class")
)

echo "[4/6] add classes.dex"
python - "$OUT/base.apk" "$OUT/dex/classes.dex" "$OUT/unaligned.apk" <<'PY'
import shutil, sys, zipfile
base, dex, dest = sys.argv[1:4]
shutil.copyfile(base, dest)
with zipfile.ZipFile(dest, "a", zipfile.ZIP_DEFLATED) as z:
    z.write(dex, "classes.dex")
PY

echo "[5/6] zipalign + sign"
: "${ANDROID_KEYSTORE:?Set ANDROID_KEYSTORE}"
: "${ANDROID_KEY_ALIAS:?Set ANDROID_KEY_ALIAS}"
: "${ANDROID_STORE_PASS:?Set ANDROID_STORE_PASS}"
: "${ANDROID_KEY_PASS:?Set ANDROID_KEY_PASS}"
"$BT/zipalign.exe" -f -p 4 "$OUT/unaligned.apk" "$OUT/aligned.apk"
mkdir -p "$ROOT/dist"
java -jar "$BT/lib/apksigner.jar" sign \
  --ks "$ANDROID_KEYSTORE" --ks-key-alias "$ANDROID_KEY_ALIAS" \
  --ks-pass env:ANDROID_STORE_PASS --key-pass env:ANDROID_KEY_PASS \
  --out "$ROOT/dist/FujiSuperTransfer-$VERSION_NAME.apk" "$OUT/aligned.apk"
java -jar "$BT/lib/apksigner.jar" verify --verbose "$ROOT/dist/FujiSuperTransfer-$VERSION_NAME.apk"
