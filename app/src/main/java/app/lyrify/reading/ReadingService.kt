package app.lyrify.reading

import android.app.Notification
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.app.Service
import android.content.ComponentName
import android.content.Context
import android.content.Intent
import android.content.ServiceConnection
import android.content.pm.ServiceInfo
import android.graphics.Color
import android.graphics.pdf.PdfRenderer
import android.os.Build
import android.os.Bundle
import android.os.Handler
import android.os.HandlerThread
import android.os.IBinder
import android.os.Looper
import android.os.Message
import android.os.Messenger
import android.os.ParcelFileDescriptor
import android.os.Process
import android.os.RemoteException
import android.os.SystemClock
import android.util.Log
import androidx.core.graphics.createBitmap
import androidx.core.os.BundleCompat
import androidx.work.BackoffPolicy
import androidx.work.Constraints
import androidx.work.CoroutineWorker
import androidx.work.ExistingWorkPolicy
import androidx.work.ForegroundInfo
import androidx.work.OneTimeWorkRequestBuilder
import androidx.work.WorkManager
import androidx.work.WorkerParameters
import androidx.work.workDataOf
import app.lyrify.LOG_TAG
import app.lyrify.R
import app.lyrify.ai.api.Wire
import app.lyrify.models.ModelStore
import app.lyrify.models.inForeground
import app.lyrify.sound.SoundAnalysis
import app.lyrify.ui.EXTRA_DESTINATION
import app.lyrify.ui.MainActivity
import app.lyrify.ui.readerDestination
import com.tom_roush.pdfbox.android.PDFBoxResourceLoader
import com.tom_roush.pdfbox.pdmodel.PDDocument
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.suspendCancellableCoroutine
import kotlinx.coroutines.withContext
import kotlinx.serialization.ExperimentalSerializationApi
import kotlinx.serialization.KSerializer
import kotlinx.serialization.Serializable
import kotlinx.serialization.builtins.ListSerializer
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.decodeFromStream
import java.io.Closeable
import java.io.File
import java.io.FileOutputStream
import java.io.IOException
import java.nio.file.Files
import java.nio.file.StandardCopyOption
import java.security.MessageDigest
import java.util.zip.GZIPInputStream
import java.util.UUID
import java.util.concurrent.TimeUnit
import java.util.zip.GZIPOutputStream
import kotlin.coroutines.resume
import kotlin.math.max
import kotlin.math.roundToInt

/**
 * 5.4: the reader's PDF text, in its own process (`:reading`, the manifest), so a hostile or huge PDF can only kill
 * that process. KJB binds it and sends [READ] with a read-only file descriptor, the output path, the page shown, the
 * book page's override and, once they are here, the OCR [MODELS] folder and the pages the person turned ([TURNS]); it
 * replies [PAGE] with each page's [PageText] JSON as it is read (arg1 the page), then [DONE] (with 3.2's text hash when
 * the book was read whole by KJB's own reading) or [FAILED] with a [PdfText.Refusal]. A page PdfText leaves to OCR is
 * read by [Ocr] when the models are given. As AiService's results: a page longer than [Wire.RESULT_PART_CHARS] comes
 * with no text, and KJB asks for it in [PART]s (arg1 the page, arg2 the part), each answered to the PART's own replyTo
 * with [Wire.part] of it, or with no text when that replyTo is not the current book's. A READ that asks
 * [WITH_CONTENTS] gets the file's outline first ([CONTENTS], JSON, no text when it would not fit one reply), and with
 * [NO_PAGES] only that, then [DONE]. [SHOW] moves a page to the front. One book at a time on one thread: a new [READ]
 * lets the one before finish its page, write and stop. When KJB's process dies, the book finishes its page, writes and
 * the service stops. It writes only the path it is given, beside and swapped in once it decodes; it logs counts and
 * times only.
 */
class ReadingService : Service() {
    private val worker = HandlerThread("reading").apply { start() }
    private val messenger = Messenger(Handler(Looper.getMainLooper()) { message -> handle(message); true })
    private var book: Book? = null

    /** OCR's nets for a models folder, and a book's pages drawn for them; a test gives its own. */
    internal var nets: (File) -> Ocr.Nets = ::OcrNets
    internal var images: (ParcelFileDescriptor) -> PageImages = ::RenderedPages

    /** The nets of the models folder last used, on the worker thread only. */
    private var loaded: Pair<File, Ocr.Nets>? = null

    override fun onCreate() {
        super.onCreate()
        PDFBoxResourceLoader.init(applicationContext)
        // PdfBox's scratch files (setupTempFileOnly, in java.io.tmpdir, the cache) outlive a `:reading` that was killed.
        cacheDir.listFiles { file -> file.name.startsWith("PDFBox") && file.name.endsWith(".tmp") }?.forEach { it.delete() }
    }

    override fun onBind(intent: Intent): IBinder = messenger.binder

    override fun onDestroy() {
        book?.stop = true
        Handler(worker.looper).post { (loaded?.second as? AutoCloseable)?.close() }
        worker.quitSafely()
        super.onDestroy()
    }

