# Onboarding a new frame (stock Frameo -> Frame Hub)

Written from the one frame this project was developed on (a Rockchip RK3126 Frameo). Everything marked **[verified]** was
observed on that frame; **[check]** means "probably the same on yours, confirm"; **[gap]** means the process was done once
but not written down, so fill it in when you do it again.

> Never commit anything device-specific: backups, `deviceUuid.conf`, `licence.key`, serials, MACs, Wi-Fi details.
> `.gitignore` already excludes `backup-*/`. Keep identity files in a private place.

## 0. What you need on the laptop
`adb`, `rkdeveloptool` + the Rockchip loader for your SoC (`rk3126_loader_v2.09.263.bin` from rkbin), `gzip`, `sha256sum`,
a boot-image unpack/repack tool (`unpack_bootimg`/`mkbootimg`, or `abootimg`), a USB-A to micro-USB data cable.
To build the app yourself: see README. Otherwise just download the APK from the Releases page.

## 1. Identify the frame
Settings > About, or `adb shell getprop`: `ro.product.*`, `ro.board.platform`, Android version, build fingerprint, eMMC size.
Frame Hub needs Android 6+ (minSdk 23) and root. The reference frame:

| | |
|---|---|
| SoC / OS | Rockchip RK3126 (`rk312x`), Android 6.0.1, 32-bit, 1 GB RAM [verified] |
| Panel | 800x1280 panel mounted rotated, shows as 1280x800 [verified] |
| Boot fingerprint | `rockchip/rk312x/rk312x:6.0.1/MXC89K/user.zfc.20240727.121711:user/release-keys` [verified] |
| Root | SuperSU (`/system/xbin/su`, `daemonsu`) is **already in the stock firmware**, started from `init.rc` [verified] |

Other models: the third-party notes in https://github.com/wesbos/photo-frame-dashboard (`docs/`) cover many Frameo clones
(RK3126, RK3326, Allwinner A33/A133). Read the page for your board first; some firmwares also contain a hidden root agent
(`/system/bin/iotv` on one ZN-DP1002 build). Check `ps -A` and outbound connections before trusting a new frame. [check]

## 2. Easy path: ADB from Frameo's own settings [check]
Some firmwares expose ADB in Frameo's hidden/beta settings. If `adb devices` then lists the frame and
`adb shell su -c id` prints `uid=0`, skip to step 4 (take the backup, then install).

## 3. Hard path: no ADB -> patch the boot image [verified on the reference frame, details = gap]
The stock `ramdisk` ships a locked adbd (`ro.secure=1`, `ro.debuggable=0`). The change that worked was only in
`default.prop` inside the boot ramdisk (this is the whole diff between the clean and patched images):

    ro.secure=0
    ro.debuggable=1
    ro.adb.secure=0
    persist.sys.usb.config=adb

plus an `adb_keys` file in the ramdisk root containing your `~/.android/adbkey.pub`, copied to where adbd and system_server
read it by a small block at the end of `init.rc`.

1. **Enter Mask ROM mode** [gap: key/pad for your model]: power off, hold the recovery/short the pads, plug USB;
   `rkdeveloptool ld` must list a device.
2. **Load the loader and back everything up** before writing anything:

       rkdeveloptool db rk3126_loader_v2.09.263.bin
       rkdeveloptool rl 0 32768 head.bin          # first 16 MiB: parameter file + idblock, not readable from Android
       rkdeveloptool rl <start> <len> pNN_name.img   # per partition, from the table in head.bin / `parameter`

   Partition table of the reference frame (sectors of 512 B):

   | # | name | start | | # | name | start |
   |---|------|-------|-|---|------|-------|
   | 1 | uboot | 0x2000 | | 8 | cache | 0x4A000 |
   | 2 | misc | 0x4000 | | 9 | metadata | 0x8A000 |
   | 3 | resource | 0x6000 | | 10 | kpanic | 0x92000 |
   | 4 | kernel | 0xE000 | | 11 | system | 0x94000 |
   | 5 | boot | 0x14000 | | 12 | radical_update | 0x294000 |
   | 6 | recovery | 0x1A000 | | 13 | userdata | 0x2B4000 |
   | 7 | backup | 0x2A000 | | | | |

