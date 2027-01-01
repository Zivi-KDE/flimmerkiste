package de.zivi.flimmerkiste.ui

import android.content.Context
import android.content.res.Resources
import androidx.annotation.StringRes
import de.zivi.flimmerkiste.R
import de.zivi.flimmerkiste.data.Episode
import de.zivi.flimmerkiste.data.TmdbProblem
import java.util.Locale

/** Versionsnummer der installierten App, zum Beispiel "1.0.12". */
fun appVersion(context: Context): String =
    context.packageManager.getPackageInfo(context.packageName, 0).versionName.orEmpty()

/** Zum Beispiel "S1 F2" oder "S1 F2–3". */
fun episodeCode(resources: Resources, episode: Episode): String {
    val end = episode.numberEnd
    return if (end == null) {
        resources.getString(R.string.episode_code, episode.season, episode.number)
    } else {
        resources.getString(R.string.episode_code_double, episode.season, episode.number, end)
    }
}

fun formatRuntime(resources: Resources, minutes: Int): String =
    if (minutes < 60) {
        resources.getString(R.string.runtime_minutes, minutes)
    } else {
        resources.getString(R.string.runtime_hours, minutes / 60, minutes % 60)
    }

/** Zum Beispiel "4:05" oder "1:04:05". */
fun formatTime(milliseconds: Long): String {
    val seconds = milliseconds.coerceAtLeast(0) / 1000
    val hours = seconds / 3600
    return if (hours > 0) {
        String.format(Locale.GERMAN, "%d:%02d:%02d", hours, seconds / 60 % 60, seconds % 60)
    } else {
        String.format(Locale.GERMAN, "%d:%02d", seconds / 60, seconds % 60)
    }
}

@StringRes
fun problemText(problem: TmdbProblem): Int = when (problem) {
    TmdbProblem.NO_KEY -> R.string.error_no_key
    TmdbProblem.BAD_KEY -> R.string.error_bad_key
    TmdbProblem.OFFLINE -> R.string.error_offline
    TmdbProblem.SERVER -> R.string.error_server
}
