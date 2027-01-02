package de.zivi.flimmerkiste.data

import de.zivi.flimmerkiste.parse.FilenameParser
import java.util.concurrent.TimeUnit
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

private val parser = FilenameParser(maxYear = 2027)

private fun file(name: String, size: Long = 1000) = VideoFile(
    id = name,
    uri = "content://test/$name",
    tree = "content://test",
    name = name,
    size = size,
    parsed = parser.parse(name),
)

private fun title(vararg names: String): MediaTitle = CatalogBuilder.build(names.map { file(it) }).single()

class FetchRulesTest {
    private val now = TimeUnit.DAYS.toMillis(1000)
    private val hour = TimeUnit.HOURS.toMillis(1)
    private val series = title("Winterlicht S01E01.mkv", "Winterlicht S02E01.mkv")
    private val movie = title("Talfahrt (2015).mkv")

    private fun known(age: Long, vararg seasons: Pair<Int, List<Int>>) = Metadata(
        tmdbId = 1,
        fetchedAt = now - age,
        seasons = seasons.associate { (season, numbers) -> season to numbers.map { EpisodeInfo(it) } },
    )

    @Test
    fun unknownTitleIsFetched() = assertTrue(FetchRules.needsFetch(movie, null, now))

    @Test
    fun missingSeasonIsFetchedAtOnce() =
        assertTrue(FetchRules.needsFetch(series, known(hour, 1 to listOf(1)), now))

    @Test
    fun seasonUnknownToTmdbIsNotAskedAgainAtOnce() =
        assertFalse(FetchRules.needsFetch(series, known(hour, 1 to listOf(1), 2 to emptyList()), now))

    @Test
    fun missingEpisodeWaitsOneDay() {
        val seasons = arrayOf(1 to listOf(1), 2 to listOf(7))
        assertFalse(FetchRules.needsFetch(series, known(23 * hour, *seasons), now))
        assertTrue(FetchRules.needsFetch(series, known(25 * hour, *seasons), now))
    }

    @Test
    fun completeTitlesStayQuiet() {
        assertFalse(FetchRules.needsFetch(series, known(999 * hour, 1 to listOf(1), 2 to listOf(1)), now))
        assertFalse(FetchRules.needsFetch(movie, known(999 * hour), now))
    }

    @Test
    fun seriesKeepsItsMatchWhenAYearAppears() {
        val before = title("Winterlicht S01E01.mkv")
        val after = title("Winterlicht S01E01.mkv", "Winterlicht (2019) S01E02.mkv")
        val chosen = Metadata(tmdbId = 7, manual = true)
        val adopted = FetchRules.adoptEntries(mapOf(before.id to chosen), listOf(after))
        assertEquals(chosen, adopted[after.id])

        val own = mapOf(before.id to chosen, after.id to Metadata(tmdbId = 8))
        assertEquals(own, FetchRules.adoptEntries(own, listOf(after)))
    }

    @Test
    fun missesAndEntriesStillInUseAreNotAdopted() {
        val before = title("Winterlicht S01E01.mkv")
        val after = title("Winterlicht (2019) S01E02.mkv")
        val miss = mapOf(before.id to Metadata(fetchedAt = 1))
        assertEquals(miss, FetchRules.adoptEntries(miss, listOf(after)))
        val used = mapOf(before.id to Metadata(tmdbId = 7))
        assertEquals(used, FetchRules.adoptEntries(used, listOf(before, after)))
    }

    @Test
    fun missesAreRetriedLaterOrAfterBetterRules() {
        val miss = Metadata(fetchedAt = now - hour, searchVersion = FetchRules.SEARCH_VERSION)
        assertFalse(FetchRules.needsFetch(movie, miss, now))
        assertTrue(FetchRules.needsFetch(movie, miss.copy(searchVersion = 0), now))
        assertTrue(FetchRules.needsFetch(movie, miss.copy(fetchedAt = now - TimeUnit.DAYS.toMillis(15)), now))
        assertFalse(FetchRules.needsFetch(movie, miss.copy(searchVersion = 0, manual = true), now))
    }
}

