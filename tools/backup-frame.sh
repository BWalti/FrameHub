#!/usr/bin/env bash
# Live backup of the frame eMMC through root over adb (RK3126 partition layout: see docs/ONBOARDING.md).
# Writes <name> and SHA256 of the *uncompressed* data into the current directory.
set -u
mkdir -p "backup-$(date +%Y%m%d)" && cd "backup-$(date +%Y%m%d)"
: > SHA256SUMS.partial; : > progress.log
adb shell "su -c sync" >/dev/null 2>&1
grab() {   # grab <device-path> <count-args> <outfile> <gz:0|1>
  local dev="$1" args="$2" out="$3" gz="$4" t0=$(date +%s)
  if [ "$gz" = 1 ]; then
    adb exec-out "su -c 'dd if=$dev bs=1048576 $args 2>/dev/null'" | tee >(sha256sum | cut -d' ' -f1 > "$out.sha") | gzip -1 > "$out.gz"
    out="$out.gz"
  else
    adb exec-out "su -c 'dd if=$dev bs=1048576 $args 2>/dev/null'" | tee >(sha256sum | cut -d' ' -f1 > "$out.sha") > "$out"
  fi
  wait; sleep 1
  echo "$(cat ${out%.gz}.sha)  ${out%.gz}  ($(stat -c%s "$out") bytes stored, $(( $(date +%s)-t0 )) s)" | tee -a progress.log >> SHA256SUMS.partial
}
grab /dev/block/mmcblk0 "count=4" 00_head_before_uboot.img 0
for spec in "1 uboot 0" "2 misc 0" "3 resource 0" "4 kernel 0" "5 boot 0" "6 recovery 0" "7 backup 1" "8 cache 1" "9 metadata 0" "10 kpanic 0" "11 system 1" "12 radical_update 1" "13 userdata 1"; do
  set -- $spec
  grab /dev/block/mmcblk0p$1 "" "p$(printf %02d $1)_$2.img" $3
done
echo DONE >> progress.log
