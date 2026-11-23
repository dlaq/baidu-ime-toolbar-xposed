#!/usr/bin/env bash
set -euo pipefail

ROOT_DIR="$(cd "$(dirname "$0")" && pwd)"
OUT_APK="${OUT_APK:-$ROOT_DIR/dist/baidu-ime-toolbar-xposed.apk}"
JAVA_HOME="${JAVA_HOME:-/home/user/dev/jdk-17}"
export JAVA_HOME
export PATH="$JAVA_HOME/bin:$PATH"
ANDROID_SDK="${ANDROID_SDK_ROOT:-/home/user/dev/android-sdk}"
BUILD_TOOLS="$ANDROID_SDK/build-tools/35.0.0"
ANDROID_JAR="$ANDROID_SDK/platforms/android-35/android.jar"
KEYSTORE="${HOME}/.android/debug.keystore"

BUILD_DIR="$ROOT_DIR/build"
rm -rf "$BUILD_DIR"
mkdir -p "$BUILD_DIR/classes" "$BUILD_DIR/res_flat" "$BUILD_DIR/dex" "$(dirname "$OUT_APK")"

echo "[1/5] Compiling Java sources against Android 35 + Xposed stubs..."
"$JAVA_HOME/bin/javac" \
  -source 11 -target 11 \
  -encoding UTF-8 \
  -classpath "$ANDROID_JAR" \
  -d "$BUILD_DIR/classes" \
  $(find "$ROOT_DIR/stubs" "$ROOT_DIR/src" -name '*.java')

echo "[2/5] Running d8 ONLY on module classes (excluding Xposed API stubs)..."
MODULE_CLASSES=$(find "$BUILD_DIR/classes/app" -name '*.class')
"$BUILD_TOOLS/d8" \
  --min-api 26 \
  --lib "$ANDROID_JAR" \
  --output "$BUILD_DIR/dex" \
  $MODULE_CLASSES

echo "[3/5] Compiling and linking resources with aapt2..."
"$BUILD_TOOLS/aapt2" compile \
  --dir "$ROOT_DIR/res" \
  -o "$BUILD_DIR/res_flat/resources.zip"

"$BUILD_TOOLS/aapt2" link \
  -I "$ANDROID_JAR" \
  --manifest "$ROOT_DIR/AndroidManifest.xml" \
  -A "$ROOT_DIR/assets" \
  -o "$BUILD_DIR/unsigned.apk" \
  "$BUILD_DIR/res_flat/resources.zip"

echo "[4/5] Adding classes.dex and aligning..."
(cd "$BUILD_DIR/dex" && zip -q "$BUILD_DIR/unsigned.apk" classes.dex)
"$BUILD_TOOLS/zipalign" -f -p 4 "$BUILD_DIR/unsigned.apk" "$BUILD_DIR/aligned.apk"

echo "[5/5] Signing APK..."
if [ ! -f "$KEYSTORE" ]; then
  mkdir -p "$(dirname "$KEYSTORE")"
  "$JAVA_HOME/bin/keytool" -genkeypair -v \
    -keystore "$KEYSTORE" \
    -storepass android -keypass android \
    -alias androiddebugkey \
    -keyalg RSA -keysize 2048 -validity 10000 \
    -dname "CN=Android Debug,O=Android,C=US"
fi

"$BUILD_TOOLS/apksigner" sign \
  --ks "$KEYSTORE" \
  --ks-pass pass:android \
  --key-pass pass:android \
  --ks-key-alias androiddebugkey \
  --out "$OUT_APK" \
  "$BUILD_DIR/aligned.apk"

"$BUILD_TOOLS/apksigner" verify --verbose "$OUT_APK"
echo "Built: $OUT_APK"
