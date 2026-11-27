#!/usr/bin/env bash
# Builds build/framehub.apk (+ .sha256) without Gradle.
#
# Needs: JDK 17+, Android SDK with build-tools and platforms/android-34, zip.
# Locations come from the environment (ANDROID_HOME, JAVA_HOME) or from an optional ./local.env (git-ignored).
#
# Version:  VERSION=1.2.3 ./build.sh      -> versionName 1.2.3, versionCode 10203 (MAJOR*10000 + MINOR*100 + PATCH)
# Signing:  KEYSTORE=path KS_PASS=... KEY_ALIAS=... KEY_PASS=...   (defaults to ~/.android/debug.keystore)
set -euo pipefail
cd "$(dirname "$0")"
[ -f local.env ] && . ./local.env
: "${ANDROID_HOME:?set ANDROID_HOME (or put it in local.env)}"
[ -n "${JAVA_HOME:-}" ] && PATH="$JAVA_HOME/bin:$PATH"

VERSION="${VERSION:-0.0.0}"
IFS=. read -r MA MI PA <<< "$VERSION"
CODE=$((MA * 10000 + MI * 100 + PA))

BT="$(ls -d "$ANDROID_HOME"/build-tools/* | sort -V | tail -1)"
JAR="$ANDROID_HOME/platforms/android-34/android.jar"
KEYSTORE="${KEYSTORE:-$HOME/.android/debug.keystore}"
KS_PASS="${KS_PASS:-android}"; KEY_ALIAS="${KEY_ALIAS:-androiddebugkey}"; KEY_PASS="${KEY_PASS:-$KS_PASS}"

rm -rf build && mkdir -p build/gen build/classes
"$BT/aapt2" compile --dir res -o build/res.zip
"$BT/aapt2" link -o build/base.apk -I "$JAR" --manifest AndroidManifest.xml build/res.zip \
  --java build/gen --min-sdk-version 23 --target-sdk-version 28 --version-code "$CODE" --version-name "$VERSION"
javac -nowarn -source 8 -target 8 -classpath "$JAR" -d build/classes \
  src/net/local/framehub/*.java build/gen/net/local/framehub/R.java
"$BT/d8" --min-api 23 --lib "$JAR" --output build $(find build/classes -name '*.class')
(cd build && zip -qj base.apk classes.dex)
"$BT/zipalign" -f 4 build/base.apk build/aligned.apk
"$BT/apksigner" sign --ks "$KEYSTORE" --ks-pass "pass:$KS_PASS" --key-pass "pass:$KEY_PASS" --ks-key-alias "$KEY_ALIAS" \
  --out build/framehub.apk build/aligned.apk
(cd build && sha256sum framehub.apk > framehub.apk.sha256)
echo "Built build/framehub.apk ($VERSION, code $CODE)"
