#!/bin/bash
# Build in the Hark arm64 sandbox. Usage: ./build.sh <logname> [gradle tasks...]
# Default tasks: unit tests (incl. screenshots) + signed release APK. Log -> logs/<logname>.log (ends with GRADLE_EXIT n)
HERE=$(cd "$(dirname "$0")" && pwd)
cd /workspace/tools/arm64 && . ./env.sh && unset TORQUE_BUILD_ROOT
python3 mkprops.py >/dev/null     # proxy + static arm64 aapt2 override + offline robolectric jars -> $GRADLE_USER_HOME/gradle.properties
cd "$HERE"
export SNOOPLOG_BUILD_ROOT=/workspace/tools/arm64/build/snooplog
LOG=logs/${1:-build}.log; shift
mkdir -p logs
gradle --console=plain -Dorg.gradle.jvmargs="-Xmx1100m -XX:MaxMetaspaceSize=448m -XX:TieredStopAtLevel=1 -XX:+UseSerialGC" \
  ${@:-:app:testReleaseUnitTest :app:assembleRelease} > $LOG 2>&1
echo "GRADLE_EXIT $?" >> $LOG
