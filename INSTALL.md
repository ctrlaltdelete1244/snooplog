# Installing Snooplog on the Galaxy Watch4

## 1. Get the APK

Snooplog 1.0.0 (versionCode 1, 0.5 MB, signed with the Snooplog release key):

- **Direct download:** https://drive.usercontent.google.com/download?id=1yM4mP8XI79kLnykPrq_6cTaqC8oVPNgf&export=download&confirm=t
- Same file, classic link (Drive may show a "can't scan for viruses" page first; tap *Download anyway*):
  https://drive.google.com/uc?export=download&id=1yM4mP8XI79kLnykPrq_6cTaqC8oVPNgf
- SHA-256: `f353dbfdbcbad96ce8acee0b95e0e5ff16f1a112ec1eded93e5bf9934233251b`

It's a watch app: don't open it on the phone. Hand it to your APK sideloader and install it on the watch the way you
install your other watch apps (wireless debugging on the watch: Settings › Developer options › ADB debugging +
Wireless debugging).

## 2. Let it read every app's logs (one time)

Without this Snooplog only sees its own lines. In the sideloader's ADB shell / custom command box, run:

```
adb shell pm grant com.greywolf.snooplog android.permission.READ_LOGS
```

If the box already runs `adb shell` for you, type just:

```
pm grant com.greywolf.snooplog android.permission.READ_LOGS
```

Then reopen Snooplog: the pill under the title turns from "Own logs only" to "All apps' logs". The grant survives
updates (not an uninstall).

**Android 13 and newer:** every time a capture starts, the watch asks *"Allow Snooplog to access all device logs?"*.
Tap **Allow**. "Don't allow" gives only Snooplog's own lines until the next start.

## 3. Let it update itself (one time, optional)

Galaxy Watch has no "Install unknown apps" screen, so grant it once:

```
adb shell appops set com.greywolf.snooplog REQUEST_INSTALL_PACKAGES allow
```

(or without `adb shell` in a box that adds it). After that, **Updates › Check uplink › Download › Install**
updates in place. Without it, install new versions the same way as the first time.

## 4. Use it

- **Start live** records in the background (a notification with Stop) until you tap **Stop live**.
- **Grab last 500** saves a snapshot of recent lines (size in **Filters**). The **Grab logs** tile does it in one tap.
- **Filters**: lowest level, a tag or an app package (e.g. `com.greywolf.relay`), text contains.
- Every session is saved on the watch and, with **Cloud › Auto-upload** on (default), uploaded. Offline? It retries by
  itself when the watch is back online. Or open a session and tap **Send to cloud**.

## 5. Read and copy the logs on a laptop or phone

Open **https://ctrlaltdelete1244.github.io/snooplog/** and type the sync code from the watch's **Cloud** screen
(`XXXX-XXXX-XXXX`), or tap **Show QR** on the watch and scan it with the phone. The code is remembered in that browser.

- Sessions newest first; pick one to read it, coloured by level.
- **Copy all** (or *Copy N shown* when filters are on), **Download .txt**, level buttons, tag filter, search
  (`/regex/` works). Click a line to select it, shift-click for a range, Ctrl/⌘-click to add; then **Copy selected**
  (or Ctrl+C). On a phone, taps add lines to the selection.
- Live sessions fill in as the watch uploads (every 2 minutes while recording); the page refreshes every 20 s.
- Logs are deleted from the cloud 30 days after their last upload. **Delete** removes one; *More › Delete all cloud
  logs* removes everything for the code. Anyone with the code can read the logs: **Cloud › New code** on the watch
  makes a new one and deletes the old code's cloud logs.
