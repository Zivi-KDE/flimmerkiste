package de.zivi.flimmerkiste.data

import java.io.IOException
import java.net.HttpURLConnection
import java.net.URL
import java.net.URLEncoder
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import kotlinx.serialization.KSerializer
import kotlinx.serialization.SerialName
import kotlinx.serialization.Serializable
import kotlinx.serialization.json.Json

enum class TmdbProblem { NO_KEY, BAD_KEY, OFFLINE, SERVER }

class TmdbException(val problem: TmdbProblem) : Exception(problem.name)

@Serializable
data class TmdbHit(
    val id: Int,
    val title: String? = null,
    val name: String? = null,
    @SerialName("original_title") val originalTitle: String? = null,
    @SerialName("original_name") val originalName: String? = null,
    @SerialName("release_date") val releaseDate: String? = null,
    @SerialName("first_air_date") val firstAirDate: String? = null,
    val overview: String? = null,
    @SerialName("poster_path") val posterPath: String? = null,
) {
    val displayTitle: String get() = title ?: name ?: originalTitle ?: originalName ?: ""
    val allTitles: List<String> get() = listOfNotNull(title, name, originalTitle, originalName)
    val year: Int? get() = yearOf(releaseDate ?: firstAirDate)
}

@Serializable
data class TmdbSearchPage(val results: List<TmdbHit> = emptyList())

@Serializable
data class TmdbDetails(
    val id: Int,
    val title: String? = null,
    val name: String? = null,
    val overview: String? = null,
    @SerialName("release_date") val releaseDate: String? = null,
    @SerialName("first_air_date") val firstAirDate: String? = null,
    @SerialName("poster_path") val posterPath: String? = null,
    @SerialName("backdrop_path") val backdropPath: String? = null,
    val runtime: Int? = null,
    @SerialName("episode_run_time") val episodeRunTime: List<Int> = emptyList(),
) {
    val displayTitle: String? get() = (title ?: name)?.takeIf { it.isNotBlank() }
    val year: Int? get() = yearOf(releaseDate ?: firstAirDate)
}

@Serializable
data class TmdbEpisode(
    @SerialName("episode_number") val number: Int,
    val name: String? = null,
    val overview: String? = null,
    @SerialName("still_path") val stillPath: String? = null,
    val runtime: Int? = null,
)

@Serializable
data class TmdbSeason(val episodes: List<TmdbEpisode> = emptyList())

@Serializable
private class TmdbStatus

private fun yearOf(date: String?): Int? = date?.take(4)?.toIntOrNull()

/**
 * Schlanker Zugang zur API von TMDB. Übertragen werden nur Suchtext, Jahr und TMDB-Nummern,
 * niemals Dateinamen oder Pfade. Adressen werden nicht protokolliert, weil sie den Schlüssel enthalten können.
 */
class TmdbClient(private val storedKey: suspend () -> String) {
    private val json = Json {
        ignoreUnknownKeys = true
        coerceInputValues = true
    }
    private val gate = Mutex()
    private var nextSlot = 0L

    /** Prüft einen Schlüssel. Wirft [TmdbException], wenn er nicht angenommen wird. */
    suspend fun checkKey(key: String) {
        get("authentication", emptyMap(), TmdbStatus.serializer(), key)
    }

    suspend fun search(kind: TitleKind, query: String, year: Int?, language: String = GERMAN): List<TmdbHit> {
        val parameters = buildMap {
            put("query", query)
            put("language", language)
            put("include_adult", "false")
            if (year != null) {
                put(if (kind == TitleKind.MOVIE) "year" else "first_air_date_year", year.toString())
            }
        }
        return get("search/${path(kind)}", parameters, TmdbSearchPage.serializer())?.results.orEmpty()
    }

    suspend fun details(kind: TitleKind, id: Int, language: String): TmdbDetails? =
        get("${path(kind)}/$id", mapOf("language" to language), TmdbDetails.serializer())

    suspend fun season(seriesId: Int, season: Int, language: String): TmdbSeason? =
        get("tv/$seriesId/season/$season", mapOf("language" to language), TmdbSeason.serializer())

