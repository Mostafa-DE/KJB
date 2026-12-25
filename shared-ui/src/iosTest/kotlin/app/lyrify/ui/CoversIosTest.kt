package app.lyrify.ui

import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.getValue
import androidx.compose.runtime.key
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.toPixelMap
import androidx.compose.ui.test.ComposeUiTest
import androidx.compose.ui.test.ExperimentalTestApi
import androidx.compose.ui.test.captureToImage
import androidx.compose.ui.test.onRoot
import androidx.compose.ui.test.v2.runComposeUiTest
import androidx.compose.ui.unit.dp
import app.lyrify.data.LedgerState
import app.lyrify.library.LibraryState
import app.lyrify.library.PlaylistsState
import app.lyrify.library.Song
import app.lyrify.library.SongPicture
import app.lyrify.library.SongRef
import app.lyrify.settings.Settings
import kotlinx.cinterop.ExperimentalForeignApi
import kotlinx.cinterop.alloc
import kotlinx.cinterop.convert
import kotlinx.cinterop.memScoped
import kotlinx.cinterop.ptr
import kotlinx.cinterop.reinterpret
import kotlinx.cinterop.sizeOf
import kotlinx.cinterop.value
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.async
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.flow.updateAndGet
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeoutOrNull
import okio.Buffer
import okio.FileSystem
import platform.Foundation.NSNotificationCenter
import platform.UIKit.UIApplicationDidReceiveMemoryWarningNotification
import platform.darwin.KERN_SUCCESS
import platform.darwin.TASK_VM_INFO
import platform.darwin.integer_tVar
import platform.darwin.mach_msg_type_number_tVar
import platform.darwin.mach_task_self_
import platform.darwin.task_info
import platform.darwin.task_vm_info_data_t
import platform.posix.usleep
import kotlin.test.AfterTest
import kotlin.test.BeforeTest
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertNull
import kotlin.test.assertTrue
import kotlin.time.Duration.Companion.milliseconds
import kotlin.time.Duration.Companion.seconds
import kotlin.time.TimeSource

/** The iPhone's covers: a song's picture as the screens draw it, from its file in KJB's folder (I4-D7). */
@OptIn(ExperimentalTestApi::class)
class CoversIosTest {
    private val own = OwnSettings(library = true)

    @BeforeTest
    fun open() {
        coverPort = IosCovers
        own.start()
    }

    @AfterTest
    fun close() {
        appCovers = IosCovers
        own.close()
    }

    private fun green(side: Int = 300): ByteArray = jpegOf(side, side, 0.0, 1.0, 0.0)

    private fun red(side: Int = 300): ByteArray = jpegOf(side, side, 1.0, 0.0, 0.0)

    private fun write(path: String, bytes: ByteArray) {
        val file = own.songs / path
        FileSystem.SYSTEM.createDirectories(checkNotNull(file.parent))
        FileSystem.SYSTEM.write(file) { write(bytes) }
    }

    /** A FLAC file of no sound, with [picture] as its front cover. */
    private fun flac(picture: ByteArray?): ByteArray {
        val block = Buffer().writeInt(3).writeInt(10).writeUtf8("image/jpeg").writeInt(0).write(ByteArray(16))
        if (picture != null) block.writeInt(picture.size).write(picture)
        val made = Buffer().writeUtf8("fLaC").writeInt(if (picture == null) 0x80000022.toInt() else 0x22).write(ByteArray(34))
        if (picture != null) made.writeInt(0x86000000.toInt() or block.size.toInt()).writeAll(block)
        return made.readByteArray()
    }

    private fun song(path: String) =
        Song(SongRef("kjb-docs:/$path"), "Tide Bell", "Wren", null, null, 200_000, null, null, null, null, "", null, null, 4_000_000, "audio/flac")

    /** How much of the screen is [color]: a cover's, as nothing else here has it. */
    private fun ComposeUiTest.shows(color: Color): Boolean {
        val drawn = onRoot().captureToImage().toPixelMap()
        var found = 0
        for (x in 0 until drawn.width step 4) for (y in 0 until drawn.height step 4) {
            val at = drawn[x, y]
            if (listOf(at.red - color.red, at.green - color.green, at.blue - color.blue).all { it in -0.15f..0.15f }) found++
        }
        return found > 10
    }

    private fun ComposeUiTest.waitFor(color: Color, what: String) = waitUntil(what, 10_000) { shows(color) }

    private fun ComposeUiTest.halfASecond() {
        val begun = TimeSource.Monotonic.markNow()
        waitUntil("half a second", 10_000) { begun.elapsedNow() > 500.milliseconds }
    }

