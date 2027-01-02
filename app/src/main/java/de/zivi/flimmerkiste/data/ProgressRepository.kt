package de.zivi.flimmerkiste.data

import kotlinx.coroutines.flow.StateFlow

/** Merkt sich Positionen und gesehene Titel. Einträge bleiben auch dann, wenn eine Datei verschwindet. */
class ProgressRepository(private val store: JsonStore<Map<String, Progress>>) {
    val entries: StateFlow<Map<String, Progress>?> = store.state

    suspend fun load(): Map<String, Progress> = store.load()

    suspend fun report(file: VideoFile, positionMs: Long, durationMs: Long, at: Long) {
        store.update { all ->
            val old = all[file.progressKey]
            val new = WatchLogic.advance(old, positionMs, durationMs, at)
            if (new == null || new == old) all else all + (file.progressKey to new)
        }
    }

    /** Merkt sich vor dem Löschen, welche Folge als Nächste dran ist. */
    suspend fun beforeDeleting(titles: List<MediaTitle>, deleted: Set<String>) {
        store.update { all -> all + titles.mapNotNull { DeleteRules.handOver(it, deleted, all) } }
    }

    suspend fun setWatched(files: List<VideoFile>, watched: Boolean) {
        val now = System.currentTimeMillis()
        store.update { all ->
            val keys = files.map { it.progressKey }
            if (watched) {
                all + keys.associateWith { key ->
                    Progress(positionMs = 0, durationMs = all[key]?.durationMs ?: 0, watched = true, updatedAt = now)
                }
            } else {
                all - keys.toSet()
            }
        }
    }
}
