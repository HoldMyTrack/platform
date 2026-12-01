# ADR-0050: A route is one or more stretches, and the gap between two is no part of it

## Status

Accepted. `tracks.trajectory` is a MultiLineStringM since migration 0070.

## Context

A workout paused and resumed elsewhere (a ride with a train in the middle, a hike resumed after a lift) arrived as one list of points (#949). Ingest summed the distance between every pair of neighbours, so the jump from the last point before the pause to the first after it counted as distance travelled, moving time and pace, cleared Fog under its straight line, matched the places it crossed, and was drawn. Most sources say where a pause falls (GPX `<trkseg>`, FIT timer events, TCX `<Track>`, Apple Health and Health Connect pauses, the apps' own recordings); ingest dropped it. The user also needs to break a route by hand where a source has no pause data, without splitting it into two tracks.

## Decision

- **A route is one or more stretches.** Across the gap between two only elapsed time counts: not distance, moving time, elevation gain, pace, Fog coverage or places.
- **A source's pauses stay in its original.** Parsing marks the first point after each pause (`parse.Point.Break`), so every reprocess reads them again, as it reads the points. A pause the user adds belongs in `route_edit`, as every other edit does. No column holds stretches.
- **`trajectory` is a MultiLineStringM, one line per stretch.** The gap is absent from the stored geometry, so a reader can't draw, cover or match across it, and the tiles serve multi-part lines already. A stretch of one point has no line: it clears Fog as a dot and isn't drawn.
- **Clients get each stretch's first index** beside every point list they draw (`route-metrics`, `route-points`).

## Alternatives considered

- **A single line with the gaps' times in a column.** Every reader of `trajectory` (tiles, places, Private location searches, photo placement, export) would have to skip the gaps itself, and one that forgot would draw or count across them without any error.
- **A track per stretch.** That is Split (`SPEC.md` FR-5.9). A paused ride is one outing, with one name, Trip membership and set of photos, and its elapsed time spans the pause.
- **Finding pauses from the points**, by a time or distance threshold. It would change tracks the user brought in on their behalf (ADR-0039), and a slow stretch or a GPS dropout looks like a pause.

## Consequences

- **The type change needs maintenance mode** (`DEPLOY.md` §7): the previous release inserts a single line, which the column refuses.
- **PostGIS functions that take one line need a part.** `ST_InterpolatePoint` refuses a multi-line and `ST_EndPoint` returns NULL for one; a reader picks its part with `ST_Dump` or `ST_GeometryN`.
- **A source with no pause data stays joined** until the user breaks it.
- **Written GPX has a segment per stretch** (`export.WriteGPX`), so an export or a Trip copy keeps the stretches when read back.