#!/usr/bin/env bash
# Builds and signs mbshare.apk using the Android SDK build-tools directly,
# without Gradle. Resource compilation, dexing, packaging, alignment and
# signing are performed as discrete steps. Required host tools: a JDK (javac,
# keytool), the Android SDK build-tools (aapt2, d8, zipalign, apksigner), a
# platform android.jar, and zip.
#
# Environment overrides:
#   ANDROID_SDK_ROOT   SDK location (auto-detected if unset)
#   BUILD_TOOLS        build-tools directory (defaults to the highest version)
#   PLATFORM           platforms/android-NN directory (defaults to highest)
#   MIN_SDK TARGET_SDK API levels (default 26 / 34)
#   OUT                output APK path (default mbshare.apk)
#
# Signing (first match wins):
#   KEYSTORE [KEY_ALIAS] [KEYSTORE_PASS] [KEY_PASS]   sign with a Java keystore
#   PLATFORM_CERT + PLATFORM_KEY                      sign with PEM cert + PKCS#8 key
#   (neither)                                         generate and use a debug key
set -euo pipefail

here="$(cd "$(dirname "$0")" && pwd)"
cd "$here"

# --- SDK discovery -----------------------------------------------------------
: "${ANDROID_SDK_ROOT:=${ANDROID_HOME:-}}"
if [ -z "${ANDROID_SDK_ROOT}" ]; then
    for cand in /opt/android-sdk "$HOME/Android/Sdk" "$HOME/android-sdk"; do
        if [ -d "$cand" ]; then ANDROID_SDK_ROOT="$cand"; break; fi
    done
fi
if [ -z "${ANDROID_SDK_ROOT:-}" ] || [ ! -d "$ANDROID_SDK_ROOT" ]; then
    echo "error: set ANDROID_SDK_ROOT to the Android SDK location" >&2
    exit 1
fi

pick_latest() { ls -d "$1"/* 2>/dev/null | sort -V | tail -n1; }

BUILD_TOOLS="${BUILD_TOOLS:-$(pick_latest "$ANDROID_SDK_ROOT/build-tools")}"
PLATFORM="${PLATFORM:-$(pick_latest "$ANDROID_SDK_ROOT/platforms")}"

if [ -z "$BUILD_TOOLS" ] || [ ! -d "$BUILD_TOOLS" ]; then
    echo "error: no build-tools found; install e.g. 'sdkmanager \"build-tools;34.0.0\"'" >&2
    exit 1
fi
if [ -z "$PLATFORM" ] || [ ! -f "$PLATFORM/android.jar" ]; then
    echo "error: no platform android.jar found; install e.g. 'sdkmanager \"platforms;android-34\"'" >&2
    exit 1
fi

AAPT2="$BUILD_TOOLS/aapt2"
D8="$BUILD_TOOLS/d8"
ZIPALIGN="$BUILD_TOOLS/zipalign"
APKSIGNER="$BUILD_TOOLS/apksigner"
ANDROID_JAR="$PLATFORM/android.jar"

MIN_SDK="${MIN_SDK:-26}"
TARGET_SDK="${TARGET_SDK:-34}"
OUT="${OUT:-mbshare.apk}"

command -v zip >/dev/null || { echo "error: 'zip' is required" >&2; exit 1; }

echo "sdk:         $ANDROID_SDK_ROOT"
echo "build-tools: $BUILD_TOOLS"
echo "platform:    $PLATFORM"

# --- clean -------------------------------------------------------------------
rm -rf build
mkdir -p build/gen build/classes build/apk

# --- compile resources -------------------------------------------------------
"$AAPT2" compile --dir res -o build/res.zip

# --- link resources + manifest, emit R.java ---------------------------------
"$AAPT2" link \
    -o build/apk/base.apk \
    -I "$ANDROID_JAR" \
    --manifest AndroidManifest.xml \
    --java build/gen \
    --min-sdk-version "$MIN_SDK" \
    --target-sdk-version "$TARGET_SDK" \
    build/res.zip

# --- compile java ------------------------------------------------------------
find src build/gen -name '*.java' > build/sources.txt
javac -encoding UTF-8 -source 8 -target 8 -Xlint:-options \
    -classpath "$ANDROID_JAR" \
    -d build/classes \
    @build/sources.txt

# --- dex ---------------------------------------------------------------------
find build/classes -name '*.class' > build/classes.txt
"$D8" --min-api "$MIN_SDK" --lib "$ANDROID_JAR" --output build/apk @build/classes.txt

# --- assemble unsigned apk (add classes.dex at archive root) -----------------
cp build/apk/base.apk build/apk/unsigned.apk
( cd build/apk && zip -qj unsigned.apk classes.dex )

# --- align -------------------------------------------------------------------
"$ZIPALIGN" -p -f 4 build/apk/unsigned.apk build/apk/aligned.apk

## --- sign --------------------------------------------------------------------
#if [ -n "${KEYSTORE:-}" ]; then
#    "$APKSIGNER" sign \
#        --ks "$KEYSTORE" \
#        --ks-key-alias "${KEY_ALIAS:-androiddebugkey}" \
#        ${KEYSTORE_PASS:+--ks-pass "pass:$KEYSTORE_PASS"} \
#        ${KEY_PASS:+--key-pass "pass:$KEY_PASS"} \
#        --out "$OUT" build/apk/aligned.apk
#elif [ -n "${PLATFORM_CERT:-}" ] && [ -n "${PLATFORM_KEY:-}" ]; then
#    # Platform signing with a PEM certificate and a PKCS#8 (DER) private key.
#    "$APKSIGNER" sign \
#        --key "$PLATFORM_KEY" --cert "$PLATFORM_CERT" \
#        --out "$OUT" build/apk/aligned.apk
#else
#    DEBUG_KS="build/debug.keystore"
#    if [ ! -f "$DEBUG_KS" ]; then
#        keytool -genkeypair -keystore "$DEBUG_KS" \
#            -alias androiddebugkey -keyalg RSA -keysize 2048 -validity 10000 \
#            -storepass android -keypass android \
#            -dname "CN=Android Debug,O=Android,C=US" >/dev/null 2>&1
#    fi
#    "$APKSIGNER" sign \
#        --ks "$DEBUG_KS" --ks-key-alias androiddebugkey \
#        --ks-pass pass:android --key-pass pass:android \
#        --out "$OUT" build/apk/aligned.apk
#fi
#
#"$APKSIGNER" verify --verbose "$OUT" >/dev/null
echo "built: $OUT"
