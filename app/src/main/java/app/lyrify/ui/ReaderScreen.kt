package app.lyrify.ui

import android.app.ActivityManager
import android.graphics.Bitmap
import android.graphics.Matrix
import android.graphics.pdf.PdfRenderer
import android.os.Build
import android.os.ParcelFileDescriptor
import android.os.Process
import android.text.format.Formatter
import android.util.Log
import android.util.LruCache
import androidx.activity.compose.LocalActivity
import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.gestures.Orientation
import androidx.compose.foundation.gestures.awaitEachGesture
import androidx.compose.foundation.gestures.awaitFirstDown
import androidx.compose.foundation.gestures.calculateCentroid
import androidx.compose.foundation.gestures.calculateZoom
import androidx.compose.foundation.gestures.detectDragGesturesAfterLongPress
import androidx.compose.foundation.gestures.detectTapGestures
import androidx.compose.foundation.gestures.drag
import androidx.compose.foundation.gestures.draggable
import androidx.compose.foundation.gestures.rememberDraggableState
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.LazyListState
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Slider
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.MutableFloatState
import androidx.compose.runtime.derivedStateOf
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableFloatStateOf
import androidx.compose.runtime.mutableStateMapOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.produceState
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.saveable.Saver
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.runtime.snapshotFlow
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.drawWithContent
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.ColorFilter
import androidx.compose.ui.graphics.ColorMatrix
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.input.pointer.PointerEventPass
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.layout.LayoutCoordinates
import androidx.compose.ui.layout.layout
import androidx.compose.ui.layout.onPlaced
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalLayoutDirection
import androidx.compose.ui.platform.LocalResources
import androidx.compose.ui.res.pluralStringResource
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.Constraints
import androidx.compose.ui.unit.IntOffset
import androidx.compose.ui.unit.IntSize
import androidx.compose.ui.unit.LayoutDirection
import androidx.compose.ui.unit.dp
import androidx.core.graphics.createBitmap
import androidx.core.graphics.scale
import androidx.lifecycle.compose.LifecycleResumeEffect
import androidx.lifecycle.compose.LocalLifecycleOwner
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import androidx.lifecycle.lifecycleScope
import androidx.work.WorkManager
import app.lyrify.LOG_TAG
import app.lyrify.Lyrify
import app.lyrify.R
import app.lyrify.SecureRandom
import app.lyrify.dupes.ContentHasher
import app.lyrify.reading.Annotation
import app.lyrify.reading.BookState
import app.lyrify.reading.Contents
import app.lyrify.reading.Ocr
import app.lyrify.reading.OcrModels
import app.lyrify.reading.PageSource
import app.lyrify.reading.PageText
import app.lyrify.reading.PageWords
import app.lyrify.reading.PdfText
import app.lyrify.reading.Place
import app.lyrify.reading.ReaderLook
import app.lyrify.reading.ReaderSettingsStore
import app.lyrify.reading.ReadingClient
import app.lyrify.reading.ReadingService
import app.lyrify.reading.ReadingWork
import app.lyrify.reading.SearchHit
import app.lyrify.reading.Shelf
import app.lyrify.reading.ShelfGraph
import app.lyrify.reading.ShelfId
import app.lyrify.reading.Stamp
import app.lyrify.reading.TextBox
import app.lyrify.reading.TextDir
import app.lyrify.reading.TextHash
import app.lyrify.reading.TextQuote
import app.lyrify.reading.Trigger
import app.lyrify.reading.Works
import app.lyrify.reading.groupField
import app.lyrify.reading.filesOf
import app.lyrify.reading.handlesOf
import app.lyrify.reading.identity
import app.lyrify.reading.partEdited
import app.lyrify.reading.pathMember
import app.lyrify.reading.reanchored
import app.lyrify.reading.searched
import app.lyrify.reading.selectedText
import app.lyrify.reading.selectionBoxes
import app.lyrify.reading.textQuote
import app.lyrify.reading.wordAt
import app.lyrify.reading.words
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.awaitCancellation
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.collectLatest
import kotlinx.coroutines.flow.filterNotNull
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.contentOrNull
import kotlinx.serialization.json.intOrNull
import kotlinx.serialization.json.jsonObject
import java.io.ByteArrayOutputStream
import java.io.Closeable
import java.io.File
import java.io.IOException
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.atomic.AtomicReference
import kotlin.math.hypot
import kotlin.math.roundToInt
import kotlin.math.sqrt

// The PDF reader (lyrify-bench handoff/readalong/reader-design-r12a.md 4.3 to 4.5, 4.8 and 5.1; reader S2b): pages drawn
// by PdfRenderer in KJB's process behind a crash marker, zoomed with tiles, their text and outline read in `:reading`
// (ReadingClient), a selection with its bar (Highlight, Note, Quote, Copy, Search, Share), the highlights, search,
// Contents, the view menu, the place and the time read. Logs hold counts only, never the book's text or its title.

/**
 * 5.1's crash marker, CrashGuard's idea (overnight/CrashGuard.kt) for a PDF in KJB's own process: each render on RENDER is
 * marked with this [process] and the page, and unmarked after, so a mark another process left is a render KJB died in,
 * counted once at the next open with its page; a mark of this process is a render still running (a turn of the screen),
 * no death. A render that throws, out of memory too, is caught and counted as one death. The count starts over only when
 * a page that died is drawn whole, or when the reader closes with no death ([closed]). A PDF that died [MAX_DEATHS]
 * times opens only on "Open anyway". By content key, one small file each, written aside and moved.
 */
internal class RenderMarks(private val dir: File, private val process: String) {
    /** At an open: a mark another process left (KJB died in its render) is counted, then the deaths so far for [key]. */
    fun opened(key: String): Int {
        val mark = File(dir, "${name(key)}.mark")
        val by = try {
            mark.readText()
        } catch (_: IOException) {
            return deaths(key).first
        }
        if (by.substringBeforeLast('\n') == process) return deaths(key).first
        val (count, pages) = deaths(key)
        return (count + 1).also {
            counted(key, it, pages + listOfNotNull(by.substringAfterLast('\n', "").toIntOrNull()))
            mark.delete()
        }
    }

    /**
     * [render] of [page] (null: the file's open) behind a mark for [key]: its result, or null when it threw anything but
     * the file's own IOException or SecurityException (rethrown), counted as a death. A page that died, drawn [whole],
     * starts [key]'s count over. On RENDER only.
     */
    fun <T> drawn(key: String, page: Int?, whole: Boolean, render: () -> T): T? {
        val mark = File(dir, "${name(key)}.mark")
        try {
            dir.mkdirs()
            mark.writeText(listOfNotNull(process, page).joinToString("\n"))
        } catch (e: IOException) {
            Log.w(LOG_TAG, "reader: no render mark (${e.javaClass.simpleName})")
        }
        try {
            return render().also { if (whole && page in deaths(key).second) counted(key, 0, emptySet()) }
        } catch (e: IOException) {
            throw e
        } catch (e: SecurityException) {
            throw e
        } catch (e: Throwable) {
            // Out of memory too: KJB stays up, the page says it couldn't be drawn, and it counts as a death.
            Log.w(LOG_TAG, "reader: a page not drawn (${e.javaClass.simpleName})")
            died += File(dir, name(key)).path
            val (count, pages) = deaths(key)
            counted(key, count + 1, pages + listOfNotNull(page))
            return null
        } finally {
            mark.delete()
        }
    }

    /** The reader on [key] closed: with no death in this reading, its count starts over; with one, the next reading's close can. */
    fun closed(key: String) {
        if (!died.remove(File(dir, name(key)).path) && deaths(key).first > 0) counted(key, 0, emptySet())
    }

