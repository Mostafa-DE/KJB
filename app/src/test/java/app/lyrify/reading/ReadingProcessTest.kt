package app.lyrify.reading

import android.app.Application
import android.content.ComponentName
import android.content.Context
import android.content.ContextWrapper
import android.content.Intent
import android.os.Binder
import android.os.Bundle
import android.os.DeadObjectException
import android.os.Handler
import android.os.IBinder
import android.os.IInterface
import android.os.Looper
import android.os.Message
import android.os.Messenger
import android.os.ParcelFileDescriptor
import androidx.test.core.app.ApplicationProvider
import app.lyrify.Lyrify
import app.lyrify.LyrifyApplication
import app.lyrify.SHARED_SOURCE_ROOTS
import app.lyrify.ai.api.Wire
import com.tom_roush.pdfbox.android.PDFBoxResourceLoader
import com.tom_roush.pdfbox.pdmodel.PDDocument
import com.tom_roush.pdfbox.pdmodel.PDPage
import com.tom_roush.pdfbox.pdmodel.encryption.AccessPermission
import com.tom_roush.pdfbox.pdmodel.encryption.StandardProtectionPolicy
import com.tom_roush.pdfbox.pdmodel.interactive.documentnavigation.destination.PDPageFitDestination
import com.tom_roush.pdfbox.pdmodel.interactive.documentnavigation.outline.PDDocumentOutline
import com.tom_roush.pdfbox.pdmodel.interactive.documentnavigation.outline.PDOutlineItem
import kotlinx.coroutines.job
import kotlinx.serialization.builtins.ListSerializer
import kotlinx.serialization.json.Json
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.Robolectric
import org.robolectric.RobolectricTestRunner
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.Config
import org.robolectric.shadows.ShadowApplication
import java.io.ByteArrayOutputStream
import java.time.Duration
import java.io.File
import java.lang.reflect.Proxy
import java.util.concurrent.CopyOnWriteArrayList
import java.util.concurrent.atomic.AtomicInteger
import java.util.zip.GZIPInputStream

/**
 * 5.4's `:reading` process: KJB's start-up stops right after the crash log there (no recovery, no DataStore, no
 * WorkManager follows), and its service reads a book in 5.4's order, replies each page (one too long for a oneway
 * message is pulled in parts, as AiService's results) and writes text that decodes; a page PdfBox fails on goes to OCR
 * (broken-scan.pdf: the same broken page before a scan; loop-scan.pdf: a page whose box lookup overflows the stack), a
 * failed write fails, and a reply that fails while KJB lives fails the book, to try again.
 */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35])
class ReadingProcessTest {
    private val context = ApplicationProvider.getApplicationContext<Context>()

    @After
    fun mainProcess() = ShadowApplication.setProcessName(context.packageName)

    @Test
    fun `in the reading process the app starts nothing after the crash log`() {
        assertEquals(0, started("${context.packageName}:reading"))
    }

    @Test
    fun `in the main process the same start launches its follows`() {
        assertTrue(started(context.packageName) >= 3)
    }

    @Test
    fun `only reading's code uses the Nuqta module, so its model lives only in the reading process`() {
        val reading = File("src/main/java/app/lyrify/reading").canonicalFile
        val users = (listOf("src/main/java", "src/debug/java") + SHARED_SOURCE_ROOTS).flatMap { root ->
            File(root).walkTopDown().filter { it.isFile && it.extension == "kt" && "app.lyrify.llama" in it.readText() }.toList()
        }
        assertEquals(emptyList<String>(), users.filterNot { it.canonicalFile.parentFile == reading }.map { it.path })
    }

