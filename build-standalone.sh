#!/bin/bash
# SPDX-License-Identifier: Apache-2.0
# Builds DeviceChecker.apk without Soong, from the SDK tools in an Android source
# tree's prebuilts (aapt2, a JDK, R8's D8, zipalign, apksigner), and signs it with
# the tree's AOSP test key. It only reads the tree and writes only below
# OUTPUT_DIR, so it can run beside a platform build of the same tree.
#
#   build-standalone.sh ANDROID_ROOT OUTPUT_DIR
#
# TARGET_SDK overrides the target SDK version, which defaults to the newest
# numbered SDK in prebuilts/sdk.
set -euo pipefail
export LC_ALL=C
HERE=$(CDPATH= cd -- "$(dirname "$0")" && pwd)
ROOT=${1:?usage: build-standalone.sh ANDROID_ROOT OUTPUT_DIR}
OUT=${2:?usage: build-standalone.sh ANDROID_ROOT OUTPUT_DIR}
ROOT=$(CDPATH= cd -- "$ROOT" && pwd)
mkdir -p "$OUT"
OUT=$(CDPATH= cd -- "$OUT" && pwd)
case "$OUT/" in "$ROOT"/*) echo "the output directory must be outside the source tree" >&2; exit 2 ;; esac

TOOLS=$ROOT/prebuilts/sdk/tools/linux
JDK=$ROOT/prebuilts/jdk/jdk21/linux-x86/bin
ANDROID_JAR=$ROOT/prebuilts/sdk/current/public/android.jar
LAMBDA_STUBS=$ROOT/prebuilts/sdk/tools/core-lambda-stubs.jar
D8=$ROOT/prebuilts/r8/r8.jar
KEYDIR=$ROOT/build/make/target/product/security
for f in "$TOOLS/bin/aapt2" "$TOOLS/bin/zipalign" "$TOOLS/lib/apksigner.jar" "$JDK/javac" "$JDK/java" "$ANDROID_JAR" \
	"$LAMBDA_STUBS" "$D8" \
	"$KEYDIR/testkey.pk8" "$KEYDIR/testkey.x509.pem"; do
	[ -e "$f" ] || { echo "missing $f" >&2; exit 2; }
done
MIN_SDK=30
TARGET_SDK=${TARGET_SDK:-$(ls "$ROOT/prebuilts/sdk" | sed -n 's/^\([0-9][0-9]*\)\(\.0\)\{0,1\}$/\1/p' | sort -n | tail -1)}
[ -n "$TARGET_SDK" ] || { echo "no numbered SDK in $ROOT/prebuilts/sdk; set TARGET_SDK" >&2; exit 2; }

work=$(mktemp -d "$OUT/.work.XXXXXX")
trap 'rm -rf "$work"' EXIT
mkdir "$work/gen" "$work/classes" "$work/dex"

# Resources, manifest and assets. The video samples stay uncompressed, so the
# app can hand MediaExtractor a file descriptor into the APK.
"$TOOLS/bin/aapt2" compile --dir "$HERE/res" -o "$work/res.zip"
"$TOOLS/bin/aapt2" link -o "$work/unsigned.apk" -I "$ANDROID_JAR" --manifest "$HERE/AndroidManifest.xml" \
	--min-sdk-version "$MIN_SDK" --target-sdk-version "$TARGET_SDK" --java "$work/gen" \
	-A "$HERE/assets" -0 .mp4 "$work/res.zip"

# Code: compiled against the public SDK alone, never the JDK's own classes, so
# an API Android lacks fails here rather than on the device. A boot class path
# needs Java 8 source; the lambda stubs stand in for the JDK's lambda factory.
"$JDK/javac" -source 8 -target 8 -bootclasspath "$ANDROID_JAR:$LAMBDA_STUBS" -encoding UTF-8 -Xlint:all,-options,-serial \
	-d "$work/classes" $(find "$HERE/src" "$work/gen" -name '*.java' | sort)
"$JDK/java" -cp "$D8" com.android.tools.r8.D8 --lib "$ANDROID_JAR" --min-api "$MIN_SDK" --release \
	--output "$work/dex" $(find "$work/classes" -name '*.class' | sort)
(CDPATH= cd -- "$work/dex" && zip -q -X "$work/unsigned.apk" classes.dex)

"$TOOLS/bin/zipalign" -f -p 4 "$work/unsigned.apk" "$work/aligned.apk"
"$JDK/java" -jar "$TOOLS/lib/apksigner.jar" sign --key "$KEYDIR/testkey.pk8" --cert "$KEYDIR/testkey.x509.pem" \
	--out "$OUT/DeviceChecker.apk" "$work/aligned.apk"
rm -f "$OUT/DeviceChecker.apk.idsig"

# What was built: the package and the signer (the AOSP test key).
"$TOOLS/bin/aapt2" dump badging "$OUT/DeviceChecker.apk" | grep -q "^package: name='app.iemu.idroid.devicechecker'" ||
	{ echo "DeviceChecker.apk is not the package app.iemu.idroid.devicechecker" >&2; exit 3; }
want=$(openssl x509 -in "$KEYDIR/testkey.x509.pem" -outform DER | sha256sum | cut -d' ' -f1)
got=$("$JDK/java" -jar "$TOOLS/lib/apksigner.jar" verify --print-certs "$OUT/DeviceChecker.apk" |
	sed -n 's/^Signer #1 certificate SHA-256 digest: //p')
[ "$got" = "$want" ] || { echo "DeviceChecker.apk is not signed with the AOSP test key ($got, expected $want)" >&2; exit 3; }
echo "DeviceChecker.apk: target SDK $TARGET_SDK, signed by the AOSP test key $want"
(CDPATH= cd -- "$OUT" && sha256sum DeviceChecker.apk)
