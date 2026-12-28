# HoldMyTrack: Data Protection Impact Assessment

Last updated: 2026-12-27.

## Summary

HoldMyTrack launches outside the EU. Its website is open to EU users; the app is promoted in the EU only once the actions in section 7 are done and this DPIA is signed off. No risk stays high after the measures in place, so prior consultation with a supervisory authority (GDPR Art. 36) is not needed. Three stay medium (section 6).

**Status:** signed off by the controller on 2026-11-29, with the actions in section 7 open. Written from the product's documents and its published privacy policy (`/privacy`), without an audit of the running system.

**Controller:** Nikolai Poriadin, the operator, personally, named in the privacy policy with hello@holdmytrack.com. HoldMyTrack runs at holdmytrack.com. The operator lives outside the EU; GDPR applies to a non-EU controller serving EU users (Art. 3(2)), who appoints an EU representative (Art. 27) (section 7).

**What is assessed:** the web app, the server and its storage, and the Android and iOS apps as they ship, with all the data in section 2. Planned cloud connectors are out of scope (section 7, review triggers).

## 1. Why a DPIA is needed

A DPIA is required: the processing meets two of the nine criteria in the EDPB's DPIA guidelines (WP248 rev.01), and two are usually enough.

| WP248 criterion | Met? | Why |
| --- | --- | --- |
| Systematic monitoring | Yes | A user's routes, kept over years, form a record of their movements. |
| Sensitive or highly personal data | Yes | Precise location reveals home, work and routines. Not an Article 9 special category; no health data is processed. |
| Large scale | Not yet | Few accounts so far; revisit as it grows. |
| Matching or combining datasets | Partly | Routes from several sources are combined, for the same purpose and controller. |
| Vulnerable data subjects | No | Not for children under 16. |

Innovative technology, evaluation or scoring, automated decisions with legal effect, and preventing a right or a service don't apply.

The ICO and the CNIL also list location tracking as needing one.

## 2. The processing

HoldMyTrack keeps the outdoor tracks a user chooses to bring in and draws them as private maps and stats, shown to no one but the account holder.

**Purposes:** run the service the user signed up for and keep it working and secure. No advertising, analytics, profiling or data sale. To measure cost per active user and which clients are still in use, it keeps daily counts across all accounts (`IMPLEMENTATION.md` §4.32), which describe no one.

**Data subjects:** registered users aged 16 and over. Third parties appear only incidentally, as faces in photos or a Trip copy recipient's email address.

**How data comes in** (each opt-in, section 3):

1. File upload on the web or in the app (GPX, FIT, TCX).
2. Health Connect on Android and Apple Health on iOS: exercise sessions or workouts and their routes, read only while the Sync screen is open, and only the ones the user ticks sent.
3. In-app GPS recording on Android and iOS, kept on the phone until sent, once the user saves it.
4. A Trip copy another user sends, added only once the recipient accepts it.
5. A past journey the user draws on the map and saves.
6. A route the user plans: drawn before the journey, with no date or times.

**What happens on the server.** Private locations are applied when a track is processed, before routes, tiles or stats are stored. The original upload is kept unclipped so routes can be rebuilt after an edit or a Private location change.

### Data inventory

