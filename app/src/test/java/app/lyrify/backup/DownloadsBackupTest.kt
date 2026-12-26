package app.lyrify.backup

import app.lyrify.backup.BackupFixtures.T0
import app.lyrify.backup.BackupFixtures.bell
import app.lyrify.backup.BackupFixtures.contents
import app.lyrify.backup.BackupFixtures.download
import app.lyrify.backup.BackupFixtures.downloads
import app.lyrify.backup.BackupFixtures.entries
import app.lyrify.backup.BackupFixtures.lantern
import app.lyrify.backup.BackupFixtures.library
import app.lyrify.backup.BackupFixtures.moved
import app.lyrify.backup.BackupFixtures.newBell
import app.lyrify.backup.BackupFixtures.newLantern
import app.lyrify.backup.BackupFixtures.newLibrary
import app.lyrify.backup.BackupFixtures.snapshot
import app.lyrify.backup.BackupFixtures.zip
import app.lyrify.backup.BackupFixtures.zipOf
import app.lyrify.downloads.DownloadFailure
import app.lyrify.downloads.DownloadSettings
import app.lyrify.downloads.DownloadState
import app.lyrify.downloads.DownloadsJson
import app.lyrify.downloads.DownloadsMemory
import app.lyrify.huddle.CardAnswer
import app.lyrify.huddle.CardSong
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

/**
 * Downloads in backups (BK1, user 2026-11-23: a backup holds every single thing): Settings > Downloads and the Downloads
 * page's list, saved and not saved, in a section of their own; never a download waiting or under way. On a new phone the
 * settings replace the phone's, as Settings do, and each download joins the list once, a saved song on its file there.
 * Made-up names only.
 */
class DownloadsBackupTest {
    private val newId = { "new" }

    /** A phone with its own downloads: one waiting, one saved long ago, and Settings > Downloads as they came. */
    private fun phone() = MemoryStores(
        downloads = DownloadsMemory(DownloadSettings(), listOf(download("d9", T0 + 5, DownloadState.Queued), download("d8", T0, DownloadState.Failed(DownloadFailure.BLOCKED)))),
    )

    @Test
    fun `Settings, Downloads and the downloads saved and not saved go into the backup and come back, never one waiting`() {
        val read = contents(zip())

        assertEquals(downloads.settings, read.downloads?.settings)
        assertEquals(listOf("d2", "d1"), read.downloads?.items?.map { it.key })
        assertEquals(downloads.items.drop(1), read.downloads?.items)
    }

    @Test
    fun `a download waiting or under way in a backup is never read, so a restore starts none`() {
        // A backup made by hand with the whole list: what waits would start downloading on this phone.
        val bytes = zipOf(
            entries(zip()).map { (name, text) ->
                name to (if (name == Section.DOWNLOADS.file) DownloadsJson.encode(downloads.copy(items = downloads.items + download("d4", T0 + 4, DownloadState.Running) + download("d5", T0 - 5, DownloadState.Queued))) else text).encodeToByteArray()
            },
        )
        val phone = phone()

        assertEquals(listOf("d2", "d1"), contents(bytes).downloads?.items?.map { it.key })
        runBlocking { RestorePlan(contents(bytes), newLibrary).apply(setOf(Section.DOWNLOADS), phone, newId) }
        assertEquals("only the phone's own waits", listOf("d9"), phone.downloads.items.filter { it.active }.map { it.key })
        assertEquals(listOf("d9", "d2", "d1", "d8"), phone.downloads.items.map { it.key })
    }

    @Test
    fun `a download twice in a backup joins the list once, the first of the two`() {
        // A backup made by hand: one key twice would be one download shown twice, and Remove would take both.
        val bytes = zipOf(
            entries(zip()).map { (name, text) ->
                name to (if (name == Section.DOWNLOADS.file) DownloadsJson.encode(downloads.copy(items = downloads.items + download("d2", T0 - 1, DownloadState.Failed(DownloadFailure.BLOCKED)))) else text).encodeToByteArray()
            },
        )
        val phone = phone()

        runBlocking { RestorePlan(contents(bytes), newLibrary).apply(setOf(Section.DOWNLOADS), phone, newId) }

        assertEquals(listOf("d9", "d2", "d1", "d8"), phone.downloads.items.map { it.key })
        assertEquals(DownloadState.Failed(DownloadFailure.OFFLINE), phone.downloads.items.first { it.key == "d2" }.state)
    }