    @Test
    fun `the service reads the page shown first, then forward, then the rest, and writes text that decodes`() {
        val out = File(context.filesDir, "shelf/text/0123-${PdfText.LAYER}.json.gz")
        val replies = readPdf("ar-amiri", out, 1)
        assertEquals(listOf(ReadingService.PAGE to 1, ReadingService.PAGE to 2, ReadingService.PAGE to 0, ReadingService.DONE to 0), replies.map { it.what to it.arg1 })
        val pages = GZIPInputStream(out.inputStream()).bufferedReader().use { Json.decodeFromString(ListSerializer(PageText.serializer()), it.readText()) }
        assertEquals(listOf(0, 1, 2), pages.map { it.page })
        assertTrue(pages.all { it.lines.isNotEmpty() })
        assertEquals(false, File(out.path + ".new").exists())
    }

    @Test
    fun `a page PdfBox fails on goes to OCR and the book goes on`() {
        val out = File(context.filesDir, "shelf/text/0456-${PdfText.LAYER}.json.gz")
        val replies = readPdf("broken", out, 0)
        assertEquals(listOf(ReadingService.PAGE to 0, ReadingService.PAGE to 1, ReadingService.PAGE to 2, ReadingService.DONE to 0), replies.map { it.what to it.arg1 })
        val broken = Json.decodeFromString(PageText.serializer(), checkNotNull(replies[1].text))
        assertEquals(PageSource.OCR to emptyList<TextLine>(), broken.source to broken.lines)
    }

    @Test
    fun `a page PdfBox fails on before a scan does not fail the scan's layer check`() {
        val replies = readPdf("broken-scan", File(context.filesDir, "shelf/text/0457-${PdfText.LAYER}.json.gz"), 0)
        val scan = Json.decodeFromString(PageText.serializer(), checkNotNull(replies[1].text))
        assertEquals(PageSource.SCAN_LAYER to listOf("Kit read the scan.".split(' ')), scan.source to scan.lines.map { line -> line.words.map { it.text } })
    }

    @Test
    fun `a page whose box lookup overflows the stack goes to OCR and a scan after it keeps its layer`() {
        val replies = readPdf("loop-scan", File(context.filesDir, "shelf/text/0458-${PdfText.LAYER}.json.gz"), 0)
        assertEquals(listOf(ReadingService.PAGE to 0, ReadingService.PAGE to 1, ReadingService.DONE to 0), replies.map { it.what to it.arg1 })
        // Its own MediaBox still gives the OCR page a size (S2a item k).
        val looping = Json.decodeFromString(PageText.serializer(), checkNotNull(replies[0].text))
        assertTrue("${looping.width} by ${looping.height}", looping.width > 0f && looping.height > 0f)
        val scan = Json.decodeFromString(PageText.serializer(), checkNotNull(replies[1].text))
        assertEquals(PageSource.SCAN_LAYER to listOf("Kit read the scan.".split(' ')), scan.source to scan.lines.map { line -> line.words.map { it.text } })
    }

    @Test
    fun `a page longer than one oneway message is pulled whole, part by part`() {
        val replies = readPdf("dense", File(context.filesDir, "shelf/text/0789-${PdfText.LAYER}.json.gz"), 0)
        assertEquals(listOf(null), replies.filter { it.what == ReadingService.PAGE }.map { it.text })
        val parts = replies.filter { it.what == ReadingService.PART }
        assertTrue(parts.size > 1 && parts.all { it.arg1 == 0 && checkNotNull(it.text).length <= Wire.RESULT_PART_CHARS })
        assertEquals(parts.indices.toList(), parts.map { it.arg2 })
        val page = Json.decodeFromString(PageText.serializer(), checkNotNull(Wire.joined { part -> parts.getOrNull(part)?.text }))
        assertEquals(3_000, page.lines.sumOf { it.words.size })
        assertTrue(ReadingService.DONE in replies.map { it.what })
    }

    @Test
    fun `a pull from a read that is no longer the book's is answered to its asker, with no text`() {
        val service = Robolectric.buildService(ReadingService::class.java).create().get()
        readPdf("ar-amiri", File(context.filesDir, "shelf/text/0126-${PdfText.LAYER}.json.gz"), 0, service = service)
        val got = mutableListOf<Message>()
        val asker = Messenger(Handler(Looper.getMainLooper()) { got += Message.obtain(it); true })
        Messenger(service.onBind(Intent())).send(Message.obtain(null, ReadingService.PART, 1, 0).apply { replyTo = asker })
        idle()
        assertEquals(listOf(Triple(ReadingService.PART, 1, null)), got.map { Triple(it.what, it.arg1, it.data.getString(ReadingService.TEXT)) })
    }