    private fun handle(message: Message) {
        when (message.what) {
            READ -> {
                val data = message.data
                val fd = BundleCompat.getParcelable(data, FD, ParcelFileDescriptor::class.java) ?: return
                val replyTo = message.replyTo ?: return fd.close()
                book?.stop = true
                val turns = data.getIntArray(TURNS)?.toList()?.chunked(2)?.associate { (page, quarter) -> page to quarter }.orEmpty()
                val next = Book(fd, File(data.getString(OUT).orEmpty()), message.arg1, PdfText.Override.entries[message.arg2], replyTo, data.getBoolean(WITH_CONTENTS), data.getBoolean(NO_PAGES), data.getString(MODELS)?.let(::File), turns)
                book = next
                try {
                    replyTo.binder.linkToDeath(next.death, 0)
                } catch (_: RemoteException) {
                    return fd.close()
                }
                Handler(worker.looper).post { next.read() }
            }
            SHOW -> book?.show(message.arg1)
            PART -> {
                val asker = message.replyTo ?: return
                val current = book
                if (current?.replyTo == asker) return current.part(message.arg1, message.arg2)
                // A pull of a read that is no longer the book's: answered with no text, as IAiAddon.result answers an unknown job.
                try {
                    asker.send(Message.obtain(null, PART, message.arg1, message.arg2).apply { data = Bundle() })
                } catch (e: RemoteException) {
                    Log.w(LOG_TAG, "reading: an old pull not answered (${e.javaClass.simpleName})")
                }
            }
        }
    }

    /** The nets for [folder], loaded once and kept for the next book; null when they do not load (the book goes on without OCR). */
    private fun netsFor(folder: File): Ocr.Nets? {
        loaded?.takeIf { it.first == folder }?.let { return it.second }
        (loaded?.second as? AutoCloseable)?.close()
        loaded = null
        return try {
            nets(folder).also { loaded = folder to it }
        } catch (e: Exception) {
            Log.w(LOG_TAG, "reading: the OCR models did not load (${e.javaClass.simpleName})")
            null
        }
    }

