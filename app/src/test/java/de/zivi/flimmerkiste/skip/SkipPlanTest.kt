package de.zivi.flimmerkiste.skip

import de.zivi.flimmerkiste.data.CatalogBuilder
import de.zivi.flimmerkiste.data.MediaTitle
import de.zivi.flimmerkiste.data.Progress
import de.zivi.flimmerkiste.data.VideoFile
import de.zivi.flimmerkiste.parse.FilenameParser
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class SkipPlanTest {
    private val parser = FilenameParser(maxYear = 2027)
    private fun file(name: String) = VideoFile(name, "content://test/$name", "content://test", name, size = 1000, parsed = parser.parse(name))
    private fun titles(vararg names: String): List<MediaTitle> = CatalogBuilder.build(names.map(::file))
    private val series = titles("Winterlicht S01E01.mkv", "Winterlicht S01E02.mkv", "Winterlicht S01E03.mkv", "Winterlicht S02E01.mkv").single()

    @Test
    fun `gelöschte Folgen helfen weiter beim Vergleich`() {
        val traces = SkipPlan.remember(emptyList(), SkipPlan.sources(series, emptyList()))
        val rest = titles("Winterlicht S01E03.mkv", "Winterlicht S02E01.mkv").single()
        val sources = SkipPlan.sources(rest, traces)
        assertEquals(listOf(1, 2, 3, 1), sources.map { it.number })
        assertEquals(listOf(true, true, false, false), sources.map { it.file == null })
        assertEquals(listOf(2, 1), SkipPlan.earlier(sources, rest.episodes[0]).map { it.number })
        assertEquals(listOf(3, 2, 1), SkipPlan.earlier(sources, rest.episodes[1]).map { it.number })
    }

    @Test
    fun `eine neue Fassung ersetzt die alte Spur`() {
        val old = listOf(SoundTrace(1, 2, key = "alt"))
        val own = SkipPlan.sources(series, old)
        assertTrue(own.none { it.key == "alt" })
        assertTrue(SkipPlan.remember(old, own).none { it.key == "alt" })
    }

    @Test
    fun `Nachbarn kommen aus derselben Staffel`() {
        val sources = SkipPlan.sources(series, emptyList())
        assertEquals(listOf(1, 3), SkipPlan.neighbors(sources, series.episodes[1]).map { it.number })
        assertTrue(SkipPlan.neighbors(sources, series.episodes[3]).isEmpty())
    }

    @Test
    fun `Ergebnis gilt nach dem Löschen weiter und wird bei neuen Folgen erneuert`() {
        val stored = StoredSkips(SkipPlan.VERSION, SkipPlan.basis(2, 1, 0))
        assertTrue(SkipPlan.isCurrent(stored, SkipPlan.basis(0, 0, 0)))
        assertTrue(SkipPlan.isCurrent(stored, SkipPlan.basis(9, 1, 0)))
        assertFalse(SkipPlan.isCurrent(stored, SkipPlan.basis(2, 2, 0)))
        assertFalse(SkipPlan.isCurrent(stored, SkipPlan.basis(2, 1, 77)))
        assertFalse(SkipPlan.isCurrent(stored.copy(version = SkipPlan.VERSION - 1), stored.basis))
        assertFalse(SkipPlan.isCurrent(null, stored.basis))
    }

    @Test
    fun `arbeitet über das Staffelende hinaus voraus`() {
        assertEquals(listOf(3, 1), SkipPlan.upcoming(series, series.episodes[1].file).map { it.number })
        assertEquals(listOf(2), SkipPlan.upcoming(series, series.episodes[0].file, 1).map { it.number })
        assertTrue(SkipPlan.upcoming(series, series.episodes[3].file).isEmpty())
    }

    @Test
    fun `vorbereitet wird die Folge, die dran ist, und die danach`() {
        val all = titles("Winterlicht S01E01.mkv", "Winterlicht S01E02.mkv", "Winterlicht S01E03.mkv", "Talfahrt S01E01.mkv", "Talfahrt S01E02.mkv", "Seegang (2015).mkv")
        val first = all.first { it.name == "Winterlicht" }.episodes[0].file
        val progress = mapOf(first.progressKey to Progress(watched = true, updatedAt = 5))
        assertEquals(listOf("Winterlicht 2", "Winterlicht 3"), SkipPlan.beforeWatching(all, progress, 5).map { (t, e) -> "${t.name} ${e.number}" })
        val everything = SkipPlan.everything(all, progress).map { (t, e) -> "${t.name} ${e.number}" }
        assertEquals(listOf("Winterlicht 2", "Winterlicht 3", "Winterlicht 1", "Talfahrt 1", "Talfahrt 2"), everything)
    }
}
