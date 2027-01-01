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