    private inner class Book(
        private val fd: ParcelFileDescriptor,
        private val out: File,
        private val first: Int,
        private val override: PdfText.Override,
        val replyTo: Messenger,
        private val withContents: Boolean,
        private val noPages: Boolean,
        private val models: File?,
        private val turns: Map<Int, Int>,
    ) {
        @Volatile var stop = false

        @Volatile var orphaned = false

        /** A reply failed while KJB lives: the book stops and fails, for KJB to ask again. */
        @Volatile private var unsent = false

        /** KJB's process dying: linked before the book is posted, let go when it ends (as AiService's runs). */
        val death = IBinder.DeathRecipient {
            stop = true
            orphaned = true
        }
        private val queue = ArrayDeque<Int>()

        /** The pages as KJB's own reading has them, written to [out]; and the pages read as the person turned them, only sent. */
        private val pages = sortedMapOf<Int, PageText>()
        private val turned = HashMap<Int, PageText>()

        /** The layer check's OCR of a scan page, which is that page's own reading when the layer fails. */
        private val checked = HashMap<Int, PageText>()

        /** Where the page in flight is noted, so a page that ends `:reading` (out of memory) is not reached again (S2a item a). */
        private val marker = File(out.path + ".page")

        fun show(page: Int) = synchronized(queue) {
            if (queue.remove(page)) queue.addFirst(page)
        }

        /** Part [part] of page [index]'s JSON, as AiService's IAiAddon.result serves a long result; no text for a page not read. */
        fun part(index: Int, part: Int) =
            reply(PART, index, part, Bundle().apply { putString(TEXT, synchronized(pages) { turned[index] ?: pages[index] }?.let { Wire.part(JSON.encodeToString(PageText.serializer(), it), part) }) })

        fun read() {
            // PdfRenderer draws OCR's pages from its own copy of the file: PdfBox's stream closes the one given.
            val copy = try {
                models?.let { fd.dup() }
            } catch (e: IOException) {
                Log.w(LOG_TAG, "reading: no copy of the book for OCR (${e.javaClass.simpleName})")
                null
            }
            var drawn: PageImages? = null
            try {
                val started = SystemClock.elapsedRealtime()
                val document = try {
                    ParcelFileDescriptor.AutoCloseInputStream(fd).use { PdfText.open(it, fd.statSize) }
                } catch (e: PdfText.Refused) {
                    return reply(FAILED, e.reason.ordinal)
                }
                document.use {
                    if (withContents) {
                        // An outline too long for one message gives the entries that fit, from the start: each entry and a comma,
                        // within the message less the list's brackets.
                        var room = Wire.RESULT_PART_CHARS - 1
                        val fits = PdfText.contents(document).takeWhile { entry ->
                            room -= JSON.encodeToString(Contents.serializer(), entry).length + 1
                            room >= 0
                        }
                        reply(CONTENTS, data = Bundle().apply { putString(TEXT, JSON.encodeToString(CONTENTS_LIST, fits)) })
                    }
                    if (noPages) return reply(DONE)
                    val ocr = models?.takeIf { copy != null }?.let(::netsFor)
                    fun ocred(index: Int, read: PageText, quarter: Int?): PageText = try {
                        val nets = checkNotNull(ocr)
                        val image = (drawn ?: images(checkNotNull(copy)).also { drawn = it }).page(index)
                        Ocr.page(nets, image, index, read.width, read.height, quarter, System.nanoTime() + Ocr.PAGE_NANOS)
                    } catch (e: Exception) {
                        // Too slow, a page PdfRenderer cannot draw, a net that fails: read, with no text.
                        Log.w(LOG_TAG, "reading: page ${index + 1} not read by OCR (${e.javaClass.simpleName})")
                        PageText(index, read.width, read.height, 0, PageSource.OCR, Ocr.LAYER, lines = emptyList())
                    }
                    // The pages a read before left in [out] stay, and only the others are read: the text never shrinks.
                    // An OCR page waits for the models, and one read by other models is kept (design F, one copy).
                    synchronized(pages) { cached(out).forEach { pages[it.page] = it } }
                    val crashed = marker.takeIf { it.isFile }?.readText()?.split(' ')?.takeIf { it.size == 2 }?.let { (page, stage) -> page.toIntOrNull()?.let { it to stage } }
                    crashed?.let { (page, stage) ->
                        Log.w(LOG_TAG, "reading: page ${page + 1} ended the last read ($stage)")
                        val size = synchronized(pages) { pages[page] }
                        if (stage == STAGE_OCR) synchronized(pages) { pages[page] = PageText(page, size?.width ?: 0f, size?.height ?: 0f, 0, PageSource.OCR, Ocr.LAYER, lines = emptyList()) }
                    }
                    fun unread(index: Int): Boolean {
                        val page = synchronized(pages) { pages[index] } ?: return true
                        return Ocr.waits(page, ocr != null, index in turns)
                    }
                    StateFiles.sweep(out)
                    StateFiles.read(StateFiles.nuqta(out), NuqtaState.serializer())?.let { state ->
                        // From the disk alone: a page stored waiting is unread whether or not this run's OCR loaded.
                        val unreadOnDisk = { index: Int -> synchronized(pages) { pages[index] }?.let { Ocr.waits(it, models = true) } ?: true }
                        state.atStart(unreadOnDisk).takeIf { it != state }?.let { StateFiles.write(StateFiles.nuqta(out), NuqtaState.serializer(), it) }
                    }
                    synchronized(queue) { queue += order(document.numberOfPages, first).filter { it < document.numberOfPages && unread(it) } }
                    // A page left to OCR unwalked keeps its own box, which a looping page tree still has (S2a item k).
                    fun unwalked(index: Int) = runCatching { document.getPage(index).mediaBox }.getOrNull()
                        .let { box -> PageText(index, box?.width ?: 0f, box?.height ?: 0f, 0, PageSource.OCR, PdfText.LAYER, lines = emptyList()) }
                    var fresh = 0
                    // Any stored decision stands, whatever layer made it.
                    val layerOk by lazy { StateFiles.read(StateFiles.layerCheck(out), LayerCheck.serializer())?.kept ?: checkLayer(document, ocr?.let { ::ocred }) }
                    while (!stop) {
                        val index = synchronized(queue) { queue.removeFirstOrNull() } ?: break
                        var page = synchronized(pages) { pages[index] }
                        if (page == null) {
                            note(index, STAGE_WALK)
                            page = if (crashed == index to STAGE_WALK) {
                                unwalked(index)
                            } else {
                                try {
                                    // The check's OCR notes its own pages; this page is the one in flight again after it.
                                    PdfText.read(document, index, { layerOk.also { note(index, STAGE_WALK) } }, override)
                                } catch (e: Throwable) {
                                    // PdfText leaves a page PdfBox fails on to OCR; this is for its page tree and the layout after. A
                                    // stack overflow (deep nesting, a looping page tree) ends only its page; out of memory ends :reading.
                                    if (e !is Exception && e !is LinkageError && e !is StackOverflowError) throw e
                                    if (e is StackOverflowError) PdfText.overflowed = true
                                    Log.w(LOG_TAG, "reading: page ${index + 1} to OCR (${e.javaClass.simpleName})")
                                    unwalked(index)
                                }
                            }
                        }
                        if (Ocr.waits(page, ocr != null)) {
                            note(index, STAGE_OCR)
                            page = checked.remove(index) ?: ocred(index, page, null)
                        }
                        synchronized(pages) { pages[index] = page }
                        val sent = turns[index]?.takeIf { ocr != null && page.source == PageSource.OCR && crashed != index to STAGE_TURN }?.let { quarter ->
                            note(index, STAGE_TURN)
                            ocred(index, page, quarter).also { synchronized(pages) { turned[index] = it } }
                        } ?: page
                        reply(PAGE, index, data = Bundle().apply { putString(TEXT, JSON.encodeToString(PageText.serializer(), sent).takeIf { it.length <= Wire.RESULT_PART_CHARS }) })
                        if (++fresh == 1 || fresh % WRITE_EVERY == 0) write()
                    }
                    // A page the marker named is written too, so the next read does not reach it either.
                    val written = fresh == 0 && crashed == null || write()
                    if (written) marker.delete()
                    Log.i(LOG_TAG, "reading: ${pages.size} of ${document.numberOfPages} pages in ${SystemClock.elapsedRealtime() - started} ms")
                    val hash = if (override == PdfText.Override.NONE) synchronized(pages) { textHash(pages, document.numberOfPages) } else null
                    if (unsent || !written) {
                        reply(FAILED, PdfText.Refusal.RETRY.ordinal)
                    } else if (queue.isEmpty()) {
                        reply(DONE, data = hash?.let { (layer, sha, letters) -> Bundle().apply { putString(LAYER, layer); putString(HASH, sha); putLong(LETTERS, letters) } })
                    }
                }
            } finally {
                drawn?.close()
                copy?.close()
                if (orphaned) stopSelf()
                // A class whose initializer overflowed stays broken for the life of the process: `:reading` is begun again.
                if (PdfText.overflowed) Process.killProcess(Process.myPid())
                replyTo.binder.unlinkToDeath(death, 0)
            }
        }

        /**
         * 5.3's layer check on the book's first three scan pages within its first [LAYER_PAGES] (Opus P3-1's bound): the
         * file's side (PdfText.layerOk), and with the models KJB's OCR of the same pages, which must agree within CER 15%
         * with no line reversed. A decision OCR made is stored in `.layercheck`.
         */
        private fun checkLayer(document: PDDocument, ocred: ((Int, PageText, Int?) -> PageText)?): Boolean {
            val scans = (0 until minOf(document.numberOfPages, LAYER_PAGES)).asSequence().mapNotNull { i -> PdfText.scanText(document, i)?.let { i to it } }.take(3).toList()
            val (kept, record) = decideLayer(scans, ocred?.let { ocr ->
                { i: Int ->
                    val layer = PdfText.read(document, i, { true }, PdfText.Override.FILE)
                    // A page read by OCR before (or one whose OCR ended `:reading`) is not drawn again.
                    val read = synchronized(pages) { pages[i] }?.takeIf { it.source == PageSource.OCR && !Ocr.waits(it, models = true) } ?: run {
                        note(i, STAGE_OCR)
                        ocr(i, layer, null).also { checked[i] = it }
                    }
                    Ocr.agrees(layer, read)
                }
            })
            record?.let { StateFiles.write(StateFiles.layerCheck(out), LayerCheck.serializer(), it) }
            return kept
        }

        private fun note(index: Int, stage: String) {
            try {
                out.parentFile?.mkdirs()
                marker.writeText("$index $stage")
            } catch (e: IOException) {
                Log.w(LOG_TAG, "reading: page ${index + 1} not noted (${e.javaClass.simpleName})")
            }
        }

        /** The pages so far, written beside [out] and swapped in once they decode; false when they were not. */
        @OptIn(ExperimentalSerializationApi::class)
        private fun write(): Boolean {
            var next: File? = null
            return try {
                out.parentFile?.mkdirs()
                // A name of its own in the same folder: two reads of one book never write one temp file.
                next = File.createTempFile(out.name, ".new", out.parentFile)
                val all = synchronized(pages) { pages.values.toList() }
                GZIPOutputStream(next.outputStream()).bufferedWriter().use { it.write(JSON.encodeToString(PAGES, all)) }
                GZIPInputStream(next.inputStream()).buffered().use { JSON.decodeFromStream(PAGES, it) }
                if (!next.renameTo(out)) throw IOException("rename")
                true
            } catch (e: IOException) {
                Log.w(LOG_TAG, "reading: ${pages.size} pages not written (${e.javaClass.simpleName})")
                next?.delete()
                false
            }
        }

        private fun reply(what: Int, arg1: Int = 0, arg2: Int = 0, data: Bundle? = null) {
            try {
                replyTo.send(Message.obtain(null, what, arg1, arg2).apply { data?.let(::setData) })
            } catch (e: RemoteException) {
                // DeadObjectException too: a full oneway buffer throws it while KJB lives. Only [death] says KJB is gone.
                Log.w(LOG_TAG, "reading: reply $what not sent (${e.javaClass.simpleName})")
                stop = true
                unsent = true
            }
        }
    }