| Data | Source | Stored at | Kept for |
| --- | --- | --- | --- |
| Email, password hash, Google/Facebook/Apple id and name; Apple's refresh token, kept only to revoke the link | User, sign-in provider | Database (DigitalOcean, US) | Until the account is deleted; an account never verified, from 7 days after signup once no verification email is under 24 hours old |
| Display name, avatar without EXIF, country, timezone, language | User | Database; avatar image in R2 | Until the account is deleted |
| Track routes: points, times, elevation, derived stats, the places they pass through (country to city) | Uploads, Health Connect, Apple Health, recording, drawing | Database, map tiles in R2 | Until the track or account is deleted |
| Original uploads and drawings, unclipped, points inside Private locations included | Uploads, Health Connect, Apple Health, recording, drawing | Cloudflare R2 | Until the track or account is deleted; no expiry yet |
| Plans: the points and paths drawn, name, type, distance, when made and changed; not clipped by Private locations, so one can start at home | User | Database | Until deleted |
| Private locations (circles around home, work) | User | Database | Until deleted |
| Trips, names, descriptions | User; a track's also from its GPX upload | Database | Until deleted |
| Photos, resized and stripped of EXIF | User | Cloudflare R2 | Until deleted |
| Spot captures (place and time, not position) | The apps | Database | Until deleted |
| Import records and notifications: file names, edited tracks' names, types and days, how many tracks a Private location change reached (never the location's name or place), how a Trip copy was answered (never the sender or the Trip), which announcements were sent, outcomes, when read | System | Database | 30 days after the import finishes; a notification, 30 days from when it was made |
| Which admin sent an announcement | Admin | Database | Until that admin's account is deleted |
| Sessions, data download links, and emailed links with a pending address | System | Database | Until expiry: 30 days, links 1 day |
| The day an account last used the service, the website and each app, and the app's version | System | Database | Until the account is deleted |
| Server logs with account ids, no routes or emails | System | Server, then Grafana Cloud (US) | Rotated on the server; 14 days at Grafana |
| Daily service statistics: counts, sums, percentiles and maximums across all accounts, none naming an account; country groups under 5 accounts folded into one, itself of at least 5 or left out | System | Database; the newest day's largest per-account track count and original bytes, without the account, also at Grafana Cloud (US) | Indefinitely; 14 days at Grafana |
| The text of each map search and, when it shows 50 km or less each way, the map's view, rounded to about 1 km, with the answer | User | API process memory, not the account | Up to a day, emptied by each deploy |
| The two points of each leg drawn, or section bridged, along paths, and the path between them | User | Memory of the API and the path server on the same server, not logged | Until answered; the path server keeps its latest points, without the account, until newer ones replace them or it restarts |
| Unsaved drawings, one per browser tab: a track's or a plan's points, paths, date, type and name | User | The browser's local storage, under the account's id | Each until saved or discarded, the account is deleted in that browser, or the browser's data is cleared; signing out leaves it |
| A web visitor's hash of address and browser under a random daily salt, for the unique-visitor count | System | Database | Deleted with the salt once that day's statistics are taken, within 2 days |
| Nightly backups: database dump, originals, photos, avatars | System | Cloudflare R2 | Up to 8 weeks after deletion; newest 3 dumps also on the server |
| Data download archive | User's request | Cloudflare R2 | 7 days |
| A GPX download of chosen tracks, clipped as the map shows them | User's request | The server's disk, while it is sent | Deleted once the request ends; one a crash leaves, when the server next starts |
| The last read of Health Connect or Apple Health: each workout waiting, its type, times, distance and route simplified for drawing | Health Connect, Apple Health | The phone, per account | Until the next read, the source is switched off, or the account is deleted from the phone |
| Unfinished drawings in the Android app, one plan and one track: points, paths, date, type and name; in no phone backup | User | The phone, per account | Until saved, a new one is started, or the account signs out or is deleted from the phone |
| Plans as the app last read them, routes included, and which one is pinned; in no phone backup | The account | The phone, per account | Until the account signs out or is deleted from the phone |
| Photos and the avatar the Android app has shown | System | The phone, in the app's cache | Until the photo is deleted, the account signs out, or newer images push it out of 64 MB |

**Who can see it:**

