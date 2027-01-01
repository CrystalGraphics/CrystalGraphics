#!/bin/sh
# Makes the corpus CgMediaCorpusTest walks, from ffmpeg's synthetic sources. Run from this folder.
set -e
F="ffmpeg -nostdin -hide_banner -loglevel error -y"
X264="-c:v libx264 -pix_fmt yuv420p -preset veryfast"
$F -f lavfi -i testsrc=s=64x32:r=10:d=1 $X264 flat.mp4
$F -display_rotation -90 -i flat.mp4 -c copy rot90.mp4
$F -f lavfi -i testsrc=s=64x64:r=10:d=1 -vf setsar=2 $X264 sar.mp4
$F -f lavfi -i testsrc=s=64x64:r=10:d=1 -vf setfield=tff $X264 -flags +ildct+ilme -x264-params tff=1 interlaced.mkv
# Each picture's grey says which it is: 16 + 4 per frame
NUMBERED="-f lavfi -i color=c=black:s=64x48:r=10:d=5 -vf geq=lum=16+4*N:cb=128:cr=128"
$F $NUMBERED $X264 -g 50 -bf 2 count.mp4
$F $NUMBERED -c:v libvpx-vp9 -pix_fmt yuv420p -g 50 count.webm
$F $NUMBERED $X264 -g 50 -bf 2 -f mpegts count.ts
# Pictures a tenth apart, then three tenths from the 25th on
$F -f lavfi -i color=c=black:s=64x48:r=10:d=5 -vf "geq=lum=16+4*N:cb=128:cr=128,setpts='if(lt(N,25),N,25+(N-25)*3)/(10*TB)'" -fps_mode passthrough $X264 -g 50 -bf 2 vfr.mp4
# Cut at the 20th picture without re-encoding: an edit list hides what the keyframe before it needs
$F -ss 2 -i count.mp4 -c copy trimmed.mp4
$F $NUMBERED -c:v libx264 -pix_fmt yuv420p10le -preset veryfast -g 50 -bf 2 ten.mp4
printf ';FFMETADATA1\ntitle=A title\nartist=An artist\n[CHAPTER]\nTIMEBASE=1/1000\nSTART=0\nEND=1000\ntitle=One\n[CHAPTER]\nTIMEBASE=1/1000\nSTART=1000\nEND=2000\ntitle=Two\n' > meta.txt
$F -f lavfi -i sine=d=2:r=44100 -i meta.txt -map_metadata 1 -map_chapters 1 -c:a libopus chapters.mka
$F -f lavfi -i color=c=red:s=16x16 -frames:v 1 cover.png
$F -f lavfi -i sine=d=1:r=44100 -i cover.png -map 0 -map 1 -c:a aac -c:v copy -disposition:v attached_pic cover.m4a
$F -f lavfi -i testsrc=s=64x48:r=10:d=0.3 -f lavfi -i sine=d=0.3:r=48000 -ac 2 $X264 -c:a dca -strict -2 dts.mkv
$F -i dts.mkv -vn -c:a copy dtsonly.mka
$F -f lavfi -i testsrc=s=64x48:r=10:d=3 $X264 -g 10 -movflags +faststart whole.mp4
head -c $(( $(wc -c < whole.mp4) * 6 / 10 )) whole.mp4 > truncated.mp4
cp whole.mp4 damaged.mp4
dd if=/dev/urandom of=damaged.mp4 bs=1 count=400 seek=$(( $(wc -c < whole.mp4) / 2 )) conv=notrunc 2>/dev/null
# A stream whose timestamps start over half way, with subtitles beside it
$F -f lavfi -i color=c=0x282828:s=64x48:r=10:d=1 $X264 -g 10 -f mpegts a.ts
$F -f lavfi -i color=c=0xc8c8c8:s=64x48:r=10:d=1 $X264 -g 10 -f mpegts b.ts
printf '#EXTM3U\n#EXT-X-TARGETDURATION:1\n#EXTINF:1.0,\na.ts\n#EXT-X-DISCONTINUITY\n#EXTINF:1.0,\nb.ts\n#EXT-X-ENDLIST\n' > video.m3u8
printf 'WEBVTT\nX-TIMESTAMP-MAP=MPEGTS:144000,LOCAL:00:00:00.000\n\n00:00.200 --> 00:00.800\nfirst\n\n00:00.900 --> 00:01.100\nacross\n' > sub0.vtt
printf 'WEBVTT\nX-TIMESTAMP-MAP=MPEGTS:144000,LOCAL:00:00:00.000\n\n00:00.900 --> 00:01.100\nacross\n\n00:01.200 --> 00:01.800\nsecond\n' > sub1.vtt
printf '#EXTM3U\n#EXT-X-TARGETDURATION:1\n#EXTINF:1.0,\nsub0.vtt\n#EXTINF:1.0,\nsub1.vtt\n#EXT-X-ENDLIST\n' > subs.m3u8
printf '#EXTM3U\n#EXT-X-MEDIA:TYPE=SUBTITLES,GROUP-ID="s",LANGUAGE="en",NAME="English",URI="subs.m3u8"\n#EXT-X-STREAM-INF:BANDWIDTH=100000,SUBTITLES="s"\nvideo.m3u8\n' > master.m3u8
rm -f meta.txt cover.png whole.mp4
