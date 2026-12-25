package app.lyrify.settings

import androidx.datastore.core.CorruptionException
import androidx.datastore.core.DataStoreFactory
import androidx.datastore.core.handlers.ReplaceFileCorruptionHandler
import androidx.datastore.core.okio.OkioSerializer
import androidx.datastore.core.okio.OkioStorage
import app.lyrify.data.ReadAgain
import app.lyrify.data.SyncedMoves
import app.lyrify.data.keepAside
import app.lyrify.data.writeWithRetries
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.filterNotNull
import okio.BufferedSink
import okio.BufferedSource
import okio.FileSystem
import okio.IOException
import okio.Path

/**
 * [SettingsStore] on DataStore over Okio, `settings.json` at [file] as SettingsRepository keeps it on Android: the same
 * JSON, read field by field, so one a newer KJB wrote gives what this version knows; one that is not settings at all
 * first copied to [backupDir] ([keepAside]), then started over; while it cannot be read a new collector gets the defaults,
 * then what it holds, and one that has it keeps it; a failed write tried again a few times, then false. One per file and
 * process. `syncFile` syncs by path, so [fileSystem]'s paths are FileSystem.SYSTEM's.
 */
internal class OkioSettingsFiles(
    private val fileSystem: FileSystem,
    private val file: Path,
    private val backupDir: Path,
    scope: CoroutineScope,
    private val clock: () -> Long,
    sync: (Path) -> Unit,
    private val log: (String) -> Unit,
) : SettingsStore {
    private val store = DataStoreFactory.create(
        storage = OkioStorage(SyncedMoves(fileSystem, sync), JsonFile()) { file },
        corruptionHandler = ReplaceFileCorruptionHandler { Settings() },
        scope = scope,
    )

    private val reads = ReadAgain()

    override val settings: Flow<Settings> = reads.reading(store.data) { e ->
        log("settings unreadable: ${e::class.simpleName}, using the defaults")
        Settings()
    }

    /** [settings] with no defaults standing in: nothing until the file is read, so setup is not taken as never done (U1g). */
    val read: Flow<Settings> = reads.reading<Settings?>(store.data) { null }.filterNotNull()

    /** What the file holds, read on this thread for the first frame; null where [read] has to say: none, not to be read, or no settings. */
    fun now(): Settings? = try {
        SettingsJson.decode(fileSystem.read(file) { readUtf8() })
    } catch (_: IOException) {
        null
    }

    override suspend fun update(change: (Settings) -> Settings): Boolean =
        writeWithRetries(onFailure = { log("settings not written: ${it::class.simpleName}") }) { store.updateData(change) }
            .also { if (it) reads.worked() }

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
}
