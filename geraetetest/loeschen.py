"""Prüft das Löschen in der App: nach dem Update von einer Fassung, die den Ordner nur lesen durfte."""
from helfer import *
import json

FLIMMER = "/sdcard/Movies/Flimmer"

def dateien(teil=""): return sorted(z for z in adb("shell", f"find {FLIMMER} -type f").splitlines() if teil in z)

def ergebnisse():
    x = adb("shell", "run-as", PAKET, "cat", "files/daten/gefundene_stellen.json")
    try: return json.loads(x)
    except ValueError: return {}

def zur_serie():
    adb("shell", "am", "force-stop", PAKET); start(); reiter("Serien"); tippe("Nebelkai"); time.sleep(2)

def suche(muster):
    for _ in range(7):
        if k := finde(muster): return k
        adb("shell", "input", "swipe", "540", "1700", "540", "1000", "300"); time.sleep(1)

# 1. Alte Fassung: Ordner auswählen. Dann kommt die neue darüber.
waehle_ordner()
folgen = dateien("Nebelkai"); folgen = [f for f in folgen if not f.endswith(".srt")]
erste, zweite, dritte = folgen[0], folgen[1], folgen[2]
adb("shell", f"echo test > '{erste.rsplit('.', 1)[0]}.de.srt'"); adb("shell", f"echo test > '{dritte.rsplit('.', 1)[0]}.de.srt'")
adb("shell", f"cp '{zweite}' '{FLIMMER}/Talfahrt (2015).{zweite.rsplit('.', 1)[1]}'")
adb("shell", "am", "force-stop", PAKET); print(adb("install", "-r", "-d", "app/build/outputs/apk/debug/app-debug.apk"))
start(); pruefe("Nach dem Update sind die Titel noch da", warte("^Mehr Infos$", 60))

# 2. Zwei Folgen gesehen. Die App bereitet die nächsten vor, während sie offen ist.
zur_serie()
for f in ("S1 F1", "S1 F2"): suche(f"^{f} als gesehen markieren$"); tippe(f"^{f} als gesehen markieren$")
adb("shell", "input", "keyevent", "BACK"); time.sleep(1); ende = time.time() + 420
while time.time() < ende and len(ergebnisse()) < 2: time.sleep(5)
e = ergebnisse(); print({k.split("|")[0]: [(s["kind"], s["startMs"], s["endMs"]) for s in v.get("segments", [])] for k, v in e.items()})
fertig3 = next((v for k, v in e.items() if k.startswith(dritte.rsplit("/", 1)[1])), {})
pruefe("Folge 3 ist vor dem Ansehen fertig untersucht", {"INTRO", "RECAP"} <= {s["kind"] for s in fertig3.get("segments", [])})

# 3. Löschen: erst abbrechen, dann mit der Erlaubnis von Android
zur_serie(); pruefe("Papierkorb oben rechts", bool(finde("^Zum Löschen auswählen$"))); tippe("^Zum Löschen auswählen$")
tippe("^Gesehene auswählen$"); bild("l01-auswahl"); pruefe("Zwei Folgen ausgewählt", bool(finde("^2 ausgewählt")))
tippe("^Löschen$"); bild("l02-frage"); pruefe("Rückfrage erscheint", bool(finde("2 Dateien endgültig löschen")))
pruefe("Nennt die Folgen", bool(finde("Nebelkai: S1 F1, S1 F2"))); pruefe("Bittet um die Erlaubnis", bool(finde("^Erlaubnis geben$")) and not finde("^Endgültig löschen$"))
tippe("^Abbrechen$"); pruefe("Nach dem Abbrechen ist alles noch da", all(f in dateien() for f in folgen))
tippe("^Löschen$"); tippe("^Erlaubnis geben$"); time.sleep(3); bild("l03-android")
pruefe("Android öffnet gleich den richtigen Ordner", bool(finde("^Flimmer$"))); tippe("Use this folder"); tippe("^Allow$"); time.sleep(2)
bild("l04-erlaubt"); tippe("^Endgültig löschen$"); time.sleep(4); bild("l05-danach")
jetzt = dateien()
pruefe("Folge 1 und 2 sind vom Gerät verschwunden", erste not in jetzt and zweite not in jetzt)
pruefe("Untertitel der gelöschten Folge ist auch weg", not any(f.startswith(erste.rsplit(".", 1)[0]) for f in jetzt))
pruefe("Alles andere ist unberührt", all(f in jetzt for f in folgen[2:]) and f"{dritte.rsplit('.', 1)[0]}.de.srt" in jetzt and bool(dateien("Talfahrt")))
pruefe("Nichts im Papierkorb von Android übrig", not adb("shell", "find /sdcard -name '.trashed*'").strip())
pruefe("Auswahl ist beendet, Folge 3 ist dran", warte("Nächste Folge: S1 F3", 10) and not finde("S1 F1|ausgewählt|Tippe an"))

# 4. Weiterschauen und der Rückblick funktionieren ohne die gelöschten Folgen
adb("shell", "am", "force-stop", PAKET); start(); warte("^Mehr Infos$", 30); bild("l06-start")
pruefe("Steht weiter unter Weiterschauen", warte(r"Nebelkai weiterschauen, S1 F3|S1 F3", 15))
zur_serie(); tippe("Nächste Folge: S1 F3"); warte_ton(); t = time.time(); k = None
while time.time() - t < 15 and not k: k = next((k for k in knoten() if k.get("text") == "Rückblick überspringen"), None)
bild("l07-rueckblick"); pruefe(f"Rückblick-Knopf ist gleich da ({time.time() - t:.0f} s)", bool(k))

# 5. Ein Film: eine einzige Rückfrage, keine neue Erlaubnis
adb("shell", "am", "force-stop", PAKET); start(); reiter("Filme"); pruefe("Film ist da", warte("Talfahrt", 30)); tippe("Talfahrt")
tippe("^Zum Löschen auswählen$"); bild("l08-film"); pruefe("Film: fragt direkt nach", bool(finde("Datei endgültig löschen")) and not finde("Erlaubnis geben"))
tippe("^Endgültig löschen$"); time.sleep(4); pruefe("Film ist vom Gerät verschwunden", not dateien("Talfahrt")); pruefe("Zurück in der Liste", not finde("Talfahrt|nicht mehr da"))
fertig()