    @Test
    fun `a reply that fails while KJB lives fails the book, to try again, and the service stays`() {
        val service = Robolectric.buildService(ReadingService::class.java).create().get()
        val replies = readPdf("ar-amiri", File(context.filesDir, "shelf/text/0124-${PdfText.LAYER}.json.gz"), 0, Kjb(failAt = 2), service)
        assertEquals(ReadingService.FAILED to PdfText.Refusal.RETRY.ordinal, replies.last().what to replies.last().arg1)
        assertEquals(false, shadowOf(service).isStoppedBySelf)
    }

    @Test
    fun `the death link to KJB is let go when the book ends`() {
        val kjb = Kjb()
        readPdf("ar-amiri", File(context.filesDir, "shelf/text/0125-${PdfText.LAYER}.json.gz"), 0, kjb)
        assertEquals(1, kjb.linked.size)
        assertEquals(kjb.linked, kjb.unlinked)
    }

    @Test
    fun `a book whose text cannot be written fails, to try again`() {
        val blocked = File(context.filesDir, "blocked").apply { writeText("Wren") }
        val replies = readPdf("ar-amiri", File(blocked, "0123-${PdfText.LAYER}.json.gz"), 0)
        assertEquals(ReadingService.FAILED to PdfText.Refusal.RETRY.ordinal, replies.last().what to replies.last().arg1)
    }

    @Test
    fun `a read that asks for the contents gets the outline first, depth first with each entry's page`() {
        val replies = readPdf("outline", File(context.filesDir, "shelf/text/0900-${PdfText.LAYER}.json.gz"), 0, withContents = true)
        assertEquals(ReadingService.CONTENTS, replies.first().what)
        val contents = ReadingService.JSON.decodeFromString(ReadingService.CONTENTS_LIST, checkNotNull(replies.first().text))
        assertEquals(listOf(Contents("Wren's chapter", 0, 0), Contents("Auk's part", 1, 1), Contents("Kit's chapter", 2, 0)), contents)
        assertEquals(listOf(ReadingService.PAGE, ReadingService.PAGE, ReadingService.PAGE, ReadingService.DONE), replies.drop(1).map { it.what })
    }

    @Test
    fun `a file with no outline has empty contents, and a read for the contents alone reads and writes no page`() {
        val out = File(context.filesDir, "shelf/text/0901-${PdfText.LAYER}.json.gz")
        val replies = readPdf("ar-amiri", out, 0, withContents = true, noPages = true)
        assertEquals(listOf(ReadingService.CONTENTS to "[]", ReadingService.DONE to null), replies.map { it.what to it.text })
        assertEquals(false, out.exists())
    }

    @Test
    fun `KJB's client ends a read to try again when the service goes, or is silent past its bound while it owes a reply`() {
        val service = bindFake()
        val heard = Heard()
        val client = ReadingClient(context, silenceMs = 5_000)
        client.read(book(), File(context.filesDir, "0902.json.gz"), 0, true, heard)
        idle()
        val read = service.got.single()
        assertEquals(ReadingService.READ to true, read.what to read.data.getBoolean(ReadingService.WITH_CONTENTS))
        idleFor(4_000)
        read.replyTo.send(Message.obtain(null, ReadingService.PAGE, 0, 0).apply { data = Bundle().apply { putString(ReadingService.TEXT, pageJson(0)) } })
        idleFor(4_000)
        assertEquals(emptyList<PdfText.Refusal?>(), heard.ended)
        idleFor(1_100)
        assertEquals(listOf<PdfText.Refusal?>(PdfText.Refusal.RETRY), heard.ended)
        assertEquals(listOf(0), heard.pages)
        client.close()

        val gone = Heard()
        val again = ReadingClient(context, silenceMs = 60_000)
        again.read(book(), File(context.filesDir, "0903.json.gz"), 0, true, gone)
        idle()
        shadowOf(context as Application).boundServiceConnections.last().onServiceDisconnected(ComponentName(context, ReadingService::class.java))
        assertEquals(listOf<PdfText.Refusal?>(PdfText.Refusal.RETRY), gone.ended)
        again.close()
    }

