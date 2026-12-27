#!/bin/sh
set -eu
out=app/build/generated/playbackAssets/playback
mkdir -p "$out"
for episode in 1 2; do
    ffmpeg -nostdin -hide_banner -loglevel error -y         -f lavfi -i 'testsrc2=size=320x180:rate=24'         -f lavfi -i "sine=frequency=$((320 + episode * 80)):sample_rate=48000"         -f lavfi -i 'sine=frequency=620:sample_rate=48000'         -t 65 -map 0:v -map 1:a -map 2:a         -c:v libx264 -threads 2 -pix_fmt yuv420p -preset fast         -c:a aac -b:a 48k -metadata:s:a:0 language=eng -metadata:s:a:1 language=jpn         -movflags +faststart "$out/episode-$episode.mp4"
    printf 'WEBVTT\n\n00:00:00.000 --> 00:01:03.000\nSynthetic caption for episode %s\n' "$episode"         > "$out/episode-$episode.vtt"
done
