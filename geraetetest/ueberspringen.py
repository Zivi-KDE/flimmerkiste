"""Prüft auf dem Emulator das Überspringen von Intro, Rückblick und Abspann und die Pause bei benutztem Mikrofon."""
from helfer import *

RECORDER = "de.zivi.mikrofontest/.Aufnahme"

def angaben(name):
    """Liest im Dialog die Zeilen zum Überspringen, sobald die Suche fertig ist. Der Player steht dabei."""
    halte_an(); ergebnis = {}
    tippe("^Tonspur und Untertitel$")
    for _ in range(40):
        for k in knoten():
            if m := re.match(r"^(Intro|Rückblick|Abspann): (.*)$", k.get("text", "")): ergebnis[m[1]] = m[2]
        if all("bis" in ergebnis.get(a, "") for a in ("Intro", "Abspann")): break
        adb("shell", "input", "swipe", "1200", "650", "1200", "420", "300"); time.sleep(1)
    bild(name); tippe("^Schließen$", 5, False); return ergebnis

def passt(text, von, bis, quelle, spiel=2):
    m = re.match(r"^(\d+:\d\d) bis (\d+:\d\d) \((.*)\)$", text or "")
    return bool(m) and abs(sekunden(m[1]) - von) <= spiel and abs(sekunden(m[2]) - bis) <= spiel and m[3] == quelle

def text_knopf(text, sek=20):
    """Nur der Knopf mit sichtbarem Text zählt, nicht das gleichnamige Zeichen oben rechts."""
    ende = time.time() + sek
    while time.time() < ende:
        if k := next((k for k in knoten() if k.get("text") == text), None): return k
        time.sleep(.5)

def druecke(text, sek=20):
    k = text_knopf(text, sek)
    pruefe(f"Knopf erscheint: {text}", bool(k))
    if k: x, y = mitte(k); adb("shell", "input", "tap", str(x), str(y)); time.sleep(1.5)

def zur_folge(nummer):
    adb("shell", "am", "force-stop", PAKET); start(); reiter("Serien"); tippe("Nebelkai")
    titel = ["Die Ankunft", "Das Signal", "Unter Wasser", "Der Leuchtturm"][nummer - 1]
    for _ in range(5):
        if finde(titel): break
        adb("shell", "input", "swipe", "540", "1700", "540", "1000", "300"); time.sleep(1)
    tippe(titel); warte_ton()

# Aufbau der Folgen aus serien.py: Rückblick 25, Auftakt je Folge, Intro 24, Inhalt 170, Abspann 40 Sekunden.
waehle_ordner()
zur_folge(1); a = angaben("u01-angaben-folge1"); print(a)
pruefe("Folge 1 (MKV ohne Cues): Intro erkannt", passt(a.get("Intro"), 14, 38, "erkannt"))
pruefe("Folge 1: kein Rückblick", a.get("Rückblick") == "nicht gefunden")
pruefe("Folge 1: Abspann erkannt", passt(a.get("Abspann"), 208, 248, "erkannt"))
zur_folge(1); druecke("Intro überspringen", 40); halte_an(); s, _ = stelle(); bild("u02-nach-intro")
pruefe(f"Folge 1: hinter dem Intro ({s} s)", 36 <= s <= 46)
for _ in range(18): tippe("^10 Sekunden vor$", 5)
tippe("^Abspielen$"); k = text_knopf("Nächste Folge", 30); bild("u03-abspann")
pruefe("Folge 1: Knopf im Abspann", bool(k))
if k: x, y = mitte(k); adb("shell", "input", "tap", str(x), str(y)); time.sleep(4)
pruefe("Folge 2 beginnt", warte(r"S1 F2", 10) or (adb("shell", "input", "tap", "800", "220") is not None and warte(r"S1 F2", 5)))
k = text_knopf("Rückblick überspringen", 15); bild("u04-rueckblick"); druecke("Rückblick überspringen", 10); halte_an(); s, _ = stelle()
pruefe(f"Folge 2: hinter dem Rückblick ({s} s)", 23 <= s <= 32)
tippe("^Abspielen$"); k = text_knopf("Intro überspringen", 20); pruefe("Folge 2: Knopf für das Intro", bool(k)); bild("u05-intro")
# Der Knopf verschwindet nach zwölf Sekunden von selbst. Mit der Bedienung ist er wieder da.
halte_an(); druecke("Intro überspringen", 10); s, _ = stelle()
pruefe(f"Folge 2: hinter dem Intro ({s} s)", 53 <= s <= 63)
a = angaben("u06-angaben-folge2"); print(a)
pruefe("Folge 2 (MP4 in Stücken): Rückblick erkannt", passt(a.get("Rückblick"), 0, 25, "erkannt"))
pruefe("Folge 2: Intro erkannt", passt(a.get("Intro"), 31, 55, "erkannt"))
pruefe("Folge 2: Abspann erkannt", passt(a.get("Abspann"), 225, 265, "erkannt"))
zur_folge(3); a = angaben("u07-angaben-folge3"); print(a)
pruefe("Folge 3 (TS mit MP3): Rückblick erkannt", passt(a.get("Rückblick"), 0, 25, "erkannt"))
pruefe("Folge 3: Intro erkannt", passt(a.get("Intro"), 34, 58, "erkannt"))
zur_folge(4); a = angaben("u08-angaben-folge4"); print(a)
pruefe("Folge 4: Rückblick aus Kapiteln", passt(a.get("Rückblick"), 0, 27, "aus der Datei", 1))
pruefe("Folge 4: Intro aus Kapiteln", passt(a.get("Intro"), 36, 60, "aus der Datei", 1))

