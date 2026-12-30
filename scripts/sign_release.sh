#!/usr/bin/env bash
# Keystore material is only available to this step on the isolated signing runner.
set -euo pipefail
umask 077
: "${DORM_RELEASE_KEYSTORE_BASE64:?Missing DORM_RELEASE_KEYSTORE_BASE64}"
: "${DORM_RELEASE_KEY_ALIAS:?Missing DORM_RELEASE_KEY_ALIAS}"
: "${DORM_RELEASE_STORE_PASSWORD:?Missing DORM_RELEASE_STORE_PASSWORD}"
: "${DORM_RELEASE_KEY_PASSWORD:?Missing DORM_RELEASE_KEY_PASSWORD}"
: "${RUNNER_TEMP:?Missing temporary directory}"
[[ -f "$1" && ! -e "$2" ]] || { echo "Invalid input or output path" >&2; exit 1; }

store=$(mktemp "$RUNNER_TEMP/dian-keystore.XXXXXXXX")
trap 'rm -- "$store"' EXIT
printf '%s' "$DORM_RELEASE_KEYSTORE_BASE64" | base64 --decode > "$store"
unset DORM_RELEASE_KEYSTORE_BASE64

"$ANDROID_HOME/build-tools/37.0.0/apksigner" sign \
  --ks "$store" --ks-key-alias "$DORM_RELEASE_KEY_ALIAS" \
  --ks-pass env:DORM_RELEASE_STORE_PASSWORD --key-pass env:DORM_RELEASE_KEY_PASSWORD \
  --v2-signing-enabled true --v4-signing-enabled false --out "$2" "$1"
