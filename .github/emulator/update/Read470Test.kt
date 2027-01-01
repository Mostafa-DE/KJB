package app.lyrify.backup

import android.app.Application
import android.content.Context
import android.os.Looper
import androidx.datastore.dataStoreFile
import androidx.test.core.app.ApplicationProvider
import app.lyrify.huddle.HuddleFiles
import app.lyrify.huddle.HuddleGraph
import app.lyrify.huddle.HuddleJson
import app.lyrify.library.VOLUME
import app.lyrify.library.song
import app.lyrify.player.PlaceFile
import app.lyrify.player.PlayerCore
import app.lyrify.player.PlayerGraph
import app.lyrify.player.QueueFiles
import app.lyrify.player.queuesStore
import java.io.File
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.async
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.Config

/**
 * For the old version's tree and the new one (release checks 2 and 3): the files of a phone in PHONE_DIR, read by this
 * version's real stores and written to READ_TO as a backup and huddle.json. A store that cannot be read fails it: KJB leaves
 * such a file as it is, so comparing files alone would call it kept. With RESTORE, a backup.zip so written is restored into
 * the phone first, as KJB does once the file is picked; the phone's songs are those of IDS (Fill470Test).
 */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35], application = Application::class)
class Read470Test {
    @Test
    fun `every store of the phone reads`() {
        val app: Context = ApplicationProvider.getApplicationContext()
        val to = File(System.getenv("READ_TO")!!).apply { mkdirs() }
        File(System.getenv("PHONE_DIR")!!).copyRecursively(app.dataDir, overwrite = true)
        coreWithoutCamp(app)
        val done = CoroutineScope(Dispatchers.IO).async {
            // A restore finds a song by what the backup says of it.
            val songs = File(System.getenv("IDS")!!).readLines().map { song(it.substringBefore('\t').removePrefix(VOLUME), id = it.substringAfter('\t').toLong()) }
            System.getenv("RESTORE")?.let { backup ->
                val made = (1..99).iterator()
                val back = RestorePlan(BackupFixtures.contents(File(backup).readBytes()), songs).apply(Section.entries.toSet(), AppBackupStores(app), { "made${made.next()}" }, now = BackupFixtures.RESTORED_AT)
                assertEquals("a part not restored", emptyList<Section>(), back.failed)
            }
            // Huddle's own part needs its graph, which names a server: its file and its tables are read apart. An empty part in its
            // place has no passphrase, so every queue is written as it is kept.
            val read = AppBackupStores(app).snapshot().copy(huddle = "{}")
            assertTrue("a store not read: ${read.stores.map { it != null }}", read.stores.none { it == null })
            File(to, "backup.zip").outputStream().use { BackupBundle.write(read, songs, "check", BackupFixtures.T0, it) }
            val huddle = HuddleFiles.of(app)
            val state = huddle.state.first()
            assertTrue("Huddle not read", huddle.readable)
            File(to, "huddle.json").writeText(HuddleJson.encode(state))
        }
        while (!done.isCompleted) {
            shadowOf(Looper.getMainLooper()).idle()
            Thread.sleep(5)
        }
        runBlocking { done.await() }
        noHuddle()
    }

    /**
     * The app's own player core asks the Camp about every queue it reads or writes, which makes Huddle's graph, and that
     * tries the server for a phone with friends. This one, on the same files, has no Camp to ask.
     */
    private fun coreWithoutCamp(app: Context) {
        val log: (String) -> Unit = { println("KJB: $it") }
        val store = queuesStore(app.dataStoreFile("queues.json"), app.filesDir, CoroutineScope(Dispatchers.IO + SupervisorJob()), System::currentTimeMillis, log)
        val files = QueueFiles(store, PlaceFile(File(app.filesDir, "playback.json"), log), Dispatchers.IO.limitedParallelism(1), log)
        field(PlayerGraph::class.java, "core").set(PlayerGraph, PlayerCore(files, CoroutineScope(SupervisorJob() + Dispatchers.Main.immediate), System::currentTimeMillis, log = log))
    }

    private fun noHuddle() = assertNull("Huddle's graph was made", field(HuddleGraph::class.java, "huddle").get(HuddleGraph))

    private fun field(of: Class<*>, name: String) = of.getDeclaredField(name).apply { isAccessible = true }
}
