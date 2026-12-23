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
#     paths      the path server's map data, 10 GB in BROUTER_DIR, and its settings
#     outlines   Fog's outlines and the timezones; needs duckdb and 30 GB free
#     places     Spots and bike paths; needs osmium-tool and 110 GB free
#
# Environment:
#   WORK_DIR     a disk or directory with the room outlines and places need; their files go into
#                holdmytrack-planet/ there, or into .planet/ if unset. That directory can be
#                deleted afterwards; the planet, planet-<date>/source.osm.pbf, is most of it.
#                Docker must share it with its containers.
#   BROUTER_DIR  where paths keeps the path server's map data, saved to .env; its value there, or
#                .brouter/, if unset.
#   NEW_PLANET   1 to load Spots and bike paths again when a newer planet is out, into a
#                directory of its own beside the last one's.
#   MAP_STYLE    the style document the basemap's address is read from, production's if unset.
#
set -euo pipefail
# The containers read what this makes as other users.
umask 022

cd "$(dirname "$0")/.."
MAP_STYLE=${MAP_STYLE:-https://holdmytrack.com/v2/map/style/light}
log() { echo "$(date -u +%FT%TZ) $*"; }
die() { echo "$*" >&2; exit 1; }

# A directory of the script's own, so that all of it can be deleted afterwards.
work=.planet
if [[ -n "${WORK_DIR:-}" ]]; then
  [[ -d "$WORK_DIR" ]] || die "WORK_DIR $WORK_DIR isn't a directory."
  work=$WORK_DIR/holdmytrack-planet
fi
mkdir -p "$work"
work=$(cd "$work" && pwd)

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

# profile <name>: adds it to .env's COMPOSE_PROFILES, a comma-separated list, beside any there.
profile() {
  local name=$1 current rest
  current=$(sed -n 's/^COMPOSE_PROFILES=//p' .env 2> /dev/null | tail -1 || true)
  if [[ -z "$current" ]]; then
    setting .env COMPOSE_PROFILES "$name"
  elif [[ ! "$current" =~ ^[A-Za-z0-9_.,-]+$ ]]; then
    die "Add $name to COMPOSE_PROFILES in .env by hand, then run this again: it holds more than a plain list ($current)."
  elif [[ ",$current," != *",$name,"* ]]; then
    rest=$(grep -v '^COMPOSE_PROFILES=' .env || true)
    printf '%s\n' "$rest" "COMPOSE_PROFILES=$current,$name" > .env
    log ".env: COMPOSE_PROFILES=$current,$name"
  fi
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
    # worker too: its image would otherwise stay behind the schema.
    docker compose build api migrate worker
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

# The directory compose mounts for the path server, as compose itself reads BROUTER_DIR.
brouter_dir() {
  docker compose --profile paths config brouter | awk '
    $1 == "source:" { sub(/^[[:space:]]*source: /, ""); gsub(/^["\047]|["\047]$/, ""); from = $0 }
    $1 == "target:" && $2 == "/data" { print from; exit }'
}

step_paths() {
  local dir files
  dir=$(brouter_dir)
  [[ "$dir" == /* ]] || die "compose.yaml mounts no directory for the path server."
  if [[ -n "${BROUTER_DIR:-}" ]]; then
    setting .env BROUTER_DIR "$dir"
    # Without the variable, as the stack will be started.
    [[ "$(unset BROUTER_DIR; brouter_dir)" == "$dir" ]] || die ".env has another BROUTER_DIR: change it there."
  fi
  mkdir -p "$dir"
  shared "$dir"
  files=$(find "$dir/segments4" -name '*.rd5' 2> /dev/null | wc -l | tr -d ' ' || true)
  if [[ "$files" -ge 1000 ]]; then
    log "$dir already has the planet ($files files)"
  else
    scripts/brouter-segments.sh "$dir"
  fi
  profile paths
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
