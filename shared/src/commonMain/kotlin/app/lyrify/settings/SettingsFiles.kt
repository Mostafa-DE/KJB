package app.lyrify.settings

import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.flowOf
import okio.FileSystem
import okio.Path

/** The iPhone's settings.json, idle: the defaults, and a change taken quietly and stored nowhere. */
internal class OkioSettingsFiles(
    private val fileSystem: FileSystem,
    file: Path,
    private val backupDir: Path,
    scope: CoroutineScope,
    private val clock: () -> Long,
    private val log: (String) -> Unit,
) : SettingsStore {
    override val settings: Flow<Settings> = flowOf(Settings())

    override suspend fun update(change: (Settings) -> Settings): Boolean = true
}
