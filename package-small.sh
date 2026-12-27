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
rm -rf "$TMP"
ls -la "$OUT"
sha256sum "$OUT" | cut -d' ' -f1
