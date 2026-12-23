#!/usr/bin/env bash
# 一键生成统一签名并编译手环 RPK + 手机 APK
set -euo pipefail
ROOT_DIR="$(cd "$(dirname "$0")/../.." && pwd)"

bash "$ROOT_DIR/android/scripts/gen-signing.sh"

echo "==> 编译手机伴侣 APK"
cd "$ROOT_DIR/android"
./gradlew assembleRelease --no-daemon

echo "==> 编译手环快应用 RPK"
cd "$ROOT_DIR/quickapp"
npm run build

echo ""
echo "构建完成："
find "$ROOT_DIR/android/app/build/outputs/apk" -name "*.apk" -type f
find "$ROOT_DIR/quickapp/dist" -name "*.rpk" -type f -newermt "-5 minutes"
