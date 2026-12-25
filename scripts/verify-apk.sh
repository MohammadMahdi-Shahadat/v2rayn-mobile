#!/usr/bin/env bash
# Checks a finished APK and writes the report that belongs to it.
set -euo pipefail
apk=$1
report=$2
tools="$ANDROID_HOME/build-tools/$(ls "$ANDROID_HOME/build-tools" | sort -V | tail -1)"
fail() { echo "::error::$1"; exit 1; }

badging=$("$tools/aapt2" dump badging "$apk")
signature=$("$tools/apksigner" verify --verbose --print-certs "$apk") || fail "apksigner does not accept the APK"
grep -q "^package: name='com.custom.v2rayn.android'" <<< "$badging" || fail "Wrong application ID"
grep -q "^application-label:'v2rayN Mobile'" <<< "$badging" || fail "Wrong app name"
grep -q "^native-code: 'arm64-v8a'$" <<< "$badging" || fail "The APK must contain arm64-v8a and nothing else"
grep -q "application-debuggable" <<< "$badging" && fail "The APK is debuggable"
unzip -l "$apk" | grep -q 'lib/arm64-v8a/libgojni.so' || fail "The Xray core is missing"
unzip -l "$apk" | grep -q 'assets/geosite.dat' || fail "The geo files are missing"

{
  echo "File:     $(basename "$apk")"
  echo "Size:     $(stat -c %s "$apk") bytes"
  echo "SHA-256:  $(sha256sum "$apk" | cut -d' ' -f1)"
  echo
  echo "== aapt2 =="
  grep -E "^(package|minSdkVersion|sdkVersion|targetSdkVersion|application-label:|application-label-fa|native-code|uses-permission)" <<< "$badging"
  echo
  echo "== apksigner =="
  grep -vE "^WARNING" <<< "$signature"
} | tee "$report"
