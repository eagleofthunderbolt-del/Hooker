#!/usr/bin/env bash
set -euo pipefail
set +x

decode_base64_file() {
  local input="$1"
  local output="$2"
  local compact

  compact="$(printf '%s' "$input" | tr -d '[:space:]')"
  [[ -n "$compact" ]] || return 1
  [[ "$compact" =~ ^[A-Za-z0-9+/]+={0,2}$ ]] || return 1
  (( ${#compact} % 4 == 0 )) || return 1

  if ! printf '%s' "$compact" | base64 --decode > "$output" 2>/dev/null; then
    rm -f -- "$output"
    return 1
  fi
  [[ -s "$output" ]]
}

fail() {
  printf 'ERROR: %s\n' "$1" >&2
  exit 1
}

self_test() {
  local dir original encoded wrapped parsed invalid truncated
  dir="$(mktemp -d)"
  trap 'rm -rf -- "$dir"' RETURN
  original="$dir/test-keystore.jks"
  parsed="$dir/parsed-keystore.jks"

  keytool -genkeypair -noprompt -storetype JKS \
    -keystore "$original" -storepass test-store-pass \
    -keypass test-key-pass -alias hooker-test \
    -dname 'CN=Hooker Signing Decoder Test' \
    -keyalg RSA -keysize 2048 -validity 1 >/dev/null 2>&1

  encoded="$(base64 --wrap=0 "$original")"
  wrapped="$(printf '%s' "$encoded" | fold -w 48 | sed 's/$/  /')"

  decode_base64_file "$encoded" "$parsed" || fail 'compact Base64 fixture was rejected'
  keytool -list -keystore "$parsed" -storepass test-store-pass \
    -alias hooker-test >/dev/null 2>&1 || fail 'decoded compact fixture is not a readable keystore'

  decode_base64_file "$wrapped" "$parsed" || fail 'whitespace-formatted Base64 fixture was rejected'
  keytool -list -keystore "$parsed" -storepass test-store-pass \
    -alias hooker-test >/dev/null 2>&1 || fail 'decoded formatted fixture is not a readable keystore'

  invalid="${encoded%?}!"
  if decode_base64_file "$invalid" "$parsed"; then
    fail 'invalid Base64 characters were accepted'
  fi

  truncated="${encoded%?}"
  if decode_base64_file "$truncated" "$parsed"; then
    fail 'truncated Base64 was accepted'
  fi

  if decode_base64_file 'bm90IGEga2V5c3RvcmU=' "$parsed"; then
    if keytool -list -keystore "$parsed" -storepass test-store-pass \
        -alias hooker-test >/dev/null 2>&1; then
      fail 'non-keystore payload passed keystore parsing'
    fi
  fi

  printf 'PASS: compact Base64, whitespace/line-break formatting, invalid-character rejection, truncation rejection, and keystore parsing.\n'
}

if [[ "${1:-}" == '--self-test' ]]; then
  self_test
  exit 0
fi

: "${HOOKER_SIGNING_KEYSTORE_BASE64:?Required signing keystore secret is missing.}"
: "${HOOKER_SIGNING_STORE_PASSWORD:?Required signing store password secret is missing.}"
: "${HOOKER_SIGNING_KEY_ALIAS:?Required signing key alias secret is missing.}"
: "${HOOKER_SIGNING_KEY_PASSWORD:?Required signing key password secret is missing.}"
: "${RUNNER_TEMP:?RUNNER_TEMP is required.}"
: "${GITHUB_ENV:?GITHUB_ENV is required.}"

umask 077
key_path="$(mktemp "$RUNNER_TEMP/hooker-signing.XXXXXX")"
csr_path="$(mktemp "$RUNNER_TEMP/hooker-signing-check.XXXXXX")"
cleanup() {
  local status=$?
  trap - EXIT
  rm -f -- "$csr_path"
  if (( status != 0 )); then
    rm -f -- "$key_path"
  fi
  exit "$status"
}
trap cleanup EXIT

if ! decode_base64_file "$HOOKER_SIGNING_KEYSTORE_BASE64" "$key_path"; then
  fail 'HOOKER_SIGNING_KEYSTORE_BASE64 is empty, malformed, truncated, or could not be decoded.'
fi

if ! keytool -list -keystore "$key_path" \
    -storepass:env HOOKER_SIGNING_STORE_PASSWORD \
    -alias "$HOOKER_SIGNING_KEY_ALIAS" >/dev/null 2>&1; then
  fail 'Signing keystore, store password, or key alias is invalid.'
fi

if ! keytool -certreq -keystore "$key_path" \
    -storepass:env HOOKER_SIGNING_STORE_PASSWORD \
    -keypass:env HOOKER_SIGNING_KEY_PASSWORD \
    -alias "$HOOKER_SIGNING_KEY_ALIAS" \
    -file "$csr_path" >/dev/null 2>&1; then
  fail 'Signing private-key password is invalid, or the selected alias has no accessible private key.'
fi

rm -f -- "$csr_path"
printf 'HOOKER_SIGNING_KEYSTORE_PATH=%s\n' "$key_path" >> "$GITHUB_ENV"
printf 'Persistent signing keystore and private-key access validated.\n'
