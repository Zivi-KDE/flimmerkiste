package de.zivi.flimmerkiste.data

/** Regeln rund um Fortschritt, Weiterschauen und die nächste Folge. */
object WatchLogic {
    const val WATCHED_FRACTION = 0.95
    const val MIN_POSITION_MS = 10_000L

    /** Was als Nächstes abgespielt wird. [episode] ist bei Filmen null. */
    data class Target(val file: VideoFile, val episode: Episode?)

    /** Berechnet den neuen Stand nach einer Meldung des Players. */
    fun advance(old: Progress?, positionMs: Long, durationMs: Long, at: Long): Progress? = when {
        old != null && old.updatedAt > at -> old
        durationMs > 0 && positionMs >= durationMs * WATCHED_FRACTION ->
            Progress(positionMs = 0, durationMs = durationMs, watched = true, updatedAt = at)
        // Ein kurzes Hineinschauen soll nichts verändern.
        positionMs < MIN_POSITION_MS -> old
        else -> Progress(positionMs, durationMs, watched = old?.watched ?: false, updatedAt = at)
    }

    /**
     * Ob der gespeicherte Stand stehen bleiben muss. Lässt sich eine Datei nicht springen, beginnt sie von
     * vorn. Erst wer über die alte Stelle hinaus geschaut hat, bekommt einen neuen Stand.
     *
     * @param savedMs Stand beim Öffnen, 0 wenn es keinen gab oder "Von vorn" gewählt wurde
     */
    fun keepsSavedPosition(canSeek: Boolean, savedMs: Long, positionMs: Long): Boolean =
        !canSeek && positionMs < savedMs

    /**
     * Stelle, die sich der Player beim Sperren oder Verlassen merkt. Anders als der gespeicherte Stand gilt sie
     * auch in den ersten Sekunden und kurz vor Schluss.
     */
    fun positionToRemember(canSeek: Boolean, savedMs: Long, positionMs: Long): Long =
        if (keepsSavedPosition(canSeek, savedMs, positionMs)) savedMs else positionMs.coerceAtLeast(0L)

    /**
     * Stand, mit dem eine Datei geöffnet wird.
     *
     * @param rememberedMs Ergebnis von [positionToRemember] für dieselbe Datei, sonst null
     */
    fun positionToOpen(rememberedMs: Long?, startOver: Boolean, savedMs: Long?): Long =
        rememberedMs ?: if (startOver) 0L else savedMs ?: 0L

    /**
     * Wo es weitergeht, wenn eine Datei erst nach dem Start springbar wird. Eine gespeicherte Stelle, die der
     * Player nicht erreichen konnte, geht vor. Wer schon weiter geschaut hat, bleibt dort.
     */
    fun positionAfterReopening(savedMs: Long, positionMs: Long, rewindMs: Long): Long =
        if (positionMs < savedMs) maxOf(positionMs, savedMs - rewindMs) else positionMs

    /** Die folgende Folge, auch über Staffelgrenzen. Extras und normale Staffeln bleiben getrennt. */
    fun nextEpisode(title: MediaTitle, file: VideoFile): Episode? = following(title, file).firstOrNull()

    private fun following(title: MediaTitle, file: VideoFile): Sequence<Episode> {
        val index = title.episodes.indexOfFirst { it.file.id == file.id }
        if (index < 0) return emptySequence()
        val current = title.episodes[index]
        return title.episodes.asSequence().drop(index + 1).filter { next ->
            (next.season == 0) == (current.season == 0) &&
                (next.season != current.season || next.number > current.lastNumber)
        }
    }

    /** Eintrag für die Reihe "Weiterschauen" oder null. */
    fun continueTarget(title: MediaTitle, progress: Map<String, Progress>): Target? {
        if (title.kind == TitleKind.MOVIE) {
            return title.movieFiles
                .filter { progress[it.progressKey]?.isStarted == true }
                .maxByOrNull { progress.getValue(it.progressKey).updatedAt }
                ?.let { Target(it, null) }
        }
        // Bei gleichem Zeitpunkt, etwa einer ganz markierten Staffel, zählt die späteste Folge.
        val latest = title.episodes
            .filter { progress.containsKey(it.file.progressKey) }
            .withIndex()
            .maxWithOrNull(
                compareBy<IndexedValue<Episode>>(
                    { progress.getValue(it.value.file.progressKey).updatedAt },
                    { it.index },
                ),
            )
            ?.value ?: return null
        val state = progress.getValue(latest.file.progressKey)
        if (state.isStarted || (state.upNext && !state.watched)) return Target(latest.file, latest)
        return following(title, latest.file)
            .firstOrNull { progress[it.file.progressKey]?.watched != true }
            ?.let { Target(it.file, it) }
    }

    /** Was der Knopf "Abspielen" startet. */
    fun playTarget(title: MediaTitle, progress: Map<String, Progress>): Target? {
        continueTarget(title, progress)?.let { return it }
        if (title.kind == TitleKind.MOVIE) return title.movieFiles.firstOrNull()?.let { Target(it, null) }
        val episode = title.episodes.firstOrNull { it.season != 0 && progress[it.file.progressKey]?.watched != true }
            ?: title.episodes.firstOrNull()
        return episode?.let { Target(it.file, it) }
    }

    fun lastActivity(title: MediaTitle, progress: Map<String, Progress>): Long =
        title.files.maxOfOrNull { progress[it.progressKey]?.updatedAt ?: 0L } ?: 0L
}
