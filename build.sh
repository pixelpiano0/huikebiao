#!/bin/bash
# 跨平台轻量打包脚本（支持标准 x86_64 Linux/CI 以及手机 aarch64 proot 环境）
set -e

REPO_ROOT="$(cd "$(dirname "$0")" && pwd)"
VERSION_NAME=${1:-1.1.0}
VERSION_CODE=${2:-77}

echo "[0/7] 合并模块化前端源码 (v$VERSION_NAME)"
bash "$REPO_ROOT/scripts/bundle-web.sh" "$VERSION_NAME"

SDK=${ANDROID_HOME:-${ANDROID_SDK_ROOT:-/root/android}}
if [ -d "$SDK/build-tools" ]; then
  BT="$(ls -d "$SDK"/build-tools/* | sort -V | tail -1)"
else
  BT="$SDK/android-14"
fi
if [ -d "$SDK/platforms" ]; then
  AJAR="$(ls "$SDK"/platforms/*/android.jar | sort -V | tail -1)"
else
  AJAR="$SDK/android-34/android.jar"
fi

QEMU=""
if [ "$(uname -m)" != "x86_64" ] && command -v qemu-x86_64-static >/dev/null 2>&1; then
  QEMU="qemu-x86_64-static"
fi

APP="$REPO_ROOT/app"
OUT="$REPO_ROOT/out"
KS_DIR="$REPO_ROOT/.keystore"
mkdir -p "$KS_DIR"
KS="$KS_DIR/huikebiao.keystore"

rm -rf "$OUT"
mkdir -p "$OUT/classes" "$OUT/dex" "$OUT/compiled"

echo "[1/7] 编译资源"
$QEMU "$BT/aapt2" compile --dir "$APP/res" -o "$OUT/compiled/res.zip"

echo "[2/7] 链接 APK"
sed -E "s/android:versionCode=\"[0-9]+\"/android:versionCode=\"$VERSION_CODE\"/; s/android:versionName=\"[^\"]+\"/android:versionName=\"$VERSION_NAME\"/" \
  "$APP/AndroidManifest.xml" > "$OUT/AndroidManifest.xml"
$QEMU "$BT/aapt2" link \
  -o "$OUT/base.apk" \
  -I "$AJAR" \
  --manifest "$OUT/AndroidManifest.xml" \
  -A "$APP/assets" \
  --min-sdk-version 24 \
  --target-sdk-version 34 \
  --version-code "$VERSION_CODE" \
  --version-name "$VERSION_NAME" \
  "$OUT/compiled/res.zip"

echo "[3/7] 编译 Java"
javac -encoding UTF-8 -source 1.8 -target 1.8 -Xlint:-options -nowarn \
  -classpath "$AJAR" -d "$OUT/classes" $(find "$APP/src" -name '*.java')

echo "[4/7] 生成 dex"
java -Xmx512m -cp "$BT/lib/d8.jar" com.android.tools.r8.D8 \
  --release --min-api 24 --lib "$AJAR" \
  --output "$OUT/dex" $(find "$OUT/classes" -name '*.class')

echo "[5/7] 注入 dex"
python3 - "$OUT/base.apk" "$OUT/dex/classes.dex" <<'PY'
import sys, zipfile
apk, dex = sys.argv[1], sys.argv[2]
with zipfile.ZipFile(apk, 'a', zipfile.ZIP_DEFLATED) as z:
    z.write(dex, 'classes.dex')
PY

echo "[6/7] 对齐"
$QEMU "$BT/zipalign" -f -p 4 "$OUT/base.apk" "$OUT/aligned.apk"

echo "[7/7] 签名"
if [ ! -f "$KS" ]; then
  keytool -genkeypair -keystore "$KS" -alias huikebiao -keyalg RSA \
    -keysize 2048 -validity 10000 -storepass android -keypass android \
    -dname "CN=HuiKeBiao, OU=CSUFT, O=HuiKeBiao, L=Changsha, ST=Hunan, C=CN" >/dev/null 2>&1
fi
java -jar "$BT/lib/apksigner.jar" sign \
  --ks "$KS" --ks-key-alias huikebiao --ks-pass pass:android --key-pass pass:android \
  --out "$OUT/huikebiao-v$VERSION_NAME.apk" "$OUT/aligned.apk"

java -jar "$BT/lib/apksigner.jar" verify --print-certs "$OUT/huikebiao-v$VERSION_NAME.apk" | head -3
ls -lh "$OUT/huikebiao-v$VERSION_NAME.apk"
