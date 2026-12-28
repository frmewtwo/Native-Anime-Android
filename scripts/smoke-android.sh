#!/bin/sh
set -eu

apk=$1
evidence=${2:-}
run_catalog=${3:-true}
scratch=$(mktemp -d)
logcat_pid=
record_pid=
cleanup() {
    if [ -n "$record_pid" ]; then kill "$record_pid" 2>/dev/null || true; fi
    if [ -n "$logcat_pid" ]; then kill "$logcat_pid" 2>/dev/null || true; fi
    rm -rf "$scratch"
    adb shell settings put system user_rotation 0 2>/dev/null || true
    adb shell settings put system font_scale 1.0 2>/dev/null || true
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
adb install -r "$apk"
adb shell pm clear "$package"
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

dismiss_system_dialog() {
    # Dismiss Android's one-time immersive education and recover from System UI ANRs.
    xml=$(adb shell cat "$window" 2>/dev/null) || return 1
    if printf '%s\n' "$xml" | grep -Fq 'com.android.systemui:id/immersive_cling_title' &&
       printf '%s\n' "$xml" | grep -Fq 'com.android.systemui:id/ok'; then
        tap_text 'Got it'
        return $?
    fi
    if printf '%s\n' "$xml" | grep -Fq 'android:id/aerr_wait' &&
       printf '%s\n' "$xml" | grep -Fq "System UI isn"; then
        printf '%s\n' 'NOTICE: System UI ANR dialog; trying Wait.' >&2
        tap_text Wait || return 1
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
            dismiss_system_dialog && continue
        fi
        sleep 2
    done
    printf 'FAIL: timed out waiting for %s\n' "$expected" >&2
    adb shell cat "$window" 2>/dev/null || true
    adb logcat -d -b crash 2>/dev/null || true
    adb logcat -d -s NativeAnime:E StillPlayback:W StillMpvJni:E AndroidRuntime:E 2>/dev/null || true
    return 1
}

report_pass() {
    printf 'PASS: %s\n' "$1"
    if [ "${GITHUB_ACTIONS:-}" = true ]; then
        printf '::notice title=Android runtime smoke::%s\n' "$1"
    fi
    if [ -n "${GITHUB_STEP_SUMMARY:-}" ]; then
        printf -- '- %s\n' "$1" >> "$GITHUB_STEP_SUMMARY"
    fi
}

screen_dims() {
    adb exec-out screencap -p | python3 -c '
import struct
import sys

image = sys.stdin.buffer.read()
if image[:8] != b"\x89PNG\r\n\x1a\n":
    sys.exit("Could not read emulator screenshot dimensions")
print(*struct.unpack(">II", image[16:24]))
'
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

wait_for_text 'Native bindings ready · Protocol 1'
report_pass 'Minified APK launched and Kotlin received protocol 1 from Rust on 16 KiB Android.'

capture() {
    if [ -n "$evidence" ]; then adb exec-out screencap -p > "$evidence/$1.png"; fi
}

# Low-rate screenshot bursts avoid stressing the emulator video encoder.
start_recording() {
    name=$1
    secs=${2:-4}
    if [ -n "$evidence" ] && command -v ffmpeg >/dev/null 2>&1; then
        set_scales 1.0
        rm -rf "$scratch/.frames-$name"
        mkdir -p "$scratch/.frames-$name"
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
        ' _ "$scratch/.frames-$name" $((secs * 2)) >/dev/null 2>&1 &
        record_pid=$!
    fi
}

stop_recording() {
    name=$1
    if [ -n "$record_pid" ]; then
        wait "$record_pid" 2>/dev/null || true
        record_pid=
        set_scales 0.0
        if [ -d "$scratch/.frames-$name" ] && command -v ffmpeg >/dev/null 2>&1; then
            ffmpeg -nostdin -hide_banner -loglevel error -y \
                -framerate 3 -i "$scratch/.frames-$name/frame_%03d.png" \
                -vf 'scale=trunc(iw/2)*2:trunc(ih/2)*2' \
                -c:v libx264 -pix_fmt yuv420p -movflags +faststart \
                "$evidence/$name.mp4" 2>/dev/null || true
        fi
        rm -rf "$scratch/.frames-$name"
    fi
}

catalog_smoke() {
    adb shell am force-stop com.google.android.gms 2>/dev/null || true
    adb shell am force-stop com.google.android.gms.unstable 2>/dev/null || true
    adb shell am force-stop "$package"

    start_recording cold-opening-and-home 6
    adb shell am start -W -n "$package/dev.nativeanime.alpha.MainActivity"
    wait_for_text 'text="Trending anime"'
    wait_for_text 'resource-id="anilist_artwork_loaded"'
    stop_recording cold-opening-and-home
    capture home
    report_pass 'Home loaded live AniList catalog and rendered default artwork on the emulator.'

    dimensions=$(screen_dims)
    set -- $dimensions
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
}

ensure_controls() {
    expected=$1
    if ! adb shell uiautomator dump "$window" >/dev/null 2>&1 || ! adb shell cat "$window" | grep -Fq "$expected"; then
        dimensions=$(screen_dims)
        set -- $dimensions
        adb shell input tap $(($1 / 2)) $(($2 / 2))
    fi
    wait_for_text "$expected"
}

# Confirm the emulator actually displays moving, colored pixels from the synthetic fixture.
# The portrait frame starts below its header. Sample inside the picture on either orientation.
verify_video_motion() {
    engine=$1
    for frame in 1 2 3; do
        adb exec-out screencap -p > "$scratch/$frame.png"
        if [ -n "$evidence" ]; then
            cp "$scratch/$frame.png" "$evidence/$engine-motion-$frame.png"
        fi
        ffmpeg -nostdin -hide_banner -loglevel error -y -i "$scratch/$frame.png" \
            -vf 'crop=iw*0.56:min(ih*0.25\,iw*0.25):(iw-ow)/2:if(gt(ih\,iw)\,iw*0.28\,(ih-oh)/2),scale=96:54' \
            -frames:v 1 -c:v rawvideo -threads:v 1 -pix_fmt rgb24 -f rawvideo "$scratch/$frame.rgb"
        sleep 0.35
    done
    python3 - "$scratch" "$engine" <<'PYEOF'
from pathlib import Path
import sys

directory, engine = sys.argv[1:]
frames = [(Path(directory) / f"{index}.rgb").read_bytes() for index in (1, 2, 3)]
if any(len(frame) != 96 * 54 * 3 for frame in frames):
    sys.exit(f"{engine}: unexpected PNG sample dimensions")

for first, second in zip(frames, frames[1:]):
    changes = 0
    for offset in range(0, len(first), 3):
        before = first[offset:offset + 3]
        after = second[offset:offset + 3]
        if max(before) - min(before) < 48 or max(after) - min(after) < 48:
            continue
        if sum(abs(a - b) for a, b in zip(before, after)) >= 55:
            changes += 1
    if changes >= 80:
        print(f"{engine}: {changes} saturated pixels changed in the video crop")
        break
else:
    sys.exit(f"{engine}: video crop contains no verified motion")
PYEOF
}

playback_position() {
    adb shell cat "$window" | sed -n 's/.*content-desc="Playback position \([0-9]*\):\([0-9]*\)".*/\1 \2/p' |
        awk 'NR == 1 { print 60 * $1 + $2 }'
}

verify_seek() {
    ensure_controls 'content-desc="Pause"'
    tap_text Pause
    ensure_controls 'content-desc="Play"'
    position_before=$(playback_position)
    tap_text 'Forward 10 seconds'
    ensure_controls 'content-desc="Play"'
    position_after=$(playback_position)
    if [ -z "$position_before" ] || [ -z "$position_after" ]; then
        printf 'FAIL: playback position is missing from the controls\n' >&2
        return 1
    fi
    delta=$((position_after - position_before))
    if [ "$delta" -lt 9 ] || [ "$delta" -gt 11 ]; then
        printf 'FAIL: expected a 10-second seek, moved %s seconds\n' "$delta" >&2
        return 1
    fi
    tap_text Play
}

adb shell am force-stop "$package"
adb shell am start -W -n "$package/dev.nativeanime.alpha.MainActivity" --ez playbackSmoke true
wait_for_text 'text="Media3 ExoPlayer video ready"'
wait_for_text 'text="Media3 ExoPlayer caption received"'
verify_video_motion media3
capture player

ensure_controls 'content-desc="Audio and subtitles"'
tap_text 'Audio and subtitles'
wait_for_text 'content-desc="Close"'
tap_text Close
verify_seek
capture player-controls

adb shell settings put system accelerometer_rotation 0
adb shell settings put system user_rotation 0
ensure_controls 'content-desc="Pause"'
tap_text Pause
ensure_controls 'content-desc="Play"'
before_rotation=$(playback_position)
test -n "$before_rotation"
playback_pid=$(adb shell pidof "$package" | tr -d '\r')
prepare_count() {
    adb logcat -d --pid="$playback_pid" -s StillPlayback:I |
        awk '/PrepareMedia3 elapsedMs=/ { count++ } END { print count + 0 }'
}
before_prepares=$(prepare_count)
test "$before_prepares" -eq 1
for rotation in 1 2; do
    ensure_controls 'text="Landscape cinema"'
    tap_text 'Landscape cinema'
    ensure_controls 'content-desc="Exit fullscreen"'
    wait_for_text 'Synthetic episode 1'
    if [ "$rotation" -eq 1 ]; then capture player-landscape; fi
    tap_text 'Exit fullscreen'
    ensure_controls 'text="Landscape cinema"'
    ensure_controls 'content-desc="Play"'
    test "$(playback_position)" = "$before_rotation"
done
test "$(prepare_count)" -eq "$before_prepares"
report_pass 'Playback stayed paused at the same position through two fullscreen round trips using the same engine.'
adb shell input keyevent KEYCODE_HOME
adb shell am start -W --activity-single-top -n "$package/dev.nativeanime.alpha.MainActivity" --ez playbackSmoke true
ensure_controls 'content-desc="Play"'
test "$(playback_position)" = "$before_rotation"
test "$(prepare_count)" -eq "$before_prepares"
report_pass 'A background and foreground round trip retained the paused episode and engine.'
adb shell settings put system font_scale 1.30
ensure_controls 'content-desc="Audio and subtitles"'
capture player-large-text
adb shell settings put system font_scale 1.0
ensure_controls 'content-desc="Play"'
test "$(playback_position)" = "$before_rotation"
test "$(prepare_count)" -eq "$before_prepares"
tap_text Play

ensure_controls 'text="Next"'
tap_text Next
ensure_controls 'Synthetic episode 2'
wait_for_text 'text="Media3 ExoPlayer caption received"'
capture player-episode2
report_pass 'Media3 displayed moving video and received WebVTT cues from the synthetic fixture, exposed audio controls, sought and switched episodes.'

ensure_controls 'content-desc="Options"'
tap_text Options
wait_for_text 'text="Playback engine"'
capture player-options
tap_text 'Playback engine'
wait_for_text 'text="libmpv (compatibility)"'
capture player-engine-sheet
tap_text 'libmpv (compatibility)'
wait_for_text 'text="libmpv (compatibility) video output ready"'
wait_for_text 'text="libmpv (compatibility) caption received"'
verify_video_motion libmpv
ensure_controls 'Synthetic episode 2'
capture player-libmpv
verify_seek
report_pass 'Spyou-MPV displayed moving video and received WebVTT cues from the same synthetic episode, and sought accurately on 16 KiB Android.'

for transport in hls dash; do
    adb shell am force-stop "$package"
    adb shell am start -W -n "$package/dev.nativeanime.alpha.MainActivity" \
        --ez playbackSmoke true --es playbackTransport "$transport"
    wait_for_text 'text="Media3 ExoPlayer video ready"'
    verify_video_motion "media3-$transport"
    report_pass "Media3 displayed moving video from the synthetic $transport manifest and segments."
done

if [ "$run_catalog" = true ]; then
    catalog_smoke
fi