class CopyCheckTest {
    private val now = 10_000_000L

    @Test
    fun oldFileAppearsAtOnce() {
        assertNull(CopyCheck.check(size = 5, modified = 1, knownSize = null, pending = null, now = now))
    }

    @Test
    fun freshFileAppearsWhenItStopsGrowing() {
        val first = CopyCheck.check(5, now, null, null, now)
        assertNotNull(first)
        val second = CopyCheck.check(9, now + 20_000, null, first, now + 20_000)
        assertEquals(CopyCheck.Pending(9, now + 20_000, now + 20_000), second)
        assertNull(CopyCheck.check(9, now + 20_000, null, second, now + 40_000))
    }

    @Test
    fun twoQuickScansAreNotEnough() {
        val first = CopyCheck.check(5, now, null, null, now)
        assertEquals(first, CopyCheck.check(5, now, null, first, now + 1_000))
    }

    @Test
    fun knownFileStaysUnlessItsSizeChanges() {
        assertNull(CopyCheck.check(5, now, 5, null, now))
        assertNotNull(CopyCheck.check(6, 1, 5, null, now))
    }

    @Test
    fun recognizesPartialNames() {
        assertTrue(CopyCheck.hasPartialName("Talfahrt.tmp.mp4", emptySet()))
        assertTrue(CopyCheck.hasPartialName("Talfahrt.mp4", setOf("talfahrt.mp4", "talfahrt.mp4.part")))
        assertFalse(CopyCheck.hasPartialName("Talfahrt.mp4", setOf("talfahrt.mp4", "nebel.mp4.part")))
        assertFalse(CopyCheck.hasPartialName("Der.letzte.Part.mkv", emptySet()))
    }

    @Test
    fun recognizesRunningDownloads() {
        val extensions = FilenameParser.VIDEO_EXTENSIONS
        assertTrue(CopyCheck.isPartialVideo("Talfahrt.MP4.part", extensions))
        assertFalse(CopyCheck.isPartialVideo("Talfahrt.mp4", extensions))
        assertFalse(CopyCheck.isPartialVideo("Brief.pdf.part", extensions))
        assertTrue(CopyCheck.isStillGrowing(modified = now - 60_000, now = now))
        // Ein vergessener Rest darf die App nicht dauernd beschäftigen.
        assertFalse(CopyCheck.isStillGrowing(modified = now - 3_600_000, now = now))
        assertFalse(CopyCheck.isStillGrowing(modified = 0, now = now))
    }
}

class SavedPositionTest {
    @Test
    fun unseekableFileKeepsLaterPosition() {
        assertTrue(WatchLogic.keepsSavedPosition(canSeek = false, savedMs = 600_000, positionMs = 30_000))
        assertFalse(WatchLogic.keepsSavedPosition(canSeek = false, savedMs = 600_000, positionMs = 600_001))
    }

    @Test
    fun startingOverOrSeekableFilesSaveAsUsual() {
        assertFalse(WatchLogic.keepsSavedPosition(canSeek = false, savedMs = 0, positionMs = 30_000))
        assertFalse(WatchLogic.keepsSavedPosition(canSeek = true, savedMs = 600_000, positionMs = 30_000))
    }

    /** Was nach dem Entsperren gilt, wenn vorher [positionMs] erreicht und [saved] gespeichert war. */
    private fun afterUnlock(saved: Progress, positionMs: Long, canSeek: Boolean = true): Long {
        val stored = WatchLogic.advance(saved, positionMs, 600_000, at = saved.updatedAt + 1)
        val remembered = WatchLogic.positionToRemember(canSeek, saved.positionMs, positionMs)
        return WatchLogic.positionToOpen(remembered, startOver = false, savedMs = stored?.positionMs)
    }

