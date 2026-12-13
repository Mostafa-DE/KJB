package app.lyrify.reading

import android.app.Service
import android.content.ComponentName
import android.content.Context
import android.content.Intent
import android.content.ServiceConnection
import android.os.Bundle
import android.os.Handler
import android.os.HandlerThread
import android.os.IBinder
import android.os.Looper
import android.os.Message
import android.os.Messenger
import android.os.ParcelFileDescriptor
import android.os.RemoteException
import android.os.SystemClock
import android.util.Log
import androidx.core.os.BundleCompat
import app.lyrify.LOG_TAG
import app.lyrify.ai.api.Wire
import com.tom_roush.pdfbox.android.PDFBoxResourceLoader
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.update
import kotlinx.serialization.ExperimentalSerializationApi
import kotlinx.serialization.builtins.ListSerializer
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.decodeFromStream
import java.io.File
import java.io.IOException
import java.security.MessageDigest
import java.util.zip.GZIPInputStream
import java.util.zip.GZIPOutputStream

/**
 * 5.4: the reader's PDF text, in its own process (`:reading`, the manifest), so a hostile or huge PDF can only kill
 * that process. KJB binds it and sends [READ] with a read-only file descriptor, the output path, the page shown and the
 * book page's override; it replies [PAGE] with each page's [PageText] JSON as it is read (arg1 the page), then [DONE]
 * or [FAILED] with a [PdfText.Refusal]. As AiService's results: a page longer than [Wire.RESULT_PART_CHARS] comes with
 * no text, and KJB asks for it in [PART]s (arg1 the page, arg2 the part), each answered with [Wire.part] of it, so no
 * burst fills KJB's binder buffer. Replies name no book: each [READ] needs its own replyTo, and a [PART] is answered
 * from the book read last. A READ that asks [WITH_CONTENTS] gets the file's outline first ([CONTENTS], JSON, no text
 * when it would not fit one reply), and with [NO_PAGES] only that, then [DONE]. [SHOW] moves a page to the front. One book at a time on one thread: a new [READ] lets the
 * one before finish its page, write and stop. When KJB's process dies, the book finishes its page, writes and the
 * service stops. It writes only the path it is given, beside and swapped in once it decodes; it logs counts and times
 * only.
 */
class ReadingService : Service() {
    private val worker = HandlerThread("reading").apply { start() }
    private val messenger = Messenger(Handler(Looper.getMainLooper()) { message -> handle(message); true })
    private var book: Book? = null

    override fun onCreate() {
        super.onCreate()
        PDFBoxResourceLoader.init(applicationContext)
        // PdfBox's scratch files (setupTempFileOnly, in java.io.tmpdir, the cache) outlive a `:reading` that was killed.
        cacheDir.listFiles { file -> file.name.startsWith("PDFBox") && file.name.endsWith(".tmp") }?.forEach { it.delete() }
    }

    override fun onBind(intent: Intent): IBinder = messenger.binder

