package de.zivi.flimmerkiste.data

import java.io.File
import java.io.FileOutputStream
import java.io.IOException
import java.nio.file.Files
import java.nio.file.StandardCopyOption
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import kotlinx.serialization.KSerializer
import kotlinx.serialization.json.Json

/**
 * Hält einen Wert im Speicher und als JSON-Datei.
 *
 * Geschrieben wird zuerst in eine Nebendatei, die dann in einem Schritt an die richtige Stelle rückt.
 * Eine beschädigte Datei wird zur Seite gelegt und durch den Startwert ersetzt. Auch eine, die sich nur nicht
 * lesen ließ, wird nie überschrieben, sondern vorher umbenannt.
 */
class JsonStore<T : Any>(
    private val file: File,
    private val serializer: KSerializer<T>,
    private val default: T,
) {
    private val mutex = Mutex()
    private var loaded = false
    private var dirty = false

    /** Die Datei ließ sich nicht lesen, kann aber in Ordnung sein. Vor dem Schreiben muss sie in Sicherheit. */
    private var mustRescue = false

    private val mutableState = MutableStateFlow<T?>(null)

    /** null, solange noch nicht geladen wurde. */
    val state: StateFlow<T?> = mutableState.asStateFlow()

    suspend fun load(): T = mutex.withLock { current() }

    /** Ändert den Wert. Mit [save] = false bleibt er bis zum nächsten [flush] nur im Speicher. */
    suspend fun update(save: Boolean = true, transform: (T) -> T): T = withContext(NonCancellable) {
        mutex.withLock {
            val old = current()
            val new = transform(old)
            if (new != old) {
                mutableState.value = new
                dirty = true
            }
            if (save) writeIfDirty(new)
            new
        }
    }

    suspend fun flush() {
        withContext(NonCancellable) {
            mutex.withLock { writeIfDirty(current()) }
        }
    }

    private suspend fun current(): T {
        val known = mutableState.value
        if (loaded && known != null) return known
        val value = withContext(Dispatchers.IO) { read() }
        loaded = true
        mutableState.value = value
        return value
    }

    private suspend fun writeIfDirty(value: T) {
        if (!dirty) return
        // Schlägt das Schreiben fehl, etwa bei vollem Speicher, versucht es die nächste Änderung erneut.
        dirty = !withContext(Dispatchers.IO) { write(value) }
    }

    private fun read(): T {
        if (!file.exists()) return default
        repeat(READ_ATTEMPTS) { attempt ->
            if (attempt > 0) Thread.sleep(RETRY_MS)
            try {
                return json.decodeFromString(serializer, file.readText())
            } catch (_: IOException) {
                // Vielleicht klappt es gleich.
            } catch (_: IllegalArgumentException) {
                // SerializationException gehört dazu.
                mustRescue = !setAside()
                return default
            }
        }
        mustRescue = true
        return default
    }

    private fun setAside(): Boolean =
        try {
            val target = File(file.parentFile, file.name + ".defekt")
            Files.move(file.toPath(), target.toPath(), StandardCopyOption.REPLACE_EXISTING)
            true
        } catch (_: IOException) {
            false
        }

    /** Legt die ungelesene Datei unter einem freien Namen ab. Eine frühere Sicherung wird nie ersetzt. */
    private fun rescue(): Boolean {
        if (!file.exists()) return true
        return try {
            val target = generateSequence(1) { it + 1 }
                .map { File(file.parentFile, "${file.name}.gesichert$it") }
                .first { !it.exists() }
            Files.move(file.toPath(), target.toPath())
            true
        } catch (_: IOException) {
            false
        }
    }

    private fun write(value: T): Boolean {
        if (mustRescue && !rescue()) return false
        mustRescue = false
        val temporary = File(file.parentFile, file.name + ".neu")
        return try {
            file.parentFile?.mkdirs()
            FileOutputStream(temporary).use { stream ->
                stream.write(json.encodeToString(serializer, value).toByteArray(Charsets.UTF_8))
                stream.flush()
                stream.fd.sync()
            }
            Files.move(
                temporary.toPath(),
                file.toPath(),
                StandardCopyOption.REPLACE_EXISTING,
                StandardCopyOption.ATOMIC_MOVE,
            )
            true
        } catch (_: IOException) {
            temporary.delete()
            false
        }
    }

    private companion object {
        const val READ_ATTEMPTS = 3
        const val RETRY_MS = 100L

        val json = Json {
            ignoreUnknownKeys = true
            coerceInputValues = true
        }
    }
}
