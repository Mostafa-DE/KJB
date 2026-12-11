package app.lyrify.reading

import android.app.Service
import android.content.Intent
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
import kotlinx.serialization.builtins.ListSerializer
import kotlinx.serialization.json.Json
import java.io.File
import java.io.IOException
import java.util.zip.GZIPInputStream
import java.util.zip.GZIPOutputStream

/**
 * 5.4: the reader's PDF text, in its own process (`:reading`, the manifest), so a hostile or huge PDF can only kill
 * that process. KJB binds it and sends [READ] with a read-only file descriptor, the output path, the page shown and the
 * book page's override; it replies [PAGE] with each page's [PageText] JSON as it is read (arg1 the page), then [DONE]
 * or [FAILED] with a [PdfText.Refusal]. As AiService's results: a page longer than [Wire.RESULT_PART_CHARS] comes with
 * no text, and KJB asks for it in [PART]s (arg1 the page, arg2 the part), each answered with [Wire.part] of it, so no
 * burst fills KJB's binder buffer. Replies name no book: each [READ] needs its own replyTo, and a [PART] is answered
 * from the book read last. [SHOW] moves a page to the front. One book at a time on one thread: a new [READ] lets the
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
                val next = Book(fd, File(data.getString(OUT).orEmpty()), message.arg1, PdfText.Override.entries[message.arg2], replyTo)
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
                    synchronized(queue) { queue += order(document.numberOfPages, first) }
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
                        if (pages.size == 1 || pages.size % WRITE_EVERY == 0) write()
                    }
                    val written = write()
                    Log.i(LOG_TAG, "reading: ${pages.size} of ${document.numberOfPages} pages in ${SystemClock.elapsedRealtime() - started} ms")
                    if (unsent || !written) reply(FAILED, PdfText.Refusal.RETRY.ordinal) else if (queue.isEmpty()) reply(DONE)
                }
            } finally {
                replyTo.binder.unlinkToDeath(death, 0)
                if (orphaned) stopSelf()
            }
        }

        /** The pages so far, written beside [out] and swapped in once they decode; false when they were not. */
        private fun write(): Boolean {
            val next = File(out.path + ".new")
            return try {
                out.parentFile?.mkdirs()
                GZIPOutputStream(next.outputStream()).bufferedWriter().use { it.write(JSON.encodeToString(PAGES, pages.values.toList())) }
                GZIPInputStream(next.inputStream()).bufferedReader().use { JSON.decodeFromString(PAGES, it.readText()) }
                if (!next.renameTo(out)) throw IOException("rename")
                true
            } catch (e: IOException) {
                Log.w(LOG_TAG, "reading: ${pages.size} pages not written (${e.javaClass.simpleName})")
                next.delete()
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
        const val FD = "fd"
        const val OUT = "out"
        const val TEXT = "text"

        /** 5.4's order: the page shown first, then forward, then the rest. */
        fun order(count: Int, first: Int): List<Int> = (first.coerceIn(0, count) until count) + (0 until first.coerceIn(0, count))

        private const val WRITE_EVERY = 25
        private val JSON = Json { ignoreUnknownKeys = true }
        private val PAGES = ListSerializer(PageText.serializer())
    }
}
