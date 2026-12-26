#!/bin/sh
set -eu

apk=$1
evidence=${2:-}
logcat_pid=
cleanup() {
    if [ -n "$logcat_pid" ]; then kill "$logcat_pid" 2>/dev/null || true; fi
    adb shell settings put system user_rotation 0 2>/dev/null || true
}
trap cleanup EXIT
if [ -n "$evidence" ]; then
    mkdir -p "$evidence"
    adb logcat -c 2>/dev/null || true
    adb logcat -v time > "$evidence/smoke-logcat.txt" 2>&1 &
    logcat_pid=$!
fi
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

screen_dims() {
    adb shell wm size | sed -n 's/.*: \([0-9]*\)x\([0-9]*\).*/\1 \2/p' | head -n 1
}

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

set -- $(screen_dims)
W=$1
H=$2
# Swipe hero artwork horizontally, then scroll vertically starting on hero artwork.
if [ -n "$evidence" ]; then
    adb shell screenrecord --time-limit 4 /sdcard/still-nav.mp4 >/dev/null 2>&1 &
    rec_pid=$!
    sleep 0.5
else
    rec_pid=
fi
adb shell input swipe $((W * 4 / 5)) $((H / 4)) $((W / 5)) $((H / 4)) 260
sleep 1
capture home-hero-swiped
adb shell input swipe $((W / 2)) $((H * 3 / 8)) $((W / 2)) $((H / 10)) 320
sleep 1
capture home-scrolled
if [ -n "$rec_pid" ]; then
    wait "$rec_pid" 2>/dev/null || true
    adb pull /sdcard/still-nav.mp4 "$evidence/anim-home.mp4" 2>/dev/null || true
    adb shell rm -f /sdcard/still-nav.mp4 2>/dev/null || true
fi
adb shell input swipe $((W / 2)) $((H / 4)) $((W / 2)) $((H * 3 / 4)) 280
sleep 1

wait_for_text 'text="Details"'
tap_text Details
wait_for_text 'text="Episodes"'
capture details
adb shell input keyevent KEYCODE_BACK
wait_for_text 'text="Search"'
tap_text Search
wait_for_text 'text="Explore anime"'
capture search
adb shell input swipe $((W / 2)) $((H * 3 / 4)) $((W / 2)) $((H / 4)) 320
sleep 1
capture search-scrolled
wait_for_text 'text="Settings"'
tap_text Settings
wait_for_text 'text="Watching"'
capture settings

if adb shell uiautomator dump "$window" >/dev/null 2>&1 && adb shell cat "$window" | grep -Fq 'text="Appearance & artwork"'; then
    tap_text 'Appearance & artwork'
    if timeout 10 sh -c "until adb shell uiautomator dump $window >/dev/null 2>&1 && adb shell cat $window | grep -Fq 'TMDB'; do sleep 1; done"; then
        adb shell cat "$window" | python3 -c '
import re, sys, xml.etree.ElementTree as ET
for node in ET.parse(sys.stdin).iter("node"):
    t = (node.get("text") or "") + " " + (node.get("content-desc") or "")
    if "TMDB" in t or "Configure" in t:
        a, b, c, d = map(int, re.findall(r"\d+", node.get("bounds")))
        if b > 200:
            print((a + c)//2, (b + d)//2)
            break
' | {
            if read -r tx ty; then
                adb shell input tap "$tx" "$ty"
                sleep 1
                adb shell input tap $((W / 2)) $((H * 2 / 3)) 2>/dev/null || true
                sleep 1
                capture settings-tmdb-ime
                adb shell input keyevent KEYCODE_BACK
                sleep 0.5
            fi
        }
        adb shell input keyevent KEYCODE_BACK
    fi
fi

adb shell am force-stop "$package"
adb shell am start -W -n "$package/dev.nativeanime.alpha.MainActivity" --ez playbackSmoke true
wait_for_text 'text="Video ready"'
wait_for_text 'text="Caption received"'
capture player

ensure_controls() {
    expected=$1
    if ! adb shell uiautomator dump "$window" >/dev/null || ! adb shell cat "$window" | grep -Fq "$expected"; then
        set -- $(screen_dims)
        adb shell input tap $(($1 / 2)) $(($2 / 2))
    fi
    wait_for_text "$expected"
}

ensure_controls 'text="Audio"'
tap_text Audio
wait_for_text 'content-desc="Close"'
tap_text Close
ensure_controls 'text="Ahead 10s"'
capture player-controls
tap_text 'Ahead 10s'
ensure_controls 'text="Next"'
adb shell cat "$window" | grep -Eq 'content-desc="Playback position 0:(1[0-9]|2[0-4])"'

adb shell settings put system accelerometer_rotation 0
adb shell settings put system user_rotation 1
sleep 1
ensure_controls 'text="Next"'
capture player-landscape
adb shell settings put system user_rotation 0
sleep 1

tap_text Next
wait_for_text 'text="Synthetic episode 2"'
wait_for_text 'text="Caption received"'
printf '%s\n' 'PASS: Media3 rendered frames and WebVTT cues, exposed audio controls, sought and switched synthetic episodes.'
