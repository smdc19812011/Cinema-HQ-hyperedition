#!/usr/bin/env bash
# Rebuild CinemaHQ-v9.1-streamfix.apk from the official v9.1 APK.
#
# Needs: JDK 17+, python3, and in tools/: apktool_2.10.0.jar, r8-8.5.35.jar,
# uber-apk-signer-1.3.0.jar, dex-tools-v2.4 (dex2jar). Pass your own keystore;
# an APK signed with a different key will not install over an existing streamfix build.
#
# Usage: build.sh <official-release.apk> <keystore> <alias> <password>
set -euo pipefail
APK=$1 KS=$2 ALIAS=$3 PASS=$4
HERE=$(cd "$(dirname "$0")" && pwd)
T=$HERE/tools
W=$(mktemp -d)

# 1. Compile the engine against the app's own (obfuscated) classes.
"$T"/dex-tools-v2.4/d2j-dex2jar.sh -f -o "$W/app.jar" "$APK"
mkdir -p "$W/classes" "$W/dex"
javac --release 8 -nowarn -cp "$HERE/stubs:$W/app.jar" -d "$W/classes" \
    $(find "$HERE/../src" "$HERE/stubs" -name '*.java')
java -cp "$T/r8-8.5.35.jar" com.android.tools.r8.D8 --release --min-api 24 \
    --classpath "$W/app.jar" --output "$W/dex" $(find "$W/classes/com" -name '*.class')

# 2. Decode, patch the hook points, rebuild.
java -jar "$T/apktool_2.10.0.jar" d -r -f -o "$W/dec" "$APK"
python3 "$HERE/apply_patches.py" "$W/dec"
java -jar "$T/apktool_2.10.0.jar" b "$W/dec" -o "$W/unsigned.apk"

# 3. Add the engine as classes4.dex, then zipalign + sign.
cp "$W/dex/classes.dex" "$W/classes4.dex"
(cd "$W" && python3 -c "import zipfile; z=zipfile.ZipFile('unsigned.apk','a',zipfile.ZIP_DEFLATED); z.write('classes4.dex'); z.close()")
java -jar "$T/uber-apk-signer-1.3.0.jar" -a "$W/unsigned.apk" --ks "$KS" --ksAlias "$ALIAS" \
    --ksPass "$PASS" --ksKeyPass "$PASS" -o "$W/out"
cp "$W"/out/*.apk ./CinemaHQ-v9.1-streamfix.apk
echo "built ./CinemaHQ-v9.1-streamfix.apk"
