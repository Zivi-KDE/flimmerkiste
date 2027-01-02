# Flimmerkiste

Eine freie Android-App zum Abspielen eigener Videodateien auf dem Handy. Sie liest Filme und Serien vom Handy oder der SD-Karte,
zeigt sie mit Titelbildern an und merkt sich, wo du aufgehört hast. Sie läuft ab Android 8.

> **English summary:** Flimmerkiste is a free, open-source Android app (Android 8 or later) for playing your own video files. It
> reads movies and series from folders you choose, sorts them by title, season and episode, and resumes where you left off. Posters
> and descriptions are optional and need your own TMDB API key. The app contains no content, downloads no videos and has no ads or
> tracking. The user interface is in German. To install it, download the APK from the Releases page.

<p>
  <img src="bilder/start.png" alt="Startseite" width="24%">
  <img src="bilder/filme.png" alt="Filme" width="24%">
  <img src="bilder/film.png" alt="Detailseite eines Films" width="24%">
  <img src="bilder/serie.png" alt="Folgen einer Serie" width="24%">
</p>

![Player mit dem Knopf zum Überspringen des Rückblicks](bilder/player.png)

*Die Titel und Bilder sind für diese Aufnahmen erfunden.*

## Funktionen

- Erkennt Titel, Jahr, Staffel und Folge aus den Dateinamen
- Setzt Filme und Folgen an der alten Stelle fort und bietet die nächste Folge an
- Spielt unter anderem MKV, MP4, WebM und MPEG-TS, auch Dateien ohne Verzeichnis zum Springen
- Überspringt Intro, Rückblick und Abspann auf Knopfdruck oder auf Wunsch von selbst. Die nächsten Folgen untersucht die App im Voraus
- Löscht gesehene Folgen und Filme nach einer Rückfrage endgültig vom Handy, ohne Umweg über den Dateimanager
- Spielt im kleinen Fenster weiter, wenn du die App verlässt (in den Einstellungen abschaltbar)
- Hält an, solange eine andere App das Mikrofon benutzt, etwa für Spracheingabe, Sprachnachricht oder Videoaufnahme
- Tonspuren und Untertitel zum Umschalten, auch aus `.srt`-Dateien
- Titelbilder und Beschreibungen von TMDB mit eigenem Schlüssel, sonst Standbilder aus den Videos
- Suche und automatisches Einlesen neuer Dateien
- Helligkeit direkt im Player am linken Rand einstellen, das Handy selbst bleibt unverändert
- Keine Werbung, keine Statistik, kein Benutzerkonto

## Installation

Du brauchst ein Handy mit Android 8 oder neuer.

1. Auf GitHub unter **Releases** die neueste APK herunterladen, am besten gleich mit dem Handy.
2. Die Datei antippen. Android fragt beim ersten Mal, ob diese App Programme installieren darf. Erlauben.
3. Installieren und öffnen.

Ein Update installierst du genauso über die alte App. Dein Fortschritt bleibt dabei erhalten.

## Was die App nicht macht

- Sie lädt keine Videos herunter.
- Sie enthält keine Filme, Serien oder andere Inhalte.
- Sie nennt keine Bezugsquellen und bindet keine Webseiten mit Videos ein.

Du bist selbst dafür verantwortlich, nur Dateien zu verwenden, die du nutzen darfst.

## Datenschutz

- Ohne TMDB-Schlüssel schickt die App nichts ins Internet.
- Mit deinem eigenen TMDB-Schlüssel gehen Titel und Jahr an TMDB, um passende Angaben zu finden. Danach fragt die App mit der
  Nummer des Treffers Beschreibungen und Bilder ab. Wie bei jedem Abruf im Internet sieht TMDB dabei deine IP-Adresse.
- Dateinamen, Ordner und dein Fortschritt bleiben auf dem Handy.

## APK bauen

Wer die App nur benutzen will, nimmt die APK aus den Releases. Für eine eigene Fassung baut GitHub die App, auf deinem Rechner
brauchst du nichts zu installieren.

1. Das Repo auf GitHub kopieren (**Fork**) und im eigenen Repo unter **Actions** die Workflows einschalten.
2. Änderungen auf den Zweig `main` bringen. Der Bau startet dann von selbst. Von Hand geht es unter **Actions → APK bauen → Run
   workflow**.
3. Den fertigen Lauf öffnen und unten bei **Artifacts** die Datei `flimmerkiste-…` herunterladen.
4. Das ZIP entpacken. Darin liegt die APK.

Zum Veröffentlichen auf GitHub unter **Releases → Draft a new release** eine neue Version anlegen und die APK anhängen. Nimm dafür nur
eine APK, die auf `main` mit dem eigenen Schlüssel signiert wurde.

### Eigener Schlüssel für Updates

Android installiert ein Update nur über die alte App, wenn beide mit demselben Schlüssel signiert sind. Ohne eigenen Schlüssel
nimmt GitHub bei jedem Lauf einen neuen Debug-Schlüssel. Dann musst du die alte App vor jedem Update entfernen und verlierst dabei
deinen Fortschritt. Richte den Schlüssel deshalb am besten vor der ersten Installation ein. Benutzt wird er nur bei Läufen auf
`main`, auf anderen Zweigen wird immer mit dem Debug-Schlüssel signiert.

