"""Bedient die App auf dem Emulator wie ein Nutzer, prüft das Ergebnis und macht Bildschirmfotos."""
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

def setzt_fort(film, name, bildname):
    """Spielt einen Film 45 Sekunden, startet die App neu und prüft die Stelle. Liefert die Zeiten im Player."""
    reiter("Filme"); tippe(film); tippe("^Abspielen$"); time.sleep(45)
    adb("shell", "input", "keyevent", "BACK"); time.sleep(3)
    adb("shell", "am", "force-stop", PAKET); start(); tippe("^Fortfahren$"); time.sleep(5)
    zeiten = []
    for _ in range(3):
        adb("shell", "input", "tap", "800", "220"); time.sleep(1)
        zeiten = zeitangaben()
        if zeiten: break
    bild(bildname)
    pruefe(f"{name} setzt fort {zeiten}", bool(zeiten) and sekunden(zeiten[0]) >= 20)
    return zeiten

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

def technische_angaben(name, erwartet, bildname):
    """Öffnet bei angehaltenem Player den Dialog mit den Spuren, blättert ans Ende und sucht die Angaben."""
    tippe("^Tonspur und Untertitel$"); texte = set()
    for _ in range(6):
        texte |= {k["text"] for k in knoten() if k.get("text")}
        adb("shell", "input", "swipe", "1200", "650", "1200", "350", "400"); time.sleep(1)
    bild(bildname)
    for muster in erwartet: pruefe(f"{name}: Angaben nennen {muster}", any(re.search(muster, t) for t in texte))
    pruefe(f"{name}: Angaben lassen sich kopieren", tippe("^Kopieren$", 6, False) and warte("^Kopiert$", 5))
    tippe("^Schließen$")

def springt(film, name, dauer, bildname, angaben=()):
    """Prüft Knöpfe, Zeitleiste, Dauer und Fortsetzen an einer Datei mit bekannter Dauer in Sekunden."""
    adb("shell", "am", "force-stop", PAKET); start()
    reiter("Filme"); tippe(film); tippe("^Abspielen$"); warte_ton()
    pruefe(f"{name}: lässt sich anhalten", halte_an())
    # Sucht die App die Sprungstellen erst jetzt, öffnet sie die Datei danach neu. Angehalten muss sie bleiben.
    time.sleep(5); pruefe(f"{name}: bleibt angehalten", bool(finde("^Abspielen$")))
    if angaben: technische_angaben(name, angaben, bildname + "-angaben")
    vorher, gesamt = stelle()
    pruefe(f"{name}: Dauer stimmt ({gesamt} s)", abs(gesamt - dauer) <= 2)
    for _ in range(3): tippe("^10 Sekunden vor$")
    nachher, _ = stelle()
    pruefe(f"{name}: dreimal vor ({vorher} s auf {nachher} s)", nachher - vorher >= 28)
    tippe("^10 Sekunden zurück$"); zurueck, _ = stelle()
    pruefe(f"{name}: einmal zurück ({nachher} s auf {zurueck} s)", 8 <= nachher - zurueck <= 12)
    if leiste := finde("^Zeitleiste$"):
        links, _, rechts, _ = map(int, re.findall(r"\d+", leiste["bounds"])); x, y = mitte(leiste)
        von = links + (rechts - links) * zurueck // dauer
        adb("shell", "input", "swipe", str(von), str(y), str(x), str(y), "800"); time.sleep(3)
    gezogen, gesamt = stelle(); bild(bildname)
    pruefe(f"{name}: Ziehen auf die Mitte ({gezogen} s)", abs(gezogen - dauer / 2) <= dauer * 0.06)
    pruefe(f"{name}: Dauer bleibt ({gesamt} s)", abs(gesamt - dauer) <= 2)
    tippe("^Abspielen$"); ton = warte_ton(); time.sleep(6); halte_an(); weiter, _ = stelle()
    pruefe(f"{name}: läuft danach weiter ({gezogen} s auf {weiter} s)", ton and weiter >= gezogen + 3)
    adb("shell", "input", "keyevent", "BACK"); time.sleep(3)
    adb("shell", "am", "force-stop", PAKET); start(); tippe("^Fortfahren$"); warte_ton(); time.sleep(5); halte_an(); wieder, _ = stelle()
    # Der Player beginnt zwei Sekunden vor der alten Stelle.
    pruefe(f"{name}: setzt fort ({wieder} s)", wieder >= weiter - 4)

