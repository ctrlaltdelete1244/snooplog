#!/usr/bin/env bash
# Publish a Snooplog release over Uplink (Drive folder "Uplink - Snooplog" on fyrefox.drew@gmail.com).
#   ./publish_update.sh release/Snooplog-1.1.0.apk "First change" "Second change"
#   FORCE=1 ./publish_update.sh ...   re-publishes the same versionCode (e.g. a rebuilt APK)
# Bump versionCode/versionName in app/build.gradle.kts first and build with ./build.sh (signs with keystore/).
# Needs gws signed in to that Drive account (in Hark: shell credentials google / fyrefox.drew@gmail.com).
set -euo pipefail
HERE=$(cd "$(dirname "$0")" && pwd)
APK=$(readlink -f "${1:?usage: publish_update.sh <apk> [note...]}"); shift
MANIFEST=1SWPnVB2wA_2lGq6FjgEhQz57Aih6Mefr
FOLDER=1sM81gOYlPgAMjF0i7R3xZRv2UnjTyVUt
SIGNER=fb32e3d1aaf9e8e7b99a731e1c264bf0474b5ab1915a549cb9c3d90dfecdc48e
T=/workspace/tools/arm64
export AAPT2=$T/sdk/build-tools/34.0.0/aapt2 APKSIGNER_JAR=$T/sdk/build-tools/34.0.0/lib/apksigner.jar JAVA=$T/jdk-17.0.21.1+2/bin/java
NOTES=(); for n in "$@"; do NOTES+=(--note "$n"); done
cd "$HERE"   # gws uploads only from under the current directory
exec "$HERE/uplink/publish.sh" --manifest "$MANIFEST" --folder "$FOLDER" --signer "$SIGNER" --app "Snooplog" \
  --apk "$APK" ${FORCE:+--force} "${NOTES[@]+"${NOTES[@]}"}"
