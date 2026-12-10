#!/usr/bin/env bash
# 以真實影片評估「影片共用片段」比對（手動執行，不在 CI）。
# 需要：ffmpeg、ffprobe、JDK、網路（下載約 130MB 的 Blender 開放影片）。
# 用法：bash tests/video-eval/run.sh [工作目錄]
set -euo pipefail
ROOT="$(cd "$(dirname "$0")/../.." && pwd)"
WORK="${1:-$ROOT/.video-eval}"
mkdir -p "$WORK/lib" "$WORK/neg" "$WORK/classes"
cd "$WORK"
[ -f ed.mp4 ] || curl -sSL -o ed.mp4 https://archive.org/download/ElephantsDream/ed_1024_512kb.mp4
[ -f sintel.mp4 ] || curl -sSL -o sintel.mp4 https://archive.org/download/Sintel/sintel-2048-stereo_512kb.mp4
[ -f bbbtrailer.mov ] || curl -sSL -o bbbtrailer.mov https://download.blender.org/peach/trailer/trailer_480p.mov
F="ffmpeg -v error -y"
if [ ! -f lib/n4_sintel_300_360.mp4 ]; then
  $F -ss 120 -i ed.mp4 -t 180 -c copy lib/p1_ed_losslesscut.mp4
  $F -ss 200 -i ed.mp4 -t 60 -vf scale=1280:-2 -c:v libx264 -crf 28 -preset veryfast -g 60 -an lib/p2_ed_reenc720.mp4
  $F -ss 400 -i sintel.mp4 -t 20 -vf scale=960:-2,fps=30 -c:v libx264 -crf 30 -preset veryfast -g 30 -an lib/p3_sintel_20s_30fps.mp4
  $F -ss 500 -i ed.mp4 -t 15 -vf scale=640:360,setsar=1 -c:v libx264 -preset veryfast -an lib/tmpA.mp4
  $F -ss 100 -i sintel.mp4 -t 15 -vf scale=640:360,setsar=1 -c:v libx264 -preset veryfast -an lib/tmpB.mp4
  $F -i lib/tmpA.mp4 -i lib/tmpB.mp4 -filter_complex "[0:v][1:v]concat=n=2:v=1[v]" -map "[v]" -c:v libx264 -preset veryfast lib/p4_compilation_ed_sintel.mp4
  $F -ss 600 -i sintel.mp4 -t 60 -vf "scale=1920:-2,eq=brightness=0.06:contrast=1.1" -c:v libx265 -preset ultrafast -crf 30 -x265-params log-level=error -an -tag:v hvc1 lib/p5_sintel_hevc_bright.mp4
  $F -ss 300 -i ed.mp4 -t 40 -vf "scale=720:-2,pad=720:1280:(ow-iw)/2:(oh-ih)/2" -c:v libx264 -preset veryfast -g 30 -an lib/p6_ed_vertical_letterbox.mp4
  $F -ss 700 -i sintel.mp4 -t 8 -vf scale=854:480,setsar=1,fps=25 -c:v libx264 -preset veryfast -an lib/tmpC.mp4
  $F -i bbbtrailer.mov -vf scale=854:480,setsar=1,fps=25 -c:v libx264 -preset veryfast -an lib/tmpD.mp4
  $F -i lib/tmpD.mp4 -i lib/tmpC.mp4 -filter_complex "[0:v][1:v]concat=n=2:v=1[v]" -map "[v]" -c:v libx264 -preset veryfast lib/p7_trailer_plus_8s_sintel.mp4
  rm -f lib/tmp*.mp4
  $F -ss 0 -i ed.mp4 -t 100 -c:v libx264 -preset veryfast -an lib/n1_ed_000_100.mp4
  $F -ss 400 -i ed.mp4 -t 100 -c:v libx264 -preset veryfast -an lib/n2_ed_400_500.mp4
  $F -ss 0 -i sintel.mp4 -t 60 -c:v libx264 -preset veryfast -an lib/n3_sintel_000_060.mp4
  $F -ss 300 -i sintel.mp4 -t 60 -c:v libx264 -preset veryfast -an lib/n4_sintel_300_360.mp4
  cp ed.mp4 lib/s1_ed_full.mp4; cp sintel.mp4 lib/s2_sintel_full.mp4; cp bbbtrailer.mov lib/s3_bbb_trailer.mov
fi
if [ ! -f neg/si_29.mp4 ]; then
  $F -i ed.mp4 -an -c:v libx264 -preset veryfast -f segment -segment_time 30 -reset_timestamps 1 -force_key_frames "expr:gte(t,n_forced*30)" neg/ed_%02d.mp4
  $F -i sintel.mp4 -an -c:v libx264 -preset veryfast -f segment -segment_time 30 -reset_timestamps 1 -force_key_frames "expr:gte(t,n_forced*30)" neg/si_%02d.mp4
fi
javac -d classes "$ROOT/app/src/main/java/tw/mediaorganizer/VideoPrint.java" "$ROOT/tests/video-eval/Eval.java" "$ROOT/tests/video-eval/Neg.java"
echo "== 14 支影片（7 組部分重複 + 4 個同片不同段落），取樣方式同手機：關鍵影格密時只取關鍵影格，否則逐格解碼；5 分鐘內每秒一張、30 分鐘內每 2 秒一張"
for bits in 8 10 12; do java -cp classes Eval lib "$bits" 3 1000 1000 device | grep -E "^(MISS|FP|bits)"; done
echo "== 52 段互不重疊的 30 秒片段（1326 組都不應相符）"
for bits in 8 10 12; do java -cp classes Neg neg "$bits" 3; done
