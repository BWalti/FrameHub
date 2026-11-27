# Frame Hub

A small native Android 6+ app for a rooted Frameo photo frame: Immich photo slideshow, clock, Outlook calendar agenda,
night schedule, SD-card cache, and its own setup screens on the frame. No WebView, no Gradle.

Status: runs on the frame. The Immich login/photo path and Microsoft sign-in are only lightly tested; treat as beta.

## Build
    cp local.env.example local.env   # point at your JDK 17 + Android SDK (build-tools 34, android-34)
    VERSION=0.3.0 ./build.sh
    adb install -r build/framehub.apk
    adb shell am start -n net.local.framehub/.MainActivity

## Layout
- `src/net/local/framehub/` Java sources. `Dashboard` picture screen, `Settings` setup pages, `Ui` view helpers, `Bridge` backend calls
  (worker thread -> JSON -> UI thread), `Immich`, `Graph` (Microsoft), `DiskCache`, `Night`, `Orient`, `Watchdog`, `Restart`, `Updater`.
- `docs/DEVICE.md` hardware notes and pitfalls. `docs/RELEASING.md` releases and OTA.

## How it works
- **Immich**: you type server, email, password once; the app creates an API key (`asset.read`, `asset.view`, `album.read`),
  logs out and keeps only the key. Not for OAuth-only/2FA logins: use "API key instead".
- **Microsoft**: device-code flow; register your own Entra app (public client, delegated `Calendars.Read`, `offline_access`)
  and enter its client ID. Events via Graph `calendarView`.
- **OTA**: from GitHub Releases, see `docs/RELEASING.md`.
- Settings (URL, key, tokens) are stored unencrypted in the app's private storage.

## Home app
    adb shell su -c 'pm enable net.local.framehub/.Home'