    /** [key]'s deaths and the pages they died on, from its `.deaths` file: the count, then the pages. */
    private fun deaths(key: String): Pair<Int, Set<Int>> = try {
        val lines = File(dir, "${name(key)}.deaths").readLines()
        lines.first().trim().toInt() to lines.getOrNull(1).orEmpty().split(',').mapNotNull { it.trim().toIntOrNull() }.toSet()
    } catch (_: IOException) {
        0 to emptySet()
    } catch (_: NumberFormatException) {
        0 to emptySet()
    } catch (_: NoSuchElementException) {
        0 to emptySet()
    }

    private fun counted(key: String, deaths: Int, pages: Set<Int>) {
        try {
            dir.mkdirs()
            val next = File(dir, "${name(key)}.deaths.new")
            next.writeText("$deaths\n${pages.joinToString(",")}")
            if (!next.renameTo(File(dir, "${name(key)}.deaths"))) throw IOException("rename")
        } catch (e: IOException) {
            Log.w(LOG_TAG, "reader: a death not counted (${e.javaClass.simpleName})")
        }
    }

    /** A key's file name: its sha, which bytes keys end in. */
    private fun name(key: String) = key.substringAfterLast(':')

    companion object {
        const val MAX_DEATHS: Int = 2

        // The books a render died on in this reading, by their files: a reader made after a turn of the phone has marks of
        // its own, and its close must not start the count over either.
        private val died = ConcurrentHashMap.newKeySet<String>()
    }
}

/**
 * 4.8's time read: counted while the reader is shown with the screen on and a touch, scroll or turn came in the last
 * [idleMs]; idle beyond it counts [idleMs], then stops.
 */
internal class ReadTime(private val idleMs: Long = IDLE_MS, private var banked: Long = 0L) {
    private var from: Long? = null
    private var touched = Long.MIN_VALUE / 2

    fun activeMs(now: Long): Long = banked + open(now)

    /** A touch, scroll or turn. */
    fun touch(now: Long) {
        if (from != null) {
            banked += open(now)
            from = now
        }
        touched = now
    }

    fun shown(now: Long) {
        if (from == null) from = now
    }

    fun hidden(now: Long) {
        banked += open(now)
        from = null
    }

    private fun open(now: Long): Long = from?.let { (minOf(now, touched + idleMs) - it).coerceAtLeast(0) } ?: 0

    companion object {
        const val IDLE_MS: Long = 2 * 60 * 1000L

        /** The time read so far, so a turn of the phone goes on counting from it. */
        val Saver: Saver<ReadTime, Long> = Saver(save = { it.activeMs(System.currentTimeMillis()) }, restore = { ReadTime(banked = it) })
    }
}

/** A [width] by [height] ARGB bitmap's size, its shape kept, within [budget] bytes (5.1: one huge page can't take KJB down). */
internal fun withinBudget(width: Int, height: Int, budget: Int): IntSize {
    val scale = minOf(1.0, sqrt(budget / (width.toDouble() * height * BYTES_A_PIXEL)))
    return IntSize((width * scale).toInt().coerceAtLeast(1), (height * scale).toInt().coerceAtLeast(1))
}

/**
 * Crop's box (4.3): the part of a page's [pixels] ([width] by [height], ARGB) that is not near white, as shares of the
 * page with a margin of [CROP_MARGIN] each side; null for a blank page.
 */
internal fun inkBounds(pixels: IntArray, width: Int, height: Int): TextBox? {
    var left = width
    var top = height
    var right = -1
    var bottom = -1
    for (y in 0 until height) {
        for (x in 0 until width) {
            val pixel = pixels[y * width + x]
            if (minOf(pixel shr 16 and 0xFF, pixel shr 8 and 0xFF, pixel and 0xFF) >= INK_LEVEL) continue
            left = minOf(left, x)
            right = maxOf(right, x)
            top = minOf(top, y)
            bottom = maxOf(bottom, y)
        }
    }
    if (right < 0) return null
    return TextBox(
        (left.toFloat() / width - CROP_MARGIN).coerceAtLeast(0f),
        (top.toFloat() / height - CROP_MARGIN).coerceAtLeast(0f),
        ((right + 1f) / width + CROP_MARGIN).coerceAtMost(1f),
        ((bottom + 1f) / height + CROP_MARGIN).coerceAtMost(1f),
    )
}

/** A PDF record's reader: its file here, behind 5.1's crash marker. */
@Composable
fun ReaderView(view: FullScreen.Reader) {
    val nav = LocalNavigator.current
    val context = LocalContext.current
    val shelf = ShelfGraph.shelf.collectAsStateWithLifecycle().value
    val identity = remember(shelf) { shelf?.identity() }
    val members = identity?.groupOf(ShelfId(view.recordId)) ?: listOf(ShelfId(view.recordId))
    val part = shelf?.parts?.values?.firstOrNull { it.recordId in members }
    val key = part?.key
    val title = (shelf?.groupField(members, "title") as? JsonPrimitive)?.contentOrNull.orEmpty()
    // The part's last known paths, newest first: the first that still holds its key (3.2). Null until looked.
    val file = produceState<Pair<File?, Boolean>?>(null, key) {
        if (key != null) value = withContext(Dispatchers.IO) { filesOf(ShelfGraph.store(context), ContentHasher(), key).firstOrNull()?.let(::File) } to true
    }.value
    // Not here (gone, or another file at its path): 3.2's find looks for it now.
    LaunchedEffect(file) { if (file != null && file.first == null) ShelfGraph.find(context, members.first()) }
    val marks = remember(context) { RenderMarks(File(context.filesDir, "shelf/render"), "${Process.myPid()}:${Process.getStartUptimeMillis()}") }
    val deaths = produceState<Int?>(null, key) { if (key != null) value = withContext(RENDER) { marks.opened(key) } }.value
    var anyway by rememberSaveable { mutableStateOf(false) }
    Box(Modifier.fillMaxSize().background(MaterialTheme.colorScheme.background)) {
        val path = file?.first
        if (shelf == null || part == null || key == null || path == null || deaths == null || deaths >= RenderMarks.MAX_DEATHS && !anyway) {
            PageFrame(topBar = { under, backdrop -> BackTopBar(title, under, backdrop) { nav.close(view) } }) { padding ->
                Column(Modifier.fillMaxSize().padding(top = padding.calculateTopPadding() + 24.dp, start = ScreenPadding, end = ScreenPadding), verticalArrangement = Arrangement.spacedBy(12.dp)) {
                    if (file != null && path == null) Text(stringResource(R.string.reader_not_here), style = MaterialTheme.typography.bodyLarge)
                    if (deaths != null && deaths >= RenderMarks.MAX_DEATHS && path != null) {
                        Text(stringResource(R.string.reader_crashed), style = MaterialTheme.typography.bodyLarge)
                        LyrifyButton(stringResource(R.string.reader_open_anyway), { anyway = true })
                    }
                }
            }
            return@Box
        }
        val pages = (part.fields["pages"] as? JsonPrimitive)?.intOrNull
        ReaderBook(view, shelf, members, key, path, title, pages, (shelf.groupField(members, "coverSha") as? JsonPrimitive)?.contentOrNull, marks)
    }
}

