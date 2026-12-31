#!/bin/bash
# Builds the debug APK and prints where it is. Run tools-setup.sh first on a
# fresh box.
set -euo pipefail
cd "$(dirname "$0")"
export JAVA_HOME=/tmp/toolchain/jdk17
export GRADLE_USER_HOME=/tmp/gradle-home
export ANDROID_HOME=/tmp/toolchain/sdk
export PATH="$JAVA_HOME/bin:$PATH"

# Two boxes of memory here, so: one worker, a serial GC, no parallel builds.
# R8 takes longer than a single 120-second call, which is why the debug build is
# unminified and the APK is delivered in parts. `assembleRelease` shrinks it when
# there is a longer window.
/tmp/toolchain/gradle-9.9.4/bin/gradle :app:assembleDebug --offline --console=plain "$@"
ls -la app/build/outputs/apk/debug/app-debug.apk
# The build's own APK stores the dex uncompressed and is about twice the size of
# the one that ships. Pack it here so there is one artifact, not two numbers.
bash package-small.sh
