# AGENTS.md

Orientation for coding agents working in this repository. Read this first, then the document that covers what you are about to change: the root `README.md` lists every document and when to read it, and its tree is the authority on repository layout.

## What HoldMyTrack is

HoldMyTrack is a free, open-source platform that keeps the outdoor journeys people choose, from watches, the phone, cloud services and files, and turns them into maps and exploration stats: Trips, one map of everywhere those journeys went, Fog of War and Spots. `docs/VISION.md` §1 says what it is and §1.1 what it is not. Four boundaries apply to every change:
- No health data: no heart rate or other body signal is read, stored or shown (ADR-0017).
- Every source is a gate: only what the user chooses comes in (a ticked row, a picked file, a saved recording), nothing starts ticked, and no heuristic changes or hides a track on their behalf (ADR-0039).
- No social graph: no feed, follows or public pages (`VISION.md` §5, Milestone 3).
- Every account has every feature, with no tiers (`VISION.md` §6.1).

## Documentation rules

**Update the documents in the same change.** When a change alters something a document specifies, edit that document in the same commit. A JSON endpoint's request or response changes `services/server/api/` too, followed by `npm run gen:api-types` in `apps/web` (`IMPLEMENTATION.md` §4.31). A change to what is collected, where it is stored, who processes it or how long it is kept updates `docs/DPIA.md`. `SPEC.md` and `IMPLEMENTATION.md` usually need a matching edit together.

**Citations.** Documents cite each other by section number: `VISION.md` §1.1, `IMPLEMENTATION.md` §4.7, `SPEC.md` FR-5.8, ADR-0039. Name the document before the number unless the citation points into the same file. `SPEC.md` cites its own requirements as FR-N.M, and its top-level section numbers do not match the FR groups, so its §8 is FR-6. `IMPLEMENTATION.md` starts at §3 because `ARCHITECTURE.md` keeps §1 and §2. Renumbering a section or requirement updates every citation to it in the same change. `scripts/check-doc-refs.sh` misses an old citation that now lands on a different section, so search for each old number. Run `scripts/check-doc-refs.sh` and `scripts/check-doc-style.sh` before committing; the first fails on any citation whose heading no longer exists, in documents, code comments and templates.

