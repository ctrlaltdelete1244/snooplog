# Snooplog

Logcat on your wrist, readable anywhere. A Wear OS app for the Galaxy Watch4 that captures logcat (live or a quick
snapshot), saves sessions on the watch, uploads them to the cloud, and a web viewer where you open them on a laptop or
phone and copy-paste.

- **Watch app**: `app/` (package `com.greywolf.snooplog`, 1.0.0 / versionCode 1). Plain Kotlin + framework Views,
  no Compose: the release APK is about 0.5 MB. minSdk 30, targetSdk 34.
- **Cloud**: isolated `snooplog` schema in Daniel's Supabase project "graphite" (`ysybxhlsmilfhhdjgtbo`), only
  reachable through `public.snooplog_*` SECURITY DEFINER functions that need the sync code. `supabase/snooplog.sql`.
- **Viewer**: `viewer/` (static, PWA-ish), deployed to https://ctrlaltdelete1244.github.io/snooplog/ by
  `.github/workflows/pages.yml` from repo `ctrlaltdelete1244/snooplog`.
- **Updates**: Uplink (own copy of Daniel's module in `uplink/`), Drive folder "Uplink - Snooplog" (`uplink-ids.txt`).

## Current release

1.0.0 (vc 1), 2026-12-30: `release/Snooplog-1.0.0.apk` (not in git), on Daniel's Drive in "Uplink - Snooplog":
direct download https://drive.usercontent.google.com/download?id=1yM4mP8XI79kLnykPrq_6cTaqC8oVPNgf&export=download&confirm=t
(published through Uplink, so the manifest already says 1.0.0). Install steps: `INSTALL.md`.

## Watch app

| Screen | What it does |
|---|---|
| Home | status pill (all apps' logs / own logs only), **Start live** / **Stop live** (+ live line count), **Grab last N**, Filters, Sessions, Cloud, Setup (if READ_LOGS missing), Updates |
| Log | the live log or a saved session, rows coloured by level (V grey, D blue, I white, W amber, E red, F pink), tap a row to expand it, crown/bezel scrolls, live view follows the newest line until you scroll up. Saved sessions: **Send to cloud**, **Delete** (tap twice; also deletes the cloud copy) |
| Sessions | every saved session with lines and cloud state; **Upload pending**; **Delete all on watch** |
| Filters | lowest level (V D I W E F), tag or app package, text contains, grab size (200 / 500 / 1k / 2k / 5k) |
| Cloud | auto-upload switch, the sync code, **Show QR** (opens the viewer with the code), upload pending, use another code, new code (deletes the old code's cloud logs) |
| Setup | the READ_LOGS grant command, the Android 13+ "Allow access to all device logs?" explanation, the Uplink appops command |
| Updates | Uplink check / download / install, notes, Check automatically |
| Tile "Grab logs" | one tap grabs and opens the log; shows the last grab or the live count |

How capture works (`capture/Capture.kt`):
- **Live**: foreground service (`specialUse` type, ongoing notification with Stop) runs
  `logcat -v threadtime -b main,system,crash -T 1 *:<level>` and keeps every matching line in
  `files/sessions/<id>.log` (+ the last 3000 in memory for the screen). Stops by itself at 16 MiB (the cloud cap).
  With auto-upload on it uploads every 2 minutes while running and once more when it stops.
- **Grab**: `logcat -d -v threadtime -b main,system,crash -t N *:<level>`, filtered, saved as a session.
- **Filters**: the level goes to logcat itself; tag (contains, any case) and text (contains) are applied in the app.
  A tag/package field with a dot also matches the package's running processes (`pidof`, refreshed every 5 s).
- **READ_LOGS**: checked with `checkSelfPermission`. Without it logcat only returns Snooplog's own lines (the app says
  "Own logs only" and shows Setup once). Android 13+ also asks on the watch, each time capture starts, whether to allow
  access to all device logs.

Uploads (`cloud/Cloud.kt`): sessions are split into ≤192 KiB chunks at line ends (`core/Sync.kt` Chunker; boundaries
never move as a live file grows, so finished chunks are sent once and only the growing tail is re-sent). Progress is
saved per session, so a failed upload continues where it stopped. Failures go to a JobScheduler job that waits for a
network (30 s, 1, 2, 5, 10, 15, then every 30 min). Refusals a retry can't fix (too big, storage full) stop retrying
until you tap Send again.

## Cloud (Supabase)

`supabase/snooplog.sql` (idempotent; applied 2026-12-30 through the dashboard SQL editor):
- tables `snooplog.sessions` and `snooplog.chunks`, RLS on, no policies, no grants: the API can't touch them.
- the watch makes a random 12-character code (alphabet without 0/O/1/I/L, ~59 bits), shown as `XXXX-XXXX-XXXX`.
  The server keeps only `sha256('snooplog:' || code)`.
- functions (anon may execute): `snooplog_save_session`, `snooplog_put_chunk`, `snooplog_list`, `snooplog_get`
  (pages of ≤40 chunks), `snooplog_delete`, `snooplog_delete_all`.
- limits: chunk ≤256 KiB, session ≤16 MiB, per code ≤64 MiB and ≤300 sessions, all codes ≤300 MiB; sessions are
  deleted 30 days after their last upload (purged on every list/save; a pg_cron job too if pg_cron is enabled).
- tests: `python3 supabase/test_sql.py` (local Postgres 15 on port 54329, acting as `anon`),
  `supabase/test_live.sh` (smoke test against the live project with the public key; cleans up).

## Build

In the Hark arm64 sandbox:

```
./build.sh b1                         # unit tests + screenshots + signed release APK  (log: logs/b1.log, ends with GRADLE_EXIT n)
./build.sh b2 :app:assembleRelease    # just the APK
```

`build.sh` sources `/workspace/tools/arm64/env.sh` (JDK 17, SDK, Gradle 8.9), runs `mkprops.py` (proxy, static arm64
aapt2 override, offline Robolectric jars) and builds into `/workspace/tools/arm64/build/snooplog`.
APK: `/workspace/tools/arm64/build/snooplog/app/outputs/apk/release/app-release.apk`.

Signing: `keystore/snooplog-release.jks` (alias `snooplog`), password in `keystore/snooplog-release-password.txt`,
read through `keystore.properties`. Backup copy `keystore/snooplog-release-BACKUP-do-not-delete.jks`.
**Never regenerate it** (updates must be signed with the same key). Not committed to git.
Signer SHA-256: `fb32e3d1aaf9e8e7b99a731e1c264bf0474b5ab1915a549cb9c3d90dfecdc48e`.

Tests (`app/src/test`):
- `CoreTest`: threadtime parser, filters, logcat commands, sync codes, chunker (incl. "boundaries never move"), plan, backoff.
- `QrTest` + `tools/qr_decode_check.py`: the built-in QR encoder's output is decoded by zxing-cpp (versions 1-10).
- `UploaderTest`: uploads against a fake RPC server: chunking, resume after a 503, live session re-sending only its tail.
- `Shots450` / `Shots396`: Robolectric renders of every screen on round 450 px and 396 px screens
  (`screenshots/450`, `screenshots/396`; `python3 tools/contact_sheet.py 450` makes a contact sheet).

Viewer tests: `node viewer/test/logic.test.js` (also run by the Pages workflow), and
`python3 viewer-test/e2e.py`: seeds the live Supabase with a throwaway code, drives the viewer in headless Chromium
(enter code, list, open, copy all, level filter, regex search, shift-click select + copy, download, wrap, phone
layout from a `#code=` link, delete) and cleans up. Needs Playwright + Chromium
(`PLAYWRIGHT_BROWSERS_PATH=/workspace/work/pw-browsers`); in the sandbox the Supabase calls are relayed through
Python because the sandbox proxy breaks Chromium's CORS preflight.

## Publish

**Viewer**: push to `main` of `ctrlaltdelete1244/snooplog`; the workflow tests and deploys `viewer/`.
From Hark: `git push` with shell credentials `[{"provider":"clashforgegit"}]` (fine-grained PAT "hark-graphite-push",
covers graphite, clashforge and snooplog; expires 2027-03-30).

**Watch app update** (in-app via Uplink):
1. Bump `versionCode` and `versionName` in `app/build.gradle.kts`.
2. `./build.sh b-release` and copy the APK to `release/Snooplog-<version>.apk`.
3. `./publish_update.sh release/Snooplog-<version>.apk "What changed" "Another change"` (needs gws signed in to
   fyrefox.drew@gmail.com). It refuses a wrong signer or a versionCode that isn't newer, uploads the APK, rewrites the
   manifest in place and checks both download without a login.
4. Watches pick it up within a day (or Updates › Check uplink). The watch needs the one-time
   `adb shell appops set com.greywolf.snooplog REQUEST_INSTALL_PACKAGES allow` grant (Galaxy Watch has no
   "Install unknown apps" screen).

## Code map

- `core/` pure Kotlin: `Log.kt` (Level, LogLine, LogParser, LogFilter, LogcatCommand), `Sync.kt` (SyncCode, Chunker,
  Backoff, Fmt), `Qr.kt` (QR encoder, byte mode, ECC M).
- `Store.kt` sessions on disk (`files/sessions/<id>.log` + `.json`) and prefs.
- `capture/Capture.kt` Access (READ_LOGS, commands), LogcatProcess, PidWatcher, Grabber, Live + LiveService.
- `cloud/Cloud.kt` CloudApi (Supabase RPC), Uploader, UploadJob.
- `ui/Kit.kt` look (true black, accent `#3DDC84`), rotary ScrollView/ListView, Screen base; `ui/Screens.kt` the
  screens; `ui/LogActivity.kt` the log view; `ui/Tile.kt` the tile.
- `App.kt` Uplink init; closes sessions a killed process left open and re-queues interrupted uploads.
