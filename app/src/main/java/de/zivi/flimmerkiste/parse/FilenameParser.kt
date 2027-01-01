package de.zivi.flimmerkiste.parse

import java.time.Year
import java.util.Locale
import kotlinx.serialization.Serializable

/** Was sich aus Datei- und Ordnernamen ablesen lässt. */
@Serializable
data class ParsedName(
    val title: String,
    val year: Int? = null,
    val season: Int? = null,
    val episode: Int? = null,
    /** Letzte Folge bei Doppelfolgen, sonst null. */
    val episodeEnd: Int? = null,
    val episodeTitle: String? = null,
) {
    val isEpisode: Boolean get() = season != null && episode != null
}

/**
 * Erkennt Filme und Serienfolgen an ihren Namen. Kennt kein Android und lässt sich deshalb direkt testen.
 *
 * Wer die Regeln ändert, erhöht [VERSION]. Dann wertet das nächste Einlesen alle Namen neu aus.
 */
class FilenameParser(private val maxYear: Int = Year.now().value + 1) {

    private data class NameAndYear(val title: String, val year: Int?)

    private data class EpisodeMatch(
        val season: Int,
        val first: Int,
        val last: Int?,
        val before: String,
        val after: String,
    )

    private data class SeasonFolder(val season: Int, val prefix: String)

    /**
     * @param fileName Dateiname mit oder ohne Endung
     * @param folders Ordnernamen von außen nach innen
     */
    fun parse(fileName: String, folders: List<String> = emptyList()): ParsedName {
        val raw = splitHyphens(stripFileExtras(fileName))
        val text = clean(raw)
        val parents = folders.map(::splitHyphens)
        return parseEpisode(raw, text, parents) ?: parseMovie(raw, text, parents)
    }

    // region Serien

    private fun parseEpisode(raw: String, text: String, folders: List<String>): ParsedName? {
        findMarker(text)?.let { return buildEpisode(it, isSceneStyle(raw), folders) }

        val parentFolder = folders.lastOrNull()
        val seasonFolder = parentFolder?.let(::parseSeasonFolder)
        if (seasonFolder != null) {
            findNumberInSeason(text, seasonFolder.season)?.let {
                return buildEpisode(it, isSceneStyle(raw), folders)
            }
        }

        // Der Ordner trägt den Namen der Folge, die Datei selbst heißt beliebig.
        if (parentFolder != null) {
            val match = findMarker(clean(parentFolder))
            if (match != null && (match.last ?: match.first) - match.first <= 2) {
                return buildEpisode(match, isSceneStyle(parentFolder), folders.dropLast(1))
            }
        }

        findWithoutSeason(raw, text)?.let { return buildEpisode(it, isSceneStyle(raw), folders) }
        return null
    }

    private fun buildEpisode(match: EpisodeMatch, scene: Boolean, folders: List<String>): ParsedName {
        val own = extractTitle(match.before, scene)
        val fromFolders = seriesFromFolders(folders)
        val series = when {
            !isUsable(own.title) -> fromFolders ?: own
            own.year == null && fromFolders != null &&
                TitleKeys.normalize(fromFolders.title) == TitleKeys.normalize(own.title) ->
                own.copy(year = fromFolders.year)
            else -> own
        }
        val episodeTitle = extractEpisodeTitle(match.after, scene)
        return ParsedName(
            title = series.title.ifBlank { episodeTitle ?: tidy(match.before + match.after) },
            year = series.year,
            season = match.season,
            episode = match.first,
            episodeEnd = match.last,
            episodeTitle = episodeTitle,
        )
    }

    private fun findMarker(text: String): EpisodeMatch? {
        SEASON_EPISODE.find(text)?.let { m ->
            val first = m.groupValues[2].toInt()
            val last = DIGITS.findAll(m.groupValues[3]).lastOrNull()?.value?.toInt()
            return match(text, m, m.groupValues[1].toInt(), first, last)
        }
        CROSS.findAll(text).firstOrNull { it.groupValues[2] != "264" && it.groupValues[2] != "265" }?.let { m ->
            return match(text, m, m.groupValues[1].toInt(), m.groupValues[2].toInt(), m.groupValues[3].toIntOrNull())
        }
        SEASON_WORD.find(text)?.let { m ->
            val last = m.groupValues[3].toIntOrNull() ?: m.groupValues[4].toIntOrNull()
            return match(text, m, m.groupValues[1].toInt(), m.groupValues[2].toInt(), last)
        }
        SEASON_WORD_REVERSED.find(text)?.let { m ->
            return match(text, m, m.groupValues[1].toInt(), m.groupValues[2].toInt(), null)
        }
        return null
    }

