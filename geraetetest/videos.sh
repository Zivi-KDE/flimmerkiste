#!/usr/bin/env bash
# Erzeugt kleine Testvideos mit erfundenen Titeln.
set -e
Z="${1:?Zielordner}"; F="$Z/Filme"; S="$Z/Serien/Hafenlichter"
mkdir -p "$F" "$S/Staffel 1" "$S/Staffel 2"
v(){ ffmpeg -loglevel error -y -f lavfi -i "testsrc2=s=640x360:r=24:d=$2" -f lavfi -i "sine=f=330:d=$2" -c:v libx264 -profile:v main -pix_fmt yuv420p -g 24 -preset ultrafast -c:a aac "$1"; }
ffmpeg -loglevel error -y -f lavfi -i "testsrc2=s=640x360:r=24:d=120" -f lavfi -i "sine=f=330:d=120" -f lavfi -i "sine=f=550:d=120" -map 0:v -map 1:a -map 2:a \
  -c:v libx264 -pix_fmt yuv420p -g 24 -preset ultrafast -c:a aac -metadata:s:a:0 language=ger -metadata:s:a:1 language=eng "$F/Der Nebelturm (2019).mkv"
printf '1\n00:00:01,000 --> 00:01:50,000\nHallo aus der Untertiteldatei äöü\n' > "$F/Der Nebelturm (2019).de.srt"
v "$F/2071.Mondfahrt.2021.German.DL.1080p.BluRay.x264-GRUPPE.mp4" 60
# Durch die Pipe kann ffmpeg nicht zurückspringen. So entsteht eine Datei ohne Cues und ohne Dauer.
ffmpeg -loglevel error -y -f lavfi -i "testsrc2=s=640x360:r=24:d=120" -f lavfi -i "sine=f=330:d=120" -c:v libx264 -pix_fmt yuv420p -g 24 \
  -preset ultrafast -c:a aac -f matroska -live 1 - | cat > "$F/Die Sandbank (2018).mkv"
# Eine MP4-Datei in Stücken. Im Kopf steht dann keine Dauer.
ffmpeg -loglevel error -y -f lavfi -i "testsrc2=s=640x360:r=24:d=120" -f lavfi -i "sine=f=330:d=120" -c:v libx264 -profile:v main -pix_fmt yuv420p \
  -g 24 -preset ultrafast -c:a aac -movflags +frag_keyframe+empty_moov+default_base_moof "$F/Der Wolkenhafen (2017).mp4"
v "$S/Staffel 1/Hafenlichter.S01E01.Ankunft.mkv" 25
v "$S/Staffel 1/Hafenlichter.S01E02.mkv" 25
v "$S/Staffel 2/Hafenlichter.S02E01.mkv" 25
head -c 200000 /dev/urandom > "$F/Kaputte Datei (2020).mkv"
