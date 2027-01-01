package de.zivi.flimmerkiste.data

import de.zivi.flimmerkiste.parse.FilenameParser
import java.io.File
import java.net.HttpURLConnection
import java.net.URL
import java.net.URLConnection
import java.net.URLStreamHandler
import kotlinx.coroutines.runBlocking
import kotlinx.serialization.builtins.MapSerializer
import kotlinx.serialization.builtins.serializer
import org.junit.Assert.assertEquals
import org.junit.Assert.fail
import org.junit.BeforeClass
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder

class TmdbClientTest {
    @get:Rule
    val folder = TemporaryFolder()

    private val client = TmdbClient { "test" }

    @Test
    fun missingInternetPermissionCountsAsOffline() {
        connect = { throw SecurityException("Kein Zugang") }
        runBlocking {
            try {
                client.search(TitleKind.MOVIE, "Talfahrt", null)
                fail("Hier muss ein Fehler kommen")
            } catch (e: TmdbException) {
                assertEquals(TmdbProblem.OFFLINE, e.problem)
            }
        }
    }

    @Test
    fun skippedTitlesAreReportedAtTheEnd() {
        // Diesen Fehler wiederholt der Zugang nicht, das hält den Test kurz.
        connect = { url -> Answer(url, HttpURLConnection.HTTP_BAD_REQUEST) }
        runBlocking {
            val store = JsonStore(
                File(folder.root, "angaben.json"),
                MapSerializer(String.serializer(), Metadata.serializer()),
                emptyMap(),
            )
            val metadata = MetadataRepository(store, client) { }
            metadata.refresh(CatalogBuilder.build(listOf(movie("Talfahrt (2015).mkv"), movie("Nachtzug (2010).mkv"))))
            assertEquals(MetadataStatus.Failed(TmdbProblem.SERVER), metadata.status.value)
            // Ohne Titel gibt es nichts zu holen, und die Meldung verschwindet.
            metadata.refresh(emptyList())
            assertEquals(MetadataStatus.Idle, metadata.status.value)
        }
    }

    private fun movie(name: String) = VideoFile(
        id = name,
        uri = "content://test/$name",
        tree = "content://test",
        name = name,
        size = 1000,
        parsed = FilenameParser(maxYear = 2027).parse(name),
    )

    private class Answer(url: URL, private val code: Int) : HttpURLConnection(url) {
        override fun getResponseCode(): Int = code
        override fun connect() = Unit
        override fun disconnect() = Unit
        override fun usingProxy(): Boolean = false
    }

    private class Handler : URLStreamHandler() {
        override fun openConnection(url: URL): URLConnection = connect(url)
    }

    companion object {
        /** Ersetzt das Internet. So geht aus den Tests nichts nach draußen. */
        private var connect: (URL) -> URLConnection = { throw SecurityException("Kein Zugang") }

        /** Geht nur einmal je Prozess. */
        @BeforeClass
        @JvmStatic
        fun replaceInternet() {
            URL.setURLStreamHandlerFactory { protocol -> if (protocol == "https") Handler() else null }
        }
    }
}
