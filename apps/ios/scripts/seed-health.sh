#!/bin/sh
# Writes test workouts with routes into a booted simulator's Health store, so HealthKit sync can
# be built and checked with no iPhone or Apple Watch (apps/ios/docs/ROADMAP.md phase 7c). Builds
# seed-health/, a separate app that holds the write permission HoldMyTrack never asks for, and
# runs it once.
#
#   scripts/seed-health.sh [seed] [file.gpx ...]   the built-in cases, then each GPX file
#   scripts/seed-health.sh list                    every workout in the store, with route sizes
#   scripts/seed-health.sh clear                   delete what this seeder wrote
#
# IOS_SIMULATOR names the device (a UDID or name); else the booted one. The first run shows
# Health's access sheet: tap Select All, then Allow. Seeding twice writes everything twice.
set -eu

here=$(cd "$(dirname "$0")" && pwd)
src="$here/seed-health"
device=${IOS_SIMULATOR:-booted}
bundle=dev.holdmytrack.healthseeder
mode=seed
case "${1:-}" in
  seed|list|clear) mode=$1; shift ;;
esac
[ "$mode" = seed ] || [ $# -eq 0 ] || { echo "$mode takes no files" >&2; exit 2; }

out="${TMPDIR:-/tmp}/holdmytrack-health-seeder"
app="$out/HealthSeeder.app"
rm -rf "$out"
mkdir -p "$app"
cp "$src/Info.plist" "$app/"
# A simulator reads entitlements from this section, as Xcode writes them, not the signature.
xcrun -sdk iphonesimulator swiftc -parse-as-library -O -target arm64-apple-ios17.0-simulator \
  "$src/Seeder.swift" -o "$app/HealthSeeder" \
  -Xlinker -sectcreate -Xlinker __TEXT -Xlinker __entitlements -Xlinker "$src/Seeder.entitlements"
codesign --force --sign - "$app" >/dev/null 2>&1
xcrun simctl install "$device" "$app"

gpx="$(xcrun simctl get_app_container "$device" "$bundle" data)/Documents/gpx"
rm -rf "$gpx"
mkdir -p "$gpx"
for file in "$@"; do cp "$file" "$gpx/"; done

echo "Running Health Seeder; on its first run tap Select All, then Allow, in the simulator."
log="$out/run.log"
status=0
xcrun simctl launch --console-pty --terminate-running-process "$device" "$bundle" "$mode" > "$log.pty" 2>&1 || status=$?
tr -d '\r' < "$log.pty" > "$log"
grep '^seed-health:' "$log" || true
# The seeder's last line says whether it finished; a launch that failed says why in the log.
if [ "$status" -ne 0 ] || ! grep -q '^seed-health: done$' "$log"; then
  cat "$log" >&2
  exit 1
fi
