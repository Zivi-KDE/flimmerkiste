package de.zivi.flimmerkiste.player

/** Bausteine, aus denen die Tests MP4-Dateien zusammensetzen. */
abstract class Mp4TestBytes {
    protected class Bytes(private val data: ByteArray) : ByteSource {
        override val size: Long = data.size.toLong()
        var bytesRead = 0
            private set

        override fun read(position: Long, count: Int): ByteArray {
            if (position < 0 || position >= data.size) return ByteArray(0)
            val start = position.toInt()
            return data.copyOfRange(start, minOf(data.size, start + count)).also { bytesRead += it.size }
        }
    }

    protected fun int(value: Long): ByteArray = ByteArray(4) { (value shr ((3 - it) * 8)).toByte() }

    protected fun long(value: Long): ByteArray = ByteArray(8) { (value shr ((7 - it) * 8)).toByte() }

    protected fun join(parts: List<ByteArray>): ByteArray = parts.fold(ByteArray(0)) { all, part -> all + part }

    protected fun name(type: String): ByteArray = type.toByteArray(Charsets.ISO_8859_1)

    protected fun box(type: String, vararg content: ByteArray): ByteArray {
        val data = join(content.toList())
        return int(data.size + 8L) + name(type) + data
    }

    protected fun longBox(type: String, vararg content: ByteArray): ByteArray {
        val data = join(content.toList())
        return int(1) + name(type) + long(data.size + 16L) + data
    }

    protected fun track(id: Long, timescale: Long, handler: String = "vide"): ByteArray = box(
        "trak",
        box("tkhd", int(0), int(0), int(0), int(id), ByteArray(68)),
        box(
            "mdia",
            box("mdhd", int(0), int(0), int(0), int(timescale), int(0), int(0)),
            box("hdlr", int(0), int(0), name(handler), ByteArray(13)),
        ),
    )

    /** Version 1 mit Zeitangaben in 64 Bit. */
    protected fun longTrack(id: Long, timescale: Long): ByteArray = box(
        "trak",
        box("tkhd", int(VERSION_1), long(0), long(0), int(id), ByteArray(72)),
        box("mdia", box("mdhd", int(VERSION_1), long(0), long(0), int(timescale), long(0), int(0))),
    )

    protected fun defaults(id: Long, duration: Long, flags: Long = 0): ByteArray =
        box("trex", int(0), int(id), int(1), int(duration), int(0), int(flags))

    protected fun fragment(vararg tracks: ByteArray): ByteArray =
        box("moof", box("mfhd", int(0), int(1)), *tracks)

    protected fun trackHeader(id: Long, duration: Long? = null): ByteArray =
        if (duration == null) {
            box("tfhd", int(0x020000), int(id))
        } else {
            box("tfhd", int(0x020008), int(id), int(duration))
        }

    protected fun startTime(ticks: Long): ByteArray = box("tfdt", int(0), int(ticks))

    /** Einträge ohne eigene Dauer, nur mit Größe. */
    protected fun plainRun(samples: Int): ByteArray =
        box("trun", int(0x201), int(samples.toLong()), int(0), ByteArray(samples * 4))

    /** Einträge mit Dauer und Größe, dazu Datenversatz und Merkmale des ersten Eintrags. */
    protected fun timedRun(vararg durations: Long): ByteArray = box(
        "trun",
        int(0x305),
        int(durations.size.toLong()),
        int(0),
        int(0),
        join(durations.map { int(it) + int(999_999) }),
    )

    protected val media = box("mdat", ByteArray(500) { 0x55 })
    protected val start = box("ftyp", name("isom"), int(0))

    protected companion object {
        const val VERSION_1 = 0x01000000L
    }
}
