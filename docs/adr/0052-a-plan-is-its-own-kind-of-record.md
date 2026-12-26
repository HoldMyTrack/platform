# ADR-0052: A plan is its own kind of record

## Status

Accepted. `plans` exists since migration 0078.

## Context

A route drawn before the journey (#1080) is the same drawing as a drawn track (ADR-0051): points placed, and each leg's mode and path. But nobody has been there yet. It has no date, and every total, Fog tile, place, Trip and photo is about where someone went. Private locations hide the ends of a track at home; a plan that didn't start there couldn't be followed from the door.

## Decision

- **A plan is a row of `plans`**, with a name, a type, the drawing and the line it makes. Nothing that reads tracks reads it.
- **It has no times or elevation**, made up or not.
- **Private locations don't clip it.** It is shown whole, and only to its owner.
- **The drawing is in the row**, not in object storage: a plan is read and saved in one request, with no job. Limits on an account's plans, in number and in points together (`SPEC.md` FR-18.1), bound what that adds to the database, its backups and the list.
- **The journey, once recorded, is a track of its own**, with no link to the plan.

## Alternatives considered

- **A track with a planned flag.** Every reader of tracks, tiles, stats and Fog included, would have to leave it out, and one that forgot would put places never visited on the map. `started_at` would need a made-up date.
- **A drawn track dated in the future.** The same, with a date that becomes wrong once it passes.
- **Clipping it like a track.** The start would be missing from what is sent to a navigator, and nobody but the owner sees the plan.
- **Drawings in object storage, as a track's original is.** An upload, a purge prefix and a daily budget to check, for a few kilobytes that no job processes.

## Consequences

- **What a track can do has to be built again for a plan** where it is wanted: the map layer, the list, GPX.
- **A plan holds points inside Private locations.** Anything that shows or sends a plan to someone other than its owner would have to clip it first.