    /** A book's pages drawn for OCR (6.2 step 1). */
    internal interface PageImages : Closeable {
        fun page(index: Int): Ocr.Rgb
    }

    /** Through PdfRenderer, the reader's own renderer: the page as shown, its long side [Ocr.RENDER_SIDE] pixels, on white. */
    private class RenderedPages(fd: ParcelFileDescriptor) : PageImages {
        private val renderer = PdfRenderer(fd)

        override fun page(index: Int): Ocr.Rgb = renderer.openPage(index).use { open ->
            val scale = Ocr.RENDER_SIDE.toFloat() / max(open.width, open.height).coerceAtLeast(1)
            val bitmap = createBitmap((open.width * scale).roundToInt().coerceAtLeast(1), (open.height * scale).roundToInt().coerceAtLeast(1))
            try {
                bitmap.eraseColor(Color.WHITE)
                open.render(bitmap, null, null, PdfRenderer.Page.RENDER_MODE_FOR_DISPLAY)
                val pixels = IntArray(bitmap.width * bitmap.height).also { bitmap.getPixels(it, 0, bitmap.width, 0, 0, bitmap.width, bitmap.height) }
                Ocr.rgb(bitmap.width, bitmap.height, pixels)
            } finally {
                bitmap.recycle()
            }
        }

        override fun close() = renderer.close()
    }

