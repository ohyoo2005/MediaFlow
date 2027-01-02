#!/bin/sh
# Lints the two pages. The admin scripts share one global scope, so they are checked as one file.
set -eu
root=$(cd "$(dirname "$0")/.." && pwd)
work=$(mktemp -d)
trap 'rm -rf "$work"' EXIT
static="$root/server/src/main/resources/static"
cp "$root/build/eslint.config.mjs" "$work/"
cat "$static/admin/labels.js" "$static/admin/app.js" "$static/admin/devices.js" "$static/admin/wizard.js" > "$work/admin.js"
cp "$static/player/app.js" "$work/player.js"
cd "$work"
npm install --silent --no-audit --no-fund eslint@9.39.1 globals@16.5.0
npx eslint admin.js player.js