def ist_klein(): return "mWindowingMode=pinned" in adb("shell", "dumpsys", "activity", "activities")

def kleines_fenster(film):
    """Verlässt die App beim Abspielen und bei Pause. Nur beim Abspielen darf ein kleines Fenster bleiben."""
    adb("shell", "am", "force-stop", PAKET); start()
    reiter("Filme"); tippe(film); tippe("^Von vorn$"); warte_ton()
    pruefe("Kleines Fenster: lässt sich vorher anhalten", halte_an()); vorher, _ = stelle()
    pruefe("Kleines Fenster: Knopf im Player", bool(finde("^Kleines Fenster$")))
    tippe("^Abspielen$"); warte_ton()
    adb("shell", "input", "keyevent", "HOME"); time.sleep(12); bild("16j-kleines-fenster")
    pruefe("Kleines Fenster: erscheint beim Verlassen", ist_klein())
    pruefe("Kleines Fenster: Ton läuft weiter", laeuft())
    # Die App zeigt wieder die Detailseite. Dort geht es mit derselben Datei im großen Player weiter.
    start(); tippe("^Fortfahren$"); time.sleep(3)
    pruefe("Kleines Fenster: wird wieder groß", not ist_klein())
    pruefe("Kleines Fenster: danach anhalten", halte_an()); nachher, _ = stelle(); bild("16k-wieder-gross")
    pruefe(f"Kleines Fenster: Zeit lief weiter ({vorher} s auf {nachher} s)", nachher >= vorher + 12)
    adb("shell", "input", "keyevent", "HOME"); time.sleep(4); bild("16l-pause-verlassen")
    pruefe("Kleines Fenster: bei Pause keines", not ist_klein())

def sperre(name):
    """Schaltet den Bildschirm aus. Danach darf nichts mehr zu hören sein."""
    adb("shell", "input", "keyevent", "POWER"); time.sleep(4)
    pruefe(f"{name}: Bildschirm ist aus", "mWakefulness=Awake" not in adb("shell", "dumpsys", "power"))
    pruefe(f"{name}: Ton ist aus", not laeuft())

def entsperre():
    adb("shell", "input", "keyevent", "POWER"); time.sleep(2)
    adb("shell", "wm", "dismiss-keyguard"); time.sleep(4)

