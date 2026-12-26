# HoldMyTrack for iOS: Spec

| | |
| :-- | :-- |
| **Status** | Current: the app as built |
| **Last updated** | 2026-11-26 |
| **Related documents** | `apps/docs/SPEC.md` (what both apps do), `docs/SPEC.md` (the server and web behavior the apps share), `apps/ios/docs/ARCHITECTURE.md` (the app's shape and stack), `apps/ios/docs/IMPLEMENTATION.md` (how it's built), `apps/ios/docs/ROADMAP.md` (the plan) |

## 1. Introduction

### 1.1 Purpose

Where the iOS app differs from what both apps do (`apps/docs/SPEC.md`), and what only it does: Sign in with Apple and the Live Activity. Its sections take that document's numbers; a requirement not named here is as written there.

## 3. FR-1 — Authentication & Session

### FR-1.1 Sign in, sign up, start a demo

- Google runs the server's own flow as Facebook does, with no Google SDK in the app. Both, and sign-up, run in the system's browser sheet.
- Sign in with Apple shows when the server reports it, in Apple's own sheet (`docs/SPEC.md` FR-1.11). The name Apple shares on the first sign-in names a new account.

### FR-1.2 Session persistence and re-verification

- The token is kept in the Keychain, on this iPhone only. A reinstall starts signed out, though the Keychain outlives an uninstall.
- The map's unreachable notice offers Sign out beside Try again, since the tab bar waits for the check.

### FR-1.5 Settings

- Avatar: the page's file input, which iOS answers with its own photo picker, camera or Files. The picked image is shrunk; one the page can't decode goes as picked.
- Language is the app's page in the system's Settings (`ARCHITECTURE.md` §1, D11); the page's Language sets only the account's.

### FR-1.7 Privacy

- Download your data hands each ready part to the share sheet, whose Save to Files keeps it.

### FR-1.8 Update screen

- It stays over every screen for the rest of the run; iOS has no Back to close the app.
- Until the app has an App Store listing it has no Update button.

## 4. FR-2 — Map Visualization

### FR-2.6 Dates

- Each end of Dates is picked in a calendar in a sheet, and applies at once.

### FR-2.7 Tracks panel

- Leaving the Tracks tab drops the Private location editor's draft: iOS has no Back.
- Download hands the file to the share sheet, whose Save to Files keeps it.

### FR-2.8 Spots

- With only approximate location allowed, Capture asks through iOS's one-time prompt for precise location; refused, nothing starts.

### FR-2.9 The bottom bar

- From Sync, ‹ or a tap on Library goes back to Library.
- You's Language opens the app's page in the system's Settings (`ARCHITECTURE.md` §1, D11).

### FR-2.10 Photos

- Added photos come from iOS's photo picker, which hands over a photo's location with its time, unlike Android's, so the placement check can place a photo by where it was taken (`docs/SPEC.md` FR-15.1).

### FR-2.11 Map image export

- The image is saved to Photos, which the app may only add to, and offered to the share sheet; with Photos refused, only to the share sheet.
- A basemap or Satellite with a tile that can't be reached is left out of the image whole, and out of its credit, where Android leaves out only the tiles it couldn't load.

### FR-2.15 Plans

- Directions open in Google Maps or Apple Maps. Before iOS 18.4 Apple Maps takes only the plan's two ends.
- Opened with no signal, the app can't confirm the session (FR-1.2) and shows the map without the tabs: the pinned plan is on it, and the list waits for the server's answer.

## 5. FR-3 — Sync and Imports

### FR-3.1 Apple Health access

Apple Health takes Health Connect's place (`apps/android/docs/SPEC.md` FR-3.1), on a screen of its own, opened from Sync by every account. It says what is read and why, and links to the privacy policy.

- A banner on the map names Apple Health and opens the screen, for the demo account too. It shows once per phone, after the tour or its offer, until it is closed or the screen is opened.
- Its switch starts off and is kept per account (`apps/docs/SPEC.md` FR-5.3). Off, Apple Health is read nowhere in the app, and what was read from it is forgotten. Turning it off leaves Health's own access alone.
- Turning it on shows Health's sheet at once. Only workouts and workout routes are asked for, read only; no other type is declared (ADR-0017).
- Apple Health never says whether reading was refused, or how far back it shares, which iOS 27 asks as the past 30 days or everything. So once its sheet was answered, the screen says where both are changed in the Health app, and so does Sync when a read finds no workout with a route.
- On a device without Health the switch can't turn on. An iPad has it from iPadOS 17 on.
- For the demo account or an unconfirmed email, the screen has no switch and says why nothing can sync, and so does Sync.

### FR-3.2 What's waiting — the list

- Apple Health's workouts are listed beside the recordings as Android lists Health Connect's sessions (`apps/android/docs/SPEC.md` FR-3.2), read only while Sync shows: on opening once a minute has passed since the last read, on Refresh, and once after switching on.
- A workout paused and resumed is one row; its distance leaves out the gap between the stretches (#949).

### FR-3.4 Sending and its feedback

- Ticked workouts go under `healthkit` as Android's sessions go under `healthconnect` (`apps/android/docs/SPEC.md` FR-3.4), each route read again from Apple Health. One gone from Apple Health, or whose route it no longer hands over, is refused with the reason and stays ticked.

### FR-3.6 Upload

- Files come from the document picker, or are opened in HoldMyTrack from Files or another app's share sheet.
- Files go on even after the app is left, sent by iOS one at a time. Imports still running show on the Upload sheet.

## 6. FR-4 — Library

### FR-4.1 Library

- Download hands the file to the share sheet, whose Save to Files keeps it.

## 7. FR-5 — In-App GPS Recording

### FR-5.1 Record — one button on the map

- Location is used while the app is in use, with iOS's location indicator showing while it records in the background. VoiceOver stops it with the record button's Stop action.
- A Live Activity on the Lock Screen and in the Dynamic Island shows while recording: the clock and distance, Pause or Resume, and Stop, which opens the app to ask first.
- iOS has no GPS-only positions: a fix vaguer than 50 m is left out.
- Swiping HoldMyTrack away in the app switcher stops the recording, which the first recording on the phone says once. Crash recovery keeps it to the last fix, and a notification posted as the app closes resumes it with a tap, with no prompt.
- A pause turns location off until Resume. Location or precise location taken away while recording pauses it.

### FR-5.2 Recorded tracks — review, edit, send

- Download GPX goes to the share sheet, which saves to Files among its choices.

## 8. Non-Functional Requirements (summary)

| Concern | Behavior |
| :-- | :-- |
| **Devices** | iPhone, on iOS 17 and later; an iPad runs it in compatibility mode. |
| **Language** | English or Russian, iOS's choice from the phone's languages and the app's own setting in Settings, else English; sent as `Accept-Language` (`docs/SPEC.md` FR-12.1). |