    /** The songs' covers through [SongCover], each look at a file in [looks], and each read in [reads] as it begins and held until [go]. */
    private inner class Counted(bytesMax: Int = FileCovers.COVER_BYTES) {
        val looks = MutableStateFlow<List<String>>(emptyList())
        val reads = MutableStateFlow<List<String>>(emptyList())
        val go = MutableStateFlow(true)
        val atOnce = MutableStateFlow(0)
        val most = MutableStateFlow(0)
        val covers = FileCovers(bytesMax, find = { path -> looks.update { it + path }.let { SongPicture.of(path) } }, read = { picture ->
            reads.update { it + picture.file.name }
            val now = atOnce.updateAndGet { it + 1 }
            most.update { maxOf(it, now) }
            runBlocking { withTimeoutOrNull(20.seconds) { go.first { it } } }
            atOnce.update { it - 1 }
            picture.read()
        }).also { appCovers = it }
    }

    private fun art(path: String) = SongArt("kjb-docs:/$path")

    @Test
    fun aSongsRowShowsThePictureInItsFile() = runComposeUiTest {
        write("Low Harbour/tide.flac", flac(green()))
        val song = song("Low Harbour/tide.flac")
        setContent {
            val ledger = remember { mutableStateOf(LedgerState()) }
            CompositionLocalProvider(LocalToasts provides rememberToastState(null), LocalUiGraph provides IosUiGraph, LocalLedger provides ledger) {
                LyrifyTheme {
                    SongRow(song, remember { LibraryUi(LibraryState.Loading, Settings(), PlaylistsState(), ledger) }, selecting = false, selected = false, onTap = {}, onLongPress = null, onMore = {})
                }
            }
        }
        waitFor(Color.Green, "the row has the file's picture")
    }

    @Test
    fun aSongWithoutAPictureTakesItsFoldersAsOnAndroidAndOneInNoFolderNone() = runComposeUiTest {
        write("Low Harbour/tide.flac", flac(null))
        write("Low Harbour/scan.jpg", red())
        write("Low Harbour/AlbumArt.jpg", green())
        write("loose.flac", flac(null))
        write("poster.jpg", green())
        write("Download/reed.flac", flac(null))
        write("Download/poster.jpg", green())
        var path by mutableStateOf("Low Harbour/tide.flac")
        setContent { LyrifyTheme { SongCover(SongArt("kjb-docs:/$path")) } }
        waitFor(Color.Green, "the album's picture")
        // Half a second for a picture that must not come.
        for (none in listOf("loose.flac", "Download/reed.flac")) {
            path = none
            halfASecond()
            assertFalse(shows(Color.Green), none)
        }
    }

    @Test
    fun aPictureChangedInTheFileIsTheRowsTheNextTimeItIsShown() = runComposeUiTest {
        write("Low Harbour/tide.flac", flac(green()))
        var shown by mutableStateOf(true)
        setContent { LyrifyTheme { Box { if (shown) SongCover(SongArt("kjb-docs:/Low Harbour/tide.flac")) } } }
        waitFor(Color.Green, "the first picture")
        shown = false
        waitForIdle()
        write("Low Harbour/tide.flac", flac(red(320)))
        shown = true
        waitFor(Color.Red, "the new picture")
    }

    @Test
    fun threePlacesThatAskForASongAtOnceReadItsFileOnce() = runComposeUiTest {
        write("Low Harbour/tide.flac", flac(green(1_200)))
        val counted = Counted()
        counted.go.value = false
        setContent { LyrifyTheme { Column { listOf(48.dp, 56.dp, 200.dp).forEach { SongCover(art("Low Harbour/tide.flac"), size = it) } } } }
        waitUntil("the read begins", 10_000) { counted.reads.value.isNotEmpty() }
        halfASecond()
        counted.go.value = true
        waitUntil("the largest place has its size", 10_000) { counted.covers.bytes >= 320 * 320 * 4 }
        waitFor(Color.Green, "it is drawn")
        assertEquals(listOf("tide.flac"), counted.reads.value)
    }