    private fun findNumberInSeason(text: String, season: Int): EpisodeMatch? {
        EPISODE_WORD.find(text)?.let { m ->
            val last = m.groupValues[2].toIntOrNull() ?: m.groupValues[3].toIntOrNull()
            return match(text, m, season, m.groupValues[1].toInt(), last)
        }
        LEADING_NUMBER.find(text)?.let { m ->
            return match(text, m, season, withoutSeason(m.groupValues[1], season), m.groupValues[2].toIntOrNull())
        }
        NUMBER_AFTER_TITLE.find(text)?.let { m ->
            return match(text, m, season, withoutSeason(m.groupValues[1], season), null)
        }
        return null
    }

    private fun findWithoutSeason(raw: String, text: String): EpisodeMatch? {
        FOLGE.find(text)?.let { m -> return match(text, m, 1, m.groupValues[1].toInt(), null) }
        // "Episode 4" steht auch in Filmtiteln. Mit Jahreszahl ist es eher ein Film.
        if (!YEAR_ANYWHERE.containsMatchIn(text)) {
            EPISODE.find(text)?.let { m -> return match(text, m, 1, m.groupValues[1].toInt(), null) }
        }
        if (raw.trimStart().startsWith("[")) {
            DASH_NUMBER.find(text)?.let { m -> return match(text, m, 1, m.groupValues[1].toInt(), null) }
        }
        return null
    }

    /** Aus "102" im Ordner "Staffel 1" wird Folge 2. */
    private fun withoutSeason(number: String, season: Int): Int {
        val value = number.toInt()
        val isCombined = number.length == 3 && season > 0 && value / 100 == season && value % 100 > 0
        return if (isCombined) value % 100 else value
    }

    private fun match(text: String, m: MatchResult, season: Int, first: Int, last: Int?) = EpisodeMatch(
        season = season,
        first = first,
        last = last?.takeIf { it > first && it - first <= MAX_EPISODES_PER_FILE },
        before = text.substring(0, m.range.first),
        after = text.substring(m.range.last + 1),
    )

    private fun parseSeasonFolder(folder: String): SeasonFolder? {
        val text = normalize(folder)
        if (SPECIALS_FOLDER.matches(text)) return SeasonFolder(0, "")
        val m = SEASON_FOLDER.find(text) ?: SEASON_FOLDER_REVERSED.find(text) ?: return null
        return SeasonFolder(m.groupValues[2].toInt(), m.groupValues[1])
    }

    private fun seriesFromFolders(folders: List<String>): NameAndYear? {
        for (folder in folders.asReversed()) {
            val seasonFolder = parseSeasonFolder(folder)
            val candidate = extractTitle(seasonFolder?.prefix ?: clean(folder), isSceneStyle(folder))
            if (isUsable(candidate.title)) return candidate
        }
        return null
    }

    private fun extractEpisodeTitle(after: String, scene: Boolean): String? {
        if (scene && GROUP_ONLY.matches(after.trim())) return null
        val tokens = after.split(' ').filter { it.isNotBlank() && !YEAR_IN_PARENS.matches(it) }
        val strong = tokens.indices.firstOrNull { isStrong(tokens, it) }
        val kept = tokens.subList(0, strong ?: tokens.size).toMutableList()
        while (kept.isNotEmpty()) {
            val last = bare(kept.last())
            val removable = last.isEmpty() || last in ALWAYS_EXTRA || (isWeak(last) && (strong != null || scene))
            if (!removable) break
            kept.removeAt(kept.lastIndex)
        }
        return capitalize(tidy(kept.joinToString(" "))).takeIf { it.isNotBlank() }
    }

    // endregion

    // region Filme

