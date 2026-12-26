package app.lyrify.ui

import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.key
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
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
import kotlinx.coroutines.CompletableDeferred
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
import kotlin.native.runtime.GC
import kotlin.native.runtime.NativeRuntimeApi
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
        // A loader of its own: no cover left from another test.
        appCovers = FileCovers()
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
    private fun flac(picture: ByteArray): ByteArray {
        val block = Buffer().writeInt(3).writeInt(10).writeUtf8("image/jpeg").writeInt(0).write(ByteArray(16)).writeInt(picture.size).write(picture)
        return Buffer().writeUtf8("fLaC").writeInt(0x22).write(ByteArray(34)).writeInt(0x86000000.toInt() or block.size.toInt()).apply { writeAll(block) }.readByteArray()
    }

    /** A second of silence, which AVFoundation reads: a song known to have no picture. */
    private fun wav(): ByteArray =
        Buffer().writeUtf8("RIFF").writeIntLe(36 + 16_000).writeUtf8("WAVEfmt ").writeIntLe(16).writeShortLe(1).writeShortLe(1).writeIntLe(8_000).writeIntLe(16_000).writeShortLe(2).writeShortLe(16)
            .writeUtf8("data").writeIntLe(16_000).write(ByteArray(16_000)).readByteArray()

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

    /** The songs' covers through [SongCover], each look at a file in [looks] as it begins and held until [see], and each read in [reads], held until [go]. */
    private inner class Counted(bytesMax: Int = FileCovers.COVER_BYTES) {
        val looks = MutableStateFlow<List<String>>(emptyList())
        val reads = MutableStateFlow<List<String>>(emptyList())
        val see = MutableStateFlow(true)
        val go = MutableStateFlow(true)
        val atOnce = MutableStateFlow(0)
        val most = MutableStateFlow(0)
        val covers = FileCovers(bytesMax, find = { path ->
            looks.update { it + path }
            waitFor(see)
            SongPicture.of(path)
        }, read = { picture ->
            reads.update { it + picture.file.name }
            val now = atOnce.updateAndGet { it + 1 }
            most.update { maxOf(it, now) }
            waitFor(go)
            picture.read().also { atOnce.update { it - 1 } }
        }).also { appCovers = it }

        private fun waitFor(gate: MutableStateFlow<Boolean>) = runBlocking { withTimeoutOrNull(20.seconds) { gate.first { it } } ?: error("the test never opened its gate") }

        /** [work] with nothing scaled till it calls what it is given, or ends. */
        fun holdsScaling(work: (letGo: () -> Unit) -> Unit) {
            assertTrue(covers.scaling.tryLock())
            var held = true
            val letGo = { if (held) covers.scaling.unlock().also { held = false } }
            try {
                work(letGo)
            } finally {
                letGo()
            }
        }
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
        write("Low Harbour/tide.wav", wav())
        write("Low Harbour/scan.jpg", red())
        write("Low Harbour/AlbumArt.jpg", green())
        write("loose.wav", wav())
        write("poster.jpg", green())
        write("Download/reed.wav", wav())
        write("Download/poster.jpg", green())
        val counted = Counted()
        var path by mutableStateOf("Low Harbour/tide.wav")
        setContent { LyrifyTheme { SongCover(SongArt("kjb-docs:/$path")) } }
        waitFor(Color.Green, "the album's picture")
        for (none in listOf("loose.wav", "Download/reed.wav")) {
            val before = counted.covers.bytes
            path = none
            waitUntil("$none is read", 10_000) { counted.covers.bytes > before }
            assertTrue(counted.covers.bytes < before + 1_000, "$none has a cover")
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
    fun theGlowIsKeptAtTheRowsSizeHoweverLargeItIsDrawnAndTheirFileIsReadOnce() = runComposeUiTest {
        write("Low Harbour/tide.flac", flac(green(1_200)))
        val counted = Counted()
        // Nothing is found till the glow is laid out: one that took its step from its size would be kept at that.
        counted.see.value = false
        var row by mutableStateOf(false)
        setContent {
            LyrifyTheme {
                Box(Modifier.fillMaxSize()) {
                    counted.covers.Cover(art("Low Harbour/tide.flac"), CoverAt.BACKDROP, Modifier.fillMaxSize())
                    if (row) SongCover(art("Low Harbour/tide.flac"))
                }
            }
        }
        waitForIdle()
        counted.see.value = true
        waitUntil("the glow is scaled", 10_000) { counted.covers.bytes > 0 }
        assertEquals(192 * 192 * 4, counted.covers.bytes)
        waitFor(Color.Green, "it is drawn")
        row = true
        waitUntil("the row looks at the file too", 10_000) { counted.looks.value.size >= 2 }
        halfASecond()
        assertEquals(192 * 192 * 4, counted.covers.bytes, "the row has the glow's")
        assertEquals(listOf("tide.flac"), counted.reads.value)
    }

    @Test
    fun aSongWhoseFileCouldNotBeReadIsNotTakenForOneWithoutACoverTheNextTime() = runComposeUiTest {
        write("Low Harbour/tide.flac", flac(green()))
        val others = List(3) { "Low Harbour/$it.flac" }.onEach { write(it, flac(red())) }
        val looks = MutableStateFlow<Set<String>>(emptySet())
        val reads = MutableStateFlow(0)
        val go = CompletableDeferred<Unit>()
        appCovers = FileCovers(find = { path ->
            looks.update { it + path }
            SongPicture.of(path)
        }, read = { picture ->
            if (picture.file.name != "tide.flac") {
                runBlocking { withTimeoutOrNull(20.seconds) { go.await() } } ?: error("the test never let the others be read")
                picture.read()
            } else if (reads.updateAndGet { it + 1 } == 1) null else picture.read()
        })
        var shown by mutableStateOf(true)
        setContent {
            LyrifyTheme {
                Column {
                    if (shown) SongCover(art("Low Harbour/tide.flac"))
                    others.forEach { SongCover(art(it), size = 20.dp) }
                }
            }
        }
        // Three have a turn at once and the others keep theirs: the fourth looks only once this row was told and gave its own back.
        waitUntil("the row is told", 10_000) { looks.value.size == 4 }
        go.complete(Unit)
        shown = false
        waitForIdle()
        shown = true
        waitFor(Color.Green, "it is read again")
        assertEquals(2, reads.value)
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
        assertEquals(3, counted.looks.value.size, "the others don't look either")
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
        counted.holdsScaling { letGo ->
            setContent { LyrifyTheme { Column { all.forEach { path -> SongCover(art(path), size = 20.dp) } } } }
            waitUntil("three are read", 10_000) { counted.reads.value.size >= 3 && counted.atOnce.value == 0 }
            halfASecond()
            assertEquals(3, counted.looks.value.size, "the others don't look either")
            assertEquals(3, counted.reads.value.size, "the others wait for a scaled cover")
            letGo()
            waitUntil("all twelve arrive", 10_000) { counted.covers.bytes == 12 * 192 * 192 * 4 }
        }
        assertEquals(List(12) { "$it.flac" }.toSet(), counted.reads.value.toSet())
        assertEquals(12, counted.reads.value.size)
    }

    @Test
    fun aRowThatLeavesWhileItsCoverWaitsToBeScaledGivesItsTurnBackAtOnce() = runComposeUiTest {
        val all = List(6) { "Low Harbour/$it.flac" }.onEach { write(it, flac(green())) }
        val counted = Counted()
        counted.holdsScaling { letGo ->
            var shown by mutableStateOf(all.take(3))
            setContent { LyrifyTheme { Column { shown.forEach { path -> key(path) { SongCover(art(path), size = 20.dp) } } } } }
            waitUntil("three are read", 10_000) { counted.reads.value.size >= 3 && counted.atOnce.value == 0 }
            halfASecond()
            assertEquals(3, counted.reads.value.size, "each once")
            shown = all.takeLast(3)
            waitUntil("the next three are read with nothing scaled yet", 10_000) { counted.reads.value.size >= 6 && counted.atOnce.value == 0 }
            halfASecond()
            assertEquals(6, counted.reads.value.size, "each once")
            letGo()
            waitUntil("all that wait are scaled", 10_000) { counted.covers.bytes > 0 && !counted.covers.scaling.isLocked }
            assertEquals(3 * 192 * 192 * 4, counted.covers.bytes, "not the ones that left")
        }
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
        // One that is not in memory is drawn only once it is read again.
        shown = all[2]
        waitFor(Color.Green, "the third is there")
        assertEquals(5, counted.reads.value.size, "the third is still in memory")
        shown = all[0]
        waitUntil("the first is read again", 10_000) { counted.reads.value.size == 6 && shows(Color.Green) }
        assertEquals(each * 3, counted.covers.bytes)
        shown = all[2]
        waitFor(Color.Green, "the third is there")
        assertEquals(6, counted.reads.value.size, "shown since, it outlived the fourth")
    }

    @Test
    fun aRowThatJustCameReadsItsFileOnceHoweverLongItsFirstFramesLast() = runComposeUiTest {
        write("Low Harbour/tide.flac", flac(green()))
        val counted = Counted()
        counted.go.value = false
        var shown by mutableStateOf(false)
        var ran = false
        setContent {
            LyrifyTheme {
                Column(Modifier.fillMaxSize()) {
                    if (shown) {
                        SongCover(art("Low Harbour/tide.flac"))
                        LaunchedEffect(Unit) { ran = true }
                    }
                }
            }
        }
        mainClock.autoAdvance = false
        shown = true
        mainClock.advanceTimeByFrame()
        waitUntil("the first frame's effects have run, the row's before this one", 10_000) { ran }
        // Far longer than a phone's frame: a look it began, if any, has come to its read before the next.
        val since = TimeSource.Monotonic.markNow()
        waitUntil("a look, or two seconds without one", 10_000) { counted.looks.value.isNotEmpty() || since.elapsedNow() > 2.seconds }
        if (counted.looks.value.isNotEmpty()) waitUntil("its read begins", 10_000) { counted.reads.value.isNotEmpty() }
        mainClock.advanceTimeByFrame()
        mainClock.autoAdvance = true
        counted.go.value = true
        waitFor(Color.Green, "it is drawn")
        assertEquals(listOf("tide.flac"), counted.reads.value)
        assertEquals(1, counted.looks.value.size)
    }

    @Test
    fun aCoverInMemoryIsThereInTheFirstFrameAndASongKnownToHaveNoneIsNotReadAgain() = runComposeUiTest {
        write("Low Harbour/tide.flac", flac(green()))
        write("Low Water/reed.wav", wav())
        val counted = Counted()
        var shown by mutableStateOf<List<String>>(emptyList())
        setContent { LyrifyTheme { Column(Modifier.fillMaxSize()) { shown.forEach { path -> key(path) { SongCover(art(path)) } } } } }
        shown = listOf("Low Harbour/tide.flac", "Low Water/reed.wav")
        waitFor(Color.Green, "the first time")
        waitUntil("both are read", 10_000) { counted.reads.value.size >= 2 && counted.covers.bytes > 192 * 192 * 4 }
        assertEquals(2, counted.reads.value.size, "each once")
        shown = emptyList()
        waitForIdle()
        assertFalse(shows(Color.Green))
        // No file can be looked at, so what is drawn was in memory as the row came.
        counted.see.value = false
        try {
            mainClock.autoAdvance = false
            shown = listOf("Low Harbour/tide.flac", "Low Water/reed.wav")
            repeat(3) {
                mainClock.advanceTimeByFrame()
                waitForIdle()
            }
            assertTrue(shows(Color.Green), "no default cover first")
        } finally {
            mainClock.autoAdvance = true
            counted.see.value = true
        }
        waitUntil("both files are looked at again", 10_000) { counted.looks.value.size >= 4 }
        halfASecond()
        assertEquals(4, counted.looks.value.size)
        assertEquals(2, counted.reads.value.size, "and neither is read again")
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
    @OptIn(NativeRuntimeApi::class)
    private fun growth(what: String, work: () -> Unit): Long {
        // What the test made is garbage by now, and no part of it.
        GC.collect()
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
