#!/bin/bash
# Rebuilds the Android build toolchain from scratch. /tmp does not survive an
# environment rebuild, and the toolchain is too big for the workspace budget, so
# this script is what makes a fresh box able to build the app again.
#
#   bash tools-setup.sh          # downloads and unpacks everything
#   bash build.sh                # builds the debug APK
#
# Versions are pinned because they are what this project actually built with on
# 23 December 2026: Compose 1.13 / Material3 1.5 refuse AGP 8.x, AGP 9 refuses
# the org.jetbrains.kotlin.android plugin, and Kotlin 2.5 needs Gradle 8.14+.

set -euo pipefail

T=/tmp/toolchain
SDK=$T/sdk
mkdir -p "$T"

# 1. JDK 17 (AGP 9 needs 17, not 11)
if [ ! -x "$T/jdk17/bin/java" ]; then
  curl -sSL -o "$T/jdk.tar.gz" https://corretto.aws/downloads/latest/amazon-corretto-17-x64-linux-jdk.tar.gz
  tar xzf "$T/jdk.tar.gz" -C "$T"
  mv "$T"/amazon-corretto-17* "$T/jdk17"
  rm "$T/jdk.tar.gz"
fi

# 2. Gradle 9.9.4 (AGP 9.5 needs Gradle 9.1+)
if [ ! -x "$T/gradle-9.9.4/bin/gradle" ]; then
  curl -sSL -o "$T/gradle.zip" https://services.gradle.org/distributions/gradle-9.9.4-bin.zip
  unzip -q "$T/gradle.zip" -d "$T"
  rm "$T/gradle.zip"
fi

# 3. Build tools 36.0.0 and the command line tools
if [ ! -x "$SDK/build-tools/36.0.0/aapt2" ]; then
  mkdir -p "$SDK/cmdline-tools"
  curl -sSL -o "$T/cmdline-tools.zip" https://dl.google.com/android/repository/commandlinetools-linux-11076708_latest.zip
  unzip -q "$T/cmdline-tools.zip" -d "$SDK/cmdline-tools"
  mv "$SDK/cmdline-tools/cmdline-tools" "$SDK/cmdline-tools/latest"
  rm "$T/cmdline-tools.zip"
  # The shipped sdkmanager script uses lib/*, but the jars sit in lib subfolders,
  # so this wrapper builds the classpath itself.
  cat > "$T/sdkmanager" <<'SH'
#!/bin/bash
export JAVA_HOME=/tmp/toolchain/jdk17
L=/tmp/toolchain/sdk/cmdline-tools/latest
CP=$(find $L/lib -name '*.jar' | tr '\n' ':')
exec $JAVA_HOME/bin/java -Xmx900m -cp "$CP" com.android.sdklib.tool.sdkmanager.SdkManagerCli --sdk_root=/tmp/toolchain/sdk "$@"
SH
  chmod +x "$T/sdkmanager"
  yes | "$T/sdkmanager" --licenses >/dev/null || true
  "$T/sdkmanager" --install "build-tools;36.0.0" >/dev/null
fi

# 4. Platform 37.1. Extracted by hand from the platform zip because the full
#    package is thousands of small files and the unzip is the slow part; AGP
#    needs android.jar, core-for-system-modules.jar (its absence is the "provider
#    has no value available" error), build.prop, source.properties and package.xml.
if [ ! -f "$SDK/platforms/android-37/android.jar" ]; then
  curl -sSL -o "$T/plat37.zip" https://dl.google.com/android/repository/platform-37.1_r01.zip
  mkdir -p "$SDK/platforms/android-37"
  unzip -o -q "$T/plat37.zip" \
    'android-37.1/android.jar' 'android-37.1/build.prop' 'android-37.1/source.properties' \
    'android-37.1/core-for-system-modules.jar' 'android-37.1/framework.aidl' -d "$T/x37"
  cp "$T"/x37/android-37.1/* "$SDK/platforms/android-37/"
  rm -rf "$T/x37" "$T/plat37.zip"
  # package.xml is what tells AGP which API level this directory is.
  sed -e 's/platforms;android-36/platforms;android-37/' \
      -e 's|<api-level>36</api-level>|<api-level>37</api-level>|' \
      -e 's|<extension-level>17</extension-level>|<extension-level>1</extension-level>|' \
      "$SDK/platforms/android-36/package.xml" > "$SDK/platforms/android-37/package.xml" 2>/dev/null || true
fi

printf 'sdk.dir=%s\n' "$SDK" > "$(dirname "$0")/local.properties"
echo "toolchain ready at $T"