    @Test
    fun `a new read ends the one before with no word to its reader, and a part no pull asked for is dropped`() {
        val service = bindFake()
        val first = Heard()
        val second = Heard()
        val client = ReadingClient(context, silenceMs = 60_000)
        client.read(book(), File(context.filesDir, "0904.json.gz"), 0, true, first)
        idle()
        val old = service.got.single().replyTo
        old.send(Message.obtain(null, ReadingService.PAGE, 0, 0))
        idle()
        assertEquals(ReadingService.PART to (0 to 0), service.got.last().let { it.what to (it.arg1 to it.arg2) })
        client.read(book(), File(context.filesDir, "0904.json.gz"), 1, true, second)
        idle()
        val new = service.got.last().replyTo
        old.send(Message.obtain(null, ReadingService.PART, 0, 0).apply { data = Bundle().apply { putString(ReadingService.TEXT, pageJson(0)) } })
        old.send(Message.obtain(null, ReadingService.PAGE, 2, 0).apply { data = Bundle().apply { putString(ReadingService.TEXT, pageJson(2)) } })
        old.send(Message.obtain(null, ReadingService.DONE))
        new.send(Message.obtain(null, ReadingService.PART, 3, 0).apply { data = Bundle().apply { putString(ReadingService.TEXT, pageJson(3)) } })
        new.send(Message.obtain(null, ReadingService.CONTENTS).apply { data = Bundle().apply { putString(ReadingService.TEXT, "[{\"title\":\"Kit's chapter\",\"page\":2,\"depth\":0}]") } })
        new.send(Message.obtain(null, ReadingService.PAGE, 1, 0).apply { data = Bundle().apply { putString(ReadingService.TEXT, pageJson(1)) } })
        new.send(Message.obtain(null, ReadingService.DONE))
        idle()
        assertEquals(emptyList<Int>(), first.pages)
        assertEquals(listOf(listOf(Contents("Kit's chapter", 2, 0))), second.contents)
        assertEquals(listOf(1), second.pages)
        assertEquals(listOf<PdfText.Refusal?>(null), second.ended)
        assertEquals(emptyList<PdfText.Refusal?>(), first.ended)
        client.close()
    }

    @Test
    fun `a background read sends nothing while the reader's client is open, ends to try again, and goes once it closes`() {
        val service = bindFake()
        assertEquals(0, ReadingClient.readers.value)
        val reader = ReadingClient(context, silenceMs = 60_000)
        assertEquals(1, ReadingClient.readers.value)
        val heard = Heard()
        val background = ReadingClient(context, silenceMs = 60_000, background = true)
        assertEquals(1, ReadingClient.readers.value)
        background.read(book(), File(context.filesDir, "0905.json.gz"), 0, true, heard)
        idle()
        assertEquals(emptyList<Message>(), service.got)
        assertEquals(listOf<PdfText.Refusal?>(PdfText.Refusal.RETRY), heard.ended)

        reader.close()
        reader.close()
        assertEquals(0, ReadingClient.readers.value)
        val later = Heard()
        background.read(book(), File(context.filesDir, "0905.json.gz"), 0, true, later)
        idle()
        assertEquals(ReadingService.READ, service.got.single().what)
        assertEquals(emptyList<PdfText.Refusal?>(), later.ended)
        background.close()
        assertEquals(0, ReadingClient.readers.value)
    }

