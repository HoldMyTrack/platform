#!/usr/bin/env bash
#
# Load or refresh the path server's map data (docs/DEPLOY.md §6, docs/IMPLEMENTATION.md §4.38):
# download brouter.de's planet segments, one file per 5° square of land, beside the set in use,
# then swap the two. BRouter opens the files per request, so it needs no restart. The set it
# replaces stays in <dir>/previous until it is deleted by hand, for going back.
#
# Usage:
#   scripts/brouter-segments.sh <dir>                 # the planet: about 10 GB, and as much again for a refresh
#   scripts/brouter-segments.sh <dir> W85_N40 …       # these squares only, for local development
#
# <dir> is the compose files' BROUTER_DIR. A square is named by its south-west corner. Re-running
# after an interruption keeps the files already complete.
#
set -euo pipefail

[[ $# -ge 1 ]] || { echo "Usage: $0 <dir> [<square> …]  (the planet when no square is given)" >&2; exit 2; }

SOURCE=https://brouter.de/brouter/segments4
# The planet has about 1,140 files; a listing far short of that is a broken page.
MIN_FILES=1000

log() { echo "$(date -u +%FT%TZ) $*"; }

dir=$1
shift
mkdir -p "$dir/next"
cd "$dir"
[[ ! -e previous ]] || { echo "$PWD/previous is the set replaced last time: delete it first." >&2; exit 1; }

# "<file> <bytes>" per line, from the server's directory listing.
curl -fsSL "$SOURCE/" | sed -nE 's/^<a href="([EW][0-9]+_[NS][0-9]+\.rd5)">.* ([0-9]+)[[:space:]]*$/\1 \2/p' > listing
count=$(wc -l < listing | tr -d ' ')
[[ "$count" -ge "$MIN_FILES" ]] || { echo "$SOURCE lists only $count files, expected over $MIN_FILES." >&2; exit 1; }

if [[ $# -gt 0 ]]; then
  : > wanted
  for square in "$@"; do
    grep "^$square\.rd5 " listing >> wanted || { echo "$SOURCE has no $square.rd5." >&2; exit 1; }
  done
  mv wanted listing
fi

size() { wc -c < "$1" | tr -d ' '; }

total=$(wc -l < listing | tr -d ' ')
log "downloading $total files, $(awk '{s += $2} END {printf "%.1f", s / 1e9}' listing) GB"
n=0
while read -r file bytes; do
  n=$((n + 1))
  if [[ ! -f "next/$file" || "$(size "next/$file")" != "$bytes" ]]; then
    curl -fsSL --retry 5 --retry-delay 30 -o "next/$file.part" "$SOURCE/$file"
    got=$(size "next/$file.part")
    [[ "$got" == "$bytes" ]] || { echo "$file is $got bytes, listed as $bytes: the set may have been rebuilt meanwhile, run again." >&2; exit 1; }
    mv "next/$file.part" "next/$file"
  fi
  [[ $((n % 100)) -ne 0 ]] || log "$n of $total"
done < listing
rm -f listing next/*.part

# BRouter runs as another user in its container.
chmod 755 . next
chmod 644 next/*.rd5
[[ ! -e segments4 ]] || mv segments4 previous
mv next segments4
log "done: $PWD/segments4, $(du -sh segments4 | cut -f 1)"
[[ ! -e previous ]] || log "check a route (docs/DEPLOY.md §6), then delete $PWD/previous"
