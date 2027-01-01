"""Gemeinsame Helfer der Gerätetests: App bedienen, prüfen, Bildschirmfotos."""
import base64, os, re, subprocess, sys, time, xml.etree.ElementTree as ET
PAKET = "de.zivi.flimmerkiste"
os.makedirs("bilder", exist_ok=True)
fehler = []

def adb(*a, roh=False):
    p = subprocess.run(["adb", *a], capture_output=True, timeout=90)
    return p.stdout if roh else p.stdout.decode(errors="replace")

def knoten():
    for _ in range(4):
        adb("shell", "rm", "-f", "/sdcard/u.xml"); adb("shell", "uiautomator", "dump", "/sdcard/u.xml")
        x = adb("shell", "cat", "/sdcard/u.xml")
        if "<hierarchy" in x:
            try: return [n.attrib for n in ET.fromstring(x[x.index("<?xml"):]).iter("node")]
            except ET.ParseError: pass
        time.sleep(1)
    return []

def finde(muster, ks=None):
    r = re.compile(muster, re.I)
    for k in (ks if ks is not None else knoten()):
        if r.search(k.get("text", "")) or r.search(k.get("content-desc", "")): return k

def mitte(k):
    a, b, c, d = map(int, re.findall(r"\d+", k["bounds"])); return (a + c) // 2, (b + d) // 2

def tippe(muster, warten=15, pflicht=True):
    ende = time.time() + warten
    while time.time() < ende:
        if k := finde(muster):
            x, y = mitte(k); adb("shell", "input", "tap", str(x), str(y)); time.sleep(2); return True
        time.sleep(1)
    if pflicht: pruefe(f"Knopf gefunden: {muster}", False)
    return False

def bild(name):
    open(f"bilder/{name}.png", "wb").write(adb("exec-out", "screencap", "-p", roh=True))

def pruefe(was, ok):
    print(("OK      " if ok else "FEHLER  ") + was, flush=True)
    if not ok: fehler.append(was); print("   sichtbar:", [k.get("text") or k.get("content-desc") for k in knoten() if k.get("text") or k.get("content-desc")][:40], flush=True)

def warte(muster, sek=20):
    ende = time.time() + sek
    while time.time() < ende:
        if finde(muster): return True
        time.sleep(1)
    return False

def start(): adb("shell", "am", "start", "-W", "-n", f"{PAKET}/.MainActivity"); time.sleep(4)
def laeuft(): return "state=PLAYING" in adb("shell", "dumpsys", "media_session") or "state:started" in adb("shell", "dumpsys", "audio")

def warte_ton(sek=25):
    ende = time.time() + sek
    while time.time() < ende:
        if laeuft(): return True
        time.sleep(1)
    return False

def sekunden(zeit): return sum(int(t) * f for t, f in zip(zeit.split(":"), (60, 1)))

def reiter(name):
    """Tippt unten in die Leiste. Auf der Startseite heißen auch zwei Reihen "Serien" und "Filme"."""
    ende = time.time() + 15
    while time.time() < ende:
        if ks := [k for k in knoten() if k.get("text") == name]:
            x, y = max((mitte(k) for k in ks), key=lambda m: m[1])
            adb("shell", "input", "tap", str(x), str(y)); time.sleep(2); return
        time.sleep(1)
    pruefe(f"Reiter gefunden: {name}", False)

def zeitangaben(): return [k["text"] for k in knoten() if re.fullmatch(r"\d+:\d\d", k.get("text", ""))]

def halte_an():
    """Hält den Player an. Dann bleibt die Bedienung stehen und die Zeit läuft nicht weiter."""
    for _ in range(10):
        ks = knoten()
        if finde("^Zeitleiste$", ks) and finde("^Abspielen$", ks): return True
        x, y = mitte(k) if (k := finde("^Pause$", ks)) else (800, 220)
        adb("shell", "input", "tap", str(x), str(y)); time.sleep(1)
    return False

def stelle():
    """Laufende Zeit und Dauer in Sekunden, 0 wenn eine davon fehlt."""
    zeiten = [sekunden(z) for z in zeitangaben()]
    return (zeiten + [0, 0])[:2]

def ist_klein(): return "mWindowingMode=pinned" in adb("shell", "dumpsys", "activity", "activities")

def sperre(name):
    """Schaltet den Bildschirm aus. Danach darf nichts mehr zu hören sein."""
    adb("shell", "input", "keyevent", "POWER"); time.sleep(4)
    pruefe(f"{name}: Bildschirm ist aus", "mWakefulness=Awake" not in adb("shell", "dumpsys", "power"))
    pruefe(f"{name}: Ton ist aus", not laeuft())

def entsperre():
    adb("shell", "input", "keyevent", "POWER"); time.sleep(2)
    adb("shell", "wm", "dismiss-keyguard"); time.sleep(4)

def waehle_ordner():
    """Erster Start: wählt den Ordner Movies/Flimmer aus."""
    adb("shell", "settings", "put", "secure", "immersive_mode_confirmations", "confirmed")
    adb("logcat", "-c"); start(); warte("Willkommen"); tippe("Ordner auswählen")
    if not finde("^Movies$"):
        tippe("Show roots", 5, False); tippe("sdk_gphone|Android SDK|Internal", 5, False)
    tippe("^Movies$"); tippe("^Flimmer$"); tippe("Use this folder"); tippe("^Allow$"); warte("Flimmer"); tippe("Los geht")
    pruefe("Startseite mit Titeln", warte("^Mehr Infos$", 60))

def fertig():
    """Prüft auf Abstürze, gibt die Bilder aus und beendet den Lauf."""
    log = adb("logcat", "-d", "-b", "crash"); pruefe("Kein Absturz", PAKET not in log); print(log[-3500:] if PAKET in log else "")
    for n in sorted(os.listdir("bilder")):
        subprocess.run(["convert", f"bilder/{n}", "-resize", "900x900>", "-quality", "60", f"/tmp/{n}.jpg"])
        if os.path.exists(f"/tmp/{n}.jpg"): print(f"@@BILD {n} {base64.b64encode(open(f'/tmp/{n}.jpg','rb').read()).decode()}")
    print(f"ERGEBNIS: {len(fehler)} Fehler", fehler)
    sys.exit(bool(fehler))