    @Test
    fun `read-along's read and the background reading's are both background, so neither counts as a reader or holds back the other`() {
        val service = bindFake()
        val readAlong = ReadingClient(context, silenceMs = 60_000, background = true)
        val reading = ReadingClient(context, silenceMs = 60_000, background = true)
        assertEquals(0, ReadingClient.readers.value)
        val first = Heard()
        val second = Heard()
        readAlong.read(book(), File(context.filesDir, "0906.json.gz"), 0, true, first)
        idle()
        reading.read(book(), File(context.filesDir, "0907.json.gz"), 0, true, second)
        idle()
        assertEquals(listOf(ReadingService.READ, ReadingService.READ), service.got.map { it.what })
        assertEquals(emptyList<PdfText.Refusal?>(), first.ended + second.ended)
        readAlong.close()
        reading.close()
    }

    @Test
    fun `a reopen reads only the pages the text lacks, and the text never shrinks`() {
        val out = File(context.filesDir, "shelf/text/0a10-${PdfText.LAYER}.json.gz")
        val all = (0 until 10).toSet()
        // Wren reads the first pages, then the reply fails: the pages read stay.
        readPdf("ten", out, 0, Kjb(failAt = 4))
        val first = pagesIn(out)
        assertTrue("$first", first.isNotEmpty() && first != all)
        // Auk opens at page 9 and leaves after one more: Wren's pages are kept with them.
        readPdf("ten", out, 8, Kjb(failAt = 2))
        val second = pagesIn(out)
        assertTrue("$second", second.containsAll(first + setOf(8, 9)))
        // Kit reads to the end: only the pages not yet in the text are read, and then it holds every page.
        val read = readPdf("ten", out, 0)
        assertEquals(all - second, read.filter { it.what == ReadingService.PAGE }.map { it.arg1 }.toSet())
        assertEquals(ReadingService.DONE, read.last().what)
        assertEquals(all, pagesIn(out))
    }

    @Test
    fun `an outline longer than one message gives the entries that fit, from the start`() {
        PDFBoxResourceLoader.init(context)
        val titles = (1..1_200).map { "Wren's chapter $it, on the salt roads and the brass bells of the old harbour" }
        val long = ByteArrayOutputStream().also { bytes ->
            PDDocument().use { document ->
                val page = PDPage().also(document::addPage)
                document.documentCatalog.documentOutline = PDDocumentOutline().apply {
                    titles.forEach { title -> addLast(PDOutlineItem().apply { this.title = title; destination = PDPageFitDestination().apply { this.page = page } }) }
                }
                document.save(bytes)
            }
        }.toByteArray()
        val replies = readPdf("long-outline", File(context.filesDir, "shelf/text/0b12-${PdfText.LAYER}.json.gz"), 0, withContents = true, noPages = true, bytes = long)
        val text = checkNotNull(replies.first { it.what == ReadingService.CONTENTS }.text)
        val contents = ReadingService.JSON.decodeFromString(ReadingService.CONTENTS_LIST, text)
        assertTrue("${contents.size} entries", contents.size in 100 until titles.size)
        assertEquals(titles.take(contents.size).map { Contents(it, 0, 0) }, contents)
        assertTrue(text.length <= Wire.RESULT_PART_CHARS)
    }

    @Test
    fun `a temp file another read left at the old name does not stop this read's write`() {
        val out = File(context.filesDir, "shelf/text/0c13-${PdfText.LAYER}.json.gz")
        // Another read's, still being written: a folder here, so nothing can write over it or remove it.
        File(out.path + ".new", "Auk's part").apply { parentFile?.mkdirs(); writeText("") }
        val replies = readPdf("ar-amiri", out, 0)
        assertEquals(ReadingService.DONE, replies.last().what)
        assertEquals(setOf(0, 1, 2), pagesIn(out))
    }

    @Test
    fun `a password-locked PDF is refused as locked`() {
        PDFBoxResourceLoader.init(context)
        val locked = ByteArrayOutputStream().also { bytes ->
            PDDocument().use { document ->
                document.addPage(PDPage())
                document.protect(StandardProtectionPolicy("kit-owner", "wren-reader", AccessPermission()))
                document.save(bytes)
            }
        }.toByteArray()
        val replies = readPdf("locked", File(context.filesDir, "shelf/text/0a11-${PdfText.LAYER}.json.gz"), 0, bytes = locked)
        assertEquals(listOf(ReadingService.FAILED to PdfText.Refusal.LOCKED.ordinal), replies.map { it.what to it.arg1 })
    }