def sperren_im_player(film):
    """Sperrt beim Abspielen, gleich nach "Von vorn" und kurz vor Schluss. Der Film muss 300 Sekunden dauern."""
    adb("shell", "am", "force-stop", PAKET); start()
    reiter("Filme"); tippe(film); tippe("^Fortfahren$"); warte_ton(); halte_an(); vorher, _ = stelle()
    pruefe(f"Sperren: Film steht für die Prüfung weit genug hinten ({vorher} s)", 90 <= vorher <= 200)
    tippe("^Abspielen$"); warte_ton(); sperre("Sperren beim Abspielen"); entsperre()
    pruefe("Sperren beim Abspielen: spielt danach weiter", warte_ton(10))
    pruefe("Sperren beim Abspielen: danach anhalten", halte_an()); nachher, _ = stelle(); bild("16m-entsperrt")
    pruefe(f"Sperren beim Abspielen: Stelle stimmt ({vorher} s auf {nachher} s)", vorher - 3 <= nachher <= vorher + 60)
    adb("shell", "input", "keyevent", "BACK"); time.sleep(3)
    # In den ersten zehn Sekunden ist noch der alte Stand gespeichert. Er darf nicht zurückkommen.
    tippe("^Von vorn$"); warte_ton(); sperre("Sperren nach Von vorn"); entsperre()
    warte_ton(10); pruefe("Sperren nach Von vorn: danach anhalten", halte_an()); nachher, _ = stelle(); bild("16n-von-vorn")
    pruefe(f"Sperren nach Von vorn: Stelle stimmt ({nachher} s)", nachher <= 60)
    # Ab 95 Prozent gilt der Film als gesehen. Angehalten, damit er während der Prüfung nicht zu Ende läuft.
    if leiste := finde("^Zeitleiste$"):
        links, _, rechts, _ = map(int, re.findall(r"\d+", leiste["bounds"])); _, y = mitte(leiste)
        von, bis = (links + (rechts - links) * s // 300 for s in (nachher, 265))
        adb("shell", "input", "swipe", str(von), str(y), str(bis), str(y), "800"); time.sleep(3)
    vorher, _ = stelle()
    for _ in range(5):
        if vorher >= 286 or vorher < 200: break
        tippe("^10 Sekunden vor$"); vorher, _ = stelle()
    pruefe(f"Sperren kurz vor Schluss: Stelle erreicht ({vorher} s)", 286 <= vorher < 300)
    sperre("Sperren kurz vor Schluss"); entsperre(); nachher, _ = stelle(); bild("16o-schluss")
    pruefe(f"Sperren kurz vor Schluss: Stelle stimmt ({vorher} s auf {nachher} s)", vorher - 3 <= nachher <= vorher)
    pruefe("Sperren kurz vor Schluss: bleibt angehalten", bool(finde("^Abspielen$")))

def sperren_im_kleinen_fenster(film):
    adb("shell", "am", "force-stop", PAKET); start()
    reiter("Filme"); tippe(film); tippe("^Fortfahren$"); warte_ton(); halte_an(); vorher, _ = stelle()
    tippe("^Abspielen$"); warte_ton(); adb("shell", "input", "keyevent", "HOME"); time.sleep(12)
    pruefe("Sperren im kleinen Fenster: Fenster ist da", ist_klein())
    sperre("Sperren im kleinen Fenster"); entsperre(); bild("16p-klein-entsperrt")
    pruefe("Sperren im kleinen Fenster: bleibt danach still", not laeuft())
    # Nach dem Beenden der App zählt nur noch, was wirklich gespeichert ist.
    adb("shell", "am", "force-stop", PAKET); start(); tippe("^Fortfahren$"); warte_ton(); halte_an(); nachher, _ = stelle()
    pruefe(f"Sperren im kleinen Fenster: Stand gespeichert ({vorher} s auf {nachher} s)", vorher + 8 <= nachher <= vorher + 90)

def gewaehlte_spuren():
    """Beschriftungen aller im offenen Dialog gewählten Zeilen. Der Text steht je nach Android in der Zeile oder darin."""
    texte = set()
    for _ in range(3):
        ks = knoten()
        for zeile in (k for k in ks if k.get("checked") == "true"):
            a, b, c, d = map(int, re.findall(r"\d+", zeile["bounds"]))
            for k in ks:
                if k.get("text") and a <= mitte(k)[0] <= c and b <= mitte(k)[1] <= d: texte.add(k["text"])
        adb("shell", "input", "swipe", "1200", "650", "1200", "450", "400"); time.sleep(1)
    for _ in range(3): adb("shell", "input", "swipe", "1200", "450", "1200", "750", "400"); time.sleep(1)
    return texte

def erzwungene_untertitel(film):
    """Die Tonspur nennt keine Sprache. Untertitel starten von selbst, und "Aus" bleibt auch nach dem Sperren aus."""
    adb("shell", "am", "force-stop", PAKET); start()
    reiter("Filme"); tippe(film); tippe("^Abspielen$"); warte_ton()
    pruefe("Erzwungene Untertitel: anhalten", halte_an()); tippe("^Tonspur und Untertitel$"); bild("16q-erzwungen")
    gewaehlt = gewaehlte_spuren()
    pruefe(f"Erzwungene Untertitel: deutsche sind gewählt {gewaehlt}", any(t.startswith("Deutsch (nur") for t in gewaehlt))
    pruefe("Erzwungene Untertitel: Aus ist nicht gewählt", "Aus" not in gewaehlt)
    tippe("^Aus$"); tippe("^Schließen$"); sperre("Erzwungene Untertitel"); entsperre()
    pruefe("Erzwungene Untertitel: nach dem Sperren anhalten", halte_an()); tippe("^Tonspur und Untertitel$"); bild("16r-erzwungen-aus")
    gewaehlt = gewaehlte_spuren(); pruefe(f"Erzwungene Untertitel: Aus bleibt nach dem Sperren {gewaehlt}", "Aus" in gewaehlt)
    tippe("^Schließen$")

def fensterhelligkeit():
    """Helligkeit, die das Fenster der App verlangt, oder None, wenn die Einstellung des Handys gilt."""
    werte = re.findall(r"sbrt=([\d.]+)", adb("shell", "dumpsys", "window", "windows"))
    return float(werte[0]) if werte else None

def helligkeit(film):
    """Zieht am Regler links. Das darf nur das Fenster betreffen und weder spulen noch die Bedienung schließen."""
    adb("shell", "am", "force-stop", PAKET); start()
    reiter("Filme"); tippe(film); tippe("^Von vorn$|^Abspielen$"); warte_ton(); pruefe("Helligkeit: anhalten", halte_an()); vorher, _ = stelle()
    pruefe("Helligkeit: am Anfang gilt die des Handys", fensterhelligkeit() is None)
    handy = adb("shell", "settings", "get", "system", "screen_brightness").strip()
    regler = finde("^Helligkeit$"); pruefe("Helligkeit: Regler ist da", bool(regler))
    if not regler: return
    links, oben, rechts, unten = map(int, re.findall(r"\d+", regler["bounds"])); x = (links + rechts) // 2
    def ziehe(von, bis): adb("shell", "input", "swipe", str(x), str(von), str(x), str(bis), "700"); time.sleep(1); return fensterhelligkeit()
    hoch, tief = oben + (unten - oben) // 10, unten - (unten - oben) // 10
    for _ in range(2): hell = ziehe(tief, hoch)
    bild("16s-hell"); pruefe(f"Helligkeit: nach oben wird es hell ({hell})", hell is not None and hell > 0.9)
    halb = ziehe(hoch, (hoch + tief) // 2); bild("16t-halb"); pruefe(f"Helligkeit: halb liegt dazwischen ({halb})", halb is not None and 0.1 < halb < 0.7)
    for _ in range(2): dunkel = ziehe(hoch, tief)
    pruefe(f"Helligkeit: nach unten wird es dunkel, nicht schwarz ({dunkel})", dunkel is not None and 0 < dunkel < 0.05)
    nachher, _ = stelle(); pruefe(f"Helligkeit: spult nicht ({vorher} s auf {nachher} s)", vorher == nachher)
    pruefe("Helligkeit: Einstellung des Handys bleibt", adb("shell", "settings", "get", "system", "screen_brightness").strip() == handy)
    tippe("^Abspielen$"); warte_ton(); adb("shell", "input", "keyevent", "HOME"); time.sleep(6)
    pruefe("Helligkeit: kleines Fenster verdunkelt das Handy nicht", ist_klein() and fensterhelligkeit() is None)
    start(); tippe("^Fortfahren$"); time.sleep(3); wieder = fensterhelligkeit()
    pruefe(f"Helligkeit: gilt im großen Player wieder ({wieder})", wieder is not None and wieder < 0.05)
    adb("shell", "input", "keyevent", "BACK"); time.sleep(3)
    pruefe("Helligkeit: nach dem Player gilt die des Handys", fensterhelligkeit() is None)

adb("shell", "settings", "put", "secure", "immersive_mode_confirmations", "confirmed")
adb("logcat", "-c"); start()
pruefe("Willkommen erscheint", warte("Willkommen")); bild("01-willkommen")
tippe("Ordner auswählen"); bild("02-auswahl")
if not finde("^Movies$"):
    tippe("Show roots", 5, False); tippe("sdk_gphone|Android SDK|Internal", 5, False)
tippe("^Movies$"); tippe("^Flimmer$")
tippe("Use this folder"); tippe("^Allow$")
pruefe("Ordner übernommen", warte("Flimmer")); bild("03-gewaehlt")
tippe("Los geht")
# "Mehr Infos" steht im großen Bild und erscheint erst, wenn Titel da sind.
pruefe("Startseite mit Titeln", warte("^Mehr Infos$", 40)); time.sleep(2); bild("04-start")
ks = knoten()
pruefe("Startseite mit Reihen", len([k for k in ks if k.get("text") == "Serien"]) >= 2)
pruefe("Keine Reihe nach Datum", not finde("Zuletzt hinzugef", ks))
reiter("Filme"); time.sleep(1); bild("05-filme")
ks = knoten()
pruefe("Film mit Jahr erkannt", bool(finde("Nebelturm", ks)))
pruefe("Jahreszahl im Titel bleibt", bool(finde("2071.*Mondfahrt", ks)))
pruefe("Zusätze entfernt", not finde("GRUPPE|1080p|BluRay", ks))
reiter("Serien"); pruefe("Serie erkannt", warte("Hafenlichter")); bild("06-serien")
tippe("Hafenlichter"); pruefe("Folgenliste", warte("Ankunft|Folge 1")); pruefe("Staffelauswahl", bool(finde("Staffel 1"))); bild("07-serie")
adb("shell", "input", "keyevent", "BACK"); time.sleep(2)
reiter("Filme"); tippe("Nebelturm"); bild("08-film")
tippe("^Abspielen$"); ton = warte_ton(); bild("09-player")
pruefe("Ton läuft im Player", ton)
adb("shell", "input", "tap", "800", "220"); time.sleep(1); bild("10-bedienung")
if tippe("Tonspur und Untertitel", 6, False) or (adb("shell", "input", "tap", "800", "220") is not None and tippe("Tonspur und Untertitel", 8)):
    ks = knoten(); bild("11-spuren")
    pruefe("Beide Tonspuren", bool(finde("Deutsch", ks)) and bool(finde("Englisch|English", ks)))
    # Der zweite Eintrag "Deutsch" ist der Untertitel.
    unten = [k for k in ks if re.search("^Deutsch", k.get("text", ""))]
    if unten:
        x, y = mitte(unten[-1]); adb("shell", "input", "tap", str(x), str(y)); time.sleep(1)
    tippe("^Schließen$", 4, False); time.sleep(3); bild("11b-untertitel")
time.sleep(14); adb("shell", "input", "keyevent", "BACK"); time.sleep(3)
if finde("Von vorn") is None and finde("Weiterschauen") is None: adb("shell", "input", "keyevent", "BACK"); time.sleep(2)
pruefe("Detailseite kennt den Fortschritt", warte("Weiterschauen|Von vorn", 8)); bild("12-fortschritt")
adb("shell", "am", "force-stop", PAKET); start()
pruefe("Weiterschauen übersteht Neustart", warte("^Fortfahren$", 15) and bool(finde("Nebelturm"))); bild("13-neustart")
reiter("Serien"); tippe("Hafenlichter"); tippe("^Abspielen$|Abspielen")
time.sleep(18); ok = False
for _ in range(20):
    k = finde("Jetzt abspielen|Nächste Folge in|S1 F2")
    if k: ok = True; bild("14-naechste"); break
    time.sleep(1)
pruefe("Nächste Folge wird angeboten", ok)
time.sleep(14); bild("15-folge2"); pruefe("Nächste Folge spielt", laeuft())
adb("shell", "am", "force-stop", PAKET); start()
pruefe("Serie steht bei Weiterschauen", warte("^(Fortfahren|Nächste Folge): S", 15) and bool(finde("Hafenlichter"))); bild("16-start2")
# Eine als Stream geschriebene MKV-Datei ohne Cues muss trotzdem an der alten Stelle weitergehen.
setzt_fort("Sandbank", "MKV ohne Cues", "16b-ohne-cues")
adb("shell", "am", "force-stop", PAKET); start()
# Bei einer MP4-Datei in Stücken steht keine Dauer im Kopf. Die App muss sie selbst ausrechnen.
zeiten = setzt_fort("Wolkenhafen", "MP4 in Stücken", "16c-mp4-stuecke")
pruefe(f"MP4 in Stücken zeigt eine Dauer {zeiten}", len(zeiten) > 1 and sekunden(zeiten[1]) > 0)
# MP4-Dateien in Stücken, für die die App eigene Sprungstellen baut. Alle drei dauern fünf Minuten.
springt("Glasbucht", "MP4 ohne Tabelle", 300, "16d-ohne-tabelle")
springt("Kupferwald", "MP4 mit Tabelle je Stück", 300, "16e-tabelle-je-stueck")
springt("Steinmeer", "MP4 aus HLS-Stücken", 300, "16f-hls-stuecke")
# Falsche Endung, und der Player hält beide für nicht springbar. Die App baut den Index erst nach dem Start.
springt("Sternwarte", "TS mit Resten am Ende", 300, "16g-ts", ["Format: MPEG-TS", "Springen: ja, erzwungener Index", "Erste Bytes: 47 "])
springt("Salzlager", "MKV mit leeren Cues", 300, "16h-leere-cues", ["Format: MKV", "Springen: ja, erzwungener Index"])
springt("Kiesgrube", "FLV ohne Schlüsselbildliste", 300, "16i-flv", ["Format: FLV", "Springen: ja, erzwungener Index", "Erste Bytes: 46 4C 56 "])
kleines_fenster("Steinmeer")
# Beide Filme stehen nach den Prüfungen oben etwa in der Mitte.
sperren_im_player("Kupferwald")
sperren_im_kleinen_fenster("Glasbucht")
erzwungene_untertitel("Moorbahn")
helligkeit("Steinmeer")
adb("shell", "am", "force-stop", PAKET); start()
reiter("Filme"); tippe("Kaputte Datei"); tippe("^Abspielen$"); pruefe("Verständliche Meldung bei kaputter Datei", warte("nicht lesbar|nicht möglich", 15)); bild("17-kaputt")
adb("shell", "am", "force-stop", PAKET); start()
tippe("^Suche$"); tippe("Titel suchen", 6, False); adb("shell", "input", "text", "mond"); time.sleep(2)
pruefe("Suche findet", bool(finde("Mondfahrt"))); bild("18-suche"); adb("shell", "input", "keyevent", "BACK")
adb("shell", "am", "force-stop", PAKET); start(); tippe("Einstellungen"); pruefe("Einstellungen mit TMDB-Hinweis", warte("Wiedergabe", 8)); bild("19-einstellungen")
adb("shell", "rm", "/sdcard/Movies/Flimmer/Filme/Kaputte*"); tippe("neu einlesen", 8, False); time.sleep(4)
for _ in range(3): adb("shell", "input", "swipe", "540", "1800", "540", "600", "300"); time.sleep(1)
pruefe("Versionsnummer in den Einstellungen", warte(r"^Flimmerkiste 1\.0\.\d+$", 8)); bild("19b-version")
adb("shell", "input", "keyevent", "BACK"); time.sleep(1); reiter("Filme"); pruefe("Gelöschte Datei verschwindet", not finde("Kaputte"))
log = adb("logcat", "-d", "-b", "crash"); pruefe("Kein Absturz", PAKET not in log); print(log[-3500:] if PAKET in log else "")
for n in sorted(os.listdir("bilder")):
    subprocess.run(["convert", f"bilder/{n}", "-resize", "900x900>", "-quality", "60", f"/tmp/{n}.jpg"])
    if os.path.exists(f"/tmp/{n}.jpg"): print(f"@@BILD {n} {base64.b64encode(open(f'/tmp/{n}.jpg','rb').read()).decode()}")
print(f"ERGEBNIS: {len(fehler)} Fehler", fehler)
sys.exit(bool(fehler))
