package app.lyrify.reading

import android.content.Context
import android.util.Log
import androidx.datastore.core.CorruptionException
import androidx.datastore.core.DataStore
import androidx.datastore.core.DataStoreFactory
import androidx.datastore.core.Serializer
import androidx.datastore.core.handlers.ReplaceFileCorruptionHandler
import androidx.datastore.dataStoreFile
import app.lyrify.LOG_TAG
import app.lyrify.data.writeWithRetries
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.catch
import kotlinx.serialization.Serializable
import kotlinx.serialization.SerializationException
import kotlinx.serialization.json.Json
import java.io.File
import java.io.IOException
import java.io.InputStream
import java.io.OutputStream

/**
 * A PDF's view (4.3, 4.7), per record: fit the page's width or the [wholePage], [crop] its white margins, [night], its
 * [pageOrder] (LTR or RTL, from the text once read) and each page's quarter [turns] (Rotate page).
 */
@Serializable
data class ReaderLook(
    val wholePage: Boolean = false,
    val crop: Boolean = false,
    val night: Boolean = false,
    val turns: Map<Int, Int> = emptyMap(),
    val pageOrder: String? = null,
)

/** 4.7's reading settings, `reader.json`: each record's [ReaderLook] by its id. */
@Serializable
data class ReaderSettings(val records: Map<String, ReaderLook> = emptyMap())

/**
 * Reads and writes [ReaderSettings]; a file that is not settings at all is kept as [aside] (the newest only, as BookStore
 * keeps books.json) and starts over.
 */
internal class ReaderSettingsSerializer(private val aside: File) : Serializer<ReaderSettings> {
    override val defaultValue: ReaderSettings = ReaderSettings()

    override suspend fun readFrom(input: InputStream): ReaderSettings {
        val bytes = input.readBytes()
        return try {
            JSON.decodeFromString(ReaderSettings.serializer(), bytes.decodeToString())
        } catch (e: SerializationException) {
            aside.writeBytes(bytes)
            throw CorruptionException("Unreadable reader settings, kept as ${aside.name}", e)
        }
    }

    override suspend fun writeTo(t: ReaderSettings, output: OutputStream) {
        output.write(JSON.encodeToString(ReaderSettings.serializer(), t).encodeToByteArray())
    }

    private companion object {
        val JSON = Json { ignoreUnknownKeys = true }
    }
}

/** The reading settings' DataStore at [file]: one per file and process. An unreadable file is kept beside it, `reader-corrupt.json`. */
internal fun readerStore(file: File, scope: CoroutineScope): DataStore<ReaderSettings> =
    DataStoreFactory.create(
        serializer = ReaderSettingsSerializer(File(file.parentFile, "reader-corrupt.json")),
        corruptionHandler = ReplaceFileCorruptionHandler { ReaderSettings() },
        scope = scope,
        produceFile = { file },
    )

/** [ReaderSettings] on a DataStore (the BookStore pattern); a failed write is retried a few times, then reported. */
class ReaderSettingsStore internal constructor(private val store: DataStore<ReaderSettings>, private val log: (String) -> Unit) {
    /** The settings; empty while the file cannot be read. */
    val state: Flow<ReaderSettings> = store.data.catch { e ->
        if (e !is IOException) throw e
        log("reader settings unreadable: ${e.javaClass.simpleName}")
        emit(ReaderSettings())
    }

    /** Record [recordId]'s view; false when it could not be written. */
    suspend fun put(recordId: String, look: ReaderLook): Boolean =
        writeWithRetries(onFailure = { log("reader settings not written: ${it.javaClass.simpleName}") }) { store.updateData { it.copy(records = it.records + (recordId to look)) } }

    companion object {
        private var shared: ReaderSettingsStore? = null

        /** The app's: app-private `files/datastore/reader.json`. One per process. */
        @Synchronized
        fun of(context: Context): ReaderSettingsStore = shared ?: ReaderSettingsStore(
            readerStore(context.applicationContext.dataStoreFile("reader.json"), CoroutineScope(Dispatchers.IO + SupervisorJob())),
        ) { Log.w(LOG_TAG, it) }.also { shared = it }
    }
}