    @Test
    fun `the order is the page shown, then forward, then the pages before it`() {
        assertEquals(listOf(2, 3, 4, 0, 1), ReadingService.order(5, 2))
        assertEquals(listOf(0, 1, 2), ReadingService.order(3, 0))
        assertEquals(listOf(0, 1), ReadingService.order(2, 7))
        assertEquals(emptyList<Int>(), ReadingService.order(0, 0))
    }

    /** What a [ReadingClient] read gave its reader. */
    private class Heard : ReadingClient.Reader {
        val contents = mutableListOf<List<Contents>>()
        val pages = mutableListOf<Int>()
        val ended = mutableListOf<PdfText.Refusal?>()

        override fun contents(entries: List<Contents>) {
            contents += entries
        }

        override fun page(text: PageText) {
            pages += text.page
        }

        override fun ended(failed: PdfText.Refusal?) {
            ended += failed
        }
    }

    /** A fake `:reading` bound in place of the service: it keeps a copy of each message KJB sends and answers nothing itself. */
    private class FakeService {
        val got = mutableListOf<Message>()
        val messenger = Messenger(Handler(Looper.getMainLooper()) { got += Message.obtain(it); true })
    }

    private fun bindFake(): FakeService = FakeService().also {
        shadowOf(context as Application).setComponentNameAndServiceForBindService(ComponentName(context, ReadingService::class.java), it.messenger.binder)
    }

    private fun book(): File = File(context.cacheDir, "book.pdf").also { it.writeBytes(checkNotNull(javaClass.getResource("/reading/ar-amiri.pdf")).readBytes()) }

    private fun pageJson(page: Int): String = ReadingService.JSON.encodeToString(PageText.serializer(), PageText(page, 600f, 800f, 0, PageSource.TEXT, PdfText.LAYER, lines = emptyList()))

    private fun pagesIn(out: File): Set<Int> = GZIPInputStream(out.inputStream()).bufferedReader().use { Json.decodeFromString(ListSerializer(PageText.serializer()), it.readText()) }.map { it.page }.toSet()

    private fun idle() = shadowOf(Looper.getMainLooper()).idle()

    private fun idleFor(ms: Long) = shadowOf(Looper.getMainLooper()).idleFor(Duration.ofMillis(ms))

    /** How many jobs a fresh [LyrifyApplication.onCreate] leaves on [Lyrify.background] in the process [name]. */
    private fun started(name: String): Int {
        ShadowApplication.setProcessName(name)
        val app = LyrifyApplication()
        ContextWrapper::class.java.getDeclaredMethod("attachBaseContext", Context::class.java).apply { isAccessible = true }
            .invoke(app, (context as ContextWrapper).baseContext)
        val before = Lyrify.background.coroutineContext.job.children.toSet()
        app.onCreate()
        return Lyrify.background.coroutineContext.job.children.count { it !in before }
    }
}

internal class Reply(val what: Int, val arg1: Int, val arg2: Int, val text: String?, val data: Bundle = Bundle())

/**
 * KJB's side: it keeps the replies and pulls a page sent with no text part by part, as it reads a long AiService
 * result (Wire.joined). Its reply binder is local: it keeps the death links, and its send number [failAt] throws
 * DeadObjectException, as a full oneway buffer does while KJB lives.
 */
internal class Kjb(private val failAt: Int = 0) : Binder() {
    lateinit var service: Messenger

    /** KJB's process dies as the service sends this page (counted from 1), before the service reads on. */
    var dieAfter = 0

