#!/bin/sh
# Build Freefall for Android without Gradle, using the Termux toolchain:
#   kotlinc, aapt2, d8, apksigner, JDK, and an android.jar.
#
# One-time setup: tools/fetch-sdk.sh downloads android.jar (API 35).
# Then: ./build.sh   ->   build/freefall.apk (debug-signed, installable)
set -eu
cd "$(dirname "$0")"

SDK="${ANDROID_JAR:-.tools/android.jar}"
KOTLIN_LIB="${KOTLIN_STDLIB:-/data/user/0/ai.antialp/files/usr/opt/kotlin/lib/kotlin-stdlib.jar}"
OUT=build

[ -f "$SDK" ] || { echo "missing $SDK: run tools/fetch-sdk.sh" >&2; exit 2; }
[ -f "$KOTLIN_LIB" ] || { echo "missing $KOTLIN_LIB: set KOTLIN_STDLIB" >&2; exit 2; }

rm -rf "$OUT"
mkdir -p "$OUT/classes" "$OUT/dex" "$OUT/gen"

echo "==> resources (aapt2)"
aapt2 compile --dir app/src/main/res -o "$OUT/res.zip"
aapt2 link -o "$OUT/base.apk" -I "$SDK" \
    --manifest app/src/main/AndroidManifest.xml \
    -R "$OUT/res.zip" --java "$OUT/gen" --auto-add-overlay

echo "==> kotlin"
kotlinc app/src/main/java -classpath "$SDK" -d "$OUT/classes"

echo "==> R.java"
javac --release 8 -classpath "$SDK" -d "$OUT/classes" "$OUT/gen/ai/freefall/android/R.java"

echo "==> dex (d8)"
# shellcheck disable=SC2046
d8 --lib "$SDK" --min-api 31 --release --output "$OUT/dex" \
    $(find "$OUT/classes" -name '*.class') "$KOTLIN_LIB"

echo "==> package"
cp "$OUT/base.apk" "$OUT/unsigned.apk"
(cd "$OUT/dex" && zip -q ../unsigned.apk classes.dex)

echo "==> sign"
KS="$OUT/debug.keystore"
if [ ! -f "$KS" ]; then
    keytool -genkeypair -keystore "$KS" -storepass android -keypass android \
        -alias androiddebugkey -dname "CN=Android Debug,O=Android,C=US" \
        -keyalg RSA -keysize 2048 -validity 10000 >/dev/null 2>&1
fi
apksigner sign --ks "$KS" --ks-pass pass:android --key-pass pass:android \
    --out "$OUT/freefall.apk" "$OUT/unsigned.apk"
apksigner verify "$OUT/freefall.apk"

echo "==> done: $OUT/freefall.apk"
ls -l "$OUT/freefall.apk"
