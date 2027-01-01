package de.zivi.flimmerkiste.data

import de.zivi.flimmerkiste.parse.FilenameParser
import java.io.File
import kotlinx.coroutines.async
import kotlinx.coroutines.awaitAll
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.runBlocking
import kotlinx.serialization.builtins.MapSerializer
import kotlinx.serialization.builtins.serializer
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder

private val parser = FilenameParser(maxYear = 2027)

private fun video(name: String, vararg folders: String, addedAt: Long = 0) = VideoFile(
    id = (folders.toList() + name).joinToString("/"),
    uri = "content://test/$name",
    tree = "content://test",
    name = name,
    folders = folders.toList(),
    size = 1000,
    addedAt = addedAt,
    parsed = parser.parse(name, folders.toList()),
)

class CatalogBuilderTest {
    @Test
    fun groupsEpisodesOfOneSeries() {
        val titles = CatalogBuilder.build(
            listOf(
                video("Winterlicht S02E01.mkv"),
                video("winterlicht.s01e02.mkv"),
                video("Winterlicht S01E01.mkv"),
                video("Winterlicht S00E01.mkv"),
                video("Talfahrt (2015).mkv"),
            ),
        )
        assertEquals(2, titles.size)
        val series = titles.single { it.kind == TitleKind.SERIES }
        assertEquals("Winterlicht", series.name)
        assertEquals(listOf(1 to 1, 1 to 2, 2 to 1, 0 to 1), series.episodes.map { it.season to it.number })
    }

    @Test
    fun mergesSeriesWhenYearIsPartlyMissing() {
        val titles = CatalogBuilder.build(
            listOf(video("Winterlicht (2019) S01E01.mkv"), video("Winterlicht S01E02.mkv")),
        )
        assertEquals(1, titles.size)
        assertEquals(2019, titles.single().year)
    }

    @Test
    fun keepsSeriesWithDifferentYearsApart() {
        val titles = CatalogBuilder.build(
            listOf(video("Winterlicht (1980) S01E01.mkv"), video("Winterlicht (2019) S01E01.mkv")),
        )
        assertEquals(2, titles.size)
    }

    @Test
    fun severalVersionsOfOneMovieBecomeOneTitle() {
        val titles = CatalogBuilder.build(
            listOf(video("Talfahrt (2015) 720p.mkv"), video("Talfahrt.2015.1080p.mkv")),
        )
        assertEquals(1, titles.size)
        assertEquals(2, titles.single().movieFiles.size)
    }
}

class WatchLogicTest {
    private val series = CatalogBuilder.build(
        listOf(
            video("Winterlicht S01E01.mkv"),
            video("Winterlicht S01E02E03.mkv"),
            video("Winterlicht S02E01.mkv"),
            video("Winterlicht S00E01.mkv"),
        ),
    ).single()
    private val files = series.episodes.map { it.file }

    private fun started(at: Long) = Progress(positionMs = 60_000, durationMs = 600_000, updatedAt = at)
    private fun watched(at: Long) = Progress(durationMs = 600_000, watched = true, updatedAt = at)

    @Test
    fun positionIsKept() {
        val result = WatchLogic.advance(null, 60_000, 600_000, 5)
        assertEquals(started(5), result)
    }

    @Test
    fun ninetyFivePercentCountsAsWatched() {
        val result = WatchLogic.advance(started(1), 570_000, 600_000, 5)
        assertEquals(watched(5), result)
    }

    @Test
    fun shortVisitChangesNothing() {
        assertNull(WatchLogic.advance(null, 3_000, 600_000, 5))
        assertEquals(started(1), WatchLogic.advance(started(1), 3_000, 600_000, 5))
    }

    @Test
    fun lateReportsAreIgnored() {
        assertEquals(watched(9), WatchLogic.advance(watched(9), 60_000, 600_000, 5))
    }