    companion object {
        const val READ = 1
        const val SHOW = 2
        const val PAGE = 3
        const val DONE = 4
        const val FAILED = 5
        const val PART = 6
        const val CONTENTS = 7
        const val FD = "fd"
        const val OUT = "out"
        const val TEXT = "text"

        /** A READ's asks: [CONTENTS] first, and no pages (the reader's text already cached). */
        const val WITH_CONTENTS = "contents"
        const val NO_PAGES = "noPages"

        /** A READ's OCR models folder, and the person's turns as pairs of page and quarter (Rotate page). */
        const val MODELS = "models"
        const val TURNS = "turns"

        /** DONE's text hash (3.2). */
        const val LAYER = "layer"
        const val HASH = "hash"
        const val LETTERS = "letters"

        /** 5.4's order: the page shown first, then forward, then the rest. */
        fun order(count: Int, first: Int): List<Int> = (first.coerceIn(0, count) until count) + (0 until first.coerceIn(0, count))

        /**
         * 3.2's text hash of a book KJB's own reading has read whole ([pages] of [count]): its layer (the one OCR layer
         * its OCR pages were read under, the text layer with none), the SHA-256 of the folded words of every page in
         * order, one space apart, and the letters in them; null while a page is not read or waits, or while two OCR
         * layers read the book.
         */
        fun textHash(pages: Map<Int, PageText>, count: Int): Triple<String, String, Long>? {
            val all = (0 until count).map { pages[it] ?: return null }
            val layers = all.filter { it.source == PageSource.OCR }.map { it.layer }.toSet()
            if (all.any { Ocr.waits(it, models = true) } || layers.size > 1) return null
            val folded = foldText(all.flatMap { page -> page.lines.flatMap { it.words } }.joinToString(" ") { it.text }).text
            val sha = MessageDigest.getInstance("SHA-256").digest(folded.encodeToByteArray()).joinToString("") { "%02x".format(it) }
            return Triple(layers.singleOrNull() ?: PdfText.LAYER, sha, letters(folded).toLong())
        }

        /** Where the reader's text of the part keyed [key] (`sha256:<hex>`) is kept: files/shelf/text/<fileSha>-<layer>.json.gz (5.4). */
        fun textFile(filesDir: File, key: String): File = File(filesDir, "shelf/text/${key.substringAfterLast(':')}-${PdfText.LAYER}.json.gz")

        /** The pages written to [out] so far, decoded as the file streams in; none when there is no file or it does not decode. */
        @OptIn(ExperimentalSerializationApi::class)
        internal fun cached(out: File): List<PageText> = try {
            GZIPInputStream(out.inputStream()).buffered().use { JSON.decodeFromStream(PAGES, it) }
        } catch (_: IOException) {
            emptyList()
        } catch (_: IllegalArgumentException) {
            emptyList()
        }

        /**
         * The layer check from the window's scan pages [scans] (index and file text) and, with OCR, whether OCR [agrees] on
         * each: kept or not, and the record to store only when OCR decided; a file-side drop or a window with
         * no scan page stores nothing.
         */
        internal fun decideLayer(scans: List<Pair<Int, String>>, agrees: ((Int) -> Boolean)?): Pair<Boolean, LayerCheck?> = when {
            !PdfText.layerOk(scans.map { it.second }) -> false to null
            agrees == null || scans.isEmpty() -> true to null
            else -> scans.all { (i, _) -> agrees(i) }.let { kept -> kept to LayerCheck(kept, Ocr.LAYER) }
        }

        private const val WRITE_EVERY = 25
        private const val LAYER_PAGES = 30
        private const val STAGE_WALK = "walk"
        private const val STAGE_OCR = "ocr"
        private const val STAGE_TURN = "turn"
        internal val JSON = Json { ignoreUnknownKeys = true }
        internal val PAGES = ListSerializer(PageText.serializer())
        internal val CONTENTS_LIST = ListSerializer(Contents.serializer())
    }
}

/**
 * `:reading`'s state files beside a book's text file (design F): `.nuqta`, the Nuqta read's tries and counts, and
 * `.layercheck`, the layer check's result. Each is written whole to `<file>.part`, synced and renamed over the file, so
 * a death leaves the old file or the new one.
 */
internal object StateFiles {
    fun nuqta(out: File) = File(out.path + ".nuqta")

    fun layerCheck(out: File) = File(out.path + ".layercheck")

    fun book(out: File) = File(out.path + ".book")

    fun stopped(out: File) = File(out.path + ".stopped")

    fun window(filesDir: File) = File(filesDir, "shelf/text/reading-window")

    fun readingBook(filesDir: File) = File(filesDir, "shelf/text/reading-book")

    fun <T> write(file: File, serializer: KSerializer<T>, value: T): Boolean {
        val part = File(file.path + ModelStore.PART)
        return try {
            file.parentFile?.mkdirs()
            FileOutputStream(part).use { stream ->
                stream.write(ReadingService.JSON.encodeToString(serializer, value).encodeToByteArray())
                stream.fd.sync()
            }
            Files.move(part.toPath(), file.toPath(), StandardCopyOption.REPLACE_EXISTING, StandardCopyOption.ATOMIC_MOVE)
            true
        } catch (e: IOException) {
            Log.w(LOG_TAG, "reading: ${file.name} not written (${e.javaClass.simpleName})")
            part.delete()
            false
        }
    }

