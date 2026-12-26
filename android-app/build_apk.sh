#!/usr/bin/env bash
set -euo pipefail
export LANG=C.UTF-8 LC_ALL=C.UTF-8
source ~/workspace/tools/env.sh
cd "$(dirname "$0")"
BT="$ANDROID_HOME/build-tools/36.0.0"
ANDROID_JAR="$ANDROID_HOME/platforms/android-36/android.jar"
KEYSTORE="$ANDROID_HOME/.android/debug.keystore"
OUT_DIR="build/app/outputs/apk/release"
WORK="build/manual"
# 版本号单点源：只改 BuildVersion.java，manifest/界面/UA/APK文件名同源注入
BV="app/src/main/java/com/musecenter/musedashboard/BuildVersion.java"
VERSION_NAME="$(sed -n 's/.*String NAME = "\([0-9.]*\)".*/\1/p' "$BV")"
VERSION_CODE="$(sed -n 's/.*int CODE = \([0-9]*\).*/\1/p' "$BV")"
[ -n "$VERSION_NAME" ] && [ -n "$VERSION_CODE" ] || { echo "FAIL: BuildVersion 解析失败"; exit 1; }
echo "BuildVersion: $VERSION_NAME / $VERSION_CODE"
cleanup(){ rm -rf "$WORK"; }
trap cleanup EXIT
rm -rf "$WORK"; mkdir -p "$WORK/compiled" "$WORK/gen" "$WORK/classes" "$WORK/dex" "$OUT_DIR"
"$BT/aapt2" compile --dir app/src/main/res -o "$WORK/compiled/res.zip"
"$BT/aapt2" link -o "$WORK/unsigned.apk" -I "$ANDROID_JAR" --manifest app/src/main/AndroidManifest.xml --java "$WORK/gen" --min-sdk-version 30 --target-sdk-version 36 --version-code "$VERSION_CODE" --version-name "$VERSION_NAME" "$WORK/compiled/res.zip"
find app/src/main/java voice/android-lib/java-api "$WORK/gen" -name "*.java" > "$WORK/sources.txt"
javac -g:none -encoding UTF-8 -source 8 -target 8 -cp "$ANDROID_JAR:app/libs/webkit-classes.jar" -d "$WORK/classes" @"$WORK/sources.txt"
(cd "$WORK/classes" && jar xf "$OLDPWD/app/libs/webkit-classes.jar" 2>/dev/null || unzip -q -o "$OLDPWD/app/libs/webkit-classes.jar")
# shared-packer: R8 全量混淆（mapping 归档不外发）
jar cf "$WORK/classes.jar" -C "$WORK/classes" .
java -cp "$ANDROID_HOME/cmdline-tools/latest/lib/r8.jar" com.android.tools.r8.R8 --release --min-api 30 --lib "$ANDROID_JAR" --pg-conf proguard-rules.pro --pg-map-output "build/mapping-$VERSION_NAME.txt" --output "$WORK/dex" "$WORK/classes.jar"
cp "$WORK/unsigned.apk" "$WORK/with-dex.apk"
(cd "$WORK/dex" && zip -q -X "../with-dex.apk" classes.dex)
mkdir -p "$WORK/lib/arm64-v8a"
cp voice/android-lib/extracted-static/arm64-v8a/libsherpa-onnx-jni.so "$WORK/lib/arm64-v8a/"
(cd "$WORK" && zip -q -9 -X with-dex.apk lib/arm64-v8a/libsherpa-onnx-jni.so)
"$BT/zipalign" -f -p 4 "$WORK/with-dex.apk" "$WORK/aligned.apk"
APK="$OUT_DIR/2026-12-26_Muse中心_v$VERSION_NAME.apk"
"$BT/apksigner" sign --ks "$KEYSTORE" --ks-pass pass:android --ks-key-alias androiddebugkey --key-pass pass:android --out "$APK" "$WORK/aligned.apk"
"$BT/apksigner" verify --print-certs "$APK" | sed -n "1,5p"
"$BT/aapt2" dump badging "$APK" | sed -n "1,12p"
# 发版校验：manifest 版本 == BuildVersion，且 dex 内版本字符串同源、无旧版残留
BADGING="$("$BT/aapt2" dump badging "$APK" | sed -n "1p")"
grep -q "versionCode='$VERSION_CODE' versionName='$VERSION_NAME'" <<<"$BADGING" \
  || { echo "FAIL: manifest 版本与 BuildVersion 不一致: $BADGING"; exit 1; }
DEX_STRINGS="$(unzip -p "$APK" classes.dex | strings)"
grep -qxF "$VERSION_NAME" <<<"$DEX_STRINGS" \
  || { echo "FAIL: dex 内找不到版本 $VERSION_NAME"; exit 1; }
STALE="$(grep -Eo '(MuseCenter|MuseUpdate)/[0-9]+\.[0-9]+\.[0-9]+|v[0-9]+\.[0-9]+\.[0-9]+ · 电脑服务器' <<<"$DEX_STRINGS" | grep -v "/$VERSION_NAME\|v$VERSION_NAME " || true)"
[ -z "$STALE" ] || { echo "FAIL: dex 内有旧版界面/UA残留: $STALE"; exit 1; }
echo "VERSION_CHECK_OK manifest=dex=$VERSION_NAME/$VERSION_CODE"
ls -l "$APK"; md5sum "$APK"; sha256sum "$APK"