# Von Hand: abschalten und zurücksetzen
tippe("^Tonspur und Untertitel$")
for _ in range(4): adb("shell", "input", "swipe", "1200", "650", "1200", "420", "300"); time.sleep(1)
tippe("^Stimmt nicht$")
for _ in range(2): adb("shell", "input", "swipe", "1200", "420", "1200", "600", "300"); time.sleep(1)
weg = [k["text"] for k in knoten() if "gibt es hier nicht" in k.get("text", "")]
pruefe(f"Von Hand: abgeschaltet {weg}", len(weg) == 1)
tippe("^Zurücksetzen$"); pruefe("Von Hand: zurückgesetzt", not finde("gibt es hier nicht")); tippe("^Schließen$", 5, False)

# Von selbst überspringen
adb("shell", "am", "force-stop", PAKET); start(); tippe("Einstellungen")
for _ in range(2): adb("shell", "input", "swipe", "540", "1500", "540", "900", "300"); time.sleep(1)
tippe("von selbst überspringen"); bild("u09-einstellungen")
zur_folge(3); halte_an(); s, _ = stelle()
if s < 20: adb("shell", "input", "keyevent", "BACK"); time.sleep(2)
adb("shell", "am", "force-stop", PAKET); start(); reiter("Serien"); tippe("Nebelkai")
zur_folge(2); ton = warte_ton(); time.sleep(6); halte_an(); s, _ = stelle(); bild("u10-von-selbst")
pruefe(f"Von selbst: Folge 2 steht nie in Rückblick oder Intro ({s} s)", s >= 25)

# Mikrofon: im kleinen Fenster und im Vollbild
tippe("^Abspielen$"); warte_ton(); adb("shell", "input", "keyevent", "HOME"); time.sleep(5)
pruefe("Mikrofon: kleines Fenster läuft", ist_klein() and laeuft())
adb("shell", "am", "start", "-n", RECORDER, "--ei", "sekunden", "10"); time.sleep(5); bild("u11-aufnahme")
pruefe("Mikrofon: Aufnahme läuft wirklich", "de.zivi.mikrofontest" in adb("shell", "dumpsys", "audio"))
pruefe("Mikrofon: hält während der Aufnahme an", not laeuft()); pruefe("Mikrofon: kleines Fenster bleibt da", ist_klein())
time.sleep(10); pruefe("Mikrofon: danach geht es weiter", laeuft())
# Wer selbst angehalten hat, soll nach einer Aufnahme nicht überrascht werden.
start(); time.sleep(2); tippe("^Fortfahren$|Fortfahren"); warte_ton(); halte_an()
adb("shell", "am", "start", "-n", RECORDER, "--ei", "sekunden", "4"); time.sleep(10)
pruefe("Mikrofon: eigene Pause bleibt bestehen", not laeuft())

# Bilder für die README
adb("shell", "settings", "put", "global", "sysui_demo_allowed", "1")
def demo(*a): adb("shell", "am", "broadcast", "-a", "com.android.systemui.demo", "-e", "command", *a)
demo("enter"); demo("clock", "-e", "hhmm", "2015"); demo("notifications", "-e", "visible", "false"); demo("battery", "-e", "level", "100", "-e", "plugged", "false")
adb("shell", "am", "force-stop", PAKET); start(); time.sleep(3); bild("r1-start")
reiter("Filme"); time.sleep(3); bild("r2-filme"); tippe("Leuchtturm"); time.sleep(3); bild("r3-film")
adb("shell", "input", "keyevent", "BACK"); time.sleep(1); reiter("Serien"); tippe("Nebelkai"); time.sleep(3); bild("r4-serie")
fertig()
