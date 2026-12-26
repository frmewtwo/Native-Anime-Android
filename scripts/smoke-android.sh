#!/bin/sh
set -eu

apk=$1
package=dev.nativeanime.alpha.smoke
window=/data/local/tmp/native-anime-smoke.xml

test "$(adb shell getconf PAGE_SIZE | tr -d '\r')" = 16384
adb install -r "$apk"
adb shell am force-stop "$package"
adb shell am start -W -n "$package/dev.nativeanime.alpha.MainActivity" --ez nativeSmoke true

for attempt in 1 2 3 4 5; do
    if adb shell uiautomator dump "$window" >/dev/null &&
       adb shell cat "$window" | grep -Fq 'Native bindings ready · Protocol 1'; then
        printf '%s\n' 'PASS: minified APK launched and Kotlin received protocol 1 from Rust on 16 KiB Android.'
        exit 0
    fi
    sleep 2
done

adb shell cat "$window" || true
adb logcat -d -s NativeAnime:E AndroidRuntime:E
exit 1