    @Test
    fun nextEpisodeCrossesSeasons() {
        assertEquals(files[1], WatchLogic.nextEpisode(series, files[0])?.file)
        assertEquals(files[2], WatchLogic.nextEpisode(series, files[1])?.file)
        assertNull(WatchLogic.nextEpisode(series, files[2]))
        assertNull(WatchLogic.nextEpisode(series, files[3]))
    }

    @Test
    fun continueShowsStartedEpisode() {
        val progress = mapOf(files[0].progressKey to watched(1), files[1].progressKey to started(2))
        assertEquals(files[1], WatchLogic.continueTarget(series, progress)?.file)
    }

    @Test
    fun continueMovesToNextSeason() {
        val progress = mapOf(files[0].progressKey to watched(1), files[1].progressKey to watched(2))
        assertEquals(files[2], WatchLogic.continueTarget(series, progress)?.file)
    }

    @Test
    fun wholeSeasonMarkedAtOnceContinuesAfterIt() {
        val progress = mapOf(files[0].progressKey to watched(7), files[1].progressKey to watched(7))
        assertEquals(files[2], WatchLogic.continueTarget(series, progress)?.file)
    }

    @Test
    fun finishedSeriesDisappears() {
        val progress = files.associate { it.progressKey to watched(1) }
        assertNull(WatchLogic.continueTarget(series, progress))
        assertEquals(files[0], WatchLogic.playTarget(series, progress)?.file)
    }

    @Test
    fun newSeriesStartsWithFirstEpisode() {
        assertNull(WatchLogic.continueTarget(series, emptyMap()))
        assertEquals(files[0], WatchLogic.playTarget(series, emptyMap())?.file)
    }
}

class HomeBuilderTest {
    private val views = CatalogBuilder.build(
        listOf(
            video("Talfahrt (2015).mkv", addedAt = 1),
            video("Ärger am See (2016).mkv", addedAt = 3),
            video("Winterlicht S01E01.mkv", addedAt = 2),
        ),
    ).map { TitleView(it, Metadata(tmdbId = 1)) }

    @Test
    fun rowsAppearInOrder() {
        // Der erste Titel steht groß oben, erst der zweite braucht die Reihe.
        val movies = views.filter { it.kind == TitleKind.MOVIE }.map { it.title.movieFiles.first() }
        val progress = movies.associate { it.progressKey to Progress(60_000, 600_000, updatedAt = 1) }
        val home = HomeBuilder.build(views, progress, day = 0)
        assertEquals(listOf(RowKind.CONTINUE, RowKind.SERIES, RowKind.MOVIES), home.rows.map { it.kind })
        assertEquals(listOf("Ärger am See", "Talfahrt"), home.rows.last().cards.map { it.view.name })
    }

    @Test
    fun newestTitleIsPresentedOnTop() {
        // Ohne Bilder von TMDB gibt es keine Auswahl, aus der täglich gewechselt wird.
        assertEquals("Ärger am See", HomeBuilder.build(views, emptyMap(), day = 0).hero?.view?.name)
    }

    @Test
    fun emptyLibraryHasNoRows() {
        assertEquals(HomeState(null, emptyList()), HomeBuilder.build(emptyList(), emptyMap(), day = 0))
    }

    @Test
    fun searchIgnoresUmlautsAndMatchesWordStarts() {
        assertEquals(listOf("Ärger am See"), SearchEngine.search(views, "aerger").map { it.name })
        assertEquals(listOf("Ärger am See"), SearchEngine.search(views, "see är").map { it.name })
        assertEquals(emptyList<String>(), SearchEngine.search(views, "rger").map { it.name })
        assertEquals(emptyList<String>(), SearchEngine.search(views, " ").map { it.name })
    }
}

class SubtitleMatcherTest {
    @Test
    fun longestVideoNameWins() {
        val result = SubtitleMatcher.assign(
            listOf("Haus.mkv", "Haus 2.mkv"),
            listOf("Haus.srt", "Haus.de.srt", "Haus 2.en.srt", "Garten.srt"),
        )
        assertEquals(
            mapOf("Haus.srt" to "Haus.mkv", "Haus.de.srt" to "Haus.mkv", "Haus 2.en.srt" to "Haus 2.mkv"),
            result,
        )
    }