    /** None when there is no file; an unreadable one is none too, logged and left in place for a person to look at. */
    fun <T> read(file: File, serializer: KSerializer<T>): T? = try {
        if (file.isFile) ReadingService.JSON.decodeFromString(serializer, file.readText()) else null
    } catch (e: IOException) {
        null.also { Log.w(LOG_TAG, "reading: ${file.name} not read (${e.javaClass.simpleName})") }
    } catch (e: IllegalArgumentException) {
        null.also { Log.w(LOG_TAG, "reading: ${file.name} not read (${e.javaClass.simpleName})") }
    }

    /** Deletes the parts a death left of the files `:reading` writes for [out]; the main process's own are not touched. */
    fun sweep(out: File) = listOf(nuqta(out), layerCheck(out)).map { File(it.path + ModelStore.PART) }.filter { it.exists() }.forEach { part ->
        if (!part.delete()) Log.w(LOG_TAG, "reading: ${part.name} not deleted")
    }
}

/** A book's `.nuqta` (design F, "The book's state file"): the plain Nuqta read in flight, the book's tries and each page's counts. */
@Serializable
internal data class NuqtaState(
    val inFlight: InFlight? = null,
    val readTries: Int = 0,
    val startTries: Int = 0,
    val firstStartTry: Long? = null,
    val pages: Map<Int, PageCounts> = emptyMap(),
) {
    /** The page being read and its start by `System.currentTimeMillis`, the clock ApplicationExitInfo's timestamps use. */
    @Serializable
    data class InFlight(val page: Int, val startedAt: Long)

    /** A page's 10-minute (and hang) stops and counted kills, cleared when the page is written. */
    @Serializable
    data class PageCounts(val stops: Int = 0, val kills: Int = 0)

    /** S3's start rule, from the disk alone: an entry whose page is no longer unread is cleared, counting nothing. */
    fun atStart(unread: (Int) -> Boolean): NuqtaState = if (inFlight != null && !unread(inFlight.page)) copy(inFlight = null) else this
}

/** A book's `.book`, settle's file (design F, "What it reads"): the worker's input, the PDF's size and time, the last refusal, the runs that wrote no page. */
@Serializable
internal data class BookState(
    val file: String,
    val key: String,
    val title: String,
    val record: String,
    val pages: Int,
    val pdfBytes: Long,
    val pdfModified: Long,
    val refusal: PdfText.Refusal? = null,
    val emptyRuns: Int = 0,
)

/** A book's `.layercheck` (design E8): the check's result and the layer it was decided under. Any record decides. */
@Serializable
internal data class LayerCheck(val kept: Boolean, val layer: String)

/**
 * KJB's side of [ReadingService] (5.4), one book at a time on the main looper: it binds the service, sends READ with the
 * file and a replyTo of the read's own, takes each PAGE (pulling one sent with no text in PARTs, joined as Wire.joined
 * joins IAiAddon.result's), then DONE or FAILED. A new [read] ends the one before without a word to its reader: each read has its
 * own replyTo, an ended read takes nothing, and a PART no pull of the read asked for is dropped, as the service
 * answers a PART from the book it read last. The service gone (disconnected, its binding dead) or silent for [silenceMs]
 * while a read or a pull is out ends the read with [PdfText.Refusal.RETRY] (S2a carry item e). [close] unbinds.
 */
internal class ReadingClient(private val context: Context, private val silenceMs: Long = PdfText.PAGE_NANOS / 1_000_000 + SILENCE_MARGIN_MS) {
    /**
     * What a read gives, on the main thread: the file's outline first, each page as it comes, then its end, [failed] null
     * when the book was read, after 3.2's text hash when KJB's own reading has read it whole.
     */
    interface Reader {
        fun contents(entries: List<Contents>)

        fun page(text: PageText)

        fun hashed(layer: String, hash: String, letters: Long) = Unit

        fun ended(failed: PdfText.Refusal?)
    }

    private val main = Handler(Looper.getMainLooper())
    private var service: Messenger? = null
    private var bound = false
    private var current: Read? = null

    private val connection = object : ServiceConnection {
        override fun onServiceConnected(name: ComponentName, binder: IBinder) {
            service = Messenger(binder)
            current?.send()
        }

        override fun onServiceDisconnected(name: ComponentName) {
            service = null
            current?.end(PdfText.Refusal.RETRY)
        }

        override fun onBindingDied(name: ComponentName) = onServiceDisconnected(name)

        override fun onNullBinding(name: ComponentName) = onServiceDisconnected(name)
    }

    /**
     * Reads [file]'s outline and, with [pages], its text into [out] for [reader], the page [first] first, ending the read
     * before; with the OCR [models] folder its scanned pages too, those the person turned ([turns]) as turned.
     */
    fun read(file: File, out: File, first: Int, pages: Boolean, reader: Reader, models: File? = null, turns: Map<Int, Int> = emptyMap()) {
        current?.drop()
        val next = Read(file, out, first, pages, reader, models, turns)
        current = next
        if (!bound) bound = context.bindService(Intent(context, ReadingService::class.java), connection, Context.BIND_AUTO_CREATE)
        if (!bound) next.end(PdfText.Refusal.RETRY) else if (service != null) next.send()
    }

    /** Moves [page] to the front of the current read. */
    fun show(page: Int) {
        if (current?.out == true) current?.post(Message.obtain(null, ReadingService.SHOW, page, 0))
    }

    fun close() {
        current?.drop()
        current = null
        service = null
        if (bound) context.unbindService(connection)
        bound = false
    }

