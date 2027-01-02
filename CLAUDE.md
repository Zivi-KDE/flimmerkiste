# Flimmerkiste

Freie Android-App (MIT-Lizenz) zum Abspielen eigener Videodateien. Sie zeigt Filme und Serien vom Handy oder der SD-Karte. Das Repo
ist für die Öffentlichkeit gedacht: Nichts Privates in Code, Tests, Bilder oder Texte schreiben.

## Bauen

- **Gebaut wird nur über GitHub Actions** (`.github/workflows/apk.yml`). Lokal gibt es weder Android-Werkzeuge noch einen
  Gradle-Wrapper. Code deshalb besonders sorgfältig prüfen und nur APIs nutzen, die sicher existieren.
- Der Ablauf führt erst `gradle testDebugUnitTest` und dann `gradle assembleRelease` aus.
- Alle Versionen stehen in `gradle/libs.versions.toml`, die Gradle-Version im Workflow.
- AGP 9 bringt Kotlin mit. `org.jetbrains.kotlin.android` nicht anwenden. Die Kotlin-Version wird in der obersten
  `build.gradle.kts` über den Classpath angehoben und muss zum Compose- und Serialisierungs-Plugin passen.
- Die Signatur-Secrets gibt es nur bei Läufen auf `main`. Workflows nie mit `pull_request_target` starten und Secrets nie in Läufen
  für Pull Requests benutzen.

Der Gerätetest (`.github/workflows/geraetetest.yml`, Skripte in `geraetetest/`: `lauf.py`, `ueberspringen.py` und `loeschen.py`) läuft nur auf Knopfdruck unter Actions, dauert
etwa 35 bis 45 Minuten und benutzt selbst erzeugte Testvideos.

## Aufbau (`app/src/main/java/de/zivi/flimmerkiste`)

| Ort | Aufgabe |
| --- | --- |
| `AppContainer.kt` | Baut alle Bausteine zusammen, ersetzt ein DI-Framework |
| `parse/` | Erkennt Titel, Jahr, Staffel und Folge aus Namen. Reines Kotlin |
| `data/JsonStore.kt` | Atomar geschriebene JSON-Datei mit Schutz vor gleichzeitigem Schreiben |
| `data/FolderScanner.kt`, `LibraryRepository.kt` | Ordner über `DocumentsContract` einlesen und abgleichen |
| `data/CopyCheck.kt` | Erkennt Dateien, die noch kopiert werden. Reines Kotlin |
| `data/CatalogBuilder.kt`, `WatchLogic.kt`, `HomeBuilder.kt` | Gruppieren, Weiterschauen, Startseite, Suche. Reines Kotlin |
| `data/TmdbClient.kt`, `MatchPicker.kt`, `MetadataRepository.kt` | Angaben und Bilder von TMDB |
| `data/FileDeleter.kt`, `DeleteRules.kt` | Dateien endgültig löschen und die Regeln dafür. `DeleteRules` ist reines Kotlin |
| `data/FetchRules.kt` | Wann bei TMDB nachgeladen wird. Reines Kotlin |
| `data/FrameStore.kt` | Standbilder und Dauer aus der Videodatei über `MediaMetadataRetriever` |
| `player/` | `PlayerSession` steuert den ExoPlayer, `PlayerScreen` zeigt die Bedienung |
| `player/MatroskaIndexer.kt` | Sprungstellen für MKV ohne Cues. Reines Kotlin |
| `player/Mp4Indexer.kt` | Sprungstellen und Dauer für MP4 in Stücken ohne brauchbare Tabelle. Reines Kotlin |
| `player/Mp4DurationReader.kt` | Dauer von MP4 in Stücken, falls sie sonst keiner kennt. Reines Kotlin |
| `player/Mp4Boxes.kt` | Gemeinsamer Box-Code der beiden MP4-Klassen |
| `player/TsIndexer.kt` | Sprungstellen für MPEG-TS aus den Zeitmarken (PCR). Reines Kotlin |
| `player/FlvIndexer.kt` | Sprungstellen für FLV aus den Tags mit Schlüsselbild. Reines Kotlin |
| `player/CoarseToFine.kt` | Reihenfolge der Suchstellen für TS und FLV. Reines Kotlin |
| `player/SeekIndexFiles.kt` | Legt fertige Sprungstellen im Cache-Ordner ab. Reines Kotlin |
| `player/PictureInPicture.kt`, `PipRules.kt` | Kleines Fenster: Anbindung an Android und Regeln dafür |
| `player/BrightnessBar.kt`, `BrightnessRules.kt` | Helligkeitsregler im Player und seine Umrechnung |
| `player/ForcedTextRules.kt` | Wann erzwungene Untertitel von selbst starten. Reines Kotlin |
| `player/PendingSeek.kt` | Merkt sich Sprünge, während die Sprungstellen gesucht werden. Reines Kotlin |
| `player/FileInspector.kt` | Echtes Format und Aufbau einer Datei für die technischen Angaben. Reines Kotlin |
| `player/IndexedExtractors.kt`, `SeekIndexCache.kt` | Reichen die Sprungstellen an Media3 weiter |
| `player/FileSource.kt` | Liest Videodateien stückweise für diese Kotlin-Klassen |
| `player/MicrophoneWatcher.kt` | Hält an, solange eine App das Mikrofon benutzt. `RecordingPause` darin ist reines Kotlin |
| `skip/SkipModels.kt` | Datentypen und Regeln zum Überspringen (`SkipRules`). Reines Kotlin |
| `skip/Chapters.kt` | Kapitel aus MKV und MP4, erkennt ihre Namen. Reines Kotlin |
| `skip/AudioPrint.kt`, `SkipFinder.kt` | Tonabdruck und Vergleich zweier Folgen. Reines Kotlin |
| `skip/PictureCredits.kt` | Abspann am Bild erkennen. Reines Kotlin |
| `skip/AudioPrintReader.kt`, `AudioPrintFiles.kt` | Ton einer Datei lesen, Abdrücke im Cache ablegen |
| `skip/SkipPlan.kt` | Welche Folgen wann untersucht werden und wie lange ein Ergebnis gilt. Reines Kotlin |
| `skip/SkipJobService.kt` | Untersucht am Ladegerät alle Serien |
| `skip/SkipRepository.kt` | Reihenfolge der Suche, Marken von Hand |
| `ui/` | Bildschirme in Compose. `Navigation.kt` hält einen einfachen Stapel von Routen |

