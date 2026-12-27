#!/usr/bin/env bash
# Creates a NEW private repo "bridgebox", makes a signing key on this machine, pushes.
# Needs: git, gh (run "gh auth login" first), keytool (in any JDK), openssl.
# Windows: run in Git Bash. Touches no other repository.
set -euo pipefail
cd "$(dirname "$0")"
for c in git gh keytool openssl; do command -v "$c" >/dev/null || { echo "Missing: $c"; exit 1; }; done
gh auth status >/dev/null

keys="$HOME/bridgebox-signing"
mkdir -p "$keys"; chmod 700 "$keys"
if [ ! -f "$keys/release.jks" ]; then
  openssl rand -hex 16 > "$keys/password.txt"
  pw=$(cat "$keys/password.txt")
  keytool -genkeypair -keystore "$keys/release.jks" -storetype PKCS12 -alias bridgebox \
    -keyalg RSA -keysize 4096 -validity 10000 -dname "CN=Bridgebox" \
    -storepass "$pw" -keypass "$pw"
fi
pw=$(cat "$keys/password.txt")

[ -d .git ] || git init -q -b main
git add -A
git diff --cached --quiet || git commit -qm "Bridgebox v0.1"
# Stops here if a repo named bridgebox already exists.
gh repo create bridgebox --private --source=. --remote=origin
base64 < "$keys/release.jks" | tr -d '\n' | gh secret set KEYSTORE_BASE64
printf %s "$pw" | gh secret set KEYSTORE_PASSWORD
printf %s "$pw" | gh secret set KEY_PASSWORD
printf %s bridgebox | gh secret set KEY_ALIAS
git push -u origin main
echo "Done. Back up $keys. Watch the build: gh run watch"
