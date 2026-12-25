#!/usr/bin/env bash
# Downloads the core library into app/libs and, with "tools", what the tests need into .tools.
set -euo pipefail
cd "$(dirname "$0")/.."
source versions.env

download() {
  echo "Downloading $1"
  curl --fail --silent --show-error --location --retry 4 --retry-delay 3 "$1" --output "$2.part"
  mv "$2.part" "$2"
}

mkdir -p app/libs
if [[ ! -s app/libs/libv2ray.aar ]]; then
  download "https://github.com/2dust/AndroidLibXrayLite/releases/download/$LIBXRAY_TAG/libv2ray.aar" app/libs/libv2ray.aar
fi
sha256sum app/libs/libv2ray.aar
for entry in jni/arm64-v8a/libgojni.so assets/geoip.dat assets/geosite.dat; do
  unzip -l app/libs/libv2ray.aar "$entry" > /dev/null || { echo "::error::$entry is missing in libv2ray.aar"; exit 1; }
done

if [[ "${1:-}" == tools ]]; then
  mkdir -p .tools/geo
  download "https://github.com/XTLS/Xray-core/releases/download/$XRAY_TAG/Xray-linux-64.zip" .tools/xray.zip
  unzip -oq .tools/xray.zip xray -d .tools
  chmod +x .tools/xray
  # The same geo files that the app installs on the phone.
  unzip -ojq app/libs/libv2ray.aar assets/geoip.dat assets/geosite.dat -d .tools/geo
  .tools/xray version
fi
