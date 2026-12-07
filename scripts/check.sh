#!/usr/bin/env bash
# Pre-release check: runs every automated test, renders the screenshots and builds the Linux packages.
# Usage: ./scripts/check.sh        (from the project folder)
set -euo pipefail
cd "$(dirname "$0")/.."

step() { printf '\n\033[1;35m==> %s\033[0m\n' "$*"; }

step "Clean build"
./gradlew --quiet clean

step "Protocol tests (signing, sealed mail, timeline rules, hub messages)"
./gradlew :protocol:jvmTest

step "Core tests (SqueakDB, Argon2id upgrade, crypto, secure channel)"
./gradlew :core:test

step "Screenshots of every screen (demo data)"
./gradlew :app:screenshots
ls -1 app/build/screenshots

step "Linux packages"
./gradlew :app:packageTarGz
if command -v dpkg-deb >/dev/null && command -v fakeroot >/dev/null; then
  ./gradlew :app:packageDeb
else
  echo "(skipping .deb: install it with 'sudo apt install fakeroot')"
fi
find app/build -name '*.deb' -o -name '*.tar.gz' | sed 's/^/  /'

printf '\n\033[1;32mAll automated checks passed.\033[0m Now do the hands-on checks in docs/RELEASE_CHECKLIST.md.\n'
