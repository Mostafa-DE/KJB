package app.lyrify.ui

import android.content.Intent
import app.lyrify.SHARED_SOURCE_ROOTS
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertThrows
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.File
import kotlin.io.path.createTempDirectory
import javax.xml.parsers.DocumentBuilderFactory
import org.w3c.dom.Element

/**
 * Share: songs as their files, lyrics as text or as the `.lrc`, a crash report as text, as the share sheet gets them.
 * Made-up names and lines only.
 */
class ShareTest {
    private fun shared(id: Long, type: String?, title: String) = SharedSong("content://media/external/audio/media/$id", type, title)

    private val lantern = shared(11, "audio/mpeg", "Paper Lantern")
    private val bell = shared(12, "audio/mpeg", "Tide Bell")
    private val water = shared(13, "audio/flac", "Low Water")
    private val several: (Int) -> String = { "$it songs" }

    // Songs

    @Test
    fun `one song goes as ACTION_SEND with its file, its own type, the read grant and its title as the subject`() {
        val request = songsShare(listOf(lantern), several)
        assertEquals(Intent.ACTION_SEND, request.action)
        assertEquals("audio/mpeg", request.type)
        assertEquals(listOf("content://media/external/audio/media/11"), request.streams)
        assertEquals(Intent.FLAG_GRANT_READ_URI_PERMISSION, request.flags)
        assertEquals("Paper Lantern", request.subject)
        assertNull(request.text)
    }

    @Test
    fun `several songs of one type go as ACTION_SEND_MULTIPLE with that type, every file in order, and the count as the subject`() {
        val request = songsShare(listOf(bell, lantern), several)
        assertEquals(Intent.ACTION_SEND_MULTIPLE, request.action)
        assertEquals("audio/mpeg", request.type)
        assertEquals(listOf("content://media/external/audio/media/12", "content://media/external/audio/media/11"), request.streams)
        assertEquals(Intent.FLAG_GRANT_READ_URI_PERMISSION, request.flags)
        assertEquals("2 songs", request.subject)
    }

    @Test
    fun `a mix of types goes as audio star, and so does a song without a type`() {
        assertEquals("audio/*", songsShare(listOf(lantern, water, bell), several).type)
        assertEquals("audio/*", songsShare(listOf(shared(14, null, "Salt Road")), several).type)
        assertEquals("audio/*", songsShare(listOf(lantern, shared(14, null, "Salt Road")), several).type)
        assertEquals(Intent.ACTION_SEND_MULTIPLE, songsShare(listOf(lantern, water, bell), several).action)
    }

    @Test
    fun `up to 500 songs go in one share, more are refused rather than cut`() {
        assertTrue(fitsOneShare(1))
        assertTrue(fitsOneShare(SHARE_SONGS_MAX))
        assertFalse(fitsOneShare(SHARE_SONGS_MAX + 1))
        assertFalse(fitsOneShare(0))
        val most = (1L..SHARE_SONGS_MAX).map { shared(it, "audio/mpeg", "Song $it") }
        assertEquals(SHARE_SONGS_MAX, songsShare(most, several).streams.size)
        assertThrows(IllegalArgumentException::class.java) { songsShare(most + shared(9_999, "audio/mpeg", "One more"), several) }
        assertThrows(IllegalArgumentException::class.java) { songsShare(emptyList(), several) }
    }

    // Starting the share sheet

    @Test
    fun `a read grant Android rejects ends as a failed share of those songs, never a crash`() {
        // A song deleted, trashed or on a card taken out after it was found: the grant check throws SecurityException.
        val rejected = runCatching { launchShare(3) { throw SecurityException("no read access to a made-up uri") } }
        assertEquals(Result.success(Shared.Failed(3)), rejected)
        assertEquals(Shared.Opened, launchShare(1) {})
    }

    @Test
    fun `any other error while starting is not hidden`() {
        assertThrows(IllegalStateException::class.java) { launchShare(1) { throw IllegalStateException("a made-up bug") } }
    }

    // Lyrics. ShareSheetsTest has the rest; this one is Android's, as the iPhone's patterns know no such digit.

    @Test
    fun `a time that makes no number, on its own line and beside one that does, is not shared`() {
        val untold = "[0:\uD835\uDFCE]First made-up line\n[00:04.00][0:\uD835\uDFCE]Second made-up line\n"
        assertEquals(LyricsShare.SYNCED, lyricsShare(untold, null))
        assertEquals("Paper Lantern\n\nSecond made-up line", lyricsText("Paper Lantern", null, untold))
    }

    // The lyrics' two shares

    @Test
    fun `As text goes as ACTION_SEND text plain with the words, the title as subject and preview, and no file`() {
        val request = lyricsTextShare("Paper Lantern", "Paper Lantern\n\nFirst made-up line")
        assertEquals(Intent.ACTION_SEND, request.action)
        assertEquals("text/plain", request.type)
        assertEquals("Paper Lantern\n\nFirst made-up line", request.text)
        assertEquals("Paper Lantern", request.subject)
        assertEquals("Paper Lantern", request.title)
        assertEquals(emptyList<String>(), request.streams)
        assertEquals(0, request.flags)
    }

