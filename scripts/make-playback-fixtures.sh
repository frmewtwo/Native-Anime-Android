#!/bin/sh
set -eu
out=app/build/generated/playbackAssets/playback
mkdir -p "$out"
for episode in 1 2; do
    ffmpeg -nostdin -hide_banner -loglevel error -y         -f lavfi -i 'testsrc2=size=320x180:rate=24'         -f lavfi -i "sine=frequency=$((320 + episode * 80)):sample_rate=48000"         -f lavfi -i 'sine=frequency=620:sample_rate=48000'         -t 65 -map 0:v -map 1:a -map 2:a         -c:v libx264 -threads 2 -pix_fmt yuv420p -preset fast         -c:a aac -b:a 48k -metadata:s:a:0 language=eng -metadata:s:a:1 language=jpn         -movflags +faststart "$out/episode-$episode.mp4"
    printf 'WEBVTT\n\n00:00:00.000 --> 00:01:03.000\nSynthetic caption for episode %s\n' "$episode"         > "$out/episode-$episode.vtt"
done

# Repackage the authorized synthetic MP4 without re-encoding. Segment paths are
# relative to the manifest so the AssetDataSource exercises native parsers.
mkdir -p "$out/hls" "$out/dash"
ffmpeg -nostdin -hide_banner -loglevel error -y -i "$out/episode-1.mp4" \
    -map 0:v -map 0:a:0 -c copy -t 20 -hls_time 4 -hls_playlist_type vod \
    -hls_segment_filename "$out/hls/segment-%03d.ts" "$out/hls/stream.m3u8"
ffmpeg -nostdin -hide_banner -loglevel error -y -i "$out/episode-1.mp4" \
    -map 0:v -map 0:a:0 -c copy -t 20 -seg_duration 4 -f dash "$out/dash/stream.mpd"

# Genuine styled ASS fixture with visibly distinct font, size, color, and positioned signs
# so broken sub-ass-override cannot falsely pass validation.
cat > "$out/episode-1-styled.ass" <<'ASS_EOF'
[Script Info]
Title: STILL ASS Override Test Fixture
ScriptType: v4.00+
PlayResX: 1280
PlayResY: 720
WrapStyle: 0

[V4+ Styles]
Format: Name, Fontname, Fontsize, PrimaryColour, SecondaryColour, OutlineColour, BackColour, Bold, Italic, Underline, StrikeOut, ScaleX, ScaleY, Spacing, Angle, BorderStyle, Outline, Shadow, Alignment, MarginL, MarginR, MarginV, Encoding
Style: Default,Serif,72,&H00FF00FF,&H0000FFFF,&H0000FF00,&H80000080,-1,0,0,0,100,100,0,0,1,4,3,2,30,30,40,1
Style: SignTop,Monospace,54,&H0000FFFF,&H00FFFFFF,&H00000000,&H00000000,1,0,0,0,100,100,0,0,1,2,0,8,20,20,24,1

[Events]
Format: Layer, Start, End, Style, Name, MarginL, MarginR, MarginV, Effect, Text
Dialogue: 0,0:00:00.00,0:01:03.00,Default,,0,0,0,,Authored magenta serif dialogue (ASS override test)
Dialogue: 1,0:00:00.00,0:01:03.00,SignTop,,0,0,0,,{\pos(640,70)}SIGN: STATION PLATFORM 7
ASS_EOF

cat > "$out/episode-1-signs.ass" <<'ASS_EOF'
[Script Info]
Title: STILL Signs & Songs Fixture
ScriptType: v4.00+
PlayResX: 1280
PlayResY: 720

[V4+ Styles]
Format: Name, Fontname, Fontsize, PrimaryColour, SecondaryColour, OutlineColour, BackColour, Bold, Italic, Underline, StrikeOut, ScaleX, ScaleY, Spacing, Angle, BorderStyle, Outline, Shadow, Alignment, MarginL, MarginR, MarginV, Encoding
Style: Signs,Monospace,48,&H0080FFFF,&H00FFFFFF,&H00000000,&H80000000,1,0,0,0,100,100,0,0,1,3,1,8,20,20,24,1

[Events]
Format: Layer, Start, End, Style, Name, MarginL, MarginR, MarginV, Effect, Text
Dialogue: 0,0:00:00.00,0:01:03.00,Signs,,0,0,0,,{\pos(640,84)}[Signs & Songs] Opening Theme
ASS_EOF

