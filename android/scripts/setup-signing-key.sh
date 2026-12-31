#!/usr/bin/env bash
# Creates airi's release signing key on this computer and stores it as GitHub Actions secrets.
# Run once. Needs keytool (any JDK) and a signed-in gh. Safe to re-run: an existing key is reused.
set -euo pipefail
umask 077

repo="${AIRI_REPO:-jduncan8142/airi}"
dir="${AIRI_KEY_DIR:-$HOME/.config/airi-signing}"
key="$dir/release.p12"
pass="$dir/password"

for tool in keytool gh openssl; do
  command -v "$tool" >/dev/null || { echo "Missing: $tool" >&2; exit 1; }
done
gh auth status >/dev/null 2>&1 || { echo "Run 'gh auth login' first." >&2; exit 1; }

mkdir -p "$dir"
if [ ! -f "$key" ]; then
  [ -f "$pass" ] || openssl rand -hex 32 > "$pass"
  keytool -genkeypair -keystore "$key" -storetype PKCS12 -storepass:file "$pass" \
    -alias airi -keyalg RSA -keysize 4096 -validity 10000 -dname "CN=airi"
fi

base64 < "$key" | tr -d '\n' | gh secret set AIRI_KEYSTORE_BASE64 --repo "$repo"
tr -d '\n' < "$pass" | gh secret set AIRI_KEYSTORE_PASSWORD --repo "$repo"

keytool -list -v -keystore "$key" -storepass:file "$pass" -alias airi | grep 'SHA256:'
echo "Done. Back up $dir somewhere private: without it, updates can't install over existing installs."