    @Test
    fun rowsThatLeftBeforeTheirTurnAreNeverReadAndThreeAreReadAtOnce() = runComposeUiTest {
        val all = List(12) { "Low Harbour/$it.flac" }.onEach { write(it, flac(green())) }
        val counted = Counted()
        counted.go.value = false
        var shown by mutableStateOf(all.take(11))
        setContent { LyrifyTheme { Column { shown.forEach { path -> key(path) { SongCover(art(path), size = 20.dp) } } } } }
        waitUntil("three begin", 10_000) { counted.reads.value.size == 3 }
        halfASecond()
        val begun = counted.reads.value
        assertEquals(3, begun.size, "the others wait")
        // Those three reads go on without their rows, whose turns the next rows have at once: these wait for a read, and leave too.
        shown = all.subList(3, 6)
        waitUntil("the next three have the turns", 10_000) { counted.looks.value.takeLast(3).toSet() == all.subList(3, 6).map { "kjb-docs:/$it" }.toSet() }
        halfASecond()
        shown = all.takeLast(1)
        waitForIdle()
        counted.go.value = true
        waitFor(Color.Green, "the row on the screen has its cover")
        halfASecond()
        assertEquals(begun + "11.flac", counted.reads.value)
        assertEquals(3, counted.most.value)
    }

    @Test
    fun ofTwelveSongsOnAScreenNoMoreThanThreeAreReadAndNotYetScaled() = runComposeUiTest {
        val all = List(12) { "Low Harbour/$it.flac" }.onEach { write(it, flac(green())) }
        val counted = Counted()
        assertTrue(counted.covers.scaling.tryLock(), "nothing is scaled till the test lets it")
        setContent { LyrifyTheme { Column { all.forEach { path -> SongCover(art(path), size = 20.dp) } } } }
        waitUntil("three are read", 10_000) { counted.reads.value.size >= 3 && counted.atOnce.value == 0 }
        halfASecond()
        assertEquals(3, counted.reads.value.size, "the others wait for a scaled cover")
        counted.covers.scaling.unlock()
        waitUntil("all twelve arrive", 10_000) { counted.covers.bytes == 12 * 192 * 192 * 4 }
        assertEquals(List(12) { "$it.flac" }.toSet(), counted.reads.value.toSet())
        assertEquals(12, counted.reads.value.size)
    }

    @Test
    fun aRowThatLeavesWhileItsCoverWaitsToBeScaledGivesItsTurnBackAtOnce() = runComposeUiTest {
        val all = List(6) { "Low Harbour/$it.flac" }.onEach { write(it, flac(green())) }
        val counted = Counted()
        assertTrue(counted.covers.scaling.tryLock(), "nothing is scaled till the test lets it")
        var shown by mutableStateOf(all.take(3))
        setContent { LyrifyTheme { Column { shown.forEach { path -> key(path) { SongCover(art(path), size = 20.dp) } } } } }
        waitUntil("three are read", 10_000) { counted.reads.value.size == 3 && counted.atOnce.value == 0 }
        shown = all.takeLast(3)
        waitUntil("the next three are read with nothing scaled yet", 10_000) { counted.reads.value.size == 6 }
        counted.covers.scaling.unlock()
        waitUntil("they arrive", 10_000) { counted.covers.bytes == 3 * 192 * 192 * 4 }
        halfASecond()
        assertEquals(3 * 192 * 192 * 4, counted.covers.bytes, "the ones that left were not scaled")
    }

    @Test
    fun theCoversInMemoryStayWithinTheirBytesAndTheOneShownLongestAgoGoesFirst() = runComposeUiTest {
        val each = 192 * 192 * 4
        val all = List(5) { "Low Harbour/$it.flac" }.onEach { write(it, flac(green())) }
        val counted = Counted(bytesMax = each * 3)
        var shown by mutableStateOf(all[0])
        setContent { LyrifyTheme { SongCover(art(shown), size = 20.dp) } }
        all.forEachIndexed { at, path ->
            shown = path
            waitUntil("$path is read and drawn", 10_000) { counted.reads.value.size == at + 1 && shows(Color.Green) }
            assertEquals(each * minOf(at + 1, 3), counted.covers.bytes)
        }
        shown = all[2]
        halfASecond()
        assertEquals(5, counted.reads.value.size, "the third is still in memory")
        shown = all[0]
        waitUntil("the first is read again", 10_000) { counted.reads.value.size == 6 }
        halfASecond()
        assertEquals(each * 3, counted.covers.bytes)
        shown = all[2]
        halfASecond()
        assertEquals(6, counted.reads.value.size, "shown since, it outlived the fourth")
    }

