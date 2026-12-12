#!/usr/bin/env bash
# 给爱加密加固后的 APK 重新签名，输出可直接覆盖安装的包。
#
# 用法: ./tools/resign-hardened.sh <加固后的.apk> <版本号，如 26.12.1> [输出目录]
# 依赖: Android SDK build-tools（zipalign、apksigner）、keytool
set -euo pipefail

HARDENED=${1:?用法: resign-hardened.sh <加固后的.apk> <版本号> [输出目录]}
VERSION=${2:?缺少版本号，例如 26.12.1}
OUTDIR=${3:-out}

ROOT=$(cd "$(dirname "$0")/.." && pwd)
KEYSTORE="$ROOT/keystore/workbuddy-release.jks"
PROPS="$ROOT/keystore.properties"

[ -f "$KEYSTORE" ] || base64 -d "$ROOT/keystore/workbuddy-release.jks.b64" > "$KEYSTORE"
STORE_PASS=$(grep '^storePassword=' "$PROPS" | cut -d= -f2-)
KEY_PASS=$(grep '^keyPassword=' "$PROPS" | cut -d= -f2-)
ALIAS=$(grep '^keyAlias=' "$PROPS" | cut -d= -f2-)

SDK=${ANDROID_HOME:-${ANDROID_SDK_ROOT:-}}
if [ -z "$SDK" ]; then
  echo "请先设置 ANDROID_HOME 或 ANDROID_SDK_ROOT" >&2
  exit 1
fi
BUILD_TOOLS=$(ls -d "$SDK"/build-tools/* 2>/dev/null | sort -V | tail -1)
ZIPALIGN="$BUILD_TOOLS/zipalign"
APKSIGNER="$BUILD_TOOLS/apksigner"

mkdir -p "$OUTDIR"
TMP="$OUTDIR/.resign-$$.apk"

# 加固平台一般会破坏原有对齐，必须先对齐再签名
"$ZIPALIGN" -p -f 4 "$HARDENED" "$TMP"
"$APKSIGNER" sign \
  --ks "$KEYSTORE" \
  --ks-key-alias "$ALIAS" \
  --ks-pass "pass:$STORE_PASS" \
  --key-pass "pass:$KEY_PASS" \
  --v1-signing-enabled true \
  --v2-signing-enabled true \
  --v3-signing-enabled true \
  --out "$OUTDIR/w2api-$VERSION.apk" \
  "$TMP"
rm -f "$TMP"

"$APKSIGNER" verify --print-certs "$OUTDIR/w2api-$VERSION.apk" | head -3
echo "完成: $OUTDIR/w2api-$VERSION.apk"
echo "上传覆盖发布资源: gh release upload v$VERSION \"$OUTDIR/w2api-$VERSION.apk\" --clobber"