    private inner class Read(
        private val file: File,
        private val into: File,
        private val first: Int,
        private val pages: Boolean,
        private val reader: Reader,
        private val models: File?,
        private val turns: Map<Int, Int>,
    ) {
        private val replies = Messenger(Handler(Looper.getMainLooper()) { message ->
            handle(message)
            true
        })

        /** Each page being pulled: the next part asked for and the parts so far. */
        private val pulls = HashMap<Int, Pair<Int, StringBuilder>>()
        private var sent = false
        private var done = false
        private var ended = false
        private var lost = false
        private val silence = Runnable { end(PdfText.Refusal.RETRY) }

        /** Whether the service still owes this read something. */
        val out: Boolean get() = sent && !ended

        fun send() {
            if (sent || ended) return
            sent = true
            val fd = try {
                ParcelFileDescriptor.open(file, ParcelFileDescriptor.MODE_READ_ONLY)
            } catch (e: IOException) {
                Log.w(LOG_TAG, "reading: book not opened (${e.javaClass.simpleName})")
                return end(PdfText.Refusal.UNREADABLE)
            }
            // The message carries its own copy of the descriptor.
            fd.use {
                post(
                    Message.obtain(null, ReadingService.READ, first, PdfText.Override.NONE.ordinal).apply {
                        data = Bundle().apply {
                            putParcelable(ReadingService.FD, it)
                            putString(ReadingService.OUT, into.path)
                            putBoolean(ReadingService.WITH_CONTENTS, true)
                            putBoolean(ReadingService.NO_PAGES, !pages)
                            models?.let { folder -> putString(ReadingService.MODELS, folder.path) }
                            putIntArray(ReadingService.TURNS, turns.flatMap { (page, quarter) -> listOf(page, quarter) }.toIntArray())
                        }
                    },
                )
            }
        }

        fun post(request: Message) {
            try {
                service?.send(request.apply { replyTo = replies }) ?: return end(PdfText.Refusal.RETRY)
                arm()
            } catch (e: RemoteException) {
                Log.w(LOG_TAG, "reading: ${request.what} not sent (${e.javaClass.simpleName})")
                end(PdfText.Refusal.RETRY)
            }
        }

        private fun handle(message: Message) {
            if (ended) return
            arm()
            val text = message.data?.getString(ReadingService.TEXT)
            when (message.what) {
                ReadingService.CONTENTS -> reader.contents(
                    try {
                        text?.let { ReadingService.JSON.decodeFromString(ReadingService.CONTENTS_LIST, it) }.orEmpty()
                    } catch (e: IllegalArgumentException) {
                        Log.w(LOG_TAG, "reading: contents not decoded (${e.javaClass.simpleName})")
                        emptyList()
                    },
                )
                ReadingService.PAGE -> if (text != null) page(text) else {
                    pulls[message.arg1] = 1 to StringBuilder()
                    post(Message.obtain(null, ReadingService.PART, message.arg1, 0))
                }
                ReadingService.PART -> {
                    val (next, parts) = pulls[message.arg1]?.takeIf { it.first == message.arg2 + 1 } ?: return
                    if (text == null) {
                        pulls -= message.arg1
                        lost = true
                    } else if (text.length == Wire.RESULT_PART_CHARS) {
                        pulls[message.arg1] = next + 1 to parts.append(text)
                        post(Message.obtain(null, ReadingService.PART, message.arg1, next))
                    } else {
                        pulls -= message.arg1
                        page(parts.append(text).toString())
                    }
                    if (done && pulls.isEmpty()) end(if (lost) PdfText.Refusal.RETRY else null)
                }
                ReadingService.DONE -> {
                    done = true
                    message.data?.getString(ReadingService.HASH)?.let { hash -> reader.hashed(message.data.getString(ReadingService.LAYER).orEmpty(), hash, message.data.getLong(ReadingService.LETTERS)) }
                    if (pulls.isEmpty()) end(if (lost) PdfText.Refusal.RETRY else null)
                }
                ReadingService.FAILED -> end(PdfText.Refusal.entries.getOrElse(message.arg1) { PdfText.Refusal.RETRY })
            }
        }

        private fun page(json: String) {
            try {
                reader.page(ReadingService.JSON.decodeFromString(PageText.serializer(), json))
            } catch (e: IllegalArgumentException) {
                Log.w(LOG_TAG, "reading: a page not decoded (${e.javaClass.simpleName})")
                lost = true
            }
        }

        /** The silence clock, again from now while the service owes something. */
        private fun arm() {
            main.removeCallbacks(silence)
            if (!ended && (!done || pulls.isNotEmpty())) main.postDelayed(silence, silenceMs)
        }

        fun end(failed: PdfText.Refusal?) {
            if (ended) return
            drop()
            reader.ended(failed)
        }

        fun drop() {
            ended = true
            pulls.clear()
            main.removeCallbacks(silence)
        }
    }

    private companion object {
        /** Beyond a page's cap, the open of a big file and a busy phone. */
        const val SILENCE_MARGIN_MS = 20_000L
    }
}

