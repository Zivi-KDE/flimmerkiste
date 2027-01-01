# Flimmerkiste

Eine private Android-App für deine eigenen Filme und Serien. Sie liest Videodateien vom Handy oder der SD-Karte, zeigt sie mit
Titelbildern an und spielt sie ab. Sie läuft ab Android 8.

## APK bauen

Die App wird auf GitHub gebaut, auf deinem Rechner brauchst du nichts zu installieren.

1. Änderungen auf den Zweig `main` bringen. Der Bau startet dann von selbst. Von Hand geht es unter **Actions → APK bauen → Run
   workflow**.
2. Den fertigen Lauf öffnen und unten bei **Artifacts** die Datei `flimmerkiste-…` herunterladen.
3. Das ZIP entpacken. Darin liegt das APK.

### Eigener Schlüssel für Updates

Android installiert ein Update nur über die alte App, wenn beide mit demselben Schlüssel signiert sind. Ohne eigenen Schlüssel
nimmt GitHub bei jedem Lauf einen neuen Debug-Schlüssel. Dann musst du die alte App vor jedem Update entfernen und verlierst dabei
deinen Fortschritt. Richte den Schlüssel deshalb am besten vor der ersten Installation ein.

1. Schlüssel einmal erzeugen (`keytool` gehört zu jedem JDK):

   ```
   keytool -genkeypair -v -keystore flimmerkiste.jks -alias flimmerkiste -keyalg RSA -keysize 4096 -validity 10000
   ```

2. In Text umwandeln:

   ```
   base64 -w0 flimmerkiste.jks > flimmerkiste.base64
   ```

3. Auf GitHub unter **Settings → Secrets and variables → Actions** vier Secrets anlegen:

   | Name | Inhalt |
   | --- | --- |
   | `KEYSTORE_BASE64` | Inhalt von `flimmerkiste.base64` |
   | `KEYSTORE_PASSWORD` | Passwort des Schlüsselspeichers |
   | `KEY_ALIAS` | `flimmerkiste` |
   | `KEY_PASSWORD` | Passwort des Schlüssels, meist dasselbe |

4. `flimmerkiste.jks` und die Passwörter sicher aufbewahren, aber nie ins Repo legen. Die Datei `flimmerkiste.base64` löschen.

### Gerätetest

Der Gerätetest bedient die App auf einem Emulator bei GitHub. Er läuft nur auf Knopfdruck unter **Actions → Gerätetest → Run
workflow**, dauert etwa 10 bis 15 Minuten und benutzt selbst erzeugte Testvideos.

## APK aufs Handy bringen

1. Das APK per USB-Kabel, Cloud oder Nachricht an dich selbst aufs Handy kopieren.
2. Die Datei dort antippen. Android fragt beim ersten Mal, ob diese App Programme installieren darf. Erlauben.
3. Installieren und öffnen.

## Einrichten

1. Beim ersten Start die Ordner mit deinen Videos auswählen. Die App sieht nur diese Ordner.
2. Kurz warten, bis alles eingelesen ist. Später prüft die App beim Öffnen und bei jeder Rückkehr von selbst auf neue, umbenannte
   und gelöschte Dateien, höchstens einmal pro Minute. Auf Start, Filme und Serien hilft auch Ziehen nach unten.

Dateien, die gerade noch kopiert oder geladen werden, erscheinen erst, wenn sie fertig sind. Das kann nach dem Kopieren etwa eine
halbe Minute dauern.

Android erlaubt bei der Auswahl weder das oberste Verzeichnis des Speichers noch den Ordner „Download“. Lege deine Videos deshalb
in eigene Ordner wie `Filme` und `Serien`.

## TMDB-Schlüssel

Titelbilder und Beschreibungen kommen von TMDB. Ohne Schlüssel funktioniert die App auch, dann mit Standbildern aus den Videos und
farbigen Kacheln.

1. Auf [themoviedb.org](https://www.themoviedb.org) ein kostenloses Konto anlegen.
2. Im Profil **Einstellungen → API** öffnen und einen Schlüssel für private Nutzung beantragen.
3. Den API-Schlüssel oder das längere Lesetoken in der App unter **Einstellungen → Titelbilder und Beschreibungen** eintragen.

An TMDB gehen nur Titel und Jahr, nie Dateipfade. Angaben und Bilder werden gespeichert und sind danach auch ohne Internet da.
Eine Ausnahme sind die kleinen Bilder der einzelnen Folgen: Sie werden erst gespeichert, wenn du die Folgenliste zum ersten Mal mit
Internet ansiehst.

This product uses the TMDB API but is not endorsed or certified by TMDB.

## Empfohlene Namen

```
Filme/
  Der letzte Leuchtturm (2014).mkv
  Der letzte Leuchtturm (2014).de.srt
  Nachtzug (2010)/
    Nachtzug (2010).mp4
Serien/
  Winterlicht (2019)/
    Staffel 1/
      Winterlicht S01E01.mkv
      Winterlicht S01E02 - Das Tor.mkv
      03 - Der Sturm.mkv
    Staffel 2/
      Winterlicht S02E01E02.mkv
```

- Filme am besten mit Jahr in Klammern. Das Jahr hilft bei gleichen Titeln.
- Folgen erkennt die App als `S01E02`, `s1e2`, `1x02`, `Staffel 1 Folge 2` oder als `02 - Titel` in einem Ordner `Staffel 1`.
- Untertitel als `.srt` neben das Video legen, mit demselben Namen am Anfang. Kürzel wie `.de` oder `.en` zeigen die Sprache.
- Zusätze wie `1080p`, `German` oder `x265` stören nicht, ebenso ` (1)`, ` - Kopie` und angehängter Werbetext.
- Namen wie `Der-letzte-Leuchtturm-2014.mkv` versteht die App auch.
- Unterstützte Endungen: mkv, mp4, m4v, avi, webm, mov, ts.

Stimmt ein Titelbild nicht, hilft auf der Detailseite **Falscher Treffer?**.

## Wenn ein Video nicht läuft

Die App nutzt die Decoder deines Handys. Fehlt dort ein Format, etwa DTS beim Ton, erscheint eine Meldung mit dem Namen des
Formats. Eine Fassung mit H.264 und AAC läuft fast überall.

Manche MKV-Dateien enthalten kein Verzeichnis zum Springen. Die App baut es dann vor dem ersten Abspielen selbst, das kann ein paar
Sekunden dauern. Erscheint „Diese Datei lässt kein Springen zu“, beginnt die Datei von vorn. Dein alter Stand bleibt gespeichert,
bis du weiter geschaut hast.