    override fun onDestroy() {
        book?.stop = true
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
                val next = Book(fd, File(data.getString(OUT).orEmpty()), message.arg1, PdfText.Override.entries[message.arg2], replyTo, data.getBoolean(WITH_CONTENTS), data.getBoolean(NO_PAGES))
                book = next
                try {
                    replyTo.binder.linkToDeath(next.death, 0)
                } catch (_: RemoteException) {
                    return fd.close()
                }
                Handler(worker.looper).post { next.read() }
            }
            SHOW -> book?.show(message.arg1)
            PART -> book?.part(message.arg1, message.arg2)
        }
    }

    private inner class Book(
        private val fd: ParcelFileDescriptor,
        private val out: File,
        private val first: Int,
        private val override: PdfText.Override,
        private val replyTo: Messenger,
        private val withContents: Boolean,
        private val noPages: Boolean,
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
        private val pages = sortedMapOf<Int, PageText>()

        fun show(page: Int) = synchronized(queue) {
            if (queue.remove(page)) queue.addFirst(page)
        }

        /** Part [part] of page [index]'s JSON, as AiService's IAiAddon.result serves a long result; no text for a page not read. */
        fun part(index: Int, part: Int) =
            reply(PART, index, part, Bundle().apply { putString(TEXT, synchronized(pages) { pages[index] }?.let { Wire.part(JSON.encodeToString(PageText.serializer(), it), part) }) })

        fun read() {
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
                    // The pages a read before left in [out] stay, and only the others are read: the text never shrinks.
                    synchronized(pages) { cached(out).forEach { pages[it.page] = it } }
                    synchronized(queue) { queue += order(document.numberOfPages, first).filter { it !in pages } }
                    var fresh = 0
                    val layerOk by lazy { PdfText.layerOk((0 until document.numberOfPages).asSequence().mapNotNull { PdfText.scanText(document, it) }.take(3).toList()) }
                    while (!stop) {
                        val index = synchronized(queue) { queue.removeFirstOrNull() } ?: break
                        val page = try {
                            PdfText.read(document, index, { layerOk }, override)
                        } catch (e: Throwable) {
                            // PdfText leaves a page PdfBox fails on to OCR; this is for its page tree and the layout after. A
                            // stack overflow (deep nesting, a looping page tree) ends only its page; out of memory ends :reading.
                            if (e !is Exception && e !is LinkageError && e !is StackOverflowError) throw e
                            Log.w(LOG_TAG, "reading: page ${index + 1} to OCR (${e.javaClass.simpleName})")
                            PageText(index, 0f, 0f, 0, PageSource.OCR, PdfText.LAYER, lines = emptyList())
                        }
                        synchronized(pages) { pages[index] = page }
                        reply(PAGE, index, data = Bundle().apply { putString(TEXT, JSON.encodeToString(PageText.serializer(), page).takeIf { it.length <= Wire.RESULT_PART_CHARS }) })
                        if (++fresh == 1 || fresh % WRITE_EVERY == 0) write()
                    }
                    val written = fresh == 0 || write()
                    Log.i(LOG_TAG, "reading: ${pages.size} of ${document.numberOfPages} pages in ${SystemClock.elapsedRealtime() - started} ms")
                    if (unsent || !written) reply(FAILED, PdfText.Refusal.RETRY.ordinal) else if (queue.isEmpty()) reply(DONE)
                }
            } finally {
                replyTo.binder.unlinkToDeath(death, 0)
                if (orphaned) stopSelf()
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
                GZIPOutputStream(next.outputStream()).bufferedWriter().use { it.write(JSON.encodeToString(PAGES, pages.values.toList())) }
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

        /** 5.4's order: the page shown first, then forward, then the rest. */
        fun order(count: Int, first: Int): List<Int> = (first.coerceIn(0, count) until count) + (0 until first.coerceIn(0, count))

        /**
         * 3.2's text hash of a book read whole ([pages] of [count]): its layer, the SHA-256 of the folded words of every page
         * in order, one space apart, and the letters in them; null while a page is not read or is OCR's (none before S3).
         */
        fun textHash(pages: Map<Int, PageText>, count: Int): Triple<String, String, Long>? {
            val all = (0 until count).map { pages[it] ?: return null }
            if (all.isNotEmpty()) return null
            if (all.any { it.source == PageSource.OCR }) return null
            val folded = foldText(all.flatMap { page -> page.lines.flatMap { it.words } }.joinToString(" ") { it.text }).text
            val sha = MessageDigest.getInstance("SHA-256").digest(folded.encodeToByteArray()).joinToString("") { "%02x".format(it) }
            return Triple(PdfText.LAYER, sha, letters(folded).toLong())
        }

        /** The pages written to [out] so far, decoded as the file streams in; none when there is no file or it does not decode. */
        @OptIn(ExperimentalSerializationApi::class)
        internal fun cached(out: File): List<PageText> = try {
            GZIPInputStream(out.inputStream()).buffered().use { JSON.decodeFromStream(PAGES, it) }
        } catch (_: IOException) {
            emptyList()
        } catch (_: IllegalArgumentException) {
            emptyList()
        }

        private const val WRITE_EVERY = 25
        internal val JSON = Json { ignoreUnknownKeys = true }
        internal val PAGES = ListSerializer(PageText.serializer())
        internal val CONTENTS_LIST = ListSerializer(Contents.serializer())
    }
}