    @Test
    fun aCoverInMemoryIsThereInTheFirstFrameAndASongKnownToHaveNoneIsNotReadAgain() = runComposeUiTest {
        write("Low Harbour/tide.flac", flac(green()))
        write("Low Water/reed.flac", flac(null))
        val counted = Counted()
        var shown by mutableStateOf<List<String>>(emptyList())
        setContent { LyrifyTheme { Column { shown.forEach { path -> key(path) { SongCover(art(path)) } } } } }
        shown = listOf("Low Harbour/tide.flac", "Low Water/reed.flac")
        waitFor(Color.Green, "the first time")
        waitUntil("both are read", 10_000) { counted.reads.value.size == 2 && counted.covers.bytes > 192 * 192 * 4 }
        shown = emptyList()
        waitForIdle()
        assertFalse(shows(Color.Green))
        mainClock.autoAdvance = false
        shown = listOf("Low Harbour/tide.flac", "Low Water/reed.flac")
        repeat(3) {
            mainClock.advanceTimeByFrame()
            waitForIdle()
        }
        assertTrue(shows(Color.Green), "no default cover first")
        mainClock.autoAdvance = true
        halfASecond()
        assertEquals(2, counted.reads.value.size)
    }

    @Test
    fun aLargeCoverIsKeptAtItsPlacesSizeAndIosWarningOfLowMemoryLetsAllGo() = runComposeUiTest {
        write("Low Harbour/tide.flac", flac(green(3_000)))
        val counted = Counted()
        setContent { LyrifyTheme { SongCover(art("Low Harbour/tide.flac"), size = 20.dp) } }
        waitFor(Color.Green, "it is drawn")
        assertEquals(192 * 192 * 4, counted.covers.bytes)
        runOnUiThread { NSNotificationCenter.defaultCenter.postNotificationName(UIApplicationDidReceiveMemoryWarningNotification, null) }
        assertTrue(mainUntil { counted.covers.bytes == 0 }, "all let go")
        assertTrue(shows(Color.Green), "the one on the screen stays")
    }

    @Test
    fun aCoverIsScaledWithoutTheWholeOfItInMemory() {
        assertNull(songCover(greyJpeg(8_001), 192), "over the most a cover may claim")
        // 7,900 x 7,900 in grey is 62 MB whole, in colour 250.
        val large = greyJpeg(7_900)
        val more = growth("scaling a 7,900 px cover") { assertEquals(192, songCover(large, 192)?.width) }
        assertTrue(more < 62_000_000, "$more bytes more")
    }

    @Test
    fun threeCoversOf3000PxReadAtOnceTakeUnder100Mb() = largeCovers(3)

    @Test
    fun aScreenOfTwelveCoversOf3000PxTakesUnder100MbToo() = largeCovers(12)

    private fun largeCovers(count: Int) = runComposeUiTest {
        // 5 MB each, as a real one's: comments of 64 KB after the JPEG's first two bytes, which take no part in the picture.
        val comment = byteArrayOf(-1, -2, -1, -1) + ByteArray(65_533)
        val large = green(3_000).let { jpeg -> Buffer().write(jpeg, 0, 2).apply { repeat(76) { write(comment) } }.write(jpeg, 2, jpeg.size - 2).readByteArray() }
        val all = List(count) { "Low Harbour/$it.flac" }.onEach { write(it, flac(large)) }
        val counted = Counted()
        var shown by mutableStateOf(emptyList<String>())
        setContent { LyrifyTheme { Column { shown.forEach { path -> key(path) { SongCover(art(path), size = 20.dp) } } } } }
        val more = growth("$count covers of 3,000 px") {
            shown = all
            waitUntil("all are in memory", 30_000) { counted.covers.bytes == count * 192 * 192 * 4 }
        }
        assertTrue(shows(Color.Green))
        assertTrue(more < 100_000_000, "$more bytes more")
    }

    /** How many bytes this process's memory grew by at the most while [work] ran, asked all the while on another thread. */
    private fun growth(what: String, work: () -> Unit): Long {
        val before = footprint()
        val done = MutableStateFlow(false)
        val most = CoroutineScope(Dispatchers.Default).async {
            var most = before
            while (!done.value) {
                most = maxOf(most, footprint())
                usleep(200u)
            }
            most
        }
        try {
            work()
        } finally {
            done.value = true
        }
        val more = runBlocking { most.await() } - before
        println("covers: $what took ${more / 1_000_000} MB more at the most, over ${before / 1_000_000} MB")
        return more
    }

    /** The memory iOS counts for this process, in bytes. */
    @OptIn(ExperimentalForeignApi::class)
    private fun footprint(): Long = memScoped {
        val info = alloc<task_vm_info_data_t>()
        val count = alloc<mach_msg_type_number_tVar>().apply { value = (sizeOf<task_vm_info_data_t>() / sizeOf<integer_tVar>()).convert() }
        check(task_info(mach_task_self_, TASK_VM_INFO.convert(), info.ptr.reinterpret(), count.ptr) == KERN_SUCCESS)
        info.phys_footprint.toLong()
    }
}
