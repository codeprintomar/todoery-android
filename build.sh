#!/usr/bin/env bash
# Build the native-WebView "To Do Task" (Todoery) APK.
#
# Takes the shipped TWA APK in base/todoery.apk, swaps the launcher for the
# in-app WebView activity (autofill switched off everywhere), adds the compiled
# activity as classes2.dex, and signs the result.
#
# Required environment:
#   JAVA_HOME        JDK 11+ (javac, java)
#   APKTOOL_JAR      path to apktool 2.11.x jar
#   BUILD_TOOLS      dir with d8, zipalign, apksigner, aapt2
#   ANDROID_JAR      path to platform android.jar
# Optional (signing):
#   KEYSTORE_PATH    keystore file (or KEYSTORE_BASE64 to decode one)
#   KEYSTORE_PASS    store password
#   KEY_ALIAS        key alias
#   KEY_PASS         key password (defaults to KEYSTORE_PASS)
# With no keystore a throwaway dev key is generated and the APK is named -dev.
set -euo pipefail

cd "$(dirname "$0")"

: "${JAVA_HOME:?JAVA_HOME is required}"
: "${APKTOOL_JAR:?APKTOOL_JAR is required}"
: "${BUILD_TOOLS:?BUILD_TOOLS is required}"
: "${ANDROID_JAR:?ANDROID_JAR is required}"

JAVA="$JAVA_HOME/bin/java"
JAVAC="$JAVA_HOME/bin/javac"

WORK="$(mktemp -d)"
trap 'rm -rf "$WORK"' EXIT
mkdir -p dist

echo "== 1/6 decode base APK"
"$JAVA" -jar "$APKTOOL_JAR" d -f -o "$WORK/base" base/todoery.apk >/dev/null

echo "== 2/6 patch manifest"
python3 tools/patch_manifest.py "$WORK/base"

echo "== 3/6 compile WebView activity"
mkdir -p "$WORK/classes" "$WORK/dex"
if ! "$JAVAC" -encoding UTF-8 -source 8 -target 8 -bootclasspath "$ANDROID_JAR" \
  -d "$WORK/classes" src/com/codeprint/tasks/WebViewActivity.java > "$WORK/javac.log" 2>&1; then
  cat "$WORK/javac.log"
  exit 1
fi
grep -v 'bootstrap class path' "$WORK/javac.log" || true
# shellcheck disable=SC2046
"$BUILD_TOOLS/d8" --min-api 24 --lib "$ANDROID_JAR" --output "$WORK/dex" \
  $(find "$WORK/classes" -name '*.class')

echo "== 4/6 rebuild APK"
"$JAVA" -jar "$APKTOOL_JAR" b "$WORK/base" -o "$WORK/unsigned.apk" >/dev/null
cp "$WORK/dex/classes.dex" "$WORK/classes2.dex"
(cd "$WORK" && zip -q -j unsigned.apk classes2.dex)
"$BUILD_TOOLS/zipalign" -p -f 4 "$WORK/unsigned.apk" "$WORK/aligned.apk"

echo "== 5/6 sign"
if [ -n "${KEYSTORE_BASE64:-}" ] && [ -z "${KEYSTORE_PATH:-}" ]; then
  printf '%s' "$KEYSTORE_BASE64" | base64 -d > "$WORK/keystore.jks"
  KEYSTORE_PATH="$WORK/keystore.jks"
fi
if [ -n "${KEYSTORE_PATH:-}" ]; then
  : "${KEYSTORE_PASS:?KEYSTORE_PASS is required with a keystore}"
  : "${KEY_ALIAS:?KEY_ALIAS is required with a keystore}"
  OUT="dist/ToDoTask-${VERSION:-2.0}-signed.apk"
  "$BUILD_TOOLS/apksigner" sign \
    --ks "$KEYSTORE_PATH" --ks-key-alias "$KEY_ALIAS" \
    --ks-pass "pass:$KEYSTORE_PASS" --key-pass "pass:${KEY_PASS:-$KEYSTORE_PASS}" \
    --out "$OUT" "$WORK/aligned.apk"
else
  echo "!! no keystore supplied: signing with a throwaway dev key"
  keytool -genkeypair -keystore "$WORK/dev.jks" -alias dev -storepass devpass \
    -keypass devpass -dname "CN=Dev Only" -keyalg RSA -keysize 2048 -validity 1000 >/dev/null 2>&1
  OUT="dist/ToDoTask-${VERSION:-2.0}-dev.apk"
  "$BUILD_TOOLS/apksigner" sign --ks "$WORK/dev.jks" --ks-key-alias dev \
    --ks-pass pass:devpass --key-pass pass:devpass --out "$OUT" "$WORK/aligned.apk"
fi

echo "== 6/6 verify"
"$BUILD_TOOLS/apksigner" verify --print-certs "$OUT" | head -4
"$BUILD_TOOLS/aapt2" dump badging "$OUT" | grep -E "^package|^launchable-activity|^minSdk|^targetSdk"
echo "-- autofill flags in manifest"
"$BUILD_TOOLS/aapt2" dump xmltree "$OUT" --file AndroidManifest.xml \
  | grep -E "importantForAutofill|WebViewActivity" | sed 's/^ */  /'
echo "-- classes2.dex present"
unzip -l "$OUT" | grep -E "classes[0-9]*\.dex"
ls -l "$OUT"
