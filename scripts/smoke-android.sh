#!/bin/sh
set -eu

apk=$1
evidence=${2:-}
logcat_pid=
record_pid=
cleanup() {
    if [ -n "$record_pid" ]; then kill "$record_pid" 2>/dev/null || true; fi
    if [ -n "$logcat_pid" ]; then kill "$logcat_pid" 2>/dev/null || true; fi
    adb shell settings put system user_rotation 0 2>/dev/null || true
    adb shell settings put global window_animation_scale 0.0 2>/dev/null || true
    adb shell settings put global transition_animation_scale 0.0 2>/dev/null || true
    adb shell settings put global animator_duration_scale 0.0 2>/dev/null || true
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
adb shell settings put global anr_show_background 0 2>/dev/null || true
adb install -r "$apk"
adb shell am force-stop "$package"
adb shell input keyevent KEYCODE_HOME 2>/dev/null || true
sleep 2
adb shell am start -W -n "$package/dev.nativeanime.alpha.MainActivity" --ez nativeSmoke true

set_scales() {
    scale=$1
    adb shell settings put global window_animation_scale "$scale" 2>/dev/null || true
    adb shell settings put global transition_animation_scale "$scale" 2>/dev/null || true
    adb shell settings put global animator_duration_scale "$scale" 2>/dev/null || true
}

dismiss_system_anr() {
    if adb shell cat "$window" 2>/dev/null | grep -Fq 'android:id/aerr_wait'; then
        tap_text Wait 2>/dev/null || true
        sleep 1
        return 0
    fi
    return 1
}

wait_for_text() {
    expected=$1
    for attempt in 1 2 3 4 5 6 7 8 9 10 11 12; do
        if ! adb get-state >/dev/null 2>&1; then
            printf '%s\n' "FAIL: emulator disconnected while waiting for: $expected" >&2
            return 1
        fi
        if timeout 20 adb shell uiautomator dump "$window" >/dev/null 2>&1; then
            if adb shell cat "$window" 2>/dev/null | grep -Fq "$expected"; then
                return 0
            fi
            dismiss_system_anr && continue
        fi
        sleep 2
    done
    adb shell cat "$window" 2>/dev/null || true
    adb logcat -d -b crash 2>/dev/null || true
    adb logcat -d -s NativeAnime:E StillPlayback:W StillMpvJni:E AndroidRuntime:E 2>/dev/null || true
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

start_recording() {
    name=$1
    secs=${2:-4}
    if [ -n "$evidence" ] && command -v ffmpeg >/dev/null 2>&1; then
        set_scales 1.0
        rm -rf "$evidence/.frames-$name"
        mkdir -p "$evidence/.frames-$name"
        sh -c '
            dir="$1"; count="$2"; i=1
            while [ "$i" -le "$count" ]; do
                idx=$(printf "%03d" "$i")
                if adb exec-out screencap -p > "$dir/.tmp_$idx.png" 2>/dev/null && [ -s "$dir/.tmp_$idx.png" ]; then
                    mv "$dir/.tmp_$idx.png" "$dir/frame_$idx.png"
                else
                    rm -f "$dir/.tmp_$idx.png"
                    break
                fi
                i=$((i + 1))
                sleep 0.25
            done
        ' _ "$evidence/.frames-$name" $((secs * 2)) >/dev/null 2>&1 &
        record_pid=$!
    fi
}

stop_recording() {
    name=$1
    if [ -n "$record_pid" ]; then
        wait "$record_pid" 2>/dev/null || true
        record_pid=
        set_scales 0.0
        if [ -d "$evidence/.frames-$name" ] && command -v ffmpeg >/dev/null 2>&1; then
            ffmpeg -nostdin -hide_banner -loglevel error -y \
                -framerate 3 -i "$evidence/.frames-$name/frame_%03d.png" \
                -vf 'scale=trunc(iw/2)*2:trunc(ih/2)*2' \
                -c:v libx264 -pix_fmt yuv420p -movflags +faststart \
                "$evidence/$name.mp4" 2>/dev/null || true
        fi
        rm -rf "$evidence/.frames-$name"
    fi
}

adb shell am force-stop com.google.android.gms 2>/dev/null || true
adb shell am force-stop com.google.android.gms.unstable 2>/dev/null || true
adb shell am force-stop "$package"

start_recording cold-opening-and-home 6
adb shell am start -W -n "$package/dev.nativeanime.alpha.MainActivity"
wait_for_text 'text="Trending anime"'
wait_for_text 'resource-id="anilist_artwork_loaded"'
stop_recording cold-opening-and-home
capture home
printf '%s\n' 'PASS: Home loaded live catalog and rendered default AniList artwork on the emulator.'

set -- $(screen_dims)
W=$1
H=$2

start_recording hero-and-scroll 5
adb shell input swipe $((W * 4 / 5)) $((H / 4)) $((W / 5)) $((H / 4)) 260
sleep 1
capture home-hero-swiped
adb shell input swipe $((W / 2)) $((H * 3 / 8)) $((W / 2)) $((H / 10)) 320
sleep 1
stop_recording hero-and-scroll
capture home-scrolled
adb shell input swipe $((W / 2)) $((H / 4)) $((W / 2)) $((H * 3 / 4)) 280
sleep 1

wait_for_text 'text="Details"'
start_recording details-and-episodes 6
tap_text Details
wait_for_text 'text="Episodes"'
capture details
tap_text Episodes
sleep 1
capture details-episodes
stop_recording details-and-episodes
adb shell input keyevent KEYCODE_BACK

wait_for_text 'text="Search"'
start_recording nav-blur-and-search 5
tap_text Search
wait_for_text 'text="Explore anime"'
capture search
adb shell input swipe $((W / 2)) $((H * 3 / 4)) $((W / 2)) $((H / 4)) 320
sleep 1
stop_recording nav-blur-and-search
capture search-scrolled

wait_for_text 'text="Settings"'
tap_text Settings
wait_for_text 'text="Watching"'
capture settings

if adb shell uiautomator dump "$window" >/dev/null 2>&1 && adb shell cat "$window" | grep -Fq 'text="Appearance"'; then
    tap_text Appearance
    wait_for_text 'text="AMOLED"'
    capture settings-appearance
    tap_text AMOLED
    sleep 1
    capture settings-theme-amoled
    adb shell input swipe $((W / 2)) $((H * 3 / 4)) $((W / 2)) $((H / 4)) 260
    sleep 1
    if adb shell uiautomator dump "$window" >/dev/null 2>&1 && adb shell cat "$window" | grep -Fq 'text="Reset appearance to defaults"'; then
        tap_text 'Reset appearance to defaults'
        sleep 1
    fi
    adb shell input keyevent KEYCODE_BACK
    sleep 1
fi

if adb shell uiautomator dump "$window" >/dev/null 2>&1 && adb shell cat "$window" | grep -Fq 'text="Sources & Artwork"'; then
    tap_text 'Sources & Artwork'
    wait_for_text 'text="TMDB API read token"'
    capture settings-sources
    if adb shell cat "$window" | grep -Fq 'text="Add TMDB token"'; then
        tap_text 'Add TMDB token'
    elif adb shell cat "$window" | grep -Fq 'text="Replace TMDB token"'; then
        tap_text 'Replace TMDB token'
    fi
    if wait_for_text 'Paste TMDB v4 read access token'; then
        tap_text 'Paste TMDB v4 read access token'
        sleep 1
        capture settings-tmdb-ime
        adb shell input keyevent KEYCODE_BACK
        sleep 0.5
    fi
    adb shell input keyevent KEYCODE_BACK
    sleep 1
fi

adb shell am force-stop "$package"
start_recording playback-media3 8
adb shell am start -W -n "$package/dev.nativeanime.alpha.MainActivity" --ez playbackSmoke true
wait_for_text 'text="Video ready"'
wait_for_text 'text="Caption received"'
capture player
stop_recording playback-media3

ensure_controls() {
    expected=$1
    if ! adb shell uiautomator dump "$window" >/dev/null 2>&1 || ! adb shell cat "$window" | grep -Fq "$expected"; then
        set -- $(screen_dims)
        adb shell input tap $(($1 / 2)) $(($2 / 2))
    fi
    wait_for_text "$expected"
}

ensure_controls 'text="Audio"'
tap_text Audio
wait_for_text 'content-desc="Close"'
tap_text Close
ensure_controls 'content-desc="Forward 10 seconds"'
capture player-controls
tap_text 'Forward 10 seconds'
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
capture player-episode2
printf '%s\n' 'PASS: Media3 rendered frames and WebVTT cues, exposed audio controls, sought and switched episodes.'

ensure_controls 'content-desc="Options"'
tap_text Options
wait_for_text 'text="Playback engine"'
tap_text 'Playback engine'
wait_for_text 'text="libmpv"'
capture player-engine-sheet
start_recording playback-libmpv 7
tap_text libmpv
sleep 1
wait_for_text 'text="Video ready"'
wait_for_text 'text="Caption received"'
capture player-libmpv
stop_recording playback-libmpv
ensure_controls 'content-desc="Forward 10 seconds"'
tap_text 'Forward 10 seconds'
ensure_controls 'text="Next"'
adb shell cat "$window" | grep -Eq 'content-desc="Playback position 0:(1[0-9]|2[0-4])"'
printf '%s\n' 'PASS: Native LGPL libmpv rendered frames and subtitles and sought accurately on 16 KiB emulator.'