    @Test
    fun `Lyrics file goes as ACTION_SEND of the lrc as a text file, with the read grant and the title as the subject`() {
        val uri = "content://app.lyrify.share/lyrics/01%20Paper%20Lantern.lrc"
        val request = lyricsFileShare(uri, "Paper Lantern")
        assertEquals(Intent.ACTION_SEND, request.action)
        assertEquals("text/plain", request.type)
        assertEquals(listOf(uri), request.streams)
        assertEquals(Intent.FLAG_GRANT_READ_URI_PERMISSION, request.flags)
        assertEquals("Paper Lantern", request.subject)
        assertNull(request.text)
    }

    @Test
    fun `KJB types a shared lrc itself, as text, whatever your phone's Android maps the name to`() {
        // MimeTypeMap types .lrc as application/lrc on some Android versions and not at all on others.
        assertEquals("text/plain", shareType("01 Paper Lantern.lrc"))
        assertEquals("text/plain", shareType("02 TIDE BELL.LRC"))
        assertNull("KJB shares nothing else through its provider", shareType("cover.jpg"))
        assertNull(shareType("lrc"))
        // And a recap's picture, which KJB drew itself.
        assertEquals("image/png", shareType("kjb-recap-2026-10.png"))
    }

    // A recap's picture

    @Test
    fun `a recap goes as ACTION_SEND of its picture, a PNG with the read grant, the month as the subject`() {
        val uri = "content://app.lyrify.share/lyrics/1800000000000/kjb-recap-2026-10.png"
        val request = recapImageShare(uri, "Your October")
        assertEquals(Intent.ACTION_SEND, request.action)
        assertEquals("image/png", request.type)
        assertEquals(listOf(uri), request.streams)
        assertEquals(Intent.FLAG_GRANT_READ_URI_PERMISSION, request.flags)
        assertEquals("Your October", request.subject)
        assertNull(request.text)
    }

    @Test
    fun `a recap's picture that could not be made says so in its own words`() {
        assertTrue(File("src/main/res/values/strings_insights.xml").readText().contains("""<string name="insights_share_failed">Couldn\'t make the picture</string>"""))
        assertTrue(File("src/main/java/app/lyrify/ui/Share.kt").readText().contains("Shared.NoPicture -> resources.getString(R.string.insights_share_failed)"))
    }

    @Test
    fun `a file to share goes in a folder of its own in the cache's share folder, and copies older than a day go`() {
        val cache = createTempDirectory("kjb-share").toFile()
        val old = File(cache, "share/1000").apply { mkdirs() }
        File(old, "kjb-recap-2026-09.png").writeBytes(byteArrayOf(1))
        old.setLastModified(1_000)
        val now = 1_000 + 24 * 3_600_000L + 1

        val copy = shareCopy(cache, "kjb-recap-2026-10.png", byteArrayOf(7, 8, 9), now)

        assertEquals(File(cache, "share/$now/kjb-recap-2026-10.png"), copy)
        assertEquals(listOf<Byte>(7, 8, 9), copy.readBytes().toList())
        assertFalse(old.exists())
        cache.deleteRecursively()
    }

    // A crash report

    @Test
    fun `a crash report goes as ACTION_SEND text plain with its text and KJB's subject, and no file`() {
        val request = crashReportShare("java.lang.IllegalStateException\n\tat app.lyrify.Made.up(Made.kt:1)")
        assertEquals(Intent.ACTION_SEND, request.action)
        assertEquals("text/plain", request.type)
        assertEquals("java.lang.IllegalStateException\n\tat app.lyrify.Made.up(Made.kt:1)", request.text)
        assertEquals("KJB crash report", request.subject)
        assertEquals(emptyList<String>(), request.streams)
        assertEquals(0, request.flags)
    }

    // KJB does not offer itself

    /** The activities of KJB's manifests (main and debug) that take a share (SEND or SEND_MULTIPLE), by class name. */
    private fun manifestShareTargets(): Set<String> = listOf("src/main/AndroidManifest.xml", "src/debug/AndroidManifest.xml").map(::File).filter(File::isFile).flatMap { file ->
        val activities = DocumentBuilderFactory.newInstance().newDocumentBuilder().parse(file).getElementsByTagName("activity")
        (0 until activities.length).map { activities.item(it) as Element }.filter { activity ->
            val actions = activity.getElementsByTagName("action")
            (0 until actions.length).any { (actions.item(it) as Element).getAttribute("android:name") in SHARE_ACTIONS }
        }.map { activity -> activity.getAttribute("android:name").let { if (it.startsWith(".")) "app.lyrify$it" else it } }
    }.toSet()

    @Test
    fun `KJB's own share sheets leave out every activity of KJB's that takes a share`() {
        assertEquals(setOf("app.lyrify.ui.MainActivity", "app.lyrify.ui.SaveToKjbActivity"), manifestShareTargets())
        assertEquals(manifestShareTargets(), OWN_SHARE_TARGETS.toSet())
    }

    @Test
    fun `every share sheet KJB opens is the share helper's`() {
        val choosers = (listOf("src/main/java") + SHARED_SOURCE_ROOTS).flatMap { root -> File(root).walkTopDown().filter { it.isFile && it.extension == "kt" && "createChooser(" in it.readText() } }.map { it.name }
        assertEquals(listOf("Share.kt"), choosers)
    }

    private companion object {
        val SHARE_ACTIONS = setOf(Intent.ACTION_SEND, Intent.ACTION_SEND_MULTIPLE)
    }
}
