#!/bin/sh
set -eu

apk=$1
package=dev.nativeanime.alpha.smoke
window=/data/local/tmp/native-anime-smoke.xml

test "$(adb shell getconf PAGE_SIZE | tr -d '\r')" = 16384
adb install -r "$apk"
adb shell am force-stop "$package"
adb shell am start -W -n "$package/dev.nativeanime.alpha.MainActivity" --ez nativeSmoke true

wait_for_text() {
    expected=$1
    for attempt in 1 2 3 4 5 6; do
        if adb shell uiautomator dump "$window" >/dev/null &&
           adb shell cat "$window" | grep -Fq "$expected"; then
            return 0
        fi
        sleep 2
    done
    adb shell cat "$window" || true
    adb logcat -d -b crash
    adb logcat -d -s NativeAnime:E StillPlayback:W AndroidRuntime:E
    return 1
}

wait_for_text 'Native bindings ready · Protocol 1'
printf '%s\n' 'PASS: minified APK launched and Kotlin received protocol 1 from Rust on 16 KiB Android.'

adb shell am force-stop "$package"
adb shell am start -W -n "$package/dev.nativeanime.alpha.MainActivity"
wait_for_text 'text="Trending"'
printf '%s\n' 'PASS: the Android Home screen loaded the live AniList catalog.'

adb shell am force-stop "$package"
adb shell am start -W -n "$package/dev.nativeanime.alpha.MainActivity" --ez playbackSmoke true
wait_for_text 'text="Video ready"'
wait_for_text 'text="Caption received"'
tap_text() {
    coords=$(adb shell cat "$window" | python3 -c '
import re, sys, xml.etree.ElementTree as ET
for node in ET.parse(sys.stdin).iter("node"):
    if node.get("text") == sys.argv[1]:
        a, b, c, d = map(int, re.findall(r"\d+", node.get("bounds")))
        print((a + c)//2, (b + d)//2)
        break
else:
    sys.exit(1)
' "$1")
    set -- $coords
    adb shell input tap "$1" "$2"
}
wait_for_text 'text="Audio"'
tap_text Audio
wait_for_text 'text="Close tracks"'
tap_text 'Close tracks'
wait_for_text 'text="Ahead 10s"'
tap_text 'Ahead 10s'
wait_for_text 'text="Next"'
adb shell cat "$window" | grep -Eq 'text="(1[0-9]|2[0-4])s / 24s"'
tap_text Next
wait_for_text 'text="Synthetic episode 2"'
wait_for_text 'text="Caption received"'
printf '%s\n' 'PASS: Media3 rendered frames and WebVTT cues, exposed audio controls, sought and switched synthetic episodes.'
