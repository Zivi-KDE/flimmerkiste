"""Erzeugt eine Serie mit Rückblick, Intro und Abspann sowie einige Filme mit gemalten Landschaften.

Alle Titel sind erfunden, Bild und Ton entstehen hier. Aufruf: python3 serien.py Zielordner
Braucht ffmpeg, numpy und Pillow.
"""
import os, subprocess, sys, tempfile, wave
import numpy as np
from PIL import Image, ImageDraw, ImageFilter

ZIEL = sys.argv[1]; RATE = 24000; T = tempfile.mkdtemp()
RUECK, INTRO, ABSPANN, INHALT = 25, 24, 40, 170

def farbe(h): return np.array([int(h[i:i + 2], 16) for i in (0, 2, 4)], float)

def landschaft(datei, samen, himmel, berge, licht, mond=False, wasser=True, text=None, b=1280, h=720):
    """Himmel mit Verlauf, Gestirn, gestaffelte Bergketten und Wasser mit Spiegelung."""
    z = np.random.default_rng(samen); y = np.linspace(0, 1, h)[:, None, None]
    oben, unten = farbe(himmel[0]), farbe(himmel[1])
    bild = np.broadcast_to(oben * (1 - y ** .8) + unten * y ** .8, (h, b, 3)).copy()
    yy, xx = np.mgrid[0:h, 0:b]; cx, cy = b * z.uniform(.3, .7), h * z.uniform(.2, .38); r = h * (.055 if mond else .08)
    d = np.hypot(xx - cx, yy - cy); glanz = np.exp(-np.maximum(d - r, 0) / (h * .16))[..., None]
    bild = bild * (1 - .75 * glanz) + farbe(licht) * .75 * glanz; bild[d < r] = farbe(licht)
    if mond:
        for _ in range(160): bild[int(z.uniform(0, h * .5)), int(z.uniform(0, b))] = 235
    for k in range(4):
        x = np.arange(b) / b; linie = np.zeros(b)
        for o in range(1, 8): linie += np.sin(2 * np.pi * (x * 2 ** o * .6 + z.uniform())) / 1.75 ** o
        hoch = h * (.44 + k * .07) + linie * h * (.11 - k * .015)
        c = unten * (1 - (k + 1) / 4) * .8 + farbe(berge) * ((k + 1) / 4 * .8 + .2)
        bild[yy > hoch[None, :]] = c
    if wasser:
        w = int(h * .7); tiefe = h - w; spiegel = bild[w - tiefe:w][::-1] * .62 + farbe(berge) * .2
        wellen = (np.sin(np.arange(tiefe) * .9) * np.linspace(1, 9, tiefe)).astype(int)
        for i in range(tiefe): bild[w + i] = np.roll(spiegel[i], wellen[i], 0)
    bild += z.normal(0, 2.2, (h, b, 1)); im = Image.fromarray(bild.clip(0, 255).astype(np.uint8)).filter(ImageFilter.GaussianBlur(.6))
    if text:
        from PIL import ImageFont
        f = ImageFont.load_default(64); ma = ImageDraw.Draw(im); l = ma.textlength(text, f)
        ma.text(((b - l) / 2, h * .42), text, (255, 244, 220), f)
    im.save(datei)

def musik(sek, samen):
    z = np.random.default_rng(samen); a = np.zeros(int(sek * RATE), np.float32); takt = z.uniform(.25, .5); n = 0
    while n * takt < sek:
        s = int(n * takt * RATE)
        for ton in range(3):
            l = int(RATE * takt * z.uniform(1, 3)); x = np.arange(l) / RATE; f = 110 * 2 ** ((z.integers(0, 12) + 12 * ton) / 12)
            k = sum(np.sin(2 * np.pi * f * o * x) / o ** 1.3 for o in range(1, 7)) * np.exp(-x * 2) * .11
            e = min(len(a), s + l); a[s:e] += k[:e - s]
        n += 1
    return a

def geraeusch(sek, samen):
    """Ersatz für Sprache: kurze Klänge mit wechselnder Höhe und Pausen."""
    z = np.random.default_rng(samen); a = np.zeros(int(sek * RATE), np.float32); p = 0
    while p < len(a):
        l = int(RATE * z.uniform(.08, .35)); x = np.arange(l) / RATE; g = z.uniform(90, 260); m = z.uniform(300, 2500, 3)
        k = sum(np.sin(2 * np.pi * g * o * x) * sum(np.exp(-((g * o - q) / 220) ** 2) for q in m) for o in range(1, 16))
        e = min(len(a), p + l); a[p:e] += (k * np.hanning(l) * .22)[:e - p]; p += l + int(RATE * (z.uniform(.3, 1.2) if z.random() < .12 else .02))
    return a + z.normal(0, .002, len(a)).astype(np.float32)

def wav(name, a):
    with wave.open(f"{T}/{name}.wav", "wb") as w:
        w.setnchannels(1); w.setsampwidth(2); w.setframerate(RATE); w.writeframes((a.clip(-1, 1) * 32000).astype("<i2").tobytes())

def ff(*a): subprocess.run(["ffmpeg", "-loglevel", "error", "-y", *a], check=True)