    @Volatile var dead = false
    private val pagesSent = AtomicInteger()
    val replies = mutableListOf<Reply>()
    var pulling = 0
    val linked = CopyOnWriteArrayList<IBinder.DeathRecipient>()
    val unlinked = CopyOnWriteArrayList<IBinder.DeathRecipient>()
    private val sent = AtomicInteger()
    private val inbox = Messenger(
        Handler(Looper.getMainLooper()) { message ->
            val text = message.data.getString(ReadingService.TEXT)
            replies += Reply(message.what, message.arg1, message.arg2, text, Bundle(message.data))
            if (message.what == ReadingService.PART) pulling--
            if (message.what == ReadingService.PAGE && text == null || message.what == ReadingService.PART && text?.length == Wire.RESULT_PART_CHARS) {
                pulling++
                service.send(Message.obtain(null, ReadingService.PART, message.arg1, if (message.what == ReadingService.PAGE) 0 else message.arg2 + 1).apply { replyTo = messenger })
            }
            true
        },
    )
    val messenger = Messenger(this)

    override fun linkToDeath(recipient: IBinder.DeathRecipient, flags: Int) {
        linked += recipient
    }

    override fun unlinkToDeath(recipient: IBinder.DeathRecipient, flags: Int): Boolean = unlinked.add(recipient)

    override fun queryLocalInterface(descriptor: String): IInterface = Class.forName("android.os.IMessenger").let { type ->
        Proxy.newProxyInstance(type.classLoader, arrayOf(type)) { _, method, args ->
            when (method.name) {
                "asBinder" -> this
                "send" -> {
                    val message = args[0] as Message
                    if (sent.incrementAndGet() == failAt) throw DeadObjectException()
                    inbox.send(message)
                    if (message.what == ReadingService.PAGE && pagesSent.incrementAndGet() == dieAfter) {
                        dead = true
                        linked.forEach { it.binderDied() }
                    }
                }
                else -> error("not in the fake: ${method.name}")
            }
        } as IInterface
    }
}

/**
 * The service's replies to one READ of the fixture [name] (or [bytes]) from page [first], written to [out], up to DONE
 * or FAILED, the last part pulled and the death link let go; with the OCR [models] folder, the person's [turns] and an
 * [override] when given.
 */
internal fun readPdf(
    name: String,
    out: File,
    first: Int,
    kjb: Kjb = Kjb(),
    service: ReadingService = Robolectric.buildService(ReadingService::class.java).create().get(),
    withContents: Boolean = false,
    noPages: Boolean = false,
    bytes: ByteArray? = null,
    models: File? = null,
    turns: Map<Int, Int> = emptyMap(),
    override: PdfText.Override = PdfText.Override.NONE,
): List<Reply> {
    val context = ApplicationProvider.getApplicationContext<Context>()
    val pdf = File(context.cacheDir, "$name.pdf").also { it.writeBytes(bytes ?: checkNotNull(Kjb::class.java.getResource("/reading/$name.pdf")).readBytes()) }
    kjb.service = Messenger(service.onBind(Intent()))
    kjb.service.send(
        Message.obtain(null, ReadingService.READ, first, override.ordinal).apply {
            replyTo = kjb.messenger
            data = Bundle().apply {
                putParcelable(ReadingService.FD, ParcelFileDescriptor.open(pdf, ParcelFileDescriptor.MODE_READ_ONLY))
                putString(ReadingService.OUT, out.path)
                putBoolean(ReadingService.WITH_CONTENTS, withContents)
                putBoolean(ReadingService.NO_PAGES, noPages)
                models?.let { putString(ReadingService.MODELS, it.path) }
                putIntArray(ReadingService.TURNS, turns.flatMap { (page, quarter) -> listOf(page, quarter) }.toIntArray())
            }
        },
    )
    val until = System.currentTimeMillis() + 60_000
    while ((kjb.replies.none { it.what == ReadingService.DONE || it.what == ReadingService.FAILED } && !kjb.dead || kjb.pulling > 0 || kjb.unlinked.isEmpty()) && System.currentTimeMillis() < until) {
        shadowOf(Looper.getMainLooper()).idle()
        Thread.sleep(20)
    }
    return kjb.replies
}