    private fun parseMovie(raw: String, text: String, folders: List<String>): ParsedName {
        val own = extractTitle(text, isSceneStyle(raw))
        if (!isUsable(own.title)) {
            val folder = folders.asReversed().firstNotNullOfOrNull(::movieFolder)
            if (folder != null) return ParsedName(folder.title, folder.year ?: own.year)
            return ParsedName(own.title.ifBlank { raw.trim() }, own.year)
        }
        if (own.year == null) {
            val parent = folders.lastOrNull()?.let(::movieFolder)
            if (parent?.year != null &&
                TitleKeys.normalize(parent.title).contains(TitleKeys.normalize(own.title))
            ) {
                return ParsedName(parent.title, parent.year)
            }
        }
        return ParsedName(own.title, own.year)
    }

    private fun movieFolder(folder: String): NameAndYear? {
        if (parseSeasonFolder(folder) != null) return null
        return extractTitle(clean(folder), isSceneStyle(folder)).takeIf { isUsable(it.title) }
    }

    // endregion

    // region Gemeinsame Regeln

    private fun extractTitle(text: String, scene: Boolean): NameAndYear =
        extractTitle(text.split(' ').filter { it.isNotBlank() }, scene)

    private fun extractTitle(tokens: List<String>, scene: Boolean): NameAndYear {
        if (tokens.isEmpty()) return NameAndYear("", null)

        val strong = (1..tokens.lastIndex).firstOrNull { isStrong(tokens, it) }
        val inParens = tokens.indices.lastOrNull { i ->
            YEAR_IN_PARENS.matches(tokens[i]) && yearOf(tokens[i]) != null
        }
        if (inParens == 0 && tokens.size > 1) {
            return extractTitle(tokens.drop(1), scene).copy(year = yearOf(tokens[0]))
        }
        // Eine Jahreszahl ganz vorn gehört zum Titel, etwa "1917" oder "2012".
        val yearIndex = inParens ?: findPlainYear(tokens, strong, scene)
        val cut = minOf(yearIndex ?: tokens.size, strong ?: tokens.size)
        val kept = tokens.subList(0, cut).toMutableList()
        val hasContext = yearIndex != null || strong != null || scene
        stripExtras(kept, hasContext)

        val title = capitalize(tidy(kept.joinToString(" ")))
        return NameAndYear(title, yearIndex?.let { yearOf(tokens[it]) })
    }

    private fun findPlainYear(tokens: List<String>, strong: Int?, scene: Boolean): Int? {
        val candidates = (1..tokens.lastIndex).filter { i ->
            if (yearOf(tokens[i]) == null) return@filter false
            val next = (i + 1..tokens.lastIndex).firstOrNull { bare(tokens[it]).isNotEmpty() }
            next == null ||
                isStrong(tokens, next) ||
                isWeak(bare(tokens[next])) ||
                tokens[next].startsWith("(") ||
                bare(tokens[next]) in PROMOTION_WORDS ||
                (scene && strong != null && strong > i)
        }
        return candidates.lastOrNull { strong == null || it < strong } ?: candidates.firstOrNull()
    }

    private fun stripExtras(tokens: MutableList<String>, hasContext: Boolean) {
        while (tokens.size > 1) {
            val last = bare(tokens.last())
            when {
                last.isEmpty() || last in ALWAYS_EXTRA || (hasContext && isWeak(last)) ->
                    tokens.removeAt(tokens.lastIndex)
                last in CUT_WORDS && tokens.size > 2 && bare(tokens[tokens.lastIndex - 1]) in CUT_PREFIXES -> {
                    tokens.removeAt(tokens.lastIndex)
                    tokens.removeAt(tokens.lastIndex)
                }
                else -> return
            }
        }
    }

    private fun yearOf(token: String): Int? {
        val text = bare(token)
        if (!YEAR.matches(text)) return null
        return text.toInt().takeIf { it in 1900..maxYear }
    }

    /** Eindeutige technische Angaben. Ab hier endet der Titel. */
    private fun isStrong(tokens: List<String>, index: Int): Boolean {
        val token = bare(tokens[index])
        if (token in STRONG || STRONG_PATTERN.matches(token)) return true
        val head = token.substringBefore('-', "")
        if (head.isNotEmpty() && (head in STRONG || STRONG_PATTERN.matches(head))) return true
        if (token in LANGUAGES && index < tokens.lastIndex) {
            return bare(tokens[index + 1]).substringBefore('-') in LANGUAGE_SUFFIXES
        }
        return false
    }