3. **Patch**: unpack `boot.img` (kernel / ramdisk / second), edit the ramdisk as above, repack with the **same** header
   parameters (page size, base, cmdline), keep the original as `boot_clean.img`.
4. **Flash only boot**: `rkdeveloptool wl 0x14000 boot_patched.img`, then `rkdeveloptool rd` to reboot.
5. `adb devices` should now list the frame (accept nothing on screen: `ro.adb.secure=0`, and your key is in `adb_keys`).
6. **[gap] System repair.** On the reference frame the `system` partition also had to be repaired once
   (`system_repaired*.img`, plus a `libeasy.so` fix noted in the old backup README). The reason and exact edits were not
   recorded. If the frame boots and `su` works after step 5, you do not need this; if it bootloops, restore the backup
   (step 9) and investigate, then write the finding down here.

Restoring is always `rkdeveloptool wl <start> <file>` for a single partition, never a whole-disk write.

## 4. Backup of the running system (do this even on the easy path)
    ./tools/backup-frame.sh            # needs adb + root; writes backup-YYYYMMDD/ with SHA-256 per partition
Partition numbers/paths are for the reference layout (`/dev/block/mmcblk0pN`); adapt the `grab` list for other layouts.
`metadata`, `cache`, `userdata` are read live (crash-consistent, run `e2fsck -p` after restoring).
Store the backup and the Frameo identity files (`/data/.../deviceUuid.conf`, `licence.key`) **outside** this repo.

## 5. Install Frame Hub
Use the release APK (it must be signed with the project key, otherwise OTA updates will be refused on that frame):

    gh release download -R BWalti/FrameHub -p framehub.apk     # or download from the Releases page
    adb install -r framehub.apk
    adb shell am start -n net.local.framehub/.MainActivity

From now on updates come over the air (Settings > System > Software).

## 6. Configure it on the frame
1. **Immich**: server URL, e-mail, password (the app swaps them for a read-only API key and forgets the password), or "API
   key instead". Pick sources (albums / people / moments).
2. **Calendar** (optional): Microsoft client ID from your Entra app, then sign in with the device code.
3. **Display**: slide time, media mode, clock/agenda panel, brightness, volume. **Orientation**: calibrate if the panel is
   rotated like the reference frame. **Night**: schedule.
4. **System**: leave hardware (GPU) drawing on; the watchdog turns it off by itself after a freeze. Optional: *Update
   automatically* (nightly, 01:00 to 03:00).
5. **Storage** (optional microSD cache): ext4 card labelled `framecache`:

       mke2fs -t ext4 -O ^has_journal -m 0 -L framecache /dev/block/mmcblk1

   (check the device node with `adb shell ls /dev/block`; formatting erases the card).
6. **Make it the home app** (so it comes back after a reboot): `adb shell su -c 'pm enable net.local.framehub/.Home'`, then
   choose Frame Hub + Always at the prompt.

## 7. What to do about Frameo
It keeps running next to Frame Hub until you disable it. Disabling keeps the way back open:
`adb shell su -c 'pm disable-user --user 0 <frameo package>'` (find it with `pm list packages | grep -i frame`).
Removing it from `/system` is not needed and not recommended.

## 8. Check that it is healthy
    adb shell dumpsys gfxinfo net.local.framehub       # frames drawn, janky frames
    adb shell su -c 'cat /data/data/net.local.framehub/files/watchdog.log'
    adb shell su -c 'ls -l /data/anr/traces.txt'

Warning for your own scripts: on this firmware `pidof` prints every pid, so never `kill $(pidof ...)`; use
`am force-stop net.local.framehub`.

## 9. Going back
Flash the saved partitions in Mask ROM mode (see `docs/DEVICE.md` for gotchas and the partition table above):
`gunzip -k` the `.gz` files, `rkdeveloptool db <loader>`, `rkdeveloptool wl <start> <file>` per partition, `userdata` last.

## Open items before the next frame
- [gap] How the Mask ROM pads/buttons were used on the reference frame.
- [gap] Why `system` needed repair and what exactly changed (`libeasy.so`).
- [gap] `rkdeveloptool` read commands actually used (the backup was done over adb with `tools/backup-frame.sh` instead).
- Decide whether to keep the patched boot image in a private release or only the recipe.
