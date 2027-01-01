package de.zivi.flimmerkiste.parse

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class FilenameParserTest {
    private val parser = FilenameParser(maxYear = 2027)

    private fun movie(title: String, year: Int? = null) = ParsedName(title = title, year = year)

    private fun episode(
        series: String,
        season: Int,
        episode: Int,
        end: Int? = null,
        title: String? = null,
        year: Int? = null,
    ) = ParsedName(series, year, season, episode, end, title)

    private fun check(expected: ParsedName, name: String, vararg folders: String) {
        assertEquals(name, expected, parser.parse(name, folders.toList()))
    }

    // Filme

    @Test
    fun movieWithYearInParentheses() =
        check(movie("Der letzte Leuchtturm", 2014), "Der letzte Leuchtturm (2014).mkv")

    @Test
    fun movieWithYearInSquareBrackets() =
        check(movie("Der letzte Leuchtturm", 2014), "Der letzte Leuchtturm [2014].mp4")

    @Test
    fun movieWithReleaseTags() = check(
        movie("Der letzte Leuchtturm", 2014),
        "Der.letzte.Leuchtturm.2014.German.DL.1080p.BluRay.x264-GRUPPE.mkv",
    )

    @Test
    fun movieWithTagsBeforeYear() =
        check(movie("Nebel und Stein", 2011), "Nebel.und.Stein.German.2011.AC3.DVDRip.XviD.avi")

    @Test
    fun movieWithLanguagePairBeforeYear() =
        check(movie("Nebel und Stein", 2011), "Nebel.und.Stein.German.DL.2011.1080p.WEB.H.265-GRUPPE.mkv")

    @Test
    fun movieWithoutYearButTags() =
        check(movie("Nebel und Stein"), "Nebel und Stein German 1080p x265.mkv")

    @Test
    fun movieWithBracketedTags() =
        check(movie("Nebel und Stein", 2011), "Nebel und Stein (2011) [1080p] [German DL] {GRUPPE}.mkv")

    @Test
    fun movieWithTagsAndYearInOneBracket() =
        check(movie("Nebel und Stein", 2011), "Nebel und Stein (2011, 1080p, German).mkv")

    @Test
    fun movieWithSurroundSound() =
        check(movie("Talfahrt", 2015), "Talfahrt.2015.German.DTS.5.1.1080p.mkv")

    @Test
    fun movieWithSurroundSoundAttached() =
        check(movie("Talfahrt", 2015), "Talfahrt.2015.2160p.UHD.HDR10.DDP5.1.H.265-GRUPPE.mkv")

    @Test
    fun movieWithExtendedCut() =
        check(movie("Talfahrt", 2015), "Talfahrt.Extended.Cut.2015.German.720p.mkv")

    @Test
    fun movieKeepsOrdinaryCut() =
        check(movie("Letzter Cut", 2015), "Letzter Cut (2015).mkv")

    @Test
    fun movieKeepsLanguageWordInsideTitle() =
        check(movie("Der German Walzer", 2015), "Der.German.Walzer.2015.1080p.mkv")

    @Test
    fun movieKeepsHyphen() =
        check(movie("Nord-Wind", 2002), "Nord-Wind.2002.1080p.BluRay.mkv")

    @Test
    fun plainNameWithHyphenStays() = check(movie("Nord-Wind"), "Nord-Wind.mkv")

    @Test
    fun movieWithUnderscores() =
        check(movie("Das kleine Haus", 1999), "Das_kleine_Haus_1999_German_DVDRip.avi")

    @Test
    fun movieKeepsAbbreviationDot() =
        check(movie("Dr. Muster und die Zeit", 1998), "Dr. Muster und die Zeit (1998).mkv")

    @Test
    fun movieWithNumberInTitle() = check(movie("Das kleine Haus 2"), "Das kleine Haus 2.mkv", "Filme")

    @Test
    fun movieWithResolutionInPixels() =
        check(movie("Das kleine Haus"), "Das kleine Haus 1920x1080.mp4")

    @Test
    fun lowercaseNameGetsCapitals() =
        check(movie("Das Kleine Haus", 1999), "das.kleine.haus.1999.german.mkv")

    @Test
    fun movieWithPartInParentheses() =
        check(movie("Talfahrt (Teil 2)", 2015), "Talfahrt (Teil 2) (2015).mkv")

    @Test
    fun movieWithDatabaseId() =
        check(movie("Talfahrt", 2015), "Talfahrt (2015) {tmdb-1999}.mkv")

    @Test
    fun movieWithEpisodeWordAndYear() =
        check(movie("Die Reise Episode 4", 1977), "Die Reise Episode 4 (1977).mkv")

    // Bindestriche statt Leerzeichen

    @Test
    fun hyphensAsSeparators() =
        check(movie("Nebel part two", 2011), "Nebel-part-two-2011.mp4")

    @Test
    fun hyphensAsSeparatorsWithQuality() =
        check(movie("Nebel part two", 2011), "Nebel-part-two-2011_720p.mp4")

    @Test
    fun hyphensAsSeparatorsWithPromotion() =
        check(movie("Nebel part two", 2011), "Nebel-part-two-2011-stream-online.mp4")

    @Test
    fun singleHyphenBeforeYearSeparates() = check(movie("Talfahrt", 2015), "Talfahrt-2015.mkv")

    @Test
    fun hyphensStayInOrdinaryNames() =
        check(movie("Nord-Wind und Ost-West-Fahrt", 2002), "Nord-Wind und Ost-West-Fahrt (2002).mkv")

    @Test
    fun hyphensInEpisodeNames() {
        check(episode("Winter licht", 1, 2, title = "Das Tor"), "Winter-licht-S01E02-Das-Tor.mkv")
        check(episode("Winter licht", 1, 1, end = 2), "Winter-licht-S01E01-02.mkv")
    }

    // Werbetext und Anhängsel

    @Test
    fun promotionAfterDashIsCut() {
        check(movie("Wilde Hasen 3 - Der Film"), "Wilde Hasen 3 - Der Film - Serie komplett streamen, F\u2026.mp4")
        check(movie("Wilde Hasen 3 - Der Film"), "Wilde Hasen 3 - Der Film - Serie komplett streamen, Folge 3.mp4")
    }

    @Test
    fun otherPromotionIsCut() {
        check(movie("Talfahrt"), "Talfahrt | jetzt kostenlos ansehen.mp4")
        check(movie("Talfahrt"), "Talfahrt - Ganzer Film.mp4")
        check(movie("Talfahrt", 2015), "Talfahrt (2015) - Download.mp4")
        check(movie("Talfahrt"), "Talfahrt (online anschauen).mp4")
    }

    @Test
    fun titleMadeOfPromotionWordStays() {
        check(movie("Online"), "Online.mkv")
        check(movie("Stream", 2020), "Stream (2020).mkv")
        check(movie("Download - Der Film"), "Download - Der Film.mkv")
    }

    @Test
    fun episodeBehindPromotionIsKept() {
        val parsed = parser.parse("Winterlicht - jetzt streamen - S01E02.mkv")
        assertEquals(1 to 2, parsed.season to parsed.episode)
        check(episode("Winterlicht", 1, 2), "Winterlicht - S01E02 - online ansehen.mkv")
    }

    @Test
    fun copySuffixesAreRemoved() {
        check(movie("Talfahrt", 2015), "Talfahrt (2015) (1).mkv")
        check(movie("Talfahrt"), "Talfahrt - Kopie.mkv")
        check(movie("Talfahrt"), "Talfahrt - Kopie (2).mkv")
        check(movie("Das kleine Haus"), "Das kleine Haus_720p.mp4")
        check(episode("Winterlicht", 1, 2), "Winterlicht S01E02 (1).mkv")
    }

    @Test
    fun doubleExtensionIsRemoved() {
        check(movie("Talfahrt"), "Talfahrt.mp4.mkv")
        check(movie("Talfahrt"), "Talfahrt.mp4 (1).mp4")
    }

    // Jahreszahlen im Titel

    @Test
    fun yearAsTitle() = check(movie("1917"), "1917.mkv")

    @Test
    fun yearAsTitleWithTags() = check(movie("2012"), "2012.German.1080p.BluRay.mkv")

    @Test
    fun yearAsTitleWithYear() = check(movie("1917", 2019), "1917 (2019).mkv")

    @Test
    fun yearAsTitleWithPlainYear() = check(movie("2012", 2009), "2012.2009.German.1080p.BluRay.mkv")

    @Test
    fun yearAtStartOfTitle() = check(movie("2010 Sterne"), "2010 Sterne.mkv")

    @Test
    fun yearInsideTitleWithYearInParentheses() =
        check(movie("Winter 1942 Die Front", 2015), "Winter 1942 Die Front (2015).mkv")

    @Test
    fun yearInsideTitleWithoutTags() =
        check(movie("Winter 1942 Die Front"), "Winter 1942 Die Front.mkv")

    @Test
    fun futureYearBelongsToTitle() = check(movie("Morgen 2049"), "Morgen 2049.mkv")

    @Test
    fun futureYearWithRealYear() =
        check(movie("Morgen 2049", 2017), "Morgen.2049.2017.German.DL.1080p.mkv")

    // Ordner helfen bei Filmen

    @Test
    fun genericFileUsesFolder() =
        check(movie("Nachtzug", 2010), "film.mkv", "Filme", "Nachtzug (2010)")

    @Test
    fun numberedFileUsesFolder() =
        check(movie("Nachtzug", 2010), "00001.ts", "Filme", "Nachtzug (2010)")

    @Test
    fun folderAddsYear() =
        check(movie("Nachtzug", 2010), "nachtzug.mkv", "Filme", "Nachtzug (2010)")

    @Test
    fun unrelatedFolderIsIgnored() =
        check(movie("Talfahrt"), "Talfahrt.mkv", "Filme", "Sammlung (2010)")

    @Test
    fun genericFileWithoutHelpKeepsItsName() = check(movie("Film"), "film.mkv", "Filme")

    // Serien

    @Test
    fun standardMarker() =
        check(episode("Winterlicht", 1, 2, title = "Das Tor"), "Winterlicht - S01E02 - Das Tor.mkv")

    @Test
    fun shortLowercaseMarker() = check(episode("Winterlicht", 1, 2), "winterlicht.s1e2.mkv")

    @Test
    fun crossMarker() =
        check(episode("Winterlicht", 1, 2, title = "Das Tor"), "Winterlicht 1x02 Das Tor.avi")

    @Test
    fun wordMarker() = check(episode("Winterlicht", 1, 2), "Winterlicht Staffel 1 Folge 2.mp4")

    @Test
    fun wordMarkerWithDots() = check(episode("Winterlicht", 1, 2), "Winterlicht.Staffel.1.Folge.2.mp4")

    @Test
    fun wordMarkerWithComma() =
        check(episode("Winterlicht", 3, 12, title = "Heimweg"), "Winterlicht, Staffel 3, Folge 12 - Heimweg.mp4")

    @Test
    fun reversedWordMarker() =
        check(episode("Winterlicht", 2, 5), "Winterlicht - 2. Staffel, 5. Folge.mp4")

    @Test
    fun markerInParentheses() =
        check(episode("Winterlicht", 1, 2, title = "Das Tor"), "Winterlicht (S01E02) Das Tor.mkv")

    @Test
    fun markerWithReleaseTags() = check(
        episode("Winterlicht", 1, 2),
        "Winterlicht.S01E02.German.DL.1080p.WEB.h264-GRUPPE.mkv",
    )

    @Test
    fun markerWithTitleAndTags() = check(
        episode("Winterlicht", 1, 2, title = "Das Tor"),
        "Winterlicht.S01E02.Das.Tor.German.1080p.WEB.h264-GRUPPE.mkv",
    )

    @Test
    fun onlyGroupAfterMarker() = check(episode("Winterlicht", 1, 2), "Winterlicht.S01E02-GRUPPE.mkv")

    @Test
    fun episodeTitleStartingWithNumber() =
        check(episode("Winterlicht", 1, 5, title = "24 Stunden"), "Winterlicht.S01E05.24.Stunden.German.mkv")

    @Test
    fun seriesWithYear() =
        check(episode("Winterlicht", 1, 2, year = 2019), "Winterlicht (2019) - S01E02.mkv")

    @Test
    fun seriesWithYearAsTitle() = check(episode("1923", 1, 2), "1923.S01E02.1080p.mkv")

    @Test
    fun threeDigitEpisode() = check(episode("Winterlicht", 1, 102), "Winterlicht S01E102.mkv")

    // Doppelfolgen

    @Test
    fun doubleEpisode() = check(episode("Winterlicht", 1, 1, end = 2), "Winterlicht.S01E01E02.German.1080p.mkv")

    @Test
    fun doubleEpisodeWithDashAndLetter() = check(episode("Winterlicht", 1, 1, end = 2), "Winterlicht S01E01-E02.mkv")

    @Test
    fun doubleEpisodeWithDash() = check(episode("Winterlicht", 1, 1, end = 2), "Winterlicht S01E01-02.mkv")

    @Test
    fun tripleEpisode() = check(episode("Winterlicht", 1, 1, end = 3), "Winterlicht S01E01E02E03.mkv")

    @Test
    fun resolutionIsNoDoubleEpisode() = check(episode("Winterlicht", 1, 1), "Winterlicht S01E01-1080p.mkv")

    @Test
    fun doubleEpisodeInWords() =
        check(episode("Winterlicht", 1, 1, end = 2), "Winterlicht Staffel 1 Folge 1+2.mkv")

    // Ordner helfen bei Serien

    @Test
    fun seasonFolderWithNumberAndTitle() = check(
        episode("Winterlicht", 1, 2, title = "Das Tor"),
        "02 - Das Tor.mkv",
        "Serien", "Winterlicht", "Staffel 1",
    )

    @Test
    fun seasonFolderWithNumberAndDot() = check(
        episode("Winterlicht", 1, 2, title = "Das Tor"),
        "02. Das Tor.mkv",
        "Serien", "Winterlicht", "Staffel 01",
    )

    @Test
    fun seasonFolderWithNumberOnly() =
        check(episode("Winterlicht", 2, 7), "07.mkv", "Winterlicht", "Season 2")

    @Test
    fun seasonFolderWithFolge() =
        check(episode("Winterlicht", 2, 7), "Folge 7.mkv", "Winterlicht", "2. Staffel")

    @Test
    fun seasonFolderWithCombinedNumber() =
        check(episode("Winterlicht", 2, 3), "Winterlicht 203.mkv", "Serien", "Winterlicht S02")

    @Test
    fun seasonFolderContainsSeriesName() =
        check(episode("Winterlicht", 2, 3), "03.mkv", "Serien", "Winterlicht Staffel 2")

    @Test
    fun seasonFolderWithYearInSeriesFolder() =
        check(episode("Winterlicht", 1, 2, year = 2019), "02.mkv", "Winterlicht (2019)", "Staffel 1")

    @Test
    fun yearFromSeriesFolderIsAdded() =
        check(episode("Winterlicht", 1, 2, year = 2019), "Winterlicht S01E02.mkv", "Winterlicht (2019)", "Staffel 1")

    @Test
    fun markerWithoutTitleUsesFolder() =
        check(episode("Winterlicht", 1, 2), "S01E02.mkv", "Serien", "Winterlicht", "Staffel 1")

    @Test
    fun specialsFolder() =
        check(episode("Winterlicht", 0, 1, title = "Rückblick"), "01 - Rückblick.mkv", "Winterlicht", "Specials")

    @Test
    fun episodeFolderWithMeaninglessFile() = check(
        episode("Winterlicht", 1, 2),
        "abc.mkv",
        "Serien", "Winterlicht.S01E02.German.1080p.WEB.h264-GRUPPE",
    )

    @Test
    fun folgeWithoutSeason() = check(episode("Winterlicht", 1, 5), "Folge 5.mkv", "Serien", "Winterlicht")

    @Test
    fun leadingGroupWithPlainNumber() =
        check(episode("Sternenpost", 1, 3), "[Gruppe] Sternenpost - 03 [1080p].mkv")

    // Sonstiges

    @Test
    fun emptyAndOddNamesDoNotCrash() {
        listOf("", ".mkv", "....mkv", "()[].mp4", "-.avi", "[REC].mkv", "(((.ts", "S01E01.mkv", "\u6771\u4eac.mkv")
            .forEach { parser.parse(it) }
    }

    @Test
    fun bracketOnlyTitleIsKept() = check(movie("REC"), "[REC].mkv")

    @Test
    fun episodeFlag() {
        assertTrue(parser.parse("Winterlicht S01E02.mkv").isEpisode)
        assertFalse(parser.parse("Talfahrt (2015).mkv").isEpisode)
    }

    @Test
    fun titleKeysIgnoreSpelling() {
        assertEquals(TitleKeys.normalize("Die Bäcker & Söhne"), TitleKeys.normalize("die baecker und soehne"))
        assertEquals("cafe am see", TitleKeys.normalize("Café am See!"))
        assertEquals("omas haus", TitleKeys.normalize("Oma's Haus"))
        assertEquals("baecker", TitleKeys.normalize("Ba\u0308cker"))
    }
}
