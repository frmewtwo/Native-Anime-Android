#!/bin/sh
set -eu

baseline_apk=$1
migration_apk=$2
report_dir=$3
package=dev.nativeanime.alpha
activity="$package/dev.nativeanime.alpha.MainActivity"
mkdir -p "$report_dir"

read_size() {
    adb shell wm size | awk -F': ' '/size:/ {size=$2} END {gsub(/\r/,"",size); print size}'
}

tap_label() {
    label=$1
    for attempt in 1 2 3 4 5; do
        if adb shell uiautomator dump /sdcard/still-profile.xml >/dev/null 2>&1; then
            point=$(adb shell cat /sdcard/still-profile.xml | python3 -c '
import re, sys, xml.etree.ElementTree as ET
label = sys.argv[1]
try:
    root = ET.parse(sys.stdin)
except ET.ParseError:
    sys.exit(0)
for node in root.iter("node"):
    values = [node.get("text", ""), node.get("content-desc", "")]
    if not any(value == label or value.split("\n")[0] == label for value in values):
        continue
    points = list(map(int, re.findall(r"\d+", node.get("bounds", ""))))
    if len(points) == 4 and points[0] < points[2] and points[1] < points[3]:
        print((points[0]+points[2])//2, (points[1]+points[3])//2)
        break' "$label")
            if [ -n "$point" ]; then
                # The coordinates come from the current accessibility bounds.
                adb shell input tap $point
                return
            fi
        fi
        sleep 1
    done
    printf 'Could not locate %s for the settings performance comparison\n' "$label" >&2
    return 1
}

run_case() {
    apk=$1
    name=$2
    adb uninstall "$package" >/dev/null 2>&1 || true
    adb install "$apk"
    adb shell pm clear "$package" >/dev/null
    adb shell am start -W -n "$activity"
    tap_label Settings
    tap_label Appearance
    sleep 1
    size=$(read_size)
    width=${size%x*}
    height=${size#*x}
    adb shell dumpsys gfxinfo "$package" reset >/dev/null
    for cycle in 1 2 3 4 5; do
        adb shell input swipe $((width / 2)) $((height * 3 / 4)) $((width / 2)) $((height / 3)) 350
        adb shell input swipe $((width / 2)) $((height / 3)) $((width / 2)) $((height * 3 / 4)) 350
    done
    adb shell dumpsys gfxinfo "$package" framestats > "$report_dir/$name-framestats.txt"
    test -s "$report_dir/$name-framestats.txt"
    adb shell am force-stop "$package"
}

# Give both builds the same emulator, window size and system animation scale.
adb shell settings put global animator_duration_scale 1.0
adb shell settings put global transition_animation_scale 1.0
adb shell settings put global window_animation_scale 1.0
run_case "$baseline_apk" baseline
run_case "$migration_apk" migration
for sample in baseline migration; do
    printf '%s settings scroll\n' "$sample"
    grep -m 8 -E 'Total frames rendered|Janky frames:|[0-9]+th percentile:' "$report_dir/$sample-framestats.txt"
done > "$report_dir/settings-frame-summary.txt"
cat "$report_dir/settings-frame-summary.txt"