    /** Übliche Zusätze, die auch normale Wörter sein könnten. Sie zählen nur am Ende des Titels. */
    private fun isWeak(token: String): Boolean =
        token in WEAK || token in LANGUAGES || DISC.matches(token) ||
            (token.contains('-') && token.substringBefore('-') in LANGUAGES)

    private fun bare(token: String): String =
        token.trim { !it.isLetterOrDigit() }.lowercase(Locale.ROOT)

    private fun isUsable(title: String): Boolean {
        val key = TitleKeys.normalize(title)
        return key.isNotEmpty() && key !in GENERIC_NAMES && !PLACEHOLDER_NAME.matches(key)
    }

    private fun isSceneStyle(raw: String): Boolean =
        !raw.trim().contains(' ') && (raw.contains('.') || raw.contains('_'))

    private fun tidy(text: String): String =
        SPACES.replace(text, " ").trim { it in " -.,+_~([:" }

    private fun capitalize(title: String): String {
        if (title.any { it.isUpperCase() }) return title
        return title.split(' ').joinToString(" ") { word ->
            word.replaceFirstChar { it.titlecase(Locale.ROOT) }
        }
    }

    private fun stripExtension(name: String): String {
        val extension = name.substringAfterLast('.', "").lowercase(Locale.ROOT)
        return if (extension in VIDEO_EXTENSIONS) name.substringBeforeLast('.') else name
    }

    /** Entfernt Endungen, auch doppelte, und Anhängsel von Kopien wie " (1)" oder " - Kopie". */
    private fun stripFileExtras(name: String): String {
        var current = stripExtension(name)
        while (true) {
            val shorter = COPY_SUFFIX.replace(stripExtension(current), "")
            if (shorter == current || shorter.isBlank()) return current
            current = shorter
        }
    }

    /**
     * Macht aus "Ein-langer-Name-2015" einen Namen mit Punkten. Ein einzelner Bindestrich ohne Jahr bleibt,
     * denn er gehört meist zum Titel. Wer sonst Leerzeichen, Punkte oder Unterstriche benutzt, meint ihn auch so.
     */
    private fun splitHyphens(raw: String): String {
        val quality = QUALITY_SUFFIX.find(raw)?.value.orEmpty()
        val name = raw.removeSuffix(quality)
        if (name.any { it == ' ' || it == '.' || it == '_' }) return raw
        val parts = name.split('-').filter { it.isNotEmpty() }
        val withLetters = parts.count { part -> part.any { it.isLetter() } }
        val isSeparated = (parts.size >= 3 && withLetters >= 2) ||
            (parts.size == 2 && withLetters >= 1 && yearOf(parts.last()) != null)
        if (!isSeparated) return raw
        // Der Strich in "S01E01-02" verbindet Folgen und bleibt.
        return EPISODE_RANGE_HYPHEN.split(name).joinToString("-") { it.replace('-', '.') } + quality
    }

    private fun clean(raw: String): String = cutPromotion(normalize(raw))

    /** Schneidet Werbetext aus Seitentiteln ab, zum Beispiel " - jetzt online ansehen". */
    private fun cutPromotion(text: String): String {
        val separators = SEPARATOR.findAll(text).toList()
        for ((index, separator) in separators.withIndex()) {
            val start = separator.range.last + 1
            val end = separators.getOrNull(index + 1)?.range?.first ?: text.length
            if (separator.range.first == 0 || !isPromotion(text.substring(start, end))) continue
            val kept = text.substring(0, separator.range.first)
            // Steht die Folge erst hinter der Werbung, ist sie wichtiger als ein sauberer Titel.
            return if (findMarker(text) != null && findMarker(kept) == null) text else kept
        }
        return text
    }

    private fun isPromotion(text: String): Boolean {
        val key = TitleKeys.normalize(text)
        return key.split(' ').any { it in PROMOTION_WORDS } || PROMOTION_PHRASES.any { " $key ".contains(" $it ") }
    }

    /** Macht aus Punkten und Unterstrichen Leerzeichen und räumt Klammern auf. */
    private fun normalize(raw: String): String {
        var text = raw.replace('_', ' ').replace('\u2013', '-').replace('\u2014', '-')
        text = AUDIO.replace(text, " AC3 ")
        text = CODEC.replace(text, "$1$2")
        text = DOT.replace(text, " ")
        val cleaned = SPACES.replace(BRACKETS.replace(text, ::replaceBracket), " ").trim()
        if (cleaned.isNotEmpty()) return cleaned
        return SPACES.replace(text.filter { it !in "[]{}()" }, " ").trim()
    }