Aus demselben Grund lässt sich eine selbst gebaute APK nicht über eine Fassung aus den Releases installieren.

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

Der Gerätetest bedient die App auf einem Emulator bei GitHub. Ein Teil prüft das Abspielen, der andere das Überspringen und das Mikrofon. Er läuft nur auf Knopfdruck unter **Actions → Gerätetest → Run
workflow**, dauert etwa 35 bis 45 Minuten und benutzt selbst erzeugte Testvideos.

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
farbigen Kacheln. Die App enthält keinen Schlüssel, jeder braucht seinen eigenen. Gib ihn nicht weiter.

1. Auf [themoviedb.org](https://www.themoviedb.org) ein kostenloses Konto anlegen.
2. Im Profil **Einstellungen → API** öffnen und einen Schlüssel für nicht kommerzielle Nutzung beantragen.
3. Den API-Schlüssel oder das längere Lesetoken in der App unter **Einstellungen → Titelbilder und Beschreibungen** eintragen.

Was dabei übertragen wird, steht unter [Datenschutz](#datenschutz). Angaben und Bilder werden gespeichert und sind danach auch
ohne Internet da. Eine Ausnahme sind die kleinen Bilder der einzelnen Folgen: Sie werden erst gespeichert, wenn du die Folgenliste zum ersten Mal mit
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
  Untertitel nur für fremdsprachige Stellen heißen `.de.forced.srt`. Sie starten von selbst, wenn ihre Sprache zur Tonspur passt oder
  die Tonspur keine Sprache nennt.
- Zusätze wie `1080p`, `German` oder `x265` stören nicht, ebenso ` (1)`, ` - Kopie` und angehängter Werbetext.
- Namen wie `Der-letzte-Leuchtturm-2014.mkv` versteht die App auch.
- Unterstützte Endungen: mkv, mp4, m4v, avi, webm, mov, ts.

Stimmt ein Titelbild nicht, hilft auf der Detailseite **Falscher Treffer?**.

## Intro, Rückblick und Abspann überspringen

Der Knopf erscheint von selbst, sobald die App eine Stelle kennt. Sie nutzt dafür mehrere Wege:

1. **Kapitel:** Heißt ein Kapitel in der Datei zum Beispiel „Intro“, „Rückblick“ oder „Abspann“, gilt das. Auch englische Namen gehen.
2. **Ton:** Sonst vergleicht die App den Ton mehrerer Folgen. Was am Anfang gleich klingt, ist das Intro, was am Ende gleich klingt,
   der Abspann. Ein Rückblick besteht aus kurzen Stellen, die es in früheren Folgen schon gab.
3. **Bild:** Wechselt die Musik im Abspann jedes Mal, sucht die App nach heller Schrift auf dunklem Grund.
4. **Von Hand:** Im Player unter **Tonspur und Untertitel** kannst du Anfang und Ende selbst festlegen oder einen falschen Fund
   abschalten. Ein festgelegtes Intro sucht die App dann auch in den anderen Folgen der Staffel.

Dafür braucht es mindestens zwei Folgen derselben Staffel auf dem Handy. Beim ersten Mal dauert die Suche etwas, sie läuft neben der
Wiedergabe. Während du eine Folge schaust, bereitet die App schon die nächste vor. Liegt über einem Rückblick viel neue Musik oder ein
Sprecher, findet sie ihn manchmal nicht. Dann erscheint einfach kein Knopf. Alles bleibt auf dem Handy.

## Wenn ein Video nicht läuft

Die App nutzt die Decoder deines Handys. Fehlt dort ein Format, etwa DTS beim Ton, erscheint eine Meldung mit dem Namen des
Formats. Eine Fassung mit H.264 und AAC läuft fast überall.

Manche MKV- und MP4-Dateien enthalten kein brauchbares Verzeichnis zum Springen. Die App baut es dann vor dem ersten Abspielen
selbst, das kann bis zu zehn Sekunden dauern. Erscheint „Diese Datei lässt kein Springen zu“, beginnt die Datei von vorn. Dein alter Stand bleibt gespeichert,
bis du weiter geschaut hast.

Bei manchen Dateien zeigt sich erst nach dem Start, dass der Player darin nicht springen kann. Dann sucht die App die Sprungstellen
im Hintergrund und springt danach an die gewünschte oder gespeicherte Stelle. Solange steht oben „Sprungstellen werden gesucht …“.
Gefundene Sprungstellen merkt sich die App im Cache, beim nächsten Mal geht es sofort los.

Hilft das alles nicht, öffne im Player **Tonspur und Untertitel** und ganz unten **Technische Angaben**. Dort steht, was wirklich in
der Datei steckt, denn die Endung kann falsch sein. Mit **Kopieren** kannst du die Angaben in eine Fehlermeldung einfügen. Dateiname
und Titel sind nicht dabei, und die App sendet nichts davon. Die Version der App steht dort und ganz unten in den Einstellungen.

Lässt sich die Dauer einer Datei nicht bestimmen, zeigt der Player statt der Zeitleiste nur die laufende Zeit.

## Lizenz

Der Code steht unter der [MIT-Lizenz](LICENSE).
