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
# Drei weitere Bauarten in Stücken aus derselben Vorlage, je fünf Minuten lang. Media3 kann darin nicht richtig springen.
T="$(mktemp -d)"; trap 'rm -rf "$T"' EXIT
v "$T/vorlage.mp4" 300
STUECKE="+frag_keyframe+empty_moov+default_base_moof"
# Ganz ohne Tabelle
ffmpeg -loglevel error -y -i "$T/vorlage.mp4" -c copy -movflags "$STUECKE+skip_trailer" "$F/Die Glasbucht (2015).mp4"
# Eine kleine Tabelle vor jedem Stück
ffmpeg -loglevel error -y -i "$T/vorlage.mp4" -c copy -movflags "$STUECKE+dash" "$F/Der Kupferwald (2016).mp4"
# Zusammengehängte HLS-Stücke
ffmpeg -loglevel error -y -i "$T/vorlage.mp4" -c copy -f hls -hls_time 6 -hls_playlist_type vod -hls_segment_type fmp4 \
  -hls_fmp4_init_filename init.mp4 -hls_segment_filename "$T/teil%03d.m4s" "$T/liste.m3u8"
cat "$T/init.mp4" "$T"/teil*.m4s > "$F/Das Steinmeer (2013).mp4"
# Zwei Dateien mit falscher Endung, die der Player für nicht springbar hält.
# MPEG-TS mit 3 MB Resten am Ende: Dort sucht Media3 vergeblich nach einer Zeitmarke.
ffmpeg -loglevel error -y -i "$T/vorlage.mp4" -c copy -f mpegts "$F/Die Sternwarte (2012).mp4"
head -c 3000000 /dev/zero >> "$F/Die Sternwarte (2012).mp4"
# MKV mit leerem Verzeichnis
ffmpeg -loglevel error -y -i "$T/vorlage.mp4" -c copy -f matroska "$F/Das Salzlager (2011).mp4"
python3 "$(dirname "$0")/leere_cues.py" "$F/Das Salzlager (2011).mp4"
# FLV mit falscher Endung. Die Dauer steht im Kopf, eine Liste der Schlüsselbilder nicht.
ffmpeg -loglevel error -y -i "$T/vorlage.mp4" -c copy -f flv "$F/Die Kiesgrube (2010).mp4"
# Die Tonspur nennt keine Sprache. Die deutschen erzwungenen Untertitel müssen trotzdem von selbst starten.
v "$F/Die Moorbahn (2009).mp4" 120
for k in en de; do printf '1\n00:00:01,000 --> 00:01:50,000\nSchild (%s)\n' "$k" > "$F/Die Moorbahn (2009).$k.forced.srt"; done
v "$S/Staffel 1/Hafenlichter.S01E01.Ankunft.mkv" 25
v "$S/Staffel 1/Hafenlichter.S01E02.mkv" 25
v "$S/Staffel 2/Hafenlichter.S02E01.mkv" 25
head -c 200000 /dev/urandom > "$F/Kaputte Datei (2020).mkv"
