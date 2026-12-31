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
 * Eine beschädigte Datei wird zur Seite gelegt und durch den Startwert ersetzt.
 */
class JsonStore<T : Any>(
    private val file: File,
    private val serializer: KSerializer<T>,
    private val default: T,
) {
    private val mutex = Mutex()
    private var loaded = false
    private var dirty = false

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
        return try {
            json.decodeFromString(serializer, file.readText())
        } catch (_: IOException) {
            default
        } catch (_: IllegalArgumentException) {
            // SerializationException gehört dazu.
            setAside()
            default
        }
    }

    private fun setAside() {
        try {
            val target = File(file.parentFile, file.name + ".defekt")
            Files.move(file.toPath(), target.toPath(), StandardCopyOption.REPLACE_EXISTING)
        } catch (_: IOException) {
            // Dann wird die Datei beim nächsten Schreiben ersetzt.
        }
    }

    private fun write(value: T): Boolean {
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
        val json = Json {
            ignoreUnknownKeys = true
            coerceInputValues = true
        }
    }
}
