#!/bin/bash
# Neue Version veröffentlichen:  ./release.sh 2.1
set -euo pipefail
cd "$(dirname "$0")"
[[ "${1:-}" =~ ^[0-9]+(\.[0-9]+)+$ ]] || { echo "Aufruf: ./release.sh 2.1"; exit 1; }
[ -f ~/.flink-signing/release.keystore ] || { echo "Signaturschlüssel fehlt in ~/.flink-signing"; exit 1; }
code=$(( $(sed -n 's/^code=//p' version.properties) + 1 ))
printf 'code=%s\nname=%s\n' "$code" "$1" > version.properties
JAVA_HOME=${JAVA_HOME:-/opt/homebrew/opt/openjdk@17} gradle -q assembleRelease
rm -rf dist && mkdir dist
cp tv/build/outputs/apk/release/tv-release.apk dist/Flink-TV.apk
cp phone/build/outputs/apk/release/phone-release.apk dist/Flink-Remote.apk
echo "$code $1" > dist/version.txt
git commit -qam "Version $1"
git push -q
gh release create "v$1" dist/* --title "Flink $1" --notes "Flink $1"
