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

Der Gerätetest (`.github/workflows/geraetetest.yml`, Skripte in `geraetetest/`) läuft nur auf Knopfdruck unter Actions, dauert
etwa 15 bis 20 Minuten und benutzt selbst erzeugte Testvideos.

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
| `data/FetchRules.kt` | Wann bei TMDB nachgeladen wird. Reines Kotlin |
| `data/FrameStore.kt` | Standbilder und Dauer aus der Videodatei über `MediaMetadataRetriever` |
| `player/` | `PlayerSession` steuert den ExoPlayer, `PlayerScreen` zeigt die Bedienung |
| `player/MatroskaIndexer.kt` | Sprungstellen für MKV ohne Cues. Reines Kotlin |
| `player/IndexedExtractors.kt`, `SeekIndexCache.kt` | Reichen diese Sprungstellen an Media3 weiter |
| `player/Mp4DurationReader.kt` | Dauer von MP4-Dateien in Stücken. Reines Kotlin |
| `player/FileSource.kt` | Liest Videodateien stückweise für die beiden Kotlin-Klassen |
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
- `removeLast()`, `removeFirst()` und `reversed()` auf veränderbaren Listen meiden. Sie stürzen auf älteren Android-Versionen ab.