- **The user:** all of their own data.
- **A Trip recipient:** the sender's display name, else email address, and the copy they accepted, with the sender's Private locations applied, theirs from then on.
- **The operator:** in the admin panel, each account's email, name, which clients it uses (web, Android, iOS) and tracks (dates, names, types, distances, places), not their routes.
- **Processors:** DigitalOcean (servers), Cloudflare (R2 storage, the basemap's CDN, the sign-up bot check), Grafana Labs (monitoring) and Zoho (email, US).
- **The OpenStreetMap Foundation (UK)**, as a controller of its own: the text of each map search and, when it shows 50 km or less each way, the map's view rounded to about 1 km, sent by the server to its Nominatim service without the user's IP address or account (`IMPLEMENTATION.md` §4.37). The UK is covered by an EU adequacy decision.
- **Other accounts:** nothing of another's searches directly. The cache of Nominatim's answers is shared, so a search answered at once shows that someone made the same search in the last day; that needs the exact text, and the same view rounded to about 1 km or none. Accepted: a cache per account would ask Nominatim again for every account, against its usage policy.

Cloudflare's CDN (basemap tiles, so which areas are viewed), Cloudflare Turnstile (the sign-up page, where the apps sign up too, which also reads browser signals; the server sends it the visitor's IP address with the check), MapTiler (Satellite only), YouTube (only once the visitor plays the About page's video) and Google/Facebook/Apple sign-in receive the user's IP address from their browser or app directly.

## 3. Legal basis, necessity and proportionality

| Processing | Lawful basis (GDPR Art. 6) |
| --- | --- |
| Account, tracks, plans, Private locations, Trips, photos, captures | (1)(b) contract: the service the user signed up for |
| Reading Health Connect, Apple Health and the phone's location | (1)(a) consent, withdrawable in the phone's settings, Health Connect or the Health app |
| Server logs, backups, sign-in rate limits, the sign-up bot check, the visitor count | (1)(f) legitimate interest in a working, secure service |
| Account emails (confirm address, reset password, data download, Trip copy) | (1)(b) contract |

No Article 9 special-category data is processed. Heart rate and other body data inside an uploaded file is never read out of it (ADR-0017).

**Data minimisation in place:**

- **Only what the user chooses comes in.** No source starts ticked, a recording is sent only once saved, and nothing is imported in bulk (ADR-0039).
- **No background location outside a recording, and no continuous location log.** Location is read in the background only between the user's start and stop of a recording, under the system's indicator: Android's foreground service notification, iOS's location indicator. Health Connect and Apple Health reads and Spot captures happen only in the foreground.
- **No health data.** Only exercise sessions and their routes are read from Health Connect, and only workouts and their routes from Apple Health, the two types the app declares and asks for.
- **The iOS app sees only the photos the user picks.** The system's picker hands over those alone, and the library is only ever written to, with exported map images.
- **Photos are stored stripped.** The file is re-encoded before upload, without EXIF. Its capture time and position are sent to place it; only the time is kept.
- **A Spot capture sends the place and the time,** not the user's position.
- **Logs leave the server scrubbed.** Routes, places, names, emails and IP addresses are removed first.

## 4. Data subjects' rights

Users exercise most rights in the product, and the rest by email to hello@holdmytrack.com, answered within a month.

| Right | How it is met |
| --- | --- |
| Information (Art. 13) | Privacy policy at `/privacy`, linked from the site, the apps and the Health Connect and Apple Health rationales |
| Access and portability (Art. 15, 20) | Settings › Download your data: originals, GPX routes, photos, plans and `account.json` |
| Rectification (Art. 16) | Settings and editing a track; anything else by email |
| Erasure (Art. 17) | Settings › Delete account on the web and in the app, gone within minutes; by email if the user cannot sign in. Backups hold it for up to 8 weeks. |
| Restriction and objection (Art. 18, 21) | By email |
| Withdrawing consent (Art. 7(3)) | The phone's settings, Health Connect or the Health app; data already sent stays until the user deletes it |
| Complaint to an authority (Art. 77) | Stated in the privacy policy |

**Trip copies limit erasure:** an accepted copy is the recipient's, so deleting the sender's account leaves it (section 2, R6).

## 5. Risks to individuals

Risks to users, rated before the measures in section 6 on the ICO template's scales.

| # | Risk | Likelihood | Severity | Overall |
| --- | --- | --- | --- | --- |
| R1 | A breach of the server, database or storage exposes users' routes, revealing home, work and routines | Possible | Severe | High |
| R2 | The original, unclipped uploads, or plans, leak, exposing points inside Private locations that users chose to hide | Possible | Severe | High |
| R3 | A software bug shows one user's routes or tiles to another | Possible | Severe | High |
| R4 | Someone takes over an account and reads its history | Possible | Significant | Medium |
| R5 | The operator, or someone with operator access, looks at a user's data without need | Remote | Significant | Low |
| R6 | An exported map image, a downloaded GPX file, or a Trip copy sent to someone, reveals more than the user meant | Possible | Significant | Medium |
| R7 | Data of EU users stored in the US is accessed by US authorities | Remote | Significant | Medium |
| R8 | A processor misuses or mishandles data, or one is used without a data processing agreement | Remote | Significant | Medium |
| R9 | Data is kept long after it is needed, for example in a dormant account, increasing what any breach exposes | Probable | Significant | Medium |

## 6. Measures and residual risk

R8 stays medium until the actions in section 7 are done. R2 and R9 stay medium by decision: HoldMyTrack keeps what a user brings until they delete it, with no dormancy policy, and keeps original uploads (section 3).

| # | Measures in place | Still missing | Residual |
| --- | --- | --- | --- |
| R1 | Private locations applied at ingest, before routes or tiles are stored (ADR-0002). TLS everywhere through Caddy. Separate R2 token for backups, with no access to the app bucket. No public profiles, so there is nothing to scrape. | Encryption at rest of the VPS disk, which holds the database and the newest dumps (section 7) | Low |
| R2 | Originals sit in a private R2 bucket, never publicly addressable. Exports, GPX downloads and Trip copies are built from clipped routes, never from originals. Plans are in the database, protected as in R1 and R3, and shown only to their owner. | A decision on how long originals are kept, after launch (`docs/ROADMAP.md`, "After launch") | Medium |
| R3 | The tile and API endpoints take the user from the session, never from a parameter; a data download link's random token stands for one part of one archive. Server tests check handlers against the API contract. | A test that one account cannot read another's tracks, tiles or photos, if none exists | Low |
| R4 | bcrypt password hashes. HttpOnly, SameSite=Lax session cookie for up to 30 days. Sign-in rate limits. Email verification. | Optional second factor; not needed for launch | Low |
| R5 | The admin panel never shows routes (section 2). Admin rights can be set only from the server's own command line. The daily statistics hold only aggregates (section 2). | An audit log, needed once an admin can see or change a route | Low |
| R6 | Exports and GPX downloads leave out Private locations and carry only clipped routes, whose ends stop a secret, random distance past each circle so many routes together don't outline it. A Trip copy needs the recipient to accept it and carries the sender's Private locations. The policy warns that a copy is the recipient's. | — | Low |
| R7 | Transfers rely on the processors' Standard Contractual Clauses or EU–US Data Privacy Framework certification, stated in the privacy policy, and are assessed in section 8. | — | Low |
| R8 | Processors are named in the privacy policy. Logs are scrubbed before they reach Grafana (section 3). | Accepted DPAs with DigitalOcean, Cloudflare, Grafana Labs and Zoho on file | Medium |
| R9 | Deletion is complete within minutes and reaches backups within 8 weeks; the rest expires as section 2 lists. | — | Medium |

## 7. Actions and sign-off

**Before promoting in the EU:**

- [x] Decide who the controller is: the operator personally, named in the privacy policy's "Who we are" (2026-10-25).
- [ ] Appoint an EU representative (Art. 27) and give a postal address in "Who we are", before the app is listed or promoted in the EU.
- [ ] Keep a record of processing tracks (Art. 30), drawn from sections 2, 3, 6 and 8, and give the EU representative a copy whenever it changes.
- [ ] Have DPAs on file with DigitalOcean, Cloudflare, Grafana Labs and Zoho (R8).
- [x] Assess the transfers to the US (R7, section 8).
- [x] R2 encrypts every object and its metadata at rest with AES-256, by default (Cloudflare's R2 data security docs, checked 2026-10-25).
- [ ] Encrypt the database at rest: DigitalOcean documents encryption at rest for Volumes, not for a Droplet's own disk, so the database and the dumps kept on the server would move to a Volume (R1).
- [x] Neither private R2 bucket has an `r2.dev` URL or a custom domain (Cloudflare dashboard, checked 2026-10-25) (R2).

**Soon after:**

- [ ] Add or confirm a test that one account cannot read another's tracks, tiles or photos (R3).
- [ ] Re-check that the cookies and browser storage the site sets still match the Cookies list on `/privacy`.
- [x] Align `VISION.md` §7 with the privacy policy's lawful basis (section 3) (2026-10-31).

**Review this DPIA** before a cloud connector ships, when an admin can see routes, or when the user base becomes large-scale. At large scale, systematic monitoring as a core activity also makes a Data Protection Officer mandatory (Art. 37(1)(b)).

### Sign-off

| Role | Name | Decision | Date |
| --- | --- | --- | --- |
| Controller | Nikolai Poriadin | Approved; section 7's "Before promoting in the EU" actions still open | 2026-11-29 |
| Reviewer with GDPR experience (recommended) | | | |

## 8. Transfers to the United States

All data in section 2 is stored in the US, by DigitalOcean and Cloudflare; Grafana Labs receives scrubbed logs there, and Zoho each email. Assessed 2026-10-25:

- **Mechanism.** DigitalOcean and Grafana Labs state certification under the EU–US Data Privacy Framework, so the Commission's adequacy decision of 10 July 2023 covers them. Cloudflare's and Zoho's DPAs carry the Standard Contractual Clauses. Each status is to be confirmed on dataprivacyframework.gov when the DPAs are filed (section 7).
- **US access.** As cloud providers, all four can receive orders under FISA Section 702. Executive Order 14086, which the adequacy decision relies on, limits such collection to what is necessary and proportionate and gives EU residents a redress route; Clauses transfers rely on the same safeguards.
- **What an order could reach.** Exercise routes and photos of a small user base, with no health data, no live location and no payment data. Provider-held encryption keys don't stop a compelled disclosure, so the protection is in what is not collected.

**Conclusion:** the transfers can continue without supplementary measures. Review this section if the adequacy decision is annulled, if a processor loses its certification, or when the user base becomes large-scale (section 7).