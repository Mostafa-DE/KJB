package app.lyrify.settings

import androidx.datastore.core.CorruptionException
import androidx.datastore.core.DataStoreFactory
import androidx.datastore.core.handlers.ReplaceFileCorruptionHandler
import androidx.datastore.core.okio.OkioSerializer
import androidx.datastore.core.okio.OkioStorage
import app.lyrify.data.keepAside
import app.lyrify.data.writeWithRetries
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.emitAll
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.flow
import kotlinx.coroutines.flow.retryWhen
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.withTimeoutOrNull
import okio.BufferedSink
import okio.BufferedSource
import okio.FileSystem
import okio.IOException
import okio.Path

/**
 * [SettingsStore] on DataStore over Okio, `settings.json` at [file] as SettingsRepository keeps it on Android: the same
 * JSON, read field by field, so one a newer KJB wrote gives what this version knows; one that is not settings at all
 * first copied to [backupDir] ([keepAside]), then started over; the defaults while it cannot be read, then what it holds;
 * a failed write tried again a few times, then false. One per file and process. `syncFile` syncs by path, so
 * [fileSystem]'s paths are FileSystem.SYSTEM's.
 */
internal class OkioSettingsFiles(
    private val fileSystem: FileSystem,
    file: Path,
    private val backupDir: Path,
    scope: CoroutineScope,
    private val clock: () -> Long,
    private val log: (String) -> Unit,
) : SettingsStore {
    private val store = DataStoreFactory.create(
        storage = OkioStorage(fileSystem, JsonFile()) { file },
        corruptionHandler = ReplaceFileCorruptionHandler { Settings() },
        scope = scope,
    )

    /** Counts the changes stored: the file can be read then, so [settings] waits no longer. */
    private val stored = MutableStateFlow(0)

    /** Read again after a failed read for as long as it is collected: an iPhone woken before its first unlock cannot yet. */
    override val settings: Flow<Settings> = kept(standIn = true)

    /** [settings] with no defaults standing in: nothing until the file is read, so setup is not taken as never done (U1g). */
    val read: Flow<Settings> = kept(standIn = false)

    private fun kept(standIn: Boolean): Flow<Settings> = flow {
        var seen = stored.value
        emitAll(
            store.data.retryWhen { e, failures ->
                if (e !is IOException) return@retryWhen false
                if (failures == 0L && standIn) {
                    log("settings unreadable: ${e::class.simpleName}, using the defaults")
                    emit(Settings())
                }
                val wait = (FIRST_WAIT_MS shl failures.coerceAtMost(5).toInt()).coerceAtMost(MAX_WAIT_MS)
                withTimeoutOrNull(wait) { stored.first { it != seen } }
                seen = stored.value
                true
            },
        )
    }

    override suspend fun update(change: (Settings) -> Settings): Boolean =
        writeWithRetries(onFailure = { log("settings not written: ${it::class.simpleName}") }) { store.updateData(change) }
            .also { if (it) stored.update { count -> count + 1 } }

    /** The JSON in the file, as SettingsSerializer reads and writes it on Android. */
    private inner class JsonFile : OkioSerializer<Settings> {
        override val defaultValue: Settings = Settings()

        override suspend fun readFrom(source: BufferedSource): Settings {
            val bytes = source.readByteArray()
            return SettingsJson.decode(bytes.decodeToString())
                ?: throw CorruptionException("Unreadable settings, kept as ${keepAside(fileSystem, backupDir, "settings", bytes, clock, log)}")
        }

        override suspend fun writeTo(t: Settings, sink: BufferedSink) {
            sink.write(SettingsJson.encode(t).encodeToByteArray())
        }
    }

    private companion object {
        const val FIRST_WAIT_MS: Long = 1_000
        const val MAX_WAIT_MS: Long = 30_000
    }
}
