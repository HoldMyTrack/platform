#!/usr/bin/env bash
#
# Give the local dev stack the whole world, as production has it (docs/DEVELOPMENT.md, "The whole
# world in dev"). Without it dev covers a small region. Safe to run again: a step already done is
# skipped or updates what is there, and an interrupted download goes on. Touches only this
# checkout's .env files, its data directories and the dev database.
#
# Usage:
#   scripts/dev-whole-world.sh                # every step
#   scripts/dev-whole-world.sh <step> …       # these only, in the order given:
#     basemap    the planet basemap, read from production's tile host; settings only
#     paths      the path server's map data, 10 GB in .brouter/, and its settings
#     outlines   Fog's outlines and the timezones; needs duckdb and 30 GB free
#     places     Spots and bike paths; needs osmium-tool and 110 GB free
#
# Environment:
#   WORK_DIR     where outlines and places keep their files, .planet/ if unset. All of it can be
#                deleted afterwards; source.osm.pbf, the planet, is most of it.
#   MAP_STYLE    the style document the basemap's address is read from, production's if unset.
#
set -euo pipefail

cd "$(dirname "$0")/.."
MAP_STYLE=${MAP_STYLE:-https://holdmytrack.com/v2/map/style/light}
mkdir -p "${WORK_DIR:=.planet}"
work=$(cd "$WORK_DIR" && pwd)

log() { echo "$(date -u +%FT%TZ) $*"; }
die() { echo "$*" >&2; exit 1; }

need() { command -v "$1" > /dev/null || die "$1 not found: install it (brew install $2)."; }

need_disk() { # <GB>
  local free
  free=$(df -Pk "$work" | awk 'NR == 2 {print int($4 / 1000000)}')
  [[ "$free" -ge "$1" ]] || die "$work has $free GB free, this step needs $1. Set WORK_DIR to a larger disk."
}

# setting <file> <key> <value>: adds key=value unless the file already gives key a value.
setting() {
  local file=$1 key=$2 value=$3 current
  touch "$file"
  current=$(sed -n "s/^$key=//p" "$file" | tail -1)
  if [[ -n "$current" ]]; then
    [[ "$current" == "$value" ]] || log "$file keeps its own $key=$current (this script would set $value)"
    return
  fi
  [[ ! -s "$file" || -z "$(tail -c 1 "$file")" ]] || echo >> "$file"
  echo "$key=$value" >> "$file"
  log "$file: $key=$value"
}

query() { docker compose exec -T db sh -c "psql -U \"\$POSTGRES_USER\" -d \"\$POSTGRES_DB\" -Atc \"$1\""; }

# The seeds and imports run from this checkout's code, on its schema.
built=
api() {
  if [[ -z "$built" ]]; then
    docker compose build api migrate
    docker compose up -d --wait db
    docker compose run --rm migrate
    built=1
  fi
  docker compose run --rm -v "$work:/data:ro" api "$@"
}

step_basemap() {
  local origin
  origin=$(curl -fsSL "$MAP_STYLE" | grep -oE 'https://[^"]+/basemap/basemap\.pmtiles' | head -1 || true)
  origin=${origin%/basemap/basemap.pmtiles}
  [[ -n "$origin" ]] || die "$MAP_STYLE names no basemap."
  setting apps/web/.env.local VITE_BASEMAP_ORIGIN "$origin"
  setting .env BASEMAP_ORIGIN "$origin"
}

step_paths() {
  local dir=.brouter files
  files=$(find "$dir/segments4" -name '*.rd5' 2> /dev/null | wc -l | tr -d ' ' || true)
  if [[ "$files" -ge 1000 ]]; then
    log "$dir already has the planet ($files files)"
  else
    scripts/brouter-segments.sh "$dir"
    rm -rf "$dir/previous"
  fi
  setting .env COMPOSE_PROFILES paths
  setting .env BROUTER_URL http://brouter:17777
}

# The newest extract of every country; one made with PLACES has theirs after the date.
world_outlines() { find "$work" -name 'overture-*-osm[0-9][0-9][0-9][0-9][0-9][0-9][0-9][0-9]-boundaries.csv.gz' | sort | tail -1; }

step_outlines() {
  local file zones key
  docker compose up -d --wait db
  if [[ "$(query 'SELECT count(*) FROM admin_cities' 2> /dev/null || echo 0)" -ge 300000 ]]; then
    log "the world's outlines are already loaded"
  else
    file=$(world_outlines)
    if [[ -z "$file" ]]; then
      need duckdb duckdb
      need_disk 30
      env -u PLACES scripts/boundaries-extract.sh "$work"
      file=$(world_outlines)
    fi
    api seed-admin-boundaries --file "/data/$(basename "$file")"
    api build-admin-tiles
  fi

  if [[ "$(query 'SELECT count(*) FROM tz_parts' 2> /dev/null || echo 0)" -gt 0 ]]; then
    log "the timezones are already loaded"
  else
    # The release the server is written for: timezones-with-oceans-<release>.geojson.zip.
    key=$(sed -n 's/^const TimezonesKey = "timezones\/\(.*\)"$/\1/p' services/server/internal/geo/timezones.go)
    zones=${key#timezones-with-oceans-}
    zones=${zones%.geojson.zip}
    [[ -n "$zones" ]] || die "services/server/internal/geo/timezones.go names no timezones release."
    if [[ ! -s "$work/$key" ]]; then
      curl -fsSL -o "$work/$key.part" "https://github.com/evansiroky/timezone-boundary-builder/releases/download/$zones/timezones-with-oceans.geojson.zip"
      mv "$work/$key.part" "$work/$key"
    fi
    api seed-timezones --file "/data/$key"
  fi
}

# Each extract is made under its own name and marked once whole, so one cut short is made again.
step_places() {
  local what
  for what in spots bike-paths; do
    if [[ -f "$work/$what.done" ]]; then
      log "$what.geojsonseq is already made; delete $work/$what.done for a newer one"
      continue
    fi
    need osmium osmium-tool
    [[ -s "$work/source.osm.pbf" ]] || need_disk 110
    "scripts/$what-extract.sh" "$work"
    touch "$work/$what.done"
  done
  api import-spots --planet /data/spots.geojsonseq
  api import-bike-paths --planet /data/bike-paths.geojsonseq
}

[[ $# -gt 0 ]] || set -- basemap paths outlines places
for step in "$@"; do
  case $step in
    basemap | paths | outlines | places) ;;
    *) die "no step $step: basemap, paths, outlines or places" ;;
  esac
done
for step in "$@"; do
  log "== $step"
  "step_$step"
done
log "done: docker compose up -d starts the stack with it. $work ($(du -sh "$work" | cut -f 1)) can be deleted."
