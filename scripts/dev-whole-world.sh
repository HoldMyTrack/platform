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
#     paths      the path server's map data, 10 GB in BROUTER_DIR (.env, else .brouter/), and its
#                settings
#     outlines   Fog's outlines and the timezones; needs duckdb and 30 GB free
#     places     Spots and bike paths; needs osmium-tool and 110 GB free
#
# Environment:
#   WORK_DIR     where outlines and places keep their files, .planet/ if unset. All of it can be
#                deleted afterwards; the planet, planet-<date>/source.osm.pbf, is most of it.
#                Docker must share it with its containers.
#   NEW_PLANET   1 to load Spots and bike paths again when a newer planet is out, into a
#                directory of its own beside the last one's.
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

# Stops unless a container sees the files in <dir>: Colima mounts a directory it doesn't share as
# an empty one, which would show only once hours of downloads are done.
shared() { # <dir>
  local dir
  dir=$(cd "$1" && pwd)
  echo seen > "$dir/.shared"
  [[ "$(docker compose run --rm --no-deps -T -v "$dir:/shared:ro" --entrypoint cat db /shared/.shared 2> /dev/null || true)" == seen ]] ||
    die "Docker's containers can't see $dir: share it with Docker (Colima: mounts in colima.yaml), or use a directory in this checkout."
}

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
  # As compose.yaml reads it: the environment, then .env.
  local dir=${BROUTER_DIR:-} files
  [[ -n "$dir" ]] || dir=$(sed -n 's/^BROUTER_DIR=//p' .env 2> /dev/null | tail -1 | tr -d "\"'" || true)
  dir=${dir:-.brouter}
  mkdir -p "$dir"
  shared "$dir"
  files=$(find "$dir/segments4" -name '*.rd5' 2> /dev/null | wc -l | tr -d ' ' || true)
  if [[ "$files" -ge 1000 ]]; then
    log "$dir already has the planet ($files files)"
  else
    scripts/brouter-segments.sh "$dir"
  fi
  setting .env COMPOSE_PROFILES paths
  setting .env BROUTER_URL http://brouter:17777
}

# The newest whole extract of every country: one cut short fails gzip's check, and one made with
# PLACES has theirs after the date.
world_outlines() {
  local file found=
  for file in "$work"/overture-*-osm[0-9][0-9][0-9][0-9][0-9][0-9][0-9][0-9]-boundaries.csv.gz; do
    if gzip -t "$file" 2> /dev/null; then found=$file; fi
  done
  echo "$found"
}

step_outlines() {
  local file zones key
  docker compose up -d --wait db
  if [[ "$(query 'SELECT count(*) FROM admin_cities' 2> /dev/null || echo 0)" -ge 300000 ]]; then
    log "the world's outlines are already loaded"
  else
    shared "$work"
    file=$(world_outlines)
    if [[ -z "$file" ]]; then
      need duckdb duckdb
      need_disk 30
      env -u PLACES scripts/boundaries-extract.sh "$work"
      file=$(world_outlines)
    fi
    api seed-admin-boundaries --file "/data/$(basename "$file")"
  fi
  # Outside the check above, for a run stopped between the two; a tile already built is skipped.
  api build-admin-tiles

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

# Which planet <table> was loaded from, empty when none was: a comment on the table, so it goes
# with the database and stays when WORK_DIR is deleted.
planet_of() { query "SELECT obj_description('$1'::regclass)" 2> /dev/null || true; }

# planet-latest's dated address: it moves on every week, and the extract scripts refuse a
# download of another file than the one they're asked for.
latest_planet() {
  local url
  url=$(curl -fsS -o /dev/null -w '%{redirect_url}' https://planet.openstreetmap.org/pbf/planet-latest.osm.pbf)
  [[ "$url" == */planet-[0-9]*.osm.pbf ]] || die "planet-latest leads to '$url', not to a dated planet."
  echo "$url"
}

# planet.url holds the planet being loaded, so a run that was stopped goes on with the same one.
# Each extract is marked once whole, so one cut short is made again.
step_places() {
  local what table url planet
  docker compose up -d --wait db
  if [[ -n "${NEW_PLANET:-}" && -n "$(planet_of spots)" && -n "$(planet_of bike_paths)" ]]; then
    url=$(latest_planet)
    planet=$(basename "$url" .osm.pbf)
    if ! [[ "$(planet_of spots)" == "$planet" && "$(planet_of bike_paths)" == "$planet" ]]; then
      echo "$url" > "$work/planet.url"
      query "COMMENT ON TABLE spots IS NULL; COMMENT ON TABLE bike_paths IS NULL" > /dev/null
    fi
  fi
  for what in spots bike-paths; do
    table=${what//-/_}
    planet=$(planet_of "$table")
    if [[ -n "$planet" ]]; then
      log "$what are loaded from $planet; NEW_PLANET=1 loads a newer one"
      continue
    fi
    shared "$work"
    if [[ ! -s "$work/planet.url" ]]; then
      url=$(latest_planet)
      echo "$url" > "$work/planet.url"
    fi
    url=$(cat "$work/planet.url")
    planet=$(basename "$url" .osm.pbf)
    mkdir -p "$work/$planet"
    if [[ ! -f "$work/$planet/$what.done" ]]; then
      need osmium osmium-tool
      [[ -s "$work/$planet/source.osm.pbf" ]] || need_disk 110
      "scripts/$what-extract.sh" "$work/$planet" "$url"
      touch "$work/$planet/$what.done"
    fi
    api "import-$what" --planet "/data/$planet/$what.geojsonseq"
    query "COMMENT ON TABLE $table IS '$planet'" > /dev/null
  done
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