    @Test
    fun unlockingContinuesAtTheSamePlace() {
        val saved = Progress(300_000, 600_000, updatedAt = 1)
        assertEquals(400_000L, afterUnlock(saved, 400_000))
        // Kurz vor Schluss ist "gesehen" mit Stelle 0 gespeichert.
        assertEquals(590_000L, afterUnlock(saved, 590_000))
        // Nach "Von vorn" ist in den ersten Sekunden noch der alte Stand gespeichert.
        assertEquals(5_000L, afterUnlock(saved, 5_000))
        // Ohne Springen beginnt die Datei vorn. Dann zählt weiter die Stelle, die noch nicht erreicht ist.
        assertEquals(300_000L, afterUnlock(saved, 5_000, canSeek = false))
    }

    @Test
    fun openingWithoutMemoryUsesTheSavedPosition() {
        assertEquals(300_000L, WatchLogic.positionToOpen(null, startOver = false, savedMs = 300_000))
        assertEquals(0L, WatchLogic.positionToOpen(null, startOver = true, savedMs = 300_000))
        assertEquals(0L, WatchLogic.positionToOpen(null, startOver = false, savedMs = null))
    }

    @Test
    fun progressSurvivesNewTitleRules() {
        val old = file("Talfahrt-zum-See-2015.mkv")
        val new = old.copy(parsed = old.parsed.copy(title = "Ganz anders", year = null))
        assertEquals(old.progressKey, new.progressKey)
    }
}

class HomeHeroTest {
    private val views = CatalogBuilder.build(
        listOf(
            file("Winterlicht S01E01.mkv"),
            file("Winterlicht S01E02.mkv"),
            file("Talfahrt (2015).mkv"),
            file("Nachtzug (2010).mkv"),
        ),
    ).map { TitleView(it, null) }

    private fun started(at: Long) = Progress(60_000, 600_000, updatedAt = at)
    private fun home(vararg progress: Pair<String, Progress>) =
        HomeBuilder.build(views, progress.associate { (name, state) -> file(name).progressKey to state }, day = 0)

    @Test
    fun latestTitleIsShownOnTopAndNotTwice() {
        val home = home("Talfahrt (2015).mkv" to started(1), "Winterlicht S01E01.mkv" to started(2))
        assertEquals("Winterlicht", home.hero?.view?.name)
        assertEquals("Winterlicht S01E01.mkv", home.hero?.target?.file?.name)
        assertEquals(started(2), home.hero?.progress)
        val row = home.rows.single { it.kind == RowKind.CONTINUE }
        assertEquals(listOf("Talfahrt"), row.cards.map { it.view.name })
    }

    @Test
    fun rowDisappearsWhenNothingElseIsLeft() {
        val home = home("Talfahrt (2015).mkv" to started(1))
        assertEquals("Talfahrt", home.hero?.view?.name)
        assertNull(home.hero?.target?.episode)
        assertTrue(home.rows.none { it.kind == RowKind.CONTINUE })
    }

    @Test
    fun watchedEpisodeOffersTheNextOne() {
        val watched = Progress(durationMs = 600_000, watched = true, updatedAt = 3)
        val home = home("Winterlicht S01E01.mkv" to watched)
        assertEquals(2, home.hero?.target?.episode?.number)
        assertNull(home.hero?.progress)
    }

    @Test
    fun withoutHistoryATitleIsPresented() {
        val home = home()
        assertNotNull(home.hero)
        assertNull(home.hero?.target)
    }
}

class ShortenedMatchTest {
    private fun hit(id: Int, title: String, year: Int? = null) =
        TmdbHit(id = id, title = title, releaseDate = year?.let { "$it-01-01" })

    private fun pick(name: String, year: Int?, vararg hits: TmdbHit) =
        MatchPicker.pickShortened(hits.toList(), name, MatchPicker.shortened(name)!!, year)?.id