    private fun replaceBracket(m: MatchResult): String {
        val inner = m.value.substring(1, m.value.length - 1).trim()
        val words = inner.split(' ', ',').filter { it.isNotBlank() }
        val isTechnical = words.indices.any { isStrong(words, it) || isWeak(bare(words[it])) }
        val isId = inner.contains("db", ignoreCase = true) && inner.any { it.isDigit() }
        val yearInside = words.firstOrNull { yearOf(it) != null }?.let { " (${bare(it)}) " } ?: " "
        return when {
            YEAR.matches(inner) -> " ($inner) "
            findMarker(inner) != null -> " $inner "
            isId -> " "
            !m.value.startsWith("(") || isTechnical || isPromotion(inner) -> yearInside
            else -> m.value
        }
    }

    // endregion

    companion object {
        const val VERSION = 2

        val VIDEO_EXTENSIONS = setOf("mkv", "mp4", "m4v", "avi", "webm", "mov", "ts")

        private const val MAX_EPISODES_PER_FILE = 10

        private val SPACES = Regex("""\s+""")
        private val DIGITS = Regex("""\d+""")
        // Ein Punkt mit Leerzeichen dahinter bleibt, damit "Dr. Muster" heil bleibt.
        private val DOT = Regex("""\.(?!\s)""")
        private val BRACKETS = Regex("""\[[^\[\]]*\]|\{[^\{\}]*\}|\([^\(\)]*\)""")
        private val AUDIO = Regex(
            """(?i)(?<![A-Za-z0-9])(?:(?:ddp|dd\+?|aac|e-?ac3|dts(?:-?hd)?(?:[ .\-]?ma)?|truehd|atmos|flac|opus|lpcm)[ .\-]?[1-8][ .][0-2]|[57]\.1)(?!\d)""",
        )
        private val CODEC = Regex("""(?i)(?<![A-Za-z0-9])([hx])[ .]?(26[45])(?!\d)""")

        private val COPY_SUFFIX = Regex("""(?i)(?:\s*\(\d{1,2}\)|\s+-\s+(?:Kopie|Copy)(?:\s*\(\d{1,2}\))?)\s*$""")
        private val QUALITY_SUFFIX = Regex("""[ ._\-]\d{3,4}[pP]$""")
        private val EPISODE_RANGE_HYPHEN = Regex("""(?i)(?<=[ex]\d{1,3})-(?=e?\d{1,3}(?![\dp]))""")
        private val SEPARATOR = Regex("""\s[\-|]\s|,\s""")

        private val YEAR = Regex("""(?:19|20)\d{2}""")
        private val YEAR_IN_PARENS = Regex("""\((?:19|20)\d{2}\)""")
        private val YEAR_ANYWHERE = Regex("""(?<!\d)(?:19|20)\d{2}(?!\d)""")

        // S01E02, s1e2, S01E01E02, S01E01-E02, S01E01-02
        private val SEASON_EPISODE = Regex(
            """(?i)\bS(\d{1,4})[\s\-]*E\s?(\d{1,4})((?:\s?E\d{1,3}|-E?\d{1,3}(?![\dp]))*)""",
        )
        // 1x02, 1x02-03, aber nicht 1920x1080
        private val CROSS = Regex(
            """(?i)(?<![A-Za-z0-9])(\d{1,2})x(\d{2,3})(?!\d)(?:-(?:\d{1,2}x)?(\d{2,3})(?![\dp]))?""",
        )
        private val SEASON_WORD = Regex(
            """(?i)\b(?:Staffel|Season)\s*(\d{1,2})[\s,.\-]*(?:Folge|Episode|Ep|E)\.?\s*(\d{1,3})(?:\s?[+&]\s?(\d{1,3})|-(\d{1,3}))?(?![\dp])""",
        )
        private val SEASON_WORD_REVERSED = Regex("""(?i)\b(\d{1,2})\.?\s*Staffel[\s,.\-]*(\d{1,3})\.?\s*Folge\b""")

        private val EPISODE_WORD = Regex(
            """(?i)\b(?:Folge|Episode|Ep|E)\.?\s*(\d{1,3})(?:\s?[+&]\s?(\d{1,3})|-E?(\d{1,3}))?(?![\dp])""",
        )
        private val LEADING_NUMBER = Regex("""^(\d{1,3})(?:-(\d{1,3}))?(?![\dpx])(?=[\s.\-]|$)""")
        private val NUMBER_AFTER_TITLE = Regex("""\s(\d{1,3})(?=\s-\s|$)""")
        private val FOLGE = Regex("""(?i)\bFolge\s*(\d{1,4})(?!\d)""")
        private val EPISODE = Regex("""(?i)\b(?:Episode|Ep)\.?\s*(\d{1,3})(?!\d)""")
        private val DASH_NUMBER = Regex("""\s-\s(\d{1,3})(?:v\d)?(?=\s|$)""")

        private val SEASON_FOLDER = Regex(
            """(?i)^(.*?)(?:^|[\s\-,(])(?:(?:Staffel|Season)\s*|S)(\d{1,2})\b(?!\s*E\d)""",
        )
        private val SEASON_FOLDER_REVERSED = Regex("""(?i)^(.*?)(?:^|[\s\-,(])(\d{1,2})\.?\s*Staffel\b""")
        private val SPECIALS_FOLDER = Regex("""(?i)(?:specials?|extras|bonus)""")

        private val GROUP_ONLY = Regex("""-[A-Za-z0-9]+""")
        private val DISC = Regex("""(?:cd|disc|disk)\d""")
        private val PLACEHOLDER_NAME = Regex("""0\d+|(?:title|titel) ?t?\d+|vts(?: \d+)*""")

        private val STRONG_PATTERN = Regex(
            """\d{3,4}[pi]|\d{3,4}x\d{3,4}|[hx]26[45]|\d{1,2}bit|\d{2,3}fps|hdr(?:10)?|ddp?\d*|e?ac3d?|dts(?:hd|x)?|dvd\d?""",
        )
        private val STRONG = setOf(
            "4k", "uhd", "hevc", "avc", "av1", "xvid", "divx", "bluray", "blu-ray", "bdrip", "brrip", "bdremux",
            "remux", "web-dl", "webdl", "webrip", "web-rip", "hdtv", "hdtvrip", "dvdrip", "hdrip", "dvdscr",
            "tvrip", "satrip", "dvbrip", "aac", "truehd", "atmos", "flac", "e-ac3", "dts-hd",
        )
        private val LANGUAGES = setOf(
            "german", "deutsch", "english", "englisch", "french", "italian", "spanish", "multi", "ger", "deu", "eng",
        )
        private val LANGUAGE_SUFFIXES = setOf("dl", "ml", "dubbed", "synced", "subbed")
        private val ALWAYS_EXTRA = setOf("german", "dl")
        private val WEAK = setOf(
            "dl", "ml", "dual", "dubbed", "synced", "subbed", "sub", "subs", "omu", "ov", "proper", "repack", "rerip",
            "internal", "uncut", "unrated", "extended", "remastered", "restored", "complete", "limited", "retail",
            "imax", "3d", "hsbs", "hou", "web", "ws", "hd", "sd", "fullhd", "dv", "nfo", "readnfo", "mp3",
        )
        private val CUT_WORDS = setOf("cut", "edition", "version", "fassung")
        private val CUT_PREFIXES = setOf(
            "director's", "directors", "director\u2019s", "extended", "final", "theatrical", "special", "uncut",
            "remastered", "anniversary",
        )
        /** Allgemeine Wörter aus Seitentiteln. Namen bestimmter Seiten gehören nicht hierher. */
        private val PROMOTION_WORDS = setOf(
            "stream", "streams", "streamen", "streaming", "online", "anschauen", "ansehen", "kostenlos", "gratis",
            "komplett", "download", "downloaden", "herunterladen",
        )
        private val PROMOTION_PHRASES = setOf("ganzer film", "ganze folge", "ganze folgen", "ganze serie")
        private val GENERIC_NAMES = setOf(
            "film", "filme", "movie", "movies", "video", "videos", "serie", "serien", "series", "show", "shows",
            "tv", "tv shows", "tv serien", "medien", "media", "download", "downloads", "dcim", "camera", "kamera",
            "kino", "neu", "extras", "specials", "bonus", "staffel", "season", "folge", "episode",
            "filme und serien", "sdcard", "primary",
        )
    }
}