Der Datenfluss geht in eine Richtung: Dateien im internen Speicher, dann `StateFlow` im Container, dann Compose.

## Regeln

- Kein Room, KSP, Dagger oder Hilt. Neue Bibliotheken nur, wenn es ohne wirklich nicht geht.
- Keine Werbung, keine Statistik, keine Absturzmeldungen an Dritte.
- An TMDB gehen nur Titel, Jahr und TMDB-Nummern, nie Dateinamen oder Pfade. Adressen nicht protokollieren, sie können den
  Schlüssel enthalten. Der Schlüssel steht nie im Code.
- Signaturschlüssel, `.env` und Ähnliches nie ins Repo.
- Alle sichtbaren Texte auf Deutsch in `strings.xml`. Bedienelemente brauchen eine Beschreibung für Vorleseprogramme.
- Eigene Gestaltung mit Bernstein auf fast schwarzem Grund. Nichts von bestehenden Streaming-Diensten übernehmen.
- Wer Regeln im `FilenameParser` ändert, erhöht dort `VERSION` und ergänzt Tests. In Tests nur erfundene oder allgemeine Titel.
- Der Fortschritt hängt an Dateiname und Größe (`VideoFile.progressKey`) und wird beim Verschwinden einer Datei nicht gelöscht.
- Lässt sich eine Datei nicht springen, darf eine frühere Stelle den gespeicherten Stand nicht ersetzen
  (`WatchLogic.keepsSavedPosition`).
- Wer die Suche bei TMDB verbessert, erhöht `FetchRules.SEARCH_VERSION`. Dann werden erfolglose Suchen sofort wiederholt.
- Die App lädt keine Videos aus dem Internet und bindet keine Webseiten an. Auch Texte und README nennen keine Bezugsquellen.
- Eine geschätzte Dauer darf nie zu kurz sein, sonst gilt ein Film zu früh als gesehen. Im Zweifel bleibt sie unbekannt.
- Steht in einer MP4-Datei eine Tabelle (`sidx`) vor jedem Stück, meldet Media3 eine springbare, aber viel zu kurze SeekMap.
  Mit eigenem Index ersetzt `IndexedExtractorsFactory` bei MP4 deshalb jede gemeldete SeekMap, bei MKV, TS und FLV nur
  nicht springbare.
