#!/bin/sh
set -eu

apk=$1
evidence=${2:-}
if [ -n "$evidence" ]; then mkdir -p "$evidence"; fi
package=dev.nativeanime.alpha.smoke
window=/data/local/tmp/native-anime-smoke.xml

test "$(adb shell getconf PAGE_SIZE | tr -d '\r')" = 16384
adb install -r "$apk"
adb shell am force-stop "$package"
adb shell am start -W -n "$package/dev.nativeanime.alpha.MainActivity" --ez nativeSmoke true

wait_for_text() {
    expected=$1
    for attempt in 1 2 3 4 5 6 7 8; do
        if ! adb get-state >/dev/null 2>&1; then
            printf '%s\n' "FAIL: emulator disconnected while waiting for: $expected" >&2
            return 1
        fi
        if timeout 20 adb shell uiautomator dump "$window" >/dev/null 2>&1 &&
           adb shell cat "$window" 2>/dev/null | grep -Fq "$expected"; then
            return 0
        fi
        sleep 2
    done
    adb shell cat "$window" 2>/dev/null || true
    adb logcat -d -b crash 2>/dev/null || true
    adb logcat -d -s NativeAnime:E StillPlayback:W AndroidRuntime:E 2>/dev/null || true
    return 1
}

wait_for_text 'Native bindings ready · Protocol 1'
printf '%s\n' 'PASS: minified APK launched and Kotlin received protocol 1 from Rust on 16 KiB Android.'

tap_text() {
    coords=$(adb shell cat "$window" | python3 -c '
import re, sys, xml.etree.ElementTree as ET
for node in ET.parse(sys.stdin).iter("node"):
    if sys.argv[1] in (node.get("text"), node.get("content-desc")):
        a, b, c, d = map(int, re.findall(r"\d+", node.get("bounds")))
        print((a + c)//2, (b + d)//2)
        break
else:
    sys.exit(1)
' "$1")
    set -- $coords
    adb shell input tap "$1" "$2"
}
capture() {
    if [ -n "$evidence" ]; then adb exec-out screencap -p > "$evidence/$1.png"; fi
}

adb shell am force-stop "$package"
adb shell am start -W -n "$package/dev.nativeanime.alpha.MainActivity"
wait_for_text 'text="Trending anime"'
wait_for_text 'resource-id="anilist_artwork_loaded"'
capture home
printf '%s\n' 'PASS: Home loaded live catalog and rendered default AniList artwork on the emulator.'

tap_text Details
wait_for_text 'text="Episodes"'
capture details
adb shell input keyevent KEYCODE_BACK
wait_for_text 'text="Search"'
tap_text Search
wait_for_text 'text="Explore anime"'
capture search
wait_for_text 'text="Settings"'
tap_text Settings
wait_for_text 'text="Watching"'
capture settings

adb shell am force-stop "$package"
adb shell am start -W -n "$package/dev.nativeanime.alpha.MainActivity" --ez playbackSmoke true
wait_for_text 'text="Video ready"'
wait_for_text 'text="Caption received"'
capture player

ensure_controls() {
    expected=$1
    if ! adb shell uiautomator dump "$window" >/dev/null || ! adb shell cat "$window" | grep -Fq "$expected"; then
        size=$(adb shell wm size | sed -n 's/.*: \([0-9]*\)x\([0-9]*\).*/\1 \2/p' | head -n 1)
        set -- $size
        adb shell input tap $(($1 / 2)) $(($2 / 2))
    fi
    wait_for_text "$expected"
}

ensure_controls 'text="Audio"'
tap_text Audio
wait_for_text 'content-desc="Close"'
tap_text Close
ensure_controls 'text="Ahead 10s"'
tap_text 'Ahead 10s'
ensure_controls 'text="Next"'
adb shell cat "$window" | grep -Eq 'content-desc="Playback position 0:(1[0-9]|2[0-4])"'
tap_text Next
wait_for_text 'text="Synthetic episode 2"'
wait_for_text 'text="Caption received"'
printf '%s\n' 'PASS: Media3 rendered frames and WebVTT cues, exposed audio controls, sought and switched synthetic episodes.'
