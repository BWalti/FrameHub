# The frame (Frameo, RK3126, Android 6)

- 800x1280 panel (rotated), 1 GB RAM, Chrome 80 WebView (not used any more), rooted with SuperSU (`su`).
- Package `net.local.framehub`. Optional home app: `adb shell su -c 'pm enable net.local.framehub/.Home'`.
- Frameo stays installed until disabled separately. Its identity (`deviceUuid.conf`, `licence.key`) must never go into this repo.

## Gotchas learned the hard way
- **`pidof` on the frame ignores its argument and prints every pid.** `kill $(pidof ...)` kills zygote/system_server/daemonsu.
  Use `am force-stop net.local.framehub`, or `ps | grep " net.local.framehub$"`.
- Original problem: WebView's GPU thread went into D state after ~1.5 days (ANR in `nSyncAndDrawFrame`). Fixed by native views;
  `Watchdog` (90 s freeze -> relaunch, GPU drawing off) and `Restart` (own process, 04:00 nightly) stay as safety nets.
  Health: `adb shell dumpsys gfxinfo net.local.framehub`, `files/watchdog.log` in the app data dir, `/data/anr/traces.txt`.
- `SystemTweaks` stops the firmware's `daemonsu` restart loop (it rewrote the eMMC superblock ~20,000x/day).
- VideoView needs a visible surface to start (VISIBLE at alpha 0 until the first frame) and `Gravity.CENTER` when added.
- Touchscreen: Silead gslX680 on `/dev/input/event1`, MT protocol B, 5 contacts, panel coords 800x1280. `adb input` is single-touch.
- SD card cache: one ext4 fs labelled `framecache`, mounted by the app with `su --mount-master` at `/data/framecache`.
- Don't run background swipe/tap loops on the frame without telling whoever is looking at it.