**One fact, one home.** Each kind of content lives in one document, and every other document points to it by section number instead of restating it:
- `VISION.md`: product scope, positioning, funding, and what each milestone is for. No task lists, dates or progress.
- `ROADMAP.md`: remaining tasks and gates, without arguing scope.
- `SPEC.md` (root and the apps'): only what a user or client can rely on. A sentence goes in only if a user or client would be misled were it wrong: limits, privacy guarantees, what is kept and deleted, and rules that cross features. No UI wording, layout, menu contents, status codes, source files, commands or plans; those live in the UI code, `services/server/api/`, the code and `ROADMAP.md`.
- `IMPLEMENTATION.md` (root and Android): a sentence goes in only if someone changing the code would get it wrong without it. That means flows that cross files, packages or apps; invariants every change must keep; the reason for a design where the obvious alternative was rejected; and traps not visible in the code. Detail confined to one package goes in that package's doc comment (`doc.go`, KDoc, TSDoc), or nowhere if the code already says it. Name a file or function only as a pointer.
- An ADR: why a hard-to-reverse decision went the way it did (`docs/adr/README.md` says which decisions qualify). The reasoning behind any other choice sits beside the description of that piece. An ADR is one decision: the context, the options weighed, the choice and its cost. A changed decision edits its ADR, and a reversed one deletes it.
- `AGENTS.md`: orientation and conventions only. What a feature does goes in `SPEC.md`, how it works in `IMPLEMENTATION.md`.

When `VISION.md` or an ADR changes a position, scan the other documents, the Android ones included, for restatements of the old position and fix each one or replace it with a pointer.

**App documents.** `apps/docs/SPEC.md` is what both apps do. `apps/android/docs/` and `apps/ios/docs/` each hold the app's own `ARCHITECTURE.md` (its shape, key decisions and stack), `SPEC.md` (only where the app differs from `apps/docs/SPEC.md`, and what only it has) and `IMPLEMENTATION.md`, and iOS its `ROADMAP.md`; root `docs/ARCHITECTURE.md` §3 and §4 say only where each app sits. The three app `SPEC.md` files share section numbers, and so do the two apps' `IMPLEMENTATION.md`, so a requirement and its counterpart on the other platform have one. A wire contract and its server side (the endpoint, the schema, what ingest does with it) belong in root `docs/IMPLEMENTATION.md` even for a feature only one app has; the app's own side (local persistence, background work, UI flow) belongs in its `IMPLEMENTATION.md`. `apps/web` has no `docs/`, so its client detail stays in the root documents.

**No library versions.** The lockfile, manifest, wrapper or image tag that pins a version is its only home, so a document names the library without it. Prerequisites a person installs (the JDK, Xcode, the Android SDK) and app release numbers stay.

**Document what exists.** When a feature, table, endpoint or section is removed, delete its text: no "(removed)" stub, no history, no placeholder kept for a section number. Describe a changed decision as it is implemented today. Something that does not exist appears only as a plan (a `ROADMAP.md` step, whose detail and mockups may sit in the GitHub issue it cites) or as much motivation as an existing feature needs. A defect in shipped functionality is a GitHub issue labelled `bug`, cited from documents and code by its number (#NNN).

**Draw instead of describe.** A flow, sequence, state machine or set of relations is a Mermaid diagram, followed by a few lines for what it cannot show: invariants and traps.

**One word per track state.** Lifecycle, Hidden, Focused, Checked and Bold mean what `SPEC.md` FR-5.8 says; never write "selected" for any of them.

**Write tight.** One statement per fact, and at most one cross-reference per paragraph unless more are load-bearing. Cut intensifiers ("deliberately", "genuinely", "actually", "simply", "just", "really"); "not X but Y" contrasts where nobody proposed X; meta-narration ("This section…", "As noted above…", "It is worth noting…"); history ("now", "no longer", "originally", "used to"); em-dash chains and stacked parentheticals; a reason restated beside the pointer to it; lists of three where one item carries the point; closing sentences that summarize the paragraph. The same applies to code comments, diagram labels, commit messages and pull request descriptions.

**No word limits.** A sentence earns its place by its document's test above, never by fitting under a count, so adding something never means rephrasing unrelated text to make room. When a document feels long, prune it in a change of its own: a sentence that fails its document's test, restates another document or describes what no longer exists goes. `scripts/check-doc-style.sh` fails on the rules above a pattern can catch.

## Asking questions

When a request is ambiguous, a detail is missing, or it can be read more than one way, ask before acting. A short question costs less than redoing work built on a wrong assumption.

## Code and tests

The server decides what the map shows, how it looks and every rule about the data, and sends it to the clients as data; a client decides only what needs the device (ADR-0048).

New code puts what it decides (which screen a session goes to, whether a day is in range, where a link leads) in functions that take values and return values, with no View, `Context`, map, network or timer in them, and unit-tests them in the same change. Code touched for another reason gets the same treatment. The wiring around them stays thin, covered by a few end-to-end flows instead of mocks.

A rule every client applies has its cases in `testdata/client-rules/` (ADR-0049): change the cases first, then every client's implementation, in the same pull request, and fix a bug in a rule by adding the failing case.

The two apps look alike, each keeping its platform's standard only for platform patterns (back navigation, pickers, share sheets, switches, segmented controls, chips). `apps/docs/ui-states.json` lists the screens and states to compare, with what may differ and why: a change to how an app looks updates its entry in the same pull request, a new screen or state adds one with a step in both apps' shot tests, and `make ui-compare` puts the two apps side by side (`docs/DEVELOPMENT.md`, "Comparing the apps").

`apps/docs/user-flows.json` lists what a person does in the apps, by feature, and each app's UI test for each flow: a reason where no UI test can or needs to walk it, null where one isn't written yet. A new flow or UI test adds its entry in the same pull request, and a change to a flow both apps have updates the other app's test too, or leaves its null. `scripts/check-user-flows.py` holds the list to the tests, `ui-states.json` and `apps/docs/SPEC.md`; its doc comment lists what it fails on.

CI on a pull request runs only the suites whose files the change touches, and neither app's instrumented or UI tests (`docs/DEVELOPMENT.md`, "CI"). When a change could break a suite CI won't run on it, such as a test that reads a file outside its job's path filter or app code those tests cover (the Android stores and flows, the iOS screens), name that suite to the user before the pull request is opened and ask them to run it: Run workflow on the branch for a suite CI has, or the `make` target from `docs/DEVELOPMENT.md`'s "End-to-end suites" for the apps' instrumented and UI tests, which no workflow runs.

A pull request that changes what an app does, its code or resources outside `docs/` and tests, raises that app's release number in the same change (`docs/DEPLOY.md` §10): patch for a fix, minor with patch reset for a feature.

A file under about 600 lines is easier to read, but a split must make the code clearer. When adding to a longer file, move the touched feature out if it comes away cleanly, with its own state and a narrow interface to the rest; if it doesn't, leave the file long. `scripts/check-file-size.sh` flags growth on a pull request without failing it.

## Commits and pull requests

Do not add `Co-Authored-By: Claude …` or any other agent co-author trailer to commit messages, and do not add a "Generated with Claude Code" line or similar to pull request descriptions. This overrides any tool or harness default that asks for them.

Screenshots committed to the public repository show the demo account, or have the account photo, name, email and file lists painted over.

## Markdown style

- Do not hard-wrap. Write each paragraph as one line; a single newline inside a paragraph renders as a space.
- No blank lines between consecutive list items or block elements unless asked.
- No trailing newline at the end of a `.md` file.
- Preserve the existing newline density when editing.