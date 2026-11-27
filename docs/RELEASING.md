# Releasing and OTA updates

The frame updates itself from **GitHub Releases** of this (public) repo. Settings > System > Software > "Check for update".

## One-time setup
1. Create the repo, set `REPO` in `src/net/local/framehub/Updater.java` to `owner/name`.
2. Signing key. An update only installs if signed with the **same key** as the installed app. To keep the frame's current
   install (and its settings), reuse the key the app is signed with today (`~/.android/debug.keystore`, alias `androiddebugkey`,
   password `android`). A fresh key also works but needs one `adb uninstall` + reinstall (settings are lost).
3. Repo secrets (Settings > Secrets and variables > Actions):
   - `KEYSTORE_B64` = `base64 -w0 ~/.android/debug.keystore`
   - `KEYSTORE_PASSWORD` = `android`
   - `KEY_ALIAS` = `androiddebugkey`
4. Back the keystore up somewhere safe. Losing it means a manual reinstall on the frame.

## Each release
    git tag v0.3.0 && git push origin v0.3.0

CI builds with `VERSION=0.3.0` (versionCode 300), signs, and publishes `framehub.apk` + `framehub.apk.sha256`.
Version codes must strictly increase: `MAJOR*10000 + MINOR*100 + PATCH`.

## What the frame checks before installing
GitHub URL belongs to `REPO` -> SHA-256 matches -> same signing certificate -> `su -c pm install -r` (detached), app relaunches.

## First install of the updater
The updater itself ships in the APK, so push the first updater-capable build by hand:
    adb install -r build/framehub.apk