/** The reader on [file], the part [key] of [members]' book: the document, its text, the place, the time read and the sheets. */
@Composable
private fun ReaderBook(view: FullScreen.Reader, shelf: Shelf, members: List<ShelfId>, key: String, file: File, title: String, pages: Int?, coverSha: String?, marks: RenderMarks) {
    val nav = LocalNavigator.current
    val context = LocalContext.current
    val resources = LocalResources.current
    val toasts = LocalToasts.current
    // Toasts and the slider's scrolls: the activity's. Writes go on Lyrify.background, which a turn of the phone does not end.
    val scope = LocalLifecycleOwner.current.lifecycleScope
    // Why the file has no pages to show: locked, or not opened.
    var refused by remember(file) { mutableStateOf<Int?>(null) }
    val document = produceState<PdfPages?>(null, file) {
        // Set on RENDER as it is made: a reader left while the file opens still closes it below.
        var made: PdfPages? = null
        try {
            refused = withContext(RENDER) {
                try {
                    made = marks.drawn(key, null, whole = false) { PdfPages(file, context.getSystemService(ActivityManager::class.java)?.memoryClass ?: DEFAULT_MEMORY_CLASS, minOf(resources.displayMetrics.widthPixels, PAGE_PX), marks, key) }
                    if (made == null) R.string.reader_open_failed else null
                } catch (e: IOException) {
                    Log.w(LOG_TAG, "reader: PDF not opened (${e.javaClass.simpleName})")
                    R.string.reader_open_failed
                } catch (e: SecurityException) {
                    Log.w(LOG_TAG, "reader: PDF locked (${e.javaClass.simpleName})")
                    R.string.reader_locked
                }
            }
            value = made
            awaitCancellation()
        } finally {
            Lyrify.background.launch(RENDER) { made?.close() }
        }
    }.value
    // 5.1: a reader left with no death starts the book's count over, after the renders already queued. A turn of the phone
    // is the same reading, no close.
    val activity = LocalActivity.current
    DisposableEffect(key) { onDispose { if (activity?.isChangingConfigurations != true) Lyrify.background.launch(RENDER) { marks.closed(key) } } }
    val member = shelf.pathMember(members, key) ?: members.first()
    // The place this reader is at, written yet or not: a turn of the phone comes back to it, not to the shelf's, which may
    // not have the last write yet. Not a state, so a scroll never recomposes the reader.
    val here = rememberSaveable(key, saver = Saver<AtomicReference<Place.Page?>, String>({ it.get()?.toJson()?.toString() }, { AtomicReference(Place.of(Json.parseToJsonElement(it).jsonObject) as? Place.Page) })) { AtomicReference(null) }
    val place = remember(key) { here.get() ?: shelf.groupPlace(members)?.place as? Place.Page }
    val list = rememberLazyListState(initialFirstVisibleItemIndex = place?.page?.toInt() ?: 0)
    val zoom = remember(key) { mutableFloatStateOf(place?.zoom?.toFloat()?.coerceIn(1f, MAX_ZOOM) ?: 1f) }
    val texts = remember(key) { mutableStateMapOf<Int, PageText>() }
    var contents by remember(key) { mutableStateOf(emptyList<Contents>()) }
    var reading by remember { mutableStateOf(true) }
    var selection by remember { mutableStateOf<PageWords?>(null) }
    var acting by remember { mutableStateOf<Annotation?>(null) }
    var noting by remember { mutableStateOf<Pair<PageWords, Annotation?>?>(null) }
    var quote by remember { mutableStateOf<Quote?>(null) }
    var searching by rememberSaveable { mutableStateOf<String?>(null) }
    var listing by rememberSaveable { mutableStateOf(false) }
    var viewing by rememberSaveable { mutableStateOf(false) }
    // 4.7: the view is the record's, in reader.json.
    val record = members.first().hex
    val settings = remember(context) { ReaderSettingsStore.of(context) }
    var loaded by remember(record) { mutableStateOf<ReaderLook?>(null) }
    LaunchedEffect(record) { loaded = settings.state.first().records[record] ?: ReaderLook() }
    val setLook = { next: ReaderLook ->
        loaded = next
        Lyrify.background.launch { settings.put(record, next) }
    }
    // 4.8: one session per open; a turn of the phone goes on with it, its time and its pages.
    val time = rememberSaveable(saver = ReadTime.Saver) { ReadTime() }
    val seen = rememberSaveable { sortedSetOf<Int>() }
    val session = ShelfId(rememberSaveable { ShelfId.random(SecureRandom()).hex })
    val opened = rememberSaveable { System.currentTimeMillis() }
    val client = remember(context) { ReadingClient(context.applicationContext) }
    DisposableEffect(client) { onDispose { client.close() } }
    val cover = produceState<File?>(null, coverSha) { value = coverSha?.let { withContext(Dispatchers.IO) { ShelfGraph.store(context).coverOf(it) } } }.value
    val count = document?.count ?: 0

    // The OCR models (6.1), once here: read again when their download ends.
    var downloading by remember { mutableStateOf(false) }
    var askedModels by rememberSaveable(key) { mutableStateOf(false) }
    val models by produceState<File?>(null) {
        WorkManager.getInstance(context).getWorkInfosForUniqueWorkFlow(OcrModels.WORK).collect { infos ->
            downloading = infos.any { !it.state.isFinished }
            value = withContext(Dispatchers.IO) { OcrModels.folder(context.filesDir).takeIf { OcrModels.ready(it, OcrModels.release) } }
        }
    }
    // Rotate page on a scanned page reads it turned (6.2); a page turned back is KJB's own reading again.
    val turns = loaded?.turns.orEmpty().filterValues { it != 0 }
    // The pages the open reader asks for come first: the background reading waits for the next leave (5.4), the shown key
    // holding off every run until then (design F). The open is not on the composition's scope, so a quick leave cannot
    // lose its delete of `.stopped`, and the leave waits for it.
    val pageCount by rememberUpdatedState(count)
    DisposableEffect(key) {
        ReadingWork.shown += key
        val opened = Lyrify.background.launch {
            ReadingWork.cancel(Works.of(context.applicationContext))
            ReadingWork.settle(context.applicationContext, key, Trigger.Open)
        }
        onDispose {
            ReadingWork.shown -= key
            if (activity?.isChangingConfigurations != true) {
                Lyrify.background.launch {
                    opened.join()
                    ReadingWork.settle(context.applicationContext, key, Trigger.Leave(BookState(file.path, key, title, view.recordId, pageCount, file.length(), file.lastModified())))
                }
            }
        }
    }
    // The text and outline: the cache first, then `:reading` for the rest, the page shown first (5.4).
    LaunchedEffect(document, models, turns) {
        val doc = document ?: return@LaunchedEffect
        val out = ReadingService.textFile(context.filesDir, key)
        withContext(Dispatchers.IO) { ReadingService.cached(out) }.forEach { texts[it.page] = it }
        reading = texts.size < doc.count || texts.values.any { Ocr.waits(it, models != null, it.page in turns) }
        client.read(file, out, list.firstVisibleItemIndex, reading, object : ReadingClient.Reader {
            override fun contents(entries: List<Contents>) {
                contents = entries
            }

            override fun page(text: PageText) {
                texts[text.page] = text
            }

            override fun hashed(layer: String, hash: String, letters: Long) {
                Lyrify.background.launch { ShelfGraph.change(context) { stored, _ -> stored.copy(textHashes = stored.textHashes + TextHash(key, layer, hash, letters)) } }
            }

            override fun ended(failed: PdfText.Refusal?) {
                when {
                    failed == PdfText.Refusal.LOCKED -> refused = R.string.reader_locked
                    failed == PdfText.Refusal.TOO_BIG -> scope.launch { toasts.say(resources, R.string.reader_too_big) }
                    failed != null && reading -> scope.launch { toasts.say(resources, R.string.reader_text_failed) }
                }
                // A READ with no pages: a complete book gets its hash now (design F).
                if (!reading) Lyrify.background.launch { ReadingWork.settle(context.applicationContext, key, Trigger.Open) }
                reading = false
                // Pages another read wrote after the cache was read above (a turn of the phone mid-read) come in now, on the main
                // thread as the read's pages do. Not on this effect's scope, which has ended by now.
                Lyrify.background.launch {
                    val more = ReadingService.cached(out)
                    withContext(Dispatchers.Main) { more.forEach { texts.putIfAbsent(it.page, it) } }
                }
            }
        }, models, turns)
    }
    // The pages and the cover copy, once the document says them (4.1: a PDF's cover is its page 1).
    LaunchedEffect(document) {
        val doc = document ?: return@LaunchedEffect
        if (pages != doc.count) ShelfGraph.change(context) { stored, clock -> stored.partEdited(members, key, "pages", JsonPrimitive(doc.count), clock).partEdited(members, key, "length", JsonPrimitive(doc.count), clock) }
        if (coverSha != null && withContext(Dispatchers.IO) { ShelfGraph.store(context).coverOf(coverSha) } != null) return@LaunchedEffect
        val jpeg = withContext(RENDER) { doc.render(0, COVER_PX)?.let { first -> ByteArrayOutputStream().use { bytes -> first.compress(Bitmap.CompressFormat.JPEG, COVER_QUALITY, bytes); bytes.toByteArray() } } } ?: return@LaunchedEffect
        val sha = withContext(Dispatchers.IO) { ShelfGraph.store(context).storeCover(jpeg, null, System.currentTimeMillis()) } ?: return@LaunchedEffect
        ShelfGraph.change(context) { stored, clock -> stored.edited(members, "coverSha", JsonPrimitive(sha), clock) }
    }
    // Design 2's place, Place.Page(page, top, zoom): back where it was on the page, then saved (W1) once a move settles,
    // and a page not read yet asked for first. No pass needs it. One write at a time with the newest place not written
    // yet, so an older one never lands last; one still settling is written when the reader goes, a turn of the phone too.
    val unsaved = remember { AtomicReference<Place.Page?>(null) }
    val placeWrites = remember { Mutex() }
    val writePlace by rememberUpdatedState {
        Lyrify.background.launch { placeWrites.withLock { unsaved.getAndSet(null)?.let { at -> ShelfGraph.change(context, rerun = false) { stored, clock -> stored.moved(members, stored.pathMember(members, key), at, clock) } } } }
    }
    DisposableEffect(Unit) { onDispose { writePlace() } }
    LaunchedEffect(list, document) {
        if (document == null) return@LaunchedEffect
        place?.let { at ->
            val tall = snapshotFlow { list.layoutInfo.visibleItemsInfo.firstOrNull { it.index == at.page.toInt() }?.size }.filterNotNull().first()
            list.scrollToItem(at.page.toInt(), (at.top * tall).roundToInt())
        }
        snapshotFlow { Triple(list.firstVisibleItemIndex, list.firstVisibleItemScrollOffset, zoom.floatValue) }.collectLatest { (page, offset, zoomed) ->
            list.layoutInfo.visibleItemsInfo.firstOrNull { it.index == page }?.size?.takeIf { it > 0 }?.let { tall ->
                val at = Place.Page(page.toLong(), offset.toDouble() / tall, zoomed.toDouble())
                here.set(at)
                unsaved.set(at)
            }
            delay(PLACE_DELAY_MS)
            time.touch(System.currentTimeMillis())
            seen += page
            if (page !in texts) client.show(page)
            writePlace()
        }
    }
    // 4.8 and 2.2: one session per open, saved once the document opens, as it goes and when the reader leaves the screen.
    // A PDF that did not open (failed, locked) has no session.
    val save by rememberUpdatedState {
        if (document != null) {
            val now = System.currentTimeMillis()
            val ms = time.activeMs(now)
            val pagesSeen = seen.toList()
            Lyrify.background.launch { ShelfGraph.change(context, rerun = false) { stored, clock -> stored.ran(session, member, opened, now, ms, null, null, clock, pagesSeen) } }
        }
    }
    LaunchedEffect(document) { save() }
    LifecycleResumeEffect(Unit) {
        val now = System.currentTimeMillis()
        time.shown(now)
        time.touch(now)
        save()
        onPauseOrDispose {
            time.hidden(System.currentTimeMillis())
            save()
        }
    }
    LaunchedEffect(Unit) {
        while (true) {
            delay(SAVE_EVERY_MS)
            save()
        }
    }
    // Highlights and notes where 3.3 finds them in this text; a page not read yet keeps its stored spot. Each result is
    // this device's (`anchors_here`), one not found listed on the book page as such, never written on the synced anchor.
    val marked = remember(shelf, members) { shelf.annotationsOf(members).filter { kindOf(it) == HIGHLIGHT || kindOf(it) == NOTE } }
    var anchored by remember { mutableStateOf(emptyMap<ShelfId, PageWords?>()) }
    val spots = produceState(emptyMap<ShelfId, PageWords>(), marked, texts.size) {
        delay(ANCHOR_DELAY_MS)
        val now = texts.toMap()
        val found = withContext(Dispatchers.Default) {
            marked.mapNotNull { mark -> anchorOf(mark)?.takeIf { (_, spot) -> spot.startPage in now && spot.endPage in now }?.let { (quote, spot) -> mark.id to reanchored(quote, spot, now)?.spot } }.toMap()
        }
        value = marked.mapNotNull { mark -> (if (mark.id in found) found[mark.id] else anchorOf(mark)?.second)?.let { mark.id to it } }.toMap()
        if (found != anchored && withContext(Dispatchers.IO) { ShelfGraph.store(context).anchorsHere(found, PdfText.LAYER) }) anchored = found
    }.value
    val edit = { mark: Annotation, field: String, value: JsonPrimitive ->
        Lyrify.background.launch { ShelfGraph.change(context) { stored, clock -> stored.annotations[mark.id]?.let { stored.copy(annotations = stored.annotations + (mark.id to it.edited(field, value, clock.past(clock.next(), it.stamps[field])))) } ?: stored } }
    }
    val annotate = { range: PageWords, kind: String, colour: String?, note: String? ->
        val quoted = textQuote(texts, range)
        val layer = texts[range.startPage]?.layer ?: PdfText.LAYER
        Lyrify.background.launch {
            ShelfGraph.change(context) { stored, clock ->
                val id = ShelfId.random(SecureRandom())
                val stamp = Stamp(clock.next(), clock.device)
                val anchor = JsonObject(mapOf("quote" to quoted.toJson(), "spot" to range.toJson(), "layer" to JsonPrimitive(layer)))
                val fields = listOfNotNull("kind" to JsonPrimitive(kind), colour?.let { "colour" to JsonPrimitive(it) }, note?.let { "note" to JsonPrimitive(it.take(NOTE_CHARS)) }, "anchor" to anchor, "createdAt" to JsonPrimitive(clock.now()), "deleted" to JsonPrimitive(false)).toMap()
                stored.copy(annotations = stored.annotations + (id to Annotation(id, member, JsonObject(fields), (fields.keys - "kind" - "createdAt").associateWith { stamp })))
            }
        }
        quoted
    }
    // 4.3: the page order from the text's script, kept with the record's view so the next open has it at once.
    LaunchedEffect(texts.size, loaded) {
        val look = loaded ?: return@LaunchedEffect
        val lines = texts.values.flatMap { it.lines }
        val order = if (lines.count { it.paragraphDir == TextDir.RTL } * 2 > lines.size) RTL else LTR
        if (lines.isNotEmpty() && look.pageOrder != order) setLook(look.copy(pageOrder = order))
    }
    val look = loaded ?: return
    val words = selection?.let { selectedText(texts, it) }

    PageFrame(
        topBar = { under, backdrop ->
            BackTopBar(title, under, backdrop, actions = {
                ChromeIconButton(R.drawable.ic_search, stringResource(R.string.reader_search), { searching = "" })
                if (contents.isNotEmpty()) ChromeIconButton(R.drawable.ic_format_list_numbered, stringResource(R.string.reader_contents), { listing = true })
                ChromeIconButton(R.drawable.ic_tune, stringResource(R.string.reader_view), { viewing = true })
            }) { nav.close(view) }
        },
    ) { padding ->
        Box(Modifier.fillMaxSize()) {
            ReaderPages(
                count, document, texts, list, padding, selection, spots, marked, look, zoom, title,
                onTouch = { time.touch(System.currentTimeMillis()) },
                onSelect = { selection = it },
                onMark = { acting = it },
            )
            refused?.let { Text(stringResource(it), style = MaterialTheme.typography.bodyLarge, modifier = Modifier.align(Alignment.Center).padding(ScreenPadding)) }
            if (selection != null && words != null) {
                Row(
                    Modifier.align(Alignment.TopCenter).padding(top = padding.calculateTopPadding() + 8.dp, start = ScreenPadding, end = ScreenPadding).horizontalScroll(rememberScrollState()),
                    horizontalArrangement = Arrangement.spacedBy(8.dp),
                ) {
                    HIGHLIGHTS.forEach { (name, colour) ->
                        Box(
                            Modifier.size(40.dp).clip(CircleShape).background(colour).semantics { contentDescription = resources.getString(R.string.reader_highlight_in, colourName(resources, name)) }
                                .clickable { selection?.let { annotate(it, HIGHLIGHT, name, null) }; selection = null },
                        )
                    }
                    LyrifyButton(stringResource(R.string.reader_note), { noting = selection!! to null }, kind = ButtonKind.SECONDARY, icon = R.drawable.ic_edit_note, compact = true)
                    LyrifyButton(stringResource(R.string.lyrics_quote), {
                        val quoted = annotate(selection!!, QUOTE, null, null)
                        // Until the cover copy is stored, the first page as drawn is the card's art (a PDF has no song art).
                        quote = Quote(quoted.exact, file.path, title, (shelf.groupField(members, "author") as? JsonPrimitive)?.contentOrNull, cover ?: document?.cached(0))
                        selection = null
                    }, kind = ButtonKind.SECONDARY, compact = true)
                    LyrifyButton(stringResource(R.string.reader_copy), {
                        copy(context.applicationContext, title, words)
                        if (Build.VERSION.SDK_INT < Build.VERSION_CODES.TIRAMISU) scope.launch { toasts.say(resources, R.string.reader_copied) }
                        selection = null
                    }, kind = ButtonKind.SECONDARY, icon = R.drawable.ic_content_copy, compact = true)
                    LyrifyButton(stringResource(R.string.reader_search), { searching = words.take(SEARCH_CHARS) }, kind = ButtonKind.SECONDARY, icon = R.drawable.ic_search, compact = true)
                    LyrifyButton(stringResource(R.string.reader_share), { scope.launch { toasts.say(resources, shareMessage(context, words)) } }, kind = ButtonKind.SECONDARY, icon = R.drawable.ic_share, compact = true)
                }
            }
            if (count > 1) {
                val shown by remember(list) { derivedStateOf { list.firstVisibleItemIndex } }
                Column(Modifier.align(Alignment.BottomCenter).fillMaxWidth().padding(bottom = padding.calculateBottomPadding()).navigationBarsPadding().padding(horizontal = ScreenPadding)) {
                    Text(stringResource(R.string.reader_page_of, shown + 1, count), style = MaterialTheme.typography.bodySmall.tabular(), color = MaterialTheme.colorScheme.onSurfaceVariant, modifier = Modifier.align(Alignment.CenterHorizontally))
                    // 4.3: a right-to-left book's slider fills from the right.
                    CompositionLocalProvider(LocalLayoutDirection provides if (look.pageOrder == RTL) LayoutDirection.Rtl else LayoutDirection.Ltr) {
                        Slider(
                            value = shown.toFloat(),
                            onValueChange = { scope.launch { list.scrollToItem(it.roundToInt()) } },
                            valueRange = 0f..(count - 1).toFloat(),
                            colors = sliderColors(),
                            modifier = Modifier.semantics { contentDescription = resources.getString(R.string.reader_page_spoken, shown + 1, count) },
                        )
                    }
                }
            }
        }
    }

    acting?.let { mark ->
        LyrifySheet(onDismiss = { acting = null }) {
            Text(stringResource(if (kindOf(mark) == NOTE) R.string.reader_note else R.string.reader_highlight), style = MaterialTheme.typography.titleLarge)
            anchorOf(mark)?.first?.exact?.let { Text(it, style = MaterialTheme.typography.bodyLarge, maxLines = 6, overflow = TextOverflow.Ellipsis) }
            mark.note?.let { Text(it, style = MaterialTheme.typography.bodyMedium, color = MaterialTheme.colorScheme.onSurfaceVariant) }
            Row(horizontalArrangement = Arrangement.spacedBy(12.dp)) {
                HIGHLIGHTS.forEach { (name, colour) ->
                    Box(
                        Modifier.size(40.dp).clip(CircleShape).background(colour).semantics { contentDescription = colourName(resources, name) }
                            .clickable { edit(mark, "colour", JsonPrimitive(name)); acting = null },
                    )
                }
            }
            SheetAction(R.drawable.ic_edit_note, stringResource(R.string.reader_note)) {
                acting = null
                noting = (spots[mark.id] ?: anchorOf(mark)!!.second) to mark
            }
            SheetAction(R.drawable.ic_delete, stringResource(R.string.reader_remove)) {
                acting = null
                edit(mark, "deleted", JsonPrimitive(true))
                scope.launch {
                    val removed = resources.getString(if (kindOf(mark) == NOTE) R.string.reader_note_removed else R.string.reader_removed)
                    if (toasts.show(Toast(removed, R.drawable.ic_delete, action = resources.getString(R.string.player_undo)))) edit(mark, "deleted", JsonPrimitive(false))
                }
            }
        }
    }
    noting?.let { (range, mark) ->
        var text by rememberSaveable { mutableStateOf(mark?.note.orEmpty()) }
        LyrifySheet(
            onDismiss = { noting = null },
            footer = {
                LyrifyButton(stringResource(R.string.reader_save), {
                    if (mark != null) edit(mark, "note", JsonPrimitive(text.take(NOTE_CHARS))) else annotate(range, NOTE, HIGHLIGHTS.first().first, text)
                    noting = null
                    selection = null
                }, Modifier.fillMaxWidth(), enabled = text.isNotBlank())
            },
        ) {
            Text(stringResource(R.string.reader_note), style = MaterialTheme.typography.titleLarge)
            Text(selectedText(texts, range).ifEmpty { anchorOf(mark ?: return@LyrifySheet)?.first?.exact.orEmpty() }, style = MaterialTheme.typography.bodyMedium, maxLines = 4, overflow = TextOverflow.Ellipsis)
            LyrifyField(text, { text = it.take(NOTE_CHARS) }, Modifier.fillMaxWidth(), placeholder = stringResource(R.string.reader_note_hint))
        }
    }
    quote?.let { QuoteSheet(it) { quote = null } }
    // 6.1 and Q5: the models on first need, after one prompt with the size, on any network.
    if (models == null && !downloading && !askedModels && texts.values.any { it.source == PageSource.OCR }) {
        ConfirmDialog(
            title = stringResource(R.string.reader_models_title, Formatter.formatShortFileSize(context, OcrModels.BYTES)),
            confirm = stringResource(R.string.reader_download),
            dismiss = stringResource(R.string.reader_not_now),
            onConfirm = {
                askedModels = true
                OcrModels.download(context.applicationContext)
            },
            onDismiss = { askedModels = true },
            text = stringResource(R.string.reader_models_text),
            icon = R.drawable.ic_download,
            destructive = false,
        )
    }
    searching?.let { query ->
        val hits = produceState(emptyList<SearchHit>(), query, texts.size) {
            delay(SEARCH_DELAY_MS)
            val now = texts.values.toList()
            value = withContext(Dispatchers.Default) { searched(now, query).take(MAX_HITS) }
        }.value
        LyrifySheet(onDismiss = { searching = null }) {
            LyrifyField(query, { searching = it }, Modifier.fillMaxWidth(), placeholder = stringResource(R.string.reader_search_hint))
            if (reading && texts.size < count) Text(pluralStringResource(R.plurals.reader_still_reading, count, texts.size, count), style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
            if (query.isNotBlank() && hits.isEmpty() && !reading) Text(stringResource(R.string.reader_no_hits), style = MaterialTheme.typography.bodyMedium)
            hits.forEach { hit ->
                val all = texts[hit.page]?.words.orEmpty()
                Column(
                    Modifier.fillMaxWidth().heightIn(min = 52.dp).clickable {
                        searching = null
                        selection = PageWords(hit.page, hit.startWord, hit.page, hit.endWord)
                        scope.launch { list.scrollToItem(hit.page) }
                    }.padding(vertical = 6.dp),
                ) {
                    Text(stringResource(R.string.reader_page, hit.page + 1), style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
                    Text(all.subList((hit.startWord - SNIPPET_WORDS).coerceAtLeast(0), (hit.endWord + SNIPPET_WORDS + 1).coerceAtMost(all.size)).joinToString(" ") { it.text }, style = MaterialTheme.typography.bodyMedium, maxLines = 2, overflow = TextOverflow.Ellipsis)
                }
            }
        }
    }
    if (listing) {
        LyrifySheet(onDismiss = { listing = false }) {
            Text(stringResource(R.string.reader_contents), style = MaterialTheme.typography.titleLarge)
            contents.forEach { entry ->
                Row(
                    Modifier.fillMaxWidth().heightIn(min = 48.dp).clickable {
                        listing = false
                        scope.launch { list.scrollToItem(entry.page.coerceIn(0, (count - 1).coerceAtLeast(0))) }
                    }.padding(start = 16.dp * entry.depth, top = 6.dp, bottom = 6.dp),
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    Text(entry.title, style = MaterialTheme.typography.bodyLarge, maxLines = 2, overflow = TextOverflow.Ellipsis, modifier = Modifier.weight(1f))
                    Text(stringResource(R.string.reader_page, entry.page + 1), style = MaterialTheme.typography.bodySmall.tabular(), color = MaterialTheme.colorScheme.onSurfaceVariant)
                }
            }
        }
    }
    if (viewing) {
        LyrifySheet(onDismiss = { viewing = false }) {
            Text(stringResource(R.string.reader_view), style = MaterialTheme.typography.titleLarge)
            SheetAction(R.drawable.ic_open_in_full, stringResource(R.string.reader_fit_width), selected = !look.wholePage) { setLook(look.copy(wholePage = false)) }
            SheetAction(R.drawable.ic_open_in_full, stringResource(R.string.reader_fit_page), selected = look.wholePage) { setLook(look.copy(wholePage = true)) }
            SheetAction(R.drawable.ic_content_cut, stringResource(R.string.reader_crop), selected = look.crop) { setLook(look.copy(crop = !look.crop)) }
            SheetAction(R.drawable.ic_dark_mode, stringResource(R.string.reader_night), selected = look.night) { setLook(look.copy(night = !look.night)) }
            SheetAction(R.drawable.ic_refresh, stringResource(R.string.reader_rotate)) {
                val page = list.firstVisibleItemIndex
                setLook(look.copy(turns = look.turns + (page to ((look.turns[page] ?: 0) + 1) % 4)))
            }
        }
    }
}

/**
 * The pages, one under another (Q7: scroll on phones), as [look] shows them: each [document] page drawn to its width or
 * whole, cropped and turned, with its highlights ([spots] of [marked]), its search or [selection] boxes and the
 * selection's handles; a page that could not be drawn says so, with Try again. Pinch or a double tap zooms ([zoomState],
 * at most [MAX_ZOOM]), a sideways drag pans, and a zoomed page gets a sharp tile over the part on screen (5.1). A long
 * press selects a word and a drag from it, or from a handle, takes the selection across lines and pages; a tap on a
 * highlight opens it ([onMark]), anywhere else ends the selection. Every touch, a scroll or a pan too, is [onTouch] (4.8).
 * Each page is described as "Page N of M" in the book [title].
 */
@Composable
internal fun ReaderPages(
    count: Int,
    document: PdfPages?,
    texts: Map<Int, PageText>,
    list: LazyListState,
    padding: PaddingValues,
    selection: PageWords?,
    spots: Map<ShelfId, PageWords>,
    marked: List<Annotation>,
    look: ReaderLook,
    zoomState: MutableFloatState,
    title: String,
    onTouch: () -> Unit,
    onSelect: (PageWords?) -> Unit,
    onMark: (Annotation) -> Unit,
) {
    val accent = LocalBrandColors.current.highlight
    val resources = LocalResources.current
    val chosen by rememberUpdatedState(selection)
    val touched by rememberUpdatedState(onTouch)
    var zoom by zoomState
    var pan by remember { mutableFloatStateOf(0f) }
    var frame by remember { mutableStateOf<LayoutCoordinates?>(null) }
    // Each page's drawn layer while it is placed: where a finger is, in any page's own space.
    val placed = remember { HashMap<Int, LayoutCoordinates>() }
    val tiles = remember(document) { mutableStateMapOf<Int, Tile>() }
    val filter = if (look.night) NIGHT else null
    // A point on screen as a page and a word.
    fun wordAt(window: Offset): Pair<Int, Int>? = placed.entries.firstNotNullOfOrNull { (page, at) ->
        val local = at.takeIf { it.isAttached }?.windowToLocal(window) ?: return@firstNotNullOfOrNull null
        val text = texts[page]?.takeIf { local.x in 0f..at.size.width.toFloat() && local.y in 0f..at.size.height.toFloat() } ?: return@firstNotNullOfOrNull null
        wordAt(text, local.x / at.size.width, local.y / at.size.height)?.let { page to it }
    }
    // Zoom by [factor] about [focal] (on the frame), keeping the point under it still.
    val zoomBy by rememberUpdatedState { factor: Float, focal: Offset ->
        val width = frame?.size?.width ?: 0
        val next = (zoom * factor).coerceIn(1f, MAX_ZOOM)
        val ratio = next / zoom
        if (ratio != 1f && width > 0) {
            pan = ((pan + focal.x) * ratio - focal.x).coerceIn(0f, width * (next - 1))
            list.requestScrollToItem(list.firstVisibleItemIndex, ((list.firstVisibleItemScrollOffset + focal.y) * ratio - focal.y).roundToInt().coerceAtLeast(0))
            zoom = next
        }
    }
    LaunchedEffect(document) {
        val doc = document ?: return@LaunchedEffect
        snapshotFlow { listOf(zoom, pan, list.firstVisibleItemIndex.toFloat(), list.firstVisibleItemScrollOffset.toFloat()) }.collectLatest {
            delay(TILE_DELAY_MS)
            val screen = frame?.takeIf { it.isAttached } ?: return@collectLatest
            val made = HashMap<Int, Tile>()
            placed.toMap().forEach { (page, at) ->
                val drawn = doc.cached(page)?.width ?: return@forEach
                if (!at.isAttached || at.size.width <= drawn * TILE_FROM) return@forEach
                val corners = listOf(Offset.Zero, Offset(screen.size.width.toFloat(), 0f), Offset(0f, screen.size.height.toFloat()), Offset(screen.size.width.toFloat(), screen.size.height.toFloat())).map { at.localPositionOf(screen, it) }
                val (w, h) = at.size.width.toFloat() to at.size.height.toFloat()
                val box = TextBox((corners.minOf { it.x } / w).coerceIn(0f, 1f), (corners.minOf { it.y } / h).coerceIn(0f, 1f), (corners.maxOf { it.x } / w).coerceIn(0f, 1f), (corners.maxOf { it.y } / h).coerceIn(0f, 1f))
                if (box.right > box.left && box.bottom > box.top) withContext(RENDER) { doc.render(page, at.size.width, at.size.height, box) }?.let { made[page] = Tile(box, it) }
            }
            tiles.clear()
            tiles.putAll(made)
        }
    }
    Box(
        Modifier
            .fillMaxSize()
            .onPlaced { frame = it }
            .pointerInput(Unit) {
                // Any touch is reading (4.8), a scroll or a pan too; two fingers zoom, before the list scrolls with them.
                awaitEachGesture {
                    awaitFirstDown(requireUnconsumed = false, pass = PointerEventPass.Initial)
                    touched()
                    do {
                        val event = awaitPointerEvent(PointerEventPass.Initial)
                        if (event.changes.count { it.pressed } > 1) {
                            zoomBy(event.calculateZoom(), event.calculateCentroid())
                            event.changes.forEach { it.consume() }
                        }
                    } while (event.changes.any { it.pressed })
                }
            }
            .draggable(rememberDraggableState { pan = (pan - it).coerceIn(0f, (frame?.size?.width ?: 0) * (zoom - 1)) }, Orientation.Horizontal, enabled = zoom > 1f),
    ) {
        LazyColumn(
            state = list,
            modifier = Modifier.layout { measurable, constraints ->
                val zoomed = measurable.measure(Constraints.fixed((constraints.maxWidth * zoom).roundToInt(), constraints.maxHeight))
                layout(constraints.maxWidth, constraints.maxHeight) { zoomed.place(-pan.roundToInt(), 0) }
            },
            contentPadding = PaddingValues(top = padding.calculateTopPadding(), bottom = padding.calculateBottomPadding() + 96.dp),
            verticalArrangement = Arrangement.spacedBy(8.dp),
        ) {
            items(count, key = { it }) { page ->
                val text = texts[page]
                // A page that could not be drawn (5.1) waits for Try again.
                var failed by remember(document, page) { mutableStateOf(false) }
                val bitmap = produceState<Bitmap?>(null, document, page, failed) {
                    val doc = document?.takeIf { !failed } ?: return@produceState
                    value = withContext(RENDER) { doc.cached(page) ?: doc.render(page, doc.width) }
                    failed = value == null
                }.value
                val full = text?.let { it.width / it.height.coerceAtLeast(1f) } ?: bitmap?.let { it.width.toFloat() / it.height } ?: PAGE_RATIO
                val cut = (if (look.crop && bitmap != null) document?.ink(page) else null) ?: WHOLE
                val turns = look.turns[page] ?: 0
                val ratio = (full * (cut.right - cut.left) / (cut.bottom - cut.top)).let { if (turns % 2 == 1) 1 / it else it }.coerceIn(0.2f, 5f)
                val tile = tiles[page]
                DisposableEffect(page) { onDispose { placed.remove(page) } }
                Box(
                    Modifier
                        .fillMaxWidth()
                        // The page's place: the list's width, or the whole page on screen.
                        .layout { measurable, constraints ->
                            val tall = (frame?.size?.height ?: 0) - padding.calculateTopPadding().roundToPx() - padding.calculateBottomPadding().roundToPx()
                            val width = if (look.wholePage && tall > 0) minOf(constraints.maxWidth, (tall * zoom * ratio).roundToInt()) else constraints.maxWidth
                            val height = (width / ratio).roundToInt()
                            val shown = measurable.measure(Constraints.fixed(width, height))
                            layout(constraints.maxWidth, height) { shown.place((constraints.maxWidth - width) / 2, 0) }
                        }
                        // Rotate page: drawn upright, turned, cut to its place.
                        .layout { measurable, constraints ->
                            val sideways = turns % 2 == 1
                            val upright = measurable.measure(Constraints.fixed(if (sideways) constraints.maxHeight else constraints.maxWidth, if (sideways) constraints.maxWidth else constraints.maxHeight))
                            layout(constraints.maxWidth, constraints.maxHeight) {
                                upright.placeWithLayer((constraints.maxWidth - upright.width) / 2, (constraints.maxHeight - upright.height) / 2) {
                                    rotationZ = 90f * turns
                                    clip = true
                                }
                            }
                        }
                        // Crop: the whole page, moved so its box fills the place.
                        .layout { measurable, constraints ->
                            val whole = measurable.measure(Constraints.fixed((constraints.maxWidth / (cut.right - cut.left)).roundToInt(), (constraints.maxHeight / (cut.bottom - cut.top)).roundToInt()))
                            layout(constraints.maxWidth, constraints.maxHeight) { whole.place(-(cut.left * whole.width).roundToInt(), -(cut.top * whole.height).roundToInt()) }
                        }
                        .onPlaced { placed[page] = it }
                        .semantics { contentDescription = resources.getString(R.string.reader_page_in, page + 1, count, title) }
                        .background(if (look.night) Color.Black else Color.White)
                        .pointerInput(page, text) {
                            detectTapGestures(
                                onDoubleTap = { at ->
                                    val screen = frame ?: return@detectTapGestures
                                    val here = placed[page] ?: return@detectTapGestures
                                    zoomBy(if (zoom > 1f) 1f / zoom else DOUBLE_TAP_ZOOM, screen.localPositionOf(here, at))
                                },
                                onTap = { at ->
                                    if (chosen != null) return@detectTapGestures onSelect(null)
                                    val w = placed[page]?.let { wordAt(it.localToWindow(at)) } ?: return@detectTapGestures
                                    marked.firstOrNull { mark -> spots[mark.id]?.holds(w.first, w.second) == true }?.let(onMark)
                                },
                            )
                        }
                        .pointerInput(page, text) {
                            var from: Pair<Int, Int>? = null
                            detectDragGesturesAfterLongPress(
                                onDragStart = { at ->
                                    from = placed[page]?.let { wordAt(it.localToWindow(at)) }
                                    from?.let { onSelect(PageWords.between(it, it)) }
                                },
                                onDrag = { change, _ ->
                                    change.consume()
                                    val start = from ?: return@detectDragGesturesAfterLongPress
                                    placed[page]?.let { wordAt(it.localToWindow(change.position)) }?.let { onSelect(PageWords.between(start, it)) }
                                },
                            )
                        }
                        .pointerInput(page, text) {
                            // A handle's drag needs no long press: the other end stays.
                            awaitEachGesture {
                                val down = awaitFirstDown(requireUnconsumed = false)
                                val range = chosen ?: return@awaitEachGesture
                                val (start, end) = handlesOf(texts, range)
                                val near = listOf(start to (range.endPage to range.endWord), end to (range.startPage to range.startWord)).firstOrNull { (handle, _) ->
                                    handle != null && handle.page == page && hypot(down.position.x - handle.x * size.width, down.position.y - handle.bottom * size.height) < HANDLE_REACH.toPx()
                                } ?: return@awaitEachGesture
                                down.consume()
                                drag(down.id) { change ->
                                    change.consume()
                                    placed[page]?.let { wordAt(it.localToWindow(change.position)) }?.let { onSelect(PageWords.between(near.second, it)) }
                                }
                            }
                        }
                        .drawWithContent {
                            drawContent()
                            tile?.let {
                                drawImage(
                                    it.bitmap.asImageBitmap(),
                                    dstOffset = IntOffset((it.box.left * size.width).roundToInt(), (it.box.top * size.height).roundToInt()),
                                    dstSize = IntSize(((it.box.right - it.box.left) * size.width).roundToInt(), ((it.box.bottom - it.box.top) * size.height).roundToInt()),
                                    colorFilter = filter,
                                )
                            }
                            if (text == null) return@drawWithContent
                            fun paint(range: PageWords, colour: Color) = selectionBoxes(text, range).forEach { box ->
                                drawRect(colour, Offset(box.left * size.width, box.top * size.height), Size((box.right - box.left) * size.width, (box.bottom - box.top) * size.height))
                            }
                            marked.forEach { mark -> spots[mark.id]?.let { paint(it, (HIGHLIGHTS.firstOrNull { (name) -> name == mark.colour } ?: HIGHLIGHTS.first()).second.copy(alpha = MARK_ALPHA)) } }
                            chosen?.let { range ->
                                paint(range, accent.copy(alpha = SELECTED_ALPHA))
                                handlesOf(mapOf(page to text), range).toList().filterNotNull().forEach { handle ->
                                    drawCircle(accent, HANDLE_RADIUS.toPx(), Offset(handle.x * size.width, handle.bottom * size.height + HANDLE_RADIUS.toPx()))
                                }
                            }
                        },
                ) {
                    bitmap?.let { Image(it.asImageBitmap(), contentDescription = null, contentScale = ContentScale.FillBounds, colorFilter = filter, modifier = Modifier.fillMaxSize()) }
                    // 4.4: an OCR page under the confidence line.
                    if (text?.source == PageSource.OCR && text.lines.isNotEmpty() && (text.confidence ?: 0f) < Ocr.IMPERFECT) {
                        StatusPill(stringResource(R.string.reader_imperfect), null, Modifier.align(Alignment.BottomStart).padding(8.dp))
                    }
                    if (failed) {
                        Column(Modifier.align(Alignment.Center).padding(ScreenPadding), horizontalAlignment = Alignment.CenterHorizontally, verticalArrangement = Arrangement.spacedBy(12.dp)) {
                            Text(stringResource(R.string.reader_page_failed), style = MaterialTheme.typography.bodyLarge, color = if (look.night) Color.White else Color.Black)
                            LyrifyButton(stringResource(R.string.reader_try_again), { failed = false }, kind = ButtonKind.SECONDARY, compact = true)
                        }
                    }
                }
            }
        }
    }
}

/** A zoomed page's sharp part (5.1's tile): its [box], shares of the page, drawn into [bitmap]. */
private class Tile(val box: TextBox, val bitmap: Bitmap)

/**
 * A PDF open for drawing (5.1): PdfRenderer over the file, used on [RENDER] only, each render inside [marks]' mark for
 * [key], whole pages [width] pixels wide in a cache of an eighth of the memory class, with crop's box of each. No one
 * bitmap is larger than that cache ([withinBudget]).
 */
internal class PdfPages(file: File, memoryClass: Int, val width: Int, private val marks: RenderMarks, private val key: String) : Closeable {
    private val fd = ParcelFileDescriptor.open(file, ParcelFileDescriptor.MODE_READ_ONLY)
    private val renderer = try {
        PdfRenderer(fd)
    } catch (e: IOException) {
        fd.close()
        throw e
    } catch (e: SecurityException) {
        fd.close()
        throw e
    }
    val count: Int = renderer.pageCount
    private val cache = object : LruCache<Int, Bitmap>(memoryClass * 1024 * 1024 / 8) {
        override fun sizeOf(key: Int, value: Bitmap): Int = value.byteCount
    }
    private val inks = ConcurrentHashMap<Int, TextBox>()

    fun cached(page: Int): Bitmap? = cache.get(page)

    /** Crop's box of a page drawn whole; null before, or for a blank page. */
    fun ink(page: Int): TextBox? = inks[page]

    /**
     * Page [page] drawn [width] by [height] pixels (null: by the page's own shape) on white, only its [box] part, scaled
     * down to the cache's budget when larger; a whole page [width] wide goes in the cache with its crop box. Null when it
     * could not be drawn (counted by [marks]).
     */
    fun render(page: Int, width: Int, height: Int? = null, box: TextBox = WHOLE): Bitmap? = marks.drawn(key, page, whole = box == WHOLE && width == this.width) {
        renderer.openPage(page).use { open ->
            val tall = height ?: (width.toLong() * open.height / open.width.coerceAtLeast(1)).toInt().coerceIn(1, width * 5)
            val part = IntSize(((box.right - box.left) * width).roundToInt().coerceAtLeast(1), ((box.bottom - box.top) * tall).roundToInt().coerceAtLeast(1))
            val size = withinBudget(part.width, part.height, cache.maxSize())
            val bitmap = createBitmap(size.width, size.height)
            bitmap.eraseColor(android.graphics.Color.WHITE)
            val matrix = Matrix().apply {
                setScale(width.toFloat() / open.width, tall.toFloat() / open.height)
                postTranslate(-box.left * width, -box.top * tall)
                postScale(size.width.toFloat() / part.width, size.height.toFloat() / part.height)
            }
            open.render(bitmap, null, matrix, PdfRenderer.Page.RENDER_MODE_FOR_DISPLAY)
            if (box == WHOLE && width == this.width) {
                cache.put(page, bitmap)
                val small = bitmap.scale((size.width / INK_STEP).coerceAtLeast(1), (size.height / INK_STEP).coerceAtLeast(1))
                val pixels = IntArray(small.width * small.height).also { small.getPixels(it, 0, small.width, 0, 0, small.width, small.height) }
                inkBounds(pixels, small.width, small.height)?.let { inks[page] = it }
            }
            bitmap
        }
    }

    override fun close() {
        renderer.close()
        fd.close()
    }
}

/** An annotation's kind (2.2). */
internal fun kindOf(mark: Annotation): String? = (mark.fields["kind"] as? JsonPrimitive)?.contentOrNull

/** A PDF annotation's quote and spot (2.2's Anchor); null for another kind of spot. */
internal fun anchorOf(mark: Annotation?): Pair<TextQuote, PageWords>? {
    val anchor = mark?.fields?.get("anchor") as? JsonObject ?: return null
    val quote = (anchor["quote"] as? JsonObject)?.let(TextQuote::of) ?: return null
    return (anchor["spot"] as? JsonObject)?.let(PageWords::of)?.let { quote to it }
}

private fun colourName(resources: android.content.res.Resources, name: String): String = resources.getString(
    when (name) {
        "green" -> R.string.reader_green
        "blue" -> R.string.reader_blue
        "pink" -> R.string.reader_pink
        else -> R.string.reader_yellow
    },
)

/** The one thread PdfRenderer is used on (5.1). */
@OptIn(kotlinx.coroutines.ExperimentalCoroutinesApi::class)
private val RENDER = Dispatchers.IO.limitedParallelism(1)

/** 4.4's highlight colours, the same on a page in either theme: marks on the paper, not the app's ink. */
private val MarkYellow = Color(0xFFFFD54F)
private val MarkGreen = Color(0xFF81C784)
private val MarkBlue = Color(0xFF64B5F6)
private val MarkPink = Color(0xFFF48FB1)
private val HIGHLIGHTS = listOf("yellow" to MarkYellow, "green" to MarkGreen, "blue" to MarkBlue, "pink" to MarkPink)

/** Night: the page's colours turned over, so white paper is black. */
private val NIGHT = ColorFilter.colorMatrix(ColorMatrix(floatArrayOf(-1f, 0f, 0f, 0f, 255f, 0f, -1f, 0f, 0f, 255f, 0f, 0f, -1f, 0f, 255f, 0f, 0f, 0f, 1f, 0f)))
private val WHOLE = TextBox(0f, 0f, 1f, 1f)
private const val RTL = "RTL"
private const val LTR = "LTR"
private const val BYTES_A_PIXEL = 4

private const val HIGHLIGHT = "HIGHLIGHT"
private const val NOTE = "NOTE"
internal const val QUOTE = "QUOTE"
private const val NOTE_CHARS = 2_000
private const val MARK_ALPHA = 0.38f
private const val SELECTED_ALPHA = 0.32f
private val HANDLE_RADIUS = 7.dp
private val HANDLE_REACH = 28.dp
private const val PAGE_PX = 1440
private const val PAGE_RATIO = 0.707f
private const val COVER_PX = 512
private const val COVER_QUALITY = 80
private const val DEFAULT_MEMORY_CLASS = 128
private const val MAX_ZOOM = 5f
private const val DOUBLE_TAP_ZOOM = 2.5f

/** A page drawn this much wider than its cached bitmap gets a tile; tiles wait for the zoom or scroll to settle. */
private const val TILE_FROM = 1.2f
private const val TILE_DELAY_MS = 150L

/** Crop: a channel under this is ink; the box's margin; pages are scanned at 1 pixel in [INK_STEP]. */
private const val INK_LEVEL = 232
private const val CROP_MARGIN = 0.02f
private const val INK_STEP = 4
private const val PLACE_DELAY_MS = 1_000L
private const val SAVE_EVERY_MS = 30_000L
private const val ANCHOR_DELAY_MS = 300L
private const val SEARCH_DELAY_MS = 250L
private const val SEARCH_CHARS = 200
private const val MAX_HITS = 200
private const val SNIPPET_WORDS = 5
