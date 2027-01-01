"""Leert das Verzeichnis zum Springen (Cues) einer MKV-Datei. Es bleibt gleich groß, enthält aber nur noch Füllung."""
import sys

KENNUNG = b"\x1c\x53\xbb\x6b"
with open(sys.argv[1], "r+b") as datei:
    daten = datei.read()
    # Die Kennung steht auch vorn im SeekHead. Die Cues selbst schreibt ffmpeg ans Ende.
    anfang = daten.rindex(KENNUNG) + len(KENNUNG)
    breite = 9 - daten[anfang].bit_length()
    laenge = int.from_bytes(daten[anfang:anfang + breite], "big") & ((1 << 7 * breite) - 1)
    inhalt = anfang + breite
    if laenge < 9 or inhalt + laenge > len(daten): sys.exit("Keine Cues gefunden")
    # Ein Void-Element mit einer Längenangabe von acht Bytes.
    datei.seek(inhalt)
    datei.write(b"\xec" + ((1 << 56) | (laenge - 9)).to_bytes(8, "big") + bytes(laenge - 9))