    @Test
    fun cutsAfterLastDash() {
        assertEquals("Nebel - Teil 1", MatchPicker.shortened("Nebel - Teil 1 - Der Film"))
        assertNull(MatchPicker.shortened("Nord-Wind"))
        assertNull(MatchPicker.shortened("Nebel"))
    }

    @Test
    fun acceptsHitThatFitsTheFullTitle() {
        assertEquals(1, pick("Wilde Hasen 3 - Der Film", null, hit(1, "Wilde Hasen 3")))
    }

    @Test
    fun rejectsOtherPartsAndUnrelatedTitles() {
        assertNull(pick("Wilde Hasen 3 - Der Film", null, hit(1, "Wilde Hasen 2"), hit(2, "Wilde Hasen")))
        assertNull(pick("Nebel - Der lange Anfang", null, hit(1, "Nebel")))
    }

    @Test
    fun shortTitleCountsWithMatchingYear() {
        assertEquals(1, pick("Nebel - Der lange Anfang", 2011, hit(1, "Nebel", 2011)))
        assertNull(pick("Nebel - Der lange Anfang", 2011, hit(1, "Nebel", 1999)))
    }
}

class DeleteRulesTest {
    private val names = (1..5).map { "Winterlicht S01E0$it.mkv" }
    private val series = title(*names.toTypedArray())
    private val seen = Progress(watched = true, updatedAt = 50)
    private val files = series.episodes.map { it.file }
    private fun ids(vararg places: Int) = places.map { files[it - 1].id }.toSet()

    @Test
    fun watchedFilesAndSize() {
        val progress = mapOf(files[0].progressKey to seen, files[2].progressKey to seen, files[3].progressKey to Progress(9, 90))
        assertEquals(ids(1, 3), DeleteRules.watched(files, progress))
        assertEquals(2000L, DeleteRules.totalSize(DeleteRules.chosen(files, ids(1, 3) + "weg")))
        assertEquals(ids(1), DeleteRules.toggle(ids(1, 3), files[2].id))
    }

    @Test
    fun accessIsAskedOncePerFolder() {
        val other = files[1].copy(tree = "content://karte")
        assertEquals(listOf("content://karte"), DeleteRules.missingAccess(listOf(files[0], other, other)) { it == "content://test" })
    }

    @Test
    fun startedEpisodeStaysAfterDeletingTheOnesBefore() {
        val progress = files.take(3).associate { it.progressKey to seen } + (files[3].progressKey to Progress(900, 9000, updatedAt = 60))
        assertNull(DeleteRules.handOver(series, ids(1, 2, 3), progress))
        val rest = title(names[3], names[4])
        assertEquals(files[3].id, WatchLogic.continueTarget(rest, progress)?.file?.id)
    }

    @Test
    fun nextEpisodeStaysInContinueRowWhenAllWatchedOnesAreDeleted() {
        val progress = files.take(3).associate { it.progressKey to seen }
        val rest = title(names[3], names[4])
        assertNull(WatchLogic.continueTarget(rest, progress))
        val entry = DeleteRules.handOver(series, ids(1, 2, 3), progress)!!
        val after = progress + entry
        assertEquals(files[3].id, WatchLogic.continueTarget(rest, after)?.file?.id)
        assertEquals(50L, WatchLogic.lastActivity(rest, after))
        assertFalse(after.getValue(files[3].progressKey).isStarted)
        // Nach dem Ansehen geht es ganz normal weiter.
        val done = after + (files[3].progressKey to Progress(watched = true, updatedAt = 70))
        assertEquals(files[4].id, WatchLogic.continueTarget(rest, done)?.file?.id)
    }

    @Test
    fun nothingToHandOverWhenTheNextOneIsDeletedToo() =
        assertNull(DeleteRules.handOver(series, ids(4), files.take(3).associate { it.progressKey to seen }))
}