    @Test
    fun `on a new phone the settings replace its own, each download joins the list once, the newest first, and a saved song is on its file there`() {
        val phone = phone()
        val plan = RestorePlan(contents(), newLibrary)

        val result = runBlocking { plan.apply(setOf(Section.DOWNLOADS), phone, newId) }

        assertEquals(listOf(Section.DOWNLOADS), result.restored)
        assertEquals(2, result.counts[Section.DOWNLOADS])
        assertEquals(0, result.notFound)
        assertEquals(downloads.settings, phone.downloads.settings)
        assertEquals(listOf("d9", "d2", "d1", "d8"), phone.downloads.items.map { it.key })
        assertEquals(DownloadState.Done(newLantern.path, T0 + 10), phone.downloads.items.single { it.key == "d1" }.state)
        // Restored again: nothing more.
        runBlocking { plan.apply(setOf(Section.DOWNLOADS), phone, newId) }
        assertEquals(listOf("d9", "d2", "d1", "d8"), phone.downloads.items.map { it.key })
    }

    @Test
    fun `a saved download not found here keeps its path for the file to come, but never one where another song is`() {
        // The new phone saved another download under the same free name first: its Play must not play that one as this.
        val taken = MemoryStores()
        val free = MemoryStores()

        runBlocking {
            RestorePlan(contents(), listOf(moved(bell, lantern.path, bell.durationMs))).apply(setOf(Section.DOWNLOADS), taken, newId)
            RestorePlan(contents(), newLibrary - newLantern).apply(setOf(Section.DOWNLOADS), free, newId)
        }

        assertEquals("never on another song's file", DownloadState.Done("", T0 + 10), taken.downloads.items.single { it.key == "d1" }.state)
        assertEquals("on its path there, Play once the file is", DownloadState.Done(lantern.path, T0 + 10), free.downloads.items.single { it.key == "d1" }.state)
    }

    @Test
    fun `answers to Is this the song go into the backup and come back on each copy's file there (item 142)`() {
        val yes = CardAnswer(CardSong("Paper Lantern", "Kit Calloway", "Harbour Glass", 201_000), lantern.path, yes = true)
        val no = CardAnswer(CardSong("Brass Bell", "Kit Calloway", "Harbour Glass", 187_000), "Music/Gone/Brass Bell.mp3", yes = false)
        val bytes = zip(snapshot.copy(downloads = downloads.copy(answers = listOf(yes, no))))
        val phone = phone()

        assertEquals(listOf(yes, no), contents(bytes).downloads?.answers)
        runBlocking { RestorePlan(contents(bytes), newLibrary).apply(setOf(Section.DOWNLOADS), phone, newId) }
        assertEquals(listOf(yes.copy(path = newLantern.path), no), phone.downloads.answers)
        // Restored again: nothing more. Never on another song's file here.
        runBlocking { RestorePlan(contents(bytes), newLibrary).apply(setOf(Section.DOWNLOADS), phone, newId) }
        assertEquals(listOf(yes.copy(path = newLantern.path), no), phone.downloads.answers)
        val taken = MemoryStores()
        runBlocking { RestorePlan(contents(bytes), listOf(moved(bell, lantern.path, bell.durationMs))).apply(setOf(Section.DOWNLOADS), taken, newId) }
        assertEquals(listOf(no), taken.downloads.answers)
    }

    @Test
    fun `an answer on any song of the library, saved from YouTube or not, comes back on its file, on this phone or a new one (Grok review)`() {
        val yes = CardAnswer(CardSong("Tide Bell", "Kit Calloway", "Harbour Glass", 185_000), bell.path, yes = true)
        // A backup of Downloads alone, so no other part names that song.
        val bytes = zip(BackupSnapshot(downloads = DownloadsMemory(answers = listOf(yes))))
        val same = MemoryStores()
        val new = MemoryStores()

        runBlocking {
            RestorePlan(contents(bytes), library).apply(setOf(Section.DOWNLOADS), same, newId)
            RestorePlan(contents(bytes), newLibrary).apply(setOf(Section.DOWNLOADS), new, newId)
        }

        assertEquals(listOf(yes), same.downloads.answers)
        assertEquals(listOf(yes.copy(path = newBell.path)), new.downloads.answers)
    }

    @Test
    fun `downloads that cannot be written leave the phone's as they were, and the summary says so`() {
        val phone = phone().apply { failing += Section.DOWNLOADS }
        val before = phone.downloads

        val result = runBlocking { RestorePlan(contents(), newLibrary).apply(setOf(Section.DOWNLOADS), phone, newId) }

        assertEquals(listOf(Section.DOWNLOADS), result.failed)
        assertEquals(before, phone.downloads)
    }

    @Test
    fun `a backup from before Downloads were kept has no such section, and the phone's downloads stay as they are`() {
        val phone = phone()
        val before = phone.downloads
        val older = contents(zip(snapshot.copy(downloads = null)))

        assertNull(older.downloads)
        runBlocking { RestorePlan(older, newLibrary).apply(Section.entries.toSet(), phone, newId, now = BackupFixtures.RESTORED_AT) }
        assertEquals(before, phone.downloads)
    }
}
