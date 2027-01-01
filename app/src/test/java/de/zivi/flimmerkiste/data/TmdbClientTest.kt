package de.zivi.flimmerkiste.data

import java.net.URL
import java.net.URLConnection
import java.net.URLStreamHandler
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.fail
import org.junit.BeforeClass
import org.junit.Test

class TmdbClientTest {
    @Test
    fun missingInternetPermissionCountsAsOffline() {
        runBlocking {
            try {
                TmdbClient { "test" }.search(TitleKind.MOVIE, "Talfahrt", null)
                fail("Hier muss ein Fehler kommen")
            } catch (e: TmdbException) {
                assertEquals(TmdbProblem.OFFLINE, e.problem)
            }
        }
    }

    companion object {
        /** Verbietet jede Verbindung, so wie Android ohne die Berechtigung. Geht nur einmal je Prozess. */
        @BeforeClass
        @JvmStatic
        fun blockInternet() {
            URL.setURLStreamHandlerFactory { protocol -> if (protocol == "https") Blocked() else null }
        }
    }

    private class Blocked : URLStreamHandler() {
        override fun openConnection(url: URL): URLConnection = throw SecurityException("Kein Zugang")
    }
}
