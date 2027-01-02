package de.zivi.flimmerkiste.data

/** Was beim Löschen auf der Detailseite zur Auswahl steht. Reines Kotlin. */
object DeleteRules {
    /** Dateien eines Titels, die schon gesehen sind. */
    fun watched(files: List<VideoFile>, progress: Map<String, Progress>): Set<String> =
        files.filter { progress[it.progressKey]?.watched == true }.mapTo(LinkedHashSet()) { it.id }

    /** Die gewählten Dateien. Was inzwischen verschwunden ist, fällt weg. */
    fun chosen(files: List<VideoFile>, ids: Set<String>): List<VideoFile> = files.filter { it.id in ids }

    /** Wie viel Platz frei wird. Unbekannte Größen zählen nicht mit. */
    fun totalSize(files: List<VideoFile>): Long = files.sumOf { it.size.coerceAtLeast(0) }

    fun toggle(ids: Set<String>, id: String): Set<String> = if (id in ids) ids - id else ids + id

    /**
     * Wer alle gesehenen Folgen löscht, soll die nächste trotzdem unter „Weiterschauen“ finden. Liefert ihren neuen
     * Eintrag oder null, wenn keiner nötig ist.
     */
    fun handOver(title: MediaTitle, deleted: Set<String>, progress: Map<String, Progress>): Pair<String, Progress>? {
        if (title.kind != TitleKind.SERIES) return null
        val target = WatchLogic.continueTarget(title, progress)?.file?.takeIf { it.id !in deleted } ?: return null
        if (progress[target.progressKey]?.isStarted == true) return null
        return target.progressKey to Progress(updatedAt = WatchLogic.lastActivity(title, progress), upNext = true)
    }

    /** Ordner, für die Android das Löschen noch nicht erlaubt hat, jeder nur einmal. */
    fun missingAccess(files: List<VideoFile>, canWrite: (String) -> Boolean): List<String> =
        files.map { it.tree }.distinct().filterNot(canWrite)
}