/**
 * 5.4's background reading of the book the reader left part read: it binds [ReadingService] through [ReadingClient]
 * in the foreground ("Reading <title>: page 40 of 312" with Stop, opening the book), with the OCR models once they are
 * here, and waits, retried later, while the sound analysis runs, so two runtimes never load together. One book at a
 * time ([WORK]): the reader cancels it when it opens a book, as pages the open reader asks for come first. A text hash
 * it gets (3.2) goes to the shelf, whose pass may then attach the same text (13.4).
 */
class ReadingWorker(context: Context, params: WorkerParameters) : CoroutineWorker(context, params) {
    override suspend fun doWork(): Result {
        if (SoundAnalysis.running.isLocked) return Result.retry()
        val app = applicationContext
        val file = File(inputData.getString(FILE) ?: return Result.failure())
        val key = inputData.getString(KEY) ?: return Result.failure()
        val title = inputData.getString(TITLE).orEmpty()
        val record = inputData.getString(RECORD).orEmpty()
        val count = inputData.getInt(PAGES, 0)
        val out = ReadingService.textFile(app.filesDir, key)
        val models = OcrModels.folder(app.filesDir).takeIf { withContext(Dispatchers.IO) { OcrModels.ready(it, OcrModels.release) } }
        var done = withContext(Dispatchers.IO) { ReadingService.cached(out).size }
        var found: TextHash? = null
        inForeground({ setForeground(foregroundInfo(app, id, title, record, done, count)) }) { e ->
            Log.w(LOG_TAG, "reading: not in the foreground (${e.javaClass.simpleName})")
        }
        val failed = withContext(Dispatchers.Main) {
            val client = ReadingClient(app)
            try {
                suspendCancellableCoroutine { ended ->
                    client.read(file, out, 0, true, object : ReadingClient.Reader {
                        override fun contents(entries: List<Contents>) = Unit

                        override fun page(text: PageText) {
                            done++
                            setForegroundAsync(foregroundInfo(app, id, title, record, done, count))
                        }

                        override fun hashed(layer: String, hash: String, letters: Long) {
                            found = TextHash(key, layer, hash, letters)
                        }

                        override fun ended(failed: PdfText.Refusal?) = ended.resume(failed)
                    }, models)
                }
            } finally {
                client.close()
            }
        }
        found?.let { hash -> ShelfGraph.change(app) { stored, _ -> stored.copy(textHashes = stored.textHashes + hash) } }
        return if (failed == PdfText.Refusal.RETRY) Result.retry() else Result.success()
    }

    companion object {
        /** The one book read in the background. */
        const val WORK = "reading"
        private const val FILE = "file"
        private const val KEY = "key"
        private const val TITLE = "title"
        private const val RECORD = "record"
        private const val PAGES = "pages"
        private const val CHANNEL = "reading"
        private const val NOTIFICATION_ID = 11
        private const val RETRY_MINUTES = 15L

        /** Reads [file] (the part keyed [key], [pages] pages, of record [record] titled [title]) in the background, replacing the book read before. */
        fun start(context: Context, file: File, key: String, record: String, title: String, pages: Int) {
            val request = OneTimeWorkRequestBuilder<ReadingWorker>()
                .setInputData(workDataOf(FILE to file.path, KEY to key, RECORD to record, TITLE to title, PAGES to pages))
                .setConstraints(Constraints.Builder().setRequiresBatteryNotLow(true).setRequiresStorageNotLow(true).build())
                .setBackoffCriteria(BackoffPolicy.EXPONENTIAL, RETRY_MINUTES, TimeUnit.MINUTES)
                .build()
            WorkManager.getInstance(context).enqueueUniqueWork(WORK, ExistingWorkPolicy.REPLACE, request)
        }

        /** "Reading <title>: page 40 of 312" with Stop, opening the book; mediaProcessing on Android 15 and later, dataSync before (5.4). */
        private fun foregroundInfo(context: Context, work: UUID, title: String, record: String, done: Int, count: Int): ForegroundInfo {
            val manager = context.getSystemService(NotificationManager::class.java)
            manager.createNotificationChannel(NotificationChannel(CHANNEL, context.getString(R.string.reader_channel), NotificationManager.IMPORTANCE_LOW))
            val open = PendingIntent.getActivity(
                context,
                0,
                // SINGLE_TOP: with KJB open already, MainActivity gets the destination in onNewIntent (as the player's does).
                Intent(context, MainActivity::class.java).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_SINGLE_TOP).putExtra(EXTRA_DESTINATION, readerDestination(record)),
                PendingIntent.FLAG_IMMUTABLE,
            )
            val stop = WorkManager.getInstance(context).createCancelPendingIntent(work)
            val notification = Notification.Builder(context, CHANNEL)
                .setSmallIcon(R.drawable.ic_stat_kjb)
                .setContentTitle(context.getString(R.string.reader_reading, title, done.coerceAtMost(count), count))
                .setProgress(count, done.coerceAtMost(count), count == 0)
                .setContentIntent(open)
                .addAction(Notification.Action.Builder(null, context.getString(R.string.reader_stop), stop).build())
                .setOngoing(true)
                .setOnlyAlertOnce(true)
                .build()
            val type = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.VANILLA_ICE_CREAM) ServiceInfo.FOREGROUND_SERVICE_TYPE_MEDIA_PROCESSING else ServiceInfo.FOREGROUND_SERVICE_TYPE_DATA_SYNC
            return ForegroundInfo(NOTIFICATION_ID, notification, type)
        }
    }
}
