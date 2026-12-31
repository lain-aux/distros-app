#!/bin/bash
# Repackages the debug APK so it fits a chat attachment or a Drive upload.
#
# AGP stores classes*.dex uncompressed in a debug build (faster incremental
# install), which makes the APK 34 MB. Deflating just the dex brings it to about
# 12 MB; zipalign and apksigner then make it installable again. The dex bytes
# are identical to the build's own, so this is the same app, only packed
# differently.
#
#   bash package-small.sh            # writes /downloads/distros-debug-single.apk
set -euo pipefail
cd "$(dirname "$0")"

SDK=${ANDROID_HOME:-/tmp/toolchain/sdk}
BT=$SDK/build-tools/36.0.0
# zipalign and apksigner are linked against the SDK's libc++.
export LD_LIBRARY_PATH=$SDK/platform-tools/lib64
export JAVA_HOME=${JAVA_HOME:-/tmp/toolchain/jdk17}
export PATH=$JAVA_HOME/bin:$PATH

APK=app/build/outputs/apk/debug/app-debug.apk
OUT=/downloads/distros-debug-single.apk
TMP=$(mktemp -d)

python3 - "$APK" "$TMP/recompressed.apk" <<'PY'
import sys, zipfile
src, dst = sys.argv[1], sys.argv[2]
with zipfile.ZipFile(src) as zin, zipfile.ZipFile(dst, "w") as zout:
    for item in zin.infolist():
        data = zin.read(item.filename)
        if item.filename.startswith("classes") and item.filename.endswith(".dex"):
            zout.writestr(
                zipfile.ZipInfo(item.filename, date_time=item.date_time),
                data,
                compress_type=zipfile.ZIP_DEFLATED,
                compresslevel=9,
            )
        else:
            zout.writestr(item, data, compress_type=item.compress_type)
PY

$BT/zipalign -p -f 4 "$TMP/recompressed.apk" "$TMP/aligned.apk"
$BT/apksigner sign \
  --ks "$HOME/.android/debug.keystore" --ks-pass pass:android \
  --ks-key-alias androiddebugkey --key-pass pass:android \
  --out "$OUT" "$TMP/aligned.apk"
$BT/apksigner verify "$OUT"

# What is in the APK is what ships, so that is what gets checked. The source
# tree was already wrong once: the asset had been replaced but the constant the
# app reports and verifies against still named the previous build, so the fork
# in the APK was never the one the launch installed.
EXPECT=$(sed -n 's/.*const val SHA256 = "\([0-9a-f]*\)".*/\1/p' \
  app/src/main/java/dev/auroxion/distros/data/WlrootsLib.kt | head -1)
[ ${#EXPECT} -eq 64 ] || { echo "package-small: no library hash in WlrootsLib.kt" >&2; exit 1; }
GOT=$(unzip -p "$OUT" assets/wlroots/libwlroots-0.20.so | sha256sum | cut -d' ' -f1)
if [ "$GOT" != "$EXPECT" ]; then
  echo "package-small: the fork inside the APK is $GOT, but the app expects $EXPECT" >&2
  exit 1
fi
if [ "$GOT" != "e1513920aadfb994a27492312783e82d6c312c716db7f376bf8c7cf1d0f99fb1" ]; then
  echo "package-small: the fork inside the APK is $GOT, not wlroots v0.20.3-distros-9" >&2
  exit 1
fi
LIBS=$(unzip -l "$OUT" | grep -c 'assets/wlroots/lib/' || true)
if [ "$LIBS" -lt 24 ]; then
  echo "package-small: only $LIBS of the fork's libraries are in the APK" >&2
  exit 1
fi
echo "fork in APK: $GOT (distros-9), $LIBS libraries beside it"
# Two numbers, because the raw build's APK is the one that looks twice its size:
# AGP stores the dex uncompressed, this script deflates it, and nothing else
# changes. Saying both stops the packed file from looking like a different app.
RAW=$(stat -c %s "$APK")
echo "dex stored in the build's APK ($RAW bytes) and deflated in $OUT ($(stat -c %s "$OUT") bytes)"
rm -rf "$TMP"
ls -la "$OUT"
sha256sum "$OUT" | cut -d' ' -f1