def film(bilder, ton, ziel, *art):
    """Reiht Standbilder mit ihrer Dauer aneinander und legt den Ton darunter."""
    liste = f"{T}/liste.txt"
    with open(liste, "w") as d:
        for datei, sek in bilder: d.write(f"file '{datei}'\nduration {sek}\n")
        d.write(f"file '{bilder[-1][0]}'\n")
    wav("ton", ton); os.makedirs(os.path.dirname(ziel), exist_ok=True)
    ff("-f", "concat", "-safe", "0", "-i", liste, "-i", f"{T}/ton.wav", *(art[0] if art and isinstance(art[0], list) else []), "-r", "12", "-c:v", "libx264", "-preset", "ultrafast",
       "-profile:v", "main", "-pix_fmt", "yuv420p", "-g", "24", *([a for a in art if not isinstance(a, list)] or ["-c:a", "aac"]), "-t", str(len(ton) / RATE), ziel)

def serie():
    name = "Nebelkai"; ordner = f"{ZIEL}/Serien/{name} (2022)/Staffel 1"
    paletten = [("2b3a67", "f2a65a", "141b2d", "ffe8b0"), ("1b2845", "65afff", "0b1320", "f5f5ff"), ("3d2645", "f0a6ca", "1a1023", "ffeef5"), ("0f3d3e", "e2c290", "08201f", "fff3d6")]
    landschaft(f"{T}/titel.png", 77, ("101a33", "c8553d"), "0b0f1d", "ffd9a0", text="N E B E L K A I")
    Image.new("RGB", (1280, 720), (4, 4, 6)).save(f"{T}/abspann.png"); im = Image.open(f"{T}/abspann.png"); m = ImageDraw.Draw(im)
    for i in range(9): m.text((470, 120 + i * 52), "Buch und Regie      A. Muster", (225, 225, 225))
    im.save(f"{T}/abspann.png")
    intro, abspann = musik(INTRO, 501), musik(ABSPANN, 502); inhalte = []; z = np.random.default_rng(9)
    for n in range(4):
        h1, h2, b, l = paletten[n]; bilder = []
        for s in range(3): landschaft(f"{T}/f{n}{s}.png", 10 * n + s, (h1, h2), b, l, mond=n == 1)
        kalt = [14, 6, 9, 11][n]; inhalt = geraeusch(INHALT, 600 + n); rueck = np.zeros(0, np.float32)
        if n:
            rueck = np.concatenate([inhalte[-1][int(p * RATE):int((p + 5) * RATE)] for p in z.uniform(10, INHALT - 10, RUECK // 5)])
            rueck = rueck + musik(RUECK, 700 + n)[:len(rueck)] * .15; bilder.append((f"{T}/f{n - 1}1.png", RUECK))
        start = len(rueck) / RATE
        bilder += [(f"{T}/f{n}0.png", kalt), (f"{T}/titel.png", INTRO), (f"{T}/f{n}1.png", INHALT / 2), (f"{T}/f{n}2.png", INHALT / 2), (f"{T}/abspann.png", ABSPANN)]
        ton = np.concatenate([rueck, geraeusch(kalt, 800 + n), intro, inhalt, abspann]); inhalte.append(inhalt)
        folge = f"{ordner}/{name} S01E0{n + 1}"; titel = ["Die Ankunft", "Das Signal", "Unter Wasser", "Der Leuchtturm"][n]
        if n == 0: film(bilder, ton, f"{T}/a.mkv"); subprocess.run(f"ffmpeg -loglevel error -i '{T}/a.mkv' -c copy -f matroska -live 1 - | cat > '{folge} - {titel}.mkv'", shell=True, check=True) if os.makedirs(ordner, exist_ok=True) is None else None
        if n == 1: film(bilder, ton, f"{folge} - {titel}.mp4", "-c:a", "aac", "-b:a", "96k", "-movflags", "+frag_keyframe+empty_moov+default_base_moof+skip_trailer")
        if n == 2: film(bilder, ton, f"{folge} - {titel}.ts", "-c:a", "libmp3lame", "-ar", "44100", "-ac", "2")
        if n == 3:
            # Die Kapitel liegen absichtlich etwas daneben. So zeigt sich, dass sie vor dem Tonvergleich gelten.
            marken = [("Was bisher geschah", 0, start + 2), ("Teil 1", start + 2, start + kalt), ("Intro", start + kalt, start + kalt + INTRO), ("Teil 2", start + kalt + INTRO, start + kalt + INTRO + INHALT)]
            with open(f"{T}/kapitel.txt", "w") as d:
                d.write(";FFMETADATA1\n" + "".join(f"[CHAPTER]\nTIMEBASE=1/1000\nSTART={int(a * 1000)}\nEND={int(e * 1000)}\ntitle={t}\n" for t, a, e in marken))
            film(bilder, ton, f"{folge} - {titel}.mkv", ["-i", f"{T}/kapitel.txt", "-map", "0:v", "-map", "1:a", "-map_chapters", "2"])

def filme():
    for i, (titel, *p) in enumerate([
        ("Der letzte Leuchtturm (2014)", "22304f", "ff9b71", "0e1524", "ffe3b3"), ("Nachtzug nach Norden (2018)", "0a1128", "3f6c9b", "060a16", "eef3ff"),
        ("Die Farbe der Dünen (2020)", "5f8fb4", "f7d9a3", "a3622c", "fffbe8"), ("Silberwald (2016)", "20362c", "b9d6c2", "0e1d16", "f2fff6"),
        ("Zwei Sommer am See (2011)", "3f88c5", "ffd29d", "1c3a2e", "fff7e0"), ("Rotes Gebirge (2023)", "3a1220", "f26b38", "1c0710", "ffd7a8"),
    ]):
        landschaft(f"{T}/film{i}.png", 200 + i, (p[0], p[1]), p[2], p[3], mond=i == 1, wasser=i not in (2, 5))
        film([(f"{T}/film{i}.png", 90)], geraeusch(90, 900 + i), f"{ZIEL}/Filme/{titel}.mp4")

serie(); filme()
