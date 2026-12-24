# ADR-0051: A drawn track is a track whose made-up times never count as measured

## Status

Accepted. `tracks.drawn` and `tracks.end_estimated` exist since migration 0077.

## Context

Journeys from before someone had a watch or HoldMyTrack can be drawn on the map (#1075). Everything built on tracks places a point in time: the trajectory's M orders the route and places photos, a route edit names a point by its timestamp, and Dates, Trips and Trends need a start. A person drawing a walk from 2009 knows its date, perhaps when it began and ended, and never how fast each part went.

## Decision

- **A drawn track is a row of `tracks`** under source `drawn`, through the same ingest as every other. Fog, places, photos, Private locations, Trips and route edits work on it with no code of their own.
- **Its original is the drawing**: the points placed, each leg's mode and the path it followed, and the span they are timed over (`parse.Drawing`). A path is kept as drawn, since asking again after a map update may give another one.
- **Its points are timed evenly by distance** between its start and its end, or an end estimated from a typical speed for its type.
- **Two stored flags keep made-up times out of Info and totals.** `drawn` leaves moving time NULL, pace and speed unshown, and the track's time out of every total. `end_estimated` hides the start, end and elapsed time too, so only the date shows (`date_only`), as when no start was typed: nobody typed an end, or a split or a route edit moved an end of the route. They are columns, since every total reads them, worked out from the original on every reprocess.
- **Photos and Edit route show the made-up times**, as on any track: there a time says where on the route a photo or a point is, so clients need no case for a drawn track.
- **What leaves the account is timed afresh over the visible route.** The stored times all run at one pace from a start anyone can read, so in a Trip copy or a download the first visible one would give away how much of the route a Private location hides. A Trip copy's original is a drawing of the visible route.

## Alternatives considered

- **A kind of record of its own**, as a plan will be (#1080). Every reader of tracks would need a second source for the same map, list, Trip and Fog.
- **Points with no times.** Photo placement, route edits, splits and stretches all rely on them, so each would need a second way to work.
- **Timing the stored points over the visible route too.** A route edit, a split and a photo each name a point by its time, so a changed Private location would leave them pointing elsewhere.
- **Showing the estimated pace.** It would sit in Trends and Trips beside measured ones with nothing to tell them apart.
- **Storing the drawing as GPX.** It has no place for a leg's mode, so the drawing couldn't be opened again as it was drawn.

## Consequences

- **A new reader of `duration_seconds` or of the trajectory's times has to check `drawn`** before showing an end, a duration or a pace, or adding up a time (`shownSecondsSQL`), and one that writes a track out of the account has to go through `ingest.DisplayedTrack`.
- **A downloaded GPX file holds the made-up times**, since HoldMyTrack refuses one without any. Uploaded again, or to another service, it is a recorded track with an even pace.
- **A drawing's original holds points inside Private locations**, as every original does, so whatever opens it again has to clip it before it reaches a client.