    @Test
    fun readsLanguageAndForced() {
        assertEquals(SubtitleMatcher.Info("de", true), SubtitleMatcher.describe("Haus.mkv", "Haus.ger.forced.srt"))
        assertEquals(SubtitleMatcher.Info(null, false), SubtitleMatcher.describe("Haus.mkv", "Haus.srt"))
    }
}

class MatchPickerTest {
    private val old = TmdbHit(id = 1, title = "Talfahrt", releaseDate = "1980-01-01")
    private val new = TmdbHit(id = 2, title = "Talfahrt", releaseDate = "2015-05-05")
    private val other = TmdbHit(id = 3, title = "Ganz etwas anderes", releaseDate = "2001-01-01")

    @Test
    fun yearDecides() {
        assertEquals(2, MatchPicker.pick(listOf(old, new), "Talfahrt", 2015)?.id)
        assertEquals(1, MatchPicker.pick(listOf(old, new), "Talfahrt", 1980)?.id)
    }

    @Test
    fun firstHitWinsWithoutYear() {
        assertEquals(1, MatchPicker.pick(listOf(old, new), "Talfahrt", null)?.id)
    }

    @Test
    fun unrelatedHitIsRejected() {
        assertNull(MatchPicker.pick(listOf(other), "Talfahrt", null))
        assertNull(MatchPicker.pick(emptyList(), "Talfahrt", 2015))
    }
}

class JsonStoreTest {
    @get:Rule
    val folder = TemporaryFolder()

    private fun store(file: File) =
        JsonStore(file, MapSerializer(String.serializer(), Progress.serializer()), emptyMap())

    @Test
    fun valuesSurviveRestart() {
        runBlocking {
            val file = File(folder.root, "neu/daten.json")
            store(file).update { it + ("a" to Progress(positionMs = 5)) }
            assertEquals(mapOf("a" to Progress(positionMs = 5)), store(file).load())
        }
    }

    @Test
    fun metadataOfOlderVersionsStaysReadable() {
        runBlocking {
            val file = File(folder.root, "angaben.json")
            file.writeText("""{"a":{"tmdbId":7,"title":"Talfahrt","genres":["Drama"],"runtimeMinutes":90}}""")
            val store = JsonStore(file, MapSerializer(String.serializer(), Metadata.serializer()), emptyMap())
            assertEquals(mapOf("a" to Metadata(tmdbId = 7, title = "Talfahrt", runtimeMinutes = 90)), store.load())
        }
    }

    @Test
    fun damagedFileIsSetAside() {
        runBlocking {
            val file = File(folder.root, "daten.json")
            file.writeText("{\"a\":{\"positionMs\":")
            val store = store(file)
            assertEquals(emptyMap<String, Progress>(), store.load())
            assertTrue(File(folder.root, "daten.json.defekt").exists())
            store.update { it + ("b" to Progress(positionMs = 1)) }
            assertEquals(setOf("b"), store(file).load().keys)
        }
    }

    @Test
    fun unreadableFileIsNeverOverwritten() {
        runBlocking {
            // Ein Ordner an dieser Stelle lässt sich nicht als Datei lesen und steht für einen Lesefehler.
            val file = File(folder.root, "daten.json")
            file.mkdirs()
            File(file, "inhalt").writeText("wichtig")
            val store = store(file)
            assertEquals(emptyMap<String, Progress>(), store.load())
            store.update { it + ("b" to Progress(positionMs = 1)) }
            assertEquals("wichtig", File(folder.root, "daten.json.gesichert1/inhalt").readText())
            assertEquals(setOf("b"), store(file).load().keys)
        }
    }

    @Test
    fun parallelUpdatesAreNotLost() {
        runBlocking {
            val file = File(folder.root, "daten.json")
            val store = store(file)
            (1..50).map { number ->
                async(Dispatchers.Default) { store.update { it + ("$number" to Progress(positionMs = 1)) } }
            }.awaitAll()
            assertEquals(50, store(file).load().size)
        }
    }
}
