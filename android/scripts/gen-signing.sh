#!/usr/bin/env bash
# 生成一套 RPK 与 APK 共用的签名证书。
# 小米 XMS interconnect 要求手环快应用与手机伴侣 App 包名一致且签名同源，
# 否则消息会被静默丢弃。生成后请永久备份 android/keystore/miband-ha.jks。
set -euo pipefail

ROOT_DIR="$(cd "$(dirname "$0")/../.." && pwd)"
ANDROID_DIR="$ROOT_DIR/android"
KEY_DIR="$ANDROID_DIR/keystore"
ALIAS="mibandha"
PASS="${MIBAND_HA_KEYPASS:-mibandha2026}"
KEYTOOL="$(command -v keytool || true)"
OPENSSL="$(command -v openssl || true)"

if [ -z "$KEYTOOL" ] && [ -n "${JAVA_HOME:-}" ]; then
  KEYTOOL="$JAVA_HOME/bin/keytool"
fi
if [ -z "$KEYTOOL" ] && [ -f "/c/Program Files/env/openjdk-21.0.2/bin/keytool.exe" ]; then
  KEYTOOL="/c/Program Files/env/openjdk-21.0.2/bin/keytool.exe"
fi
[ -n "$KEYTOOL" ] || { echo "找不到 keytool，请先安装 JDK 17/21"; exit 1; }
[ -n "$OPENSSL" ] || { echo "找不到 openssl"; exit 1; }

mkdir -p "$KEY_DIR" "$ROOT_DIR/quickapp/sign/release" "$ROOT_DIR/quickapp/sign/debug"

if [ -f "$KEY_DIR/miband-ha.jks" ] && [ "${1:-}" != "--force" ]; then
  echo "已存在 keystore，跳过生成（如需重建请加 --force）"
else
  rm -f "$KEY_DIR/miband-ha.jks" "$KEY_DIR/miband-ha.p12" "$KEY_DIR/miband-ha.pem"
  "$KEYTOOL" -genkeypair -v \
    -keystore "$KEY_DIR/miband-ha.jks" \
    -storetype PKCS12 \
    -alias "$ALIAS" \
    -keyalg RSA -keysize 2048 -validity 3650 \
    -storepass "$PASS" -keypass "$PASS" \
    -dname "CN=miband-ha, OU=companion, O=miband-ha, L=Beijing, ST=Beijing, C=CN"
fi

cat > "$KEY_DIR/keystore.properties" <<EOF
storeFile=keystore/miband-ha.jks
storePassword=$PASS
keyAlias=$ALIAS
keyPassword=$PASS
EOF

# keystore 本身即为 PKCS12 格式，直接用 openssl 导出 PEM 并拆分
"$OPENSSL" pkcs12 -in "$KEY_DIR/miband-ha.jks" -passin "pass:$PASS" -nodes \
  -out "$KEY_DIR/miband-ha.pem" >/dev/null 2>&1
"$OPENSSL" pkey -in "$KEY_DIR/miband-ha.pem" -out "$KEY_DIR/private.pem" 2>/dev/null
"$OPENSSL" x509 -in "$KEY_DIR/miband-ha.pem" -out "$KEY_DIR/certificate.pem" 2>/dev/null

for d in release debug; do
  cp "$KEY_DIR/certificate.pem" "$ROOT_DIR/quickapp/sign/$d/certificate.pem"
  cp "$KEY_DIR/private.pem" "$ROOT_DIR/quickapp/sign/$d/private.pem"
done

echo "签名就绪：$KEY_DIR/miband-ha.jks"
echo "快应用证书：$ROOT_DIR/quickapp/sign/release/certificate.pem"
echo "APK 指纹："
"$KEYTOOL" -list -v -keystore "$KEY_DIR/miband-ha.jks" -storepass "$PASS" | grep SHA256