/**
 * KJB's side of [ReadingService] (5.4), one book at a time on the main looper: it binds the service, sends READ with the
 * file and a replyTo of the read's own, takes each PAGE (pulling one sent with no text in PARTs, joined as Wire.joined
 * joins IAiAddon.result's), then DONE or FAILED. A new [read] ends the one before without a word to its reader: each read has its
 * own replyTo, an ended read takes nothing, and a PART no pull of the read asked for is dropped, as the service
 * answers a PART from the book it read last. The service gone (disconnected, its binding dead) or silent for [silenceMs]
 * while a read or a pull is out ends the read with [PdfText.Refusal.RETRY] (S2a carry item e). [close] unbinds.
 * A [background] client (read-along's) never stops a reader's read: its READ, when it would be sent while a reader's
 * client is open ([readers]), is not sent and ends with RETRY.
 */
internal class ReadingClient(
    private val context: Context,
    private val silenceMs: Long = PdfText.PAGE_NANOS / 1_000_000 + SILENCE_MARGIN_MS,
    private val background: Boolean = false,
) {
    /** What a read gives, on the main thread: the file's outline first, each page as it comes, then its end, [failed] null when the book was read. */
    interface Reader {
        fun contents(entries: List<Contents>)

        fun page(text: PageText)

        fun ended(failed: PdfText.Refusal?)
    }

    private val main = Handler(Looper.getMainLooper())
    private var service: Messenger? = null
    private var bound = false
    private var current: Read? = null
    private var counted = !background

    init {
        if (counted) openReaders.update { it + 1 }
    }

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

    /** Reads [file]'s outline and, with [pages], its text into [out] for [reader], the page [first] first, ending the read before. */
    fun read(file: File, out: File, first: Int, pages: Boolean, reader: Reader) {
        current?.drop()
        val next = Read(file, out, first, pages, reader)
        current = next
        if (!bound) bound = context.bindService(Intent(context, ReadingService::class.java), connection, Context.BIND_AUTO_CREATE)
        if (!bound) next.end(PdfText.Refusal.RETRY) else if (service != null) next.send()
    }

    /** Moves [page] to the front of the current read. */
    fun show(page: Int) {
        if (current?.out == true) current?.post(Message.obtain(null, ReadingService.SHOW, page, 0))
    }

    fun close() {
        if (counted) openReaders.update { it - 1 }
        counted = false
        current?.drop()
        current = null
        service = null
        if (bound) context.unbindService(connection)
        bound = false
    }

    private inner class Read(private val file: File, private val into: File, private val first: Int, private val pages: Boolean, private val reader: Reader) {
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
            if (background && readers.value > 0) return end(PdfText.Refusal.RETRY)
            sent = true
            val fd = try {
                ParcelFileDescriptor.open(file, ParcelFileDescriptor.MODE_READ_ONLY)
            } catch (e: IOException) {
                Log.w(LOG_TAG, "reading: book not opened (${e.javaClass.simpleName})")
                return end(PdfText.Refusal.UNREADABLE)
            }
            // The message carries its own copy of the descriptor.
            fd.use { post(Message.obtain(null, ReadingService.READ, first, PdfText.Override.NONE.ordinal).apply { data = Bundle().apply { putParcelable(ReadingService.FD, it); putString(ReadingService.OUT, into.path); putBoolean(ReadingService.WITH_CONTENTS, true); putBoolean(ReadingService.NO_PAGES, !pages) } }) }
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

    companion object {
        /** Beyond a page's cap, the open of a big file and a busy phone. */
        private const val SILENCE_MARGIN_MS = 20_000L

        private val openReaders = MutableStateFlow(0)

        /** This process's open clients that are not [background]: the reader's, while it is open. */
        val readers: StateFlow<Int> = openReaders.asStateFlow()
    }
}
