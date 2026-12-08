#!/usr/bin/env bash
set -euo pipefail

here=$(cd -- "$(dirname -- "${BASH_SOURCE[0]}")" && pwd)
output=${1:?Pass an output APK path}
output=$(realpath -m -- "$output")
sdk=${ANDROID_HOME:-"$HOME/Android/Sdk"}
android_tools="$sdk/build-tools/36.0.0"
platform="$sdk/platforms/android-36/android.jar"
if [[ -n ${JAVA_HOME:-} ]]; then export PATH="$JAVA_HOME/bin:$PATH"; fi
work=$(mktemp -d)
trap 'rm -rf -- "$work"' EXIT
cd -- "$work"
mkdir classes dex
cat > AndroidManifest.xml <<'MANIFEST'
<manifest xmlns:android="http://schemas.android.com/apk/res/android" package="com.doview.dictation.eval">
    <uses-sdk android:minSdkVersion="26" android:targetSdkVersion="36"/>
    <application android:testOnly="true" android:label="Dictation history eval"/>
    <instrumentation android:name=".HistoryEval" android:targetPackage="com.doview.dictation.debug"/>
</manifest>
MANIFEST
javac --release 8 -cp "$platform" -d classes "$here/HistoryEval.java"
find classes -type f -name '*.class' -print0 | xargs -0 "$android_tools/d8" --lib "$platform" --min-api 26 --output dex
"$android_tools/aapt2" link -I "$platform" --manifest AndroidManifest.xml -o unsigned.apk
zip -j -q unsigned.apk dex/classes.dex
"$android_tools/zipalign" -f 4 unsigned.apk aligned.apk
"$android_tools/apksigner" sign --ks "${ANDROID_DEBUG_KEYSTORE:-"$HOME/.android/debug.keystore"}" --ks-pass pass:android --out "$output" aligned.apk
"$android_tools/apksigner" verify "$output"