    private fun path(kind: TitleKind): String = if (kind == TitleKind.MOVIE) "movie" else "tv"

    /** Liefert null, wenn es den Eintrag nicht gibt. */
    private suspend fun <T> get(
        path: String,
        parameters: Map<String, String>,
        serializer: KSerializer<T>,
        overrideKey: String? = null,
    ): T? {
        val key = (overrideKey ?: storedKey()).trim()
        if (key.isEmpty()) throw TmdbException(TmdbProblem.NO_KEY)

        repeat(MAX_ATTEMPTS) { attempt ->
            awaitSlot()
            val response = withContext(Dispatchers.IO) { request(path, parameters, key) }
            when (response.code) {
                HttpURLConnection.HTTP_OK -> return try {
                    json.decodeFromString(serializer, response.body)
                } catch (_: IllegalArgumentException) {
                    throw TmdbException(TmdbProblem.SERVER)
                }
                HttpURLConnection.HTTP_NOT_FOUND -> return null
                HttpURLConnection.HTTP_UNAUTHORIZED, HttpURLConnection.HTTP_FORBIDDEN ->
                    throw TmdbException(TmdbProblem.BAD_KEY)
                TOO_MANY_REQUESTS -> delay((response.retryAfterSeconds ?: (attempt + 1L) * 2).coerceIn(1, 30) * 1000)
                in 500..599 -> delay((attempt + 1) * 1000L)
                else -> throw TmdbException(TmdbProblem.SERVER)
            }
        }
        throw TmdbException(TmdbProblem.SERVER)
    }

    private class Response(val code: Int, val body: String, val retryAfterSeconds: Long?)

    private fun request(path: String, parameters: Map<String, String>, key: String): Response {
        // Es gibt kurze Schlüssel für die Adresse und lange Lesetoken für den Kopf der Anfrage.
        val isToken = key.startsWith("eyJ")
        val all = if (isToken) parameters else parameters + ("api_key" to key)
        val query = all.entries.joinToString("&") { (name, value) -> "$name=${URLEncoder.encode(value, "UTF-8")}" }
        var connection: HttpURLConnection? = null
        try {
            connection = URL("$BASE$path?$query").openConnection() as HttpURLConnection
            connection.connectTimeout = TIMEOUT_MS
            connection.readTimeout = TIMEOUT_MS
            connection.setRequestProperty("Accept", "application/json")
            connection.setRequestProperty("User-Agent", "Flimmerkiste")
            if (isToken) connection.setRequestProperty("Authorization", "Bearer $key")
            val code = connection.responseCode
            val body = if (code == HttpURLConnection.HTTP_OK) {
                connection.inputStream.use { it.readBytes().toString(Charsets.UTF_8) }
            } else {
                ""
            }
            return Response(code, body, connection.getHeaderField("Retry-After")?.toLongOrNull())
        } catch (_: IOException) {
            throw TmdbException(TmdbProblem.OFFLINE)
        } catch (_: SecurityException) {
            // Manche Systeme können einer App den Zugang zum Internet entziehen.
            throw TmdbException(TmdbProblem.OFFLINE)
        } catch (_: IllegalArgumentException) {
            // Ein Schlüssel mit unerlaubten Zeichen, etwa einem Zeilenumbruch.
            throw TmdbException(TmdbProblem.BAD_KEY)
        } finally {
            connection?.disconnect()
        }
    }

    private suspend fun awaitSlot() {
        gate.withLock {
            val now = System.nanoTime() / 1_000_000
            if (nextSlot > now) delay(nextSlot - now)
            nextSlot = maxOf(now, nextSlot) + MIN_INTERVAL_MS
        }
    }

    companion object {
        const val GERMAN = "de-DE"
        const val ENGLISH = "en-US"
        private const val BASE = "https://api.themoviedb.org/3/"
        private const val TIMEOUT_MS = 15_000
        private const val MIN_INTERVAL_MS = 120L
        private const val MAX_ATTEMPTS = 3
        private const val TOO_MANY_REQUESTS = 429
    }
}
