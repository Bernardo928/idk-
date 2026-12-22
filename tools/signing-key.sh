#!/usr/bin/env bash
# Gives Gradle the key that signs the app. Every build must use the same key, or the phone refuses to
# install the new version over the old one and the person loses the downloaded AIs and conversations.
# The key is kept in signing/ci.jks.enc (this repository is public, so it is encrypted); the password
# is the SIGNING_PASSWORD secret of the repository.
set -euo pipefail

enc=signing/ci.jks.enc
ks=$HOME/.ci-signing/ci.jks
want=${SIGNING_FINGERPRINT:-4ef190dc35a3666c132e2bcd296d2c90425bd64b7dd9896c6e1484f6090dde5c}
crypt=(openssl enc -aes-256-cbc -pbkdf2 -iter 1000000 -salt -pass env:SIGNING_PASSWORD)
die() { echo "::error::$*"; exit 1; }

# Pull requests have no access to the secret: Gradle signs those with a debug key.
if [ "${GITHUB_EVENT_NAME:-}" = pull_request ]; then exit 0; fi

[ "$(printf %s "${SIGNING_PASSWORD:-}" | wc -c)" -ge 20 ] ||
  die "Crie o secret SIGNING_PASSWORD no repositório, com 20 caracteres ou mais."

mkdir -p "$(dirname "$ks")"
if [ -f "$enc" ]; then
  "${crypt[@]}" -d -in "$enc" -out "$ks" 2>/dev/null || die "SIGNING_PASSWORD não abre $enc."
fi

got=$(keytool -list -v -keystore "$ks" -storepass localllm-ci -alias ci 2>/dev/null |
  sed -n 's/^[[:space:]]*SHA256: //p' | tr -d ':' | tr A-F a-f || true)
[ "$got" = "$want" ] || die "Esta não é a chave das versões já publicadas (veio '$got')."

if [ ! -f "$enc" ]; then
  # One time only: the encrypted copy to commit as signing/ci.jks.enc.
  echo "SIGNING_KEY_ENC=$("${crypt[@]}" -in "$ks" | base64 -w0)"
fi

{
  echo "ANDROID_KEYSTORE_PATH=$ks"
  echo "ANDROID_KEYSTORE_PASSWORD=localllm-ci"
  echo "ANDROID_KEY_ALIAS=ci"
  echo "ANDROID_KEY_PASSWORD=localllm-ci"
} >> "$GITHUB_ENV"
