package de.zivi.flimmerkiste.data

import de.zivi.flimmerkiste.parse.TitleKeys

/** Ein Titel zusammen mit seinen Angaben von TMDB. */
data class TitleView(val title: MediaTitle, val metadata: Metadata?) {
    val id: String get() = title.id
    val kind: TitleKind get() = title.kind
    val name: String = metadata?.title?.takeIf { it.isNotBlank() } ?: title.name
    val year: Int? = metadata?.year ?: title.year
    val genres: List<String> get() = metadata?.genres.orEmpty()
    val posterUrl: String? = TmdbImages.poster(metadata?.posterPath)
    val backdropUrl: String? = TmdbImages.backdrop(metadata?.backdropPath)
    val sortKey: String = TitleKeys.normalize(name)

    /** Suchtext aus angezeigtem Namen und Dateinamen. */
    val searchKey: String = " $sortKey ${TitleKeys.normalize(title.name)}"

    fun episodeInfo(episode: Episode): EpisodeInfo? =
        metadata?.seasons?.get(episode.season)?.firstOrNull { it.number == episode.number }
}

object TmdbImages {
    private const val BASE = "https://image.tmdb.org/t/p/"

    fun poster(path: String?): String? = path?.let { "${BASE}w500$it" }
    fun backdrop(path: String?): String? = path?.let { "${BASE}w1280$it" }
    fun still(path: String?): String? = path?.let { "${BASE}w300$it" }
}

enum class RowKind { CONTINUE, RECENT, SERIES, MOVIES, GENRE }

data class HomeCard(
    val view: TitleView,
    val target: WatchLogic.Target? = null,
    val fraction: Float? = null,
)

data class HomeRow(val kind: RowKind, val genre: String? = null, val cards: List<HomeCard>) {
    val id: String get() = kind.name + (genre ?: "")
}

/** Das große Bild ganz oben. */
data class HomeHero(
    val view: TitleView,
    /** Womit es weitergeht. null, wenn es nichts zum Weiterschauen gibt und nur ein Titel vorgestellt wird. */
    val target: WatchLogic.Target? = null,
    /** Stand von [target], null wenn die Datei noch nicht begonnen ist. */
    val progress: Progress? = null,
)

data class HomeState(val hero: HomeHero?, val rows: List<HomeRow>)

/** Stellt die Startseite zusammen. */
object HomeBuilder {
    private const val ROW_LIMIT = 40
    private const val RECENT_LIMIT = 20
    private const val GENRE_LIMIT = 14
    private const val GENRE_MIN_TITLES = 2
    private const val HERO_POOL = 12

    /** @param day sorgt dafür, dass das große Bild täglich wechselt, aber nicht bei jedem Neuzeichnen */
    fun build(views: List<TitleView>, progress: Map<String, Progress>, day: Long): HomeState {
        val byDate = views.sortedWith(compareByDescending<TitleView> { it.title.addedAt }.thenBy { it.sortKey })
        val byName = views.sortedBy { it.sortKey }
        val continued = continueCards(views, progress)
        val rows = buildList {
            // Der zuletzt angesehene Titel steht schon groß darüber.
            add(HomeRow(RowKind.CONTINUE, cards = continued.drop(1)))
            add(HomeRow(RowKind.RECENT, cards = byDate.take(RECENT_LIMIT).map { HomeCard(it) }))
            add(HomeRow(RowKind.SERIES, cards = cards(byName) { it.kind == TitleKind.SERIES }))
            add(HomeRow(RowKind.MOVIES, cards = cards(byName) { it.kind == TitleKind.MOVIE }))
            byName.flatMap { it.genres.distinct() }
                .groupingBy { it }
                .eachCount()
                .entries
                .filter { it.value >= GENRE_MIN_TITLES }
                .sortedWith(compareByDescending<Map.Entry<String, Int>> { it.value }.thenBy { it.key })
                .take(GENRE_LIMIT)
                .forEach { (genre, _) ->
                    add(HomeRow(RowKind.GENRE, genre, cards(byName) { genre in it.genres }))
                }
        }
        val hero = continued.firstOrNull()?.let { resumeHero(it, progress) } ?: dailyHero(byDate, day)
        return HomeState(hero, rows.filter { it.cards.isNotEmpty() })
    }

    private fun resumeHero(card: HomeCard, progress: Map<String, Progress>): HomeHero? {
        val target = card.target ?: return null
        return HomeHero(card.view, target, progress[target.file.progressKey]?.takeIf { it.isStarted })
    }

    private fun cards(views: List<TitleView>, accept: (TitleView) -> Boolean): List<HomeCard> =
        views.filter(accept).take(ROW_LIMIT).map { HomeCard(it) }

    private fun continueCards(views: List<TitleView>, progress: Map<String, Progress>): List<HomeCard> {
        if (progress.isEmpty()) return emptyList()
        return views
            .mapNotNull { view -> WatchLogic.continueTarget(view.title, progress)?.let { view to it } }
            .sortedByDescending { (view, _) -> WatchLogic.lastActivity(view.title, progress) }
            .take(ROW_LIMIT)
            .map { (view, target) ->
                val state = progress[target.file.progressKey]
                HomeCard(view, target, state?.takeIf { it.isStarted }?.fraction)
            }
    }

    private fun dailyHero(byDate: List<TitleView>, day: Long): HomeHero? {
        val pool = byDate.filter { it.backdropUrl != null }.take(HERO_POOL).ifEmpty { byDate.take(1) }
        if (pool.isEmpty()) return null
        return HomeHero(pool[Math.floorMod(day, pool.size.toLong()).toInt()])
    }
}

object SearchEngine {
    /** Alle Wörter müssen am Anfang eines Wortes im Titel stehen. Treffer am Titelanfang zuerst. */
    fun search(views: List<TitleView>, query: String): List<TitleView> {
        val key = TitleKeys.normalize(query)
        if (key.isEmpty()) return emptyList()
        val words = key.split(' ')
        return views
            .filter { view -> words.all { view.searchKey.contains(" $it") } }
            .sortedWith(compareBy({ !it.sortKey.startsWith(key) }, { it.sortKey }))
    }
}