- Wer einen der Indexer ändert, erhöht `SeekIndexFiles.VERSION`. Sonst gelten alte Ergebnisse aus dem Cache-Ordner weiter.
- `PlayerActivity` gibt es nur einmal (`singleTask`). Ein neuer Titel kommt über `onNewIntent`, sonst liefen neben dem kleinen
  Fenster zwei Player. Beim Wechsel ins kleine Fenster darf sie nicht neu entstehen, siehe `configChanges` im Manifest.
- Das kleine Fenster erscheint von selbst nur, wenn etwas läuft oder gleich läuft (`PipRules.mayEnter`). Alle Aufrufe an Android
  dafür gehen über `PictureInPicture`, das Fehler abfängt.
- Die Helligkeit im Player gilt nur für sein Fenster (`screenBrightness`), nie für das Handy. Im kleinen Fenster wird sie
  zurückgenommen, sonst bliebe das ganze Handy so.
- Beim Sperren gibt `PlayerSession.onStop` den Player frei und merkt sich Datei, Stelle, Pause oder Wiedergabe, Spurwahl und „ohne
  Ton“. Nach dem Entsperren gilt das, nicht der gespeicherte Stand: Der ist kurz vor Schluss 0 und in den ersten zehn Sekunden
  noch der alte. Gelöscht wird es erst bei `STATE_READY`.
- Media3 wählt erzwungene Untertitel nur passend zur Sprache der Tonspur. Nennt die keine, wählt `PlayerSession` sie nach
  `ForcedTextRules`. „Aus“ und jede Wahl von Hand gehen vor.
- Die Kennung einer Serie enthält das Jahr. Kommt eines dazu, übernimmt `FetchRules.adoptEntries` die alten Angaben.
- `JsonStore` überschreibt nie eine Datei, die sich nicht lesen ließ. Sie wird vorher umbenannt.
- Meldet der Player eine Datei beim ersten `STATE_READY` als nicht springbar, baut `PlayerSession` über `SeekIndexCache.force` einen
  Index, der vorhandene Tabellen nicht beachtet, und öffnet die Datei damit neu. Höchstens einmal je geöffneter Datei. Die Meldung
  „lässt kein Springen zu“ kommt erst, wenn auch das gescheitert ist.
- `DefaultExtractorsFactory` nie direkt erzeugen, sondern über `defaultExtractors()`. Dort steht die größere Suchweite für TS.
- Beim Überspringen gilt: von Hand vor Kapitel vor Ton vor Bild. Im Zweifel kein Knopf: Wer zu weit springt, verpasst etwas.
  Deshalb enden gefundene Stellen absichtlich etwas zu früh.
- Wer `AudioPrinter` ändert, erhöht `AudioPrintFiles.VERSION`. Alte und neue Abdrücke passen nicht zueinander.
- Der Vergleich läuft nie zweimal zugleich und im Voraus mit niedriger Priorität, nur für die laufende Folge etwas schneller. Der
  Rückblick beginnt sofort, deshalb arbeitet die App voraus: beim Schauen, beim Öffnen der App und am Ladegerät. Sucht ein Player,
  macht die Vorarbeit Platz (`SkipRepository.searching`).
- Wer die Erkennung verbessert, erhöht `SkipPlan.VERSION`. Sonst bleiben die dauerhaft gespeicherten alten Ergebnisse.
- Gelöschte Folgen behalten ihren Tonabdruck (`SoundTrace`), ihr Ergebnis und ihren Fortschritt. So klappen Rückblick und
  Weiterschauen auch danach.
- Gelöscht wird nur nach einer Rückfrage und nur, was angehakt ist. Als gelöscht gilt eine Datei erst, wenn Android sie nicht mehr
  kennt. Fehlt die Karte, ist nichts gelöscht.
- Ältere Fassungen durften Ordner nur lesen. Vor dem ersten Löschen holt `DeleteDialog` deshalb das Schreibrecht für genau diesen
  Ordner nach.
- Nach einer Aufnahme geht es nur weiter, wenn die App selbst angehalten hat (`RecordingPause`). Anrufe regelt der Audiofokus.
- Die technischen Angaben im Player enthalten nie Dateiname, Pfad, Titel oder Spurnamen und werden nicht gesendet.
- Die Startseite zeigt nur Weiterschauen, Serien und Filme. Genres werden nirgends angezeigt und nicht gespeichert.
- `removeLast()`, `removeFirst()` und `reversed()` auf veränderbaren Listen meiden. Sie stürzen auf älteren Android-Versionen ab.
