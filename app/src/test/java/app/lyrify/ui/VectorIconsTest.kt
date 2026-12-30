package app.lyrify.ui

import androidx.compose.ui.graphics.toArgb
import app.lyrify.R
import app.lyrify.SHARED_SOURCE_ROOTS
import app.lyrify.settings.DockTab
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import org.w3c.dom.Element
import java.io.File
import javax.xml.parsers.DocumentBuilderFactory
import kotlin.math.hypot
import kotlin.math.max
import kotlin.math.min

/**
 * Every `res/drawable/ic_*.xml` vector (the debug build's too) draws something that shows. A path in another coordinate
 * system than its viewport (24 units in a 960 viewport, or Material Symbols' y from -960 to 0
 * left untranslated) builds fine and draws a speck or nothing at all. The launcher icon, the in-app mark, the default
 * cover and the notification icon are Note pocket (a coral sleeve with a black eighth note, its record sliding out).
 */
class VectorIconsTest {
    /** Unit tests run in the module's folder. */
    private val drawables = File("src/main/res/drawable")
    private val debugDrawables = File("src/debug/res/drawable")

    private val vectors: List<Pair<String, Element>> by lazy {
        listOf("" to drawables, "debug/" to debugDrawables).flatMap { (prefix, folder) ->
            val files = folder.listFiles { file -> file.name.startsWith("ic_") && file.name.endsWith(".xml") }.orEmpty().sortedBy { it.name }
            files.map { prefix + it.name to parse(it) }.filter { it.second.tagName == "vector" }
        }
    }

    private fun parse(file: File): Element =
        DocumentBuilderFactory.newInstance().apply { isNamespaceAware = true }.newDocumentBuilder().parse(file).documentElement

    @Test
    fun `the icons are found`() {
        assertTrue("no vectors in ${drawables.absolutePath}", vectors.size >= 50)
        assertTrue(vectors.any { it.first == "ic_auto_awesome.xml" })
    }

    @Test
    fun `every icon has a size, a viewport and paths with a colour`() {
        val problems = vectors.flatMap { (name, vector) ->
            val tinted = vector.attr("tint") != null
            listOfNotNull(
                "$name: no width or height".takeIf { vector.attr("width") == null || vector.attr("height") == null },
                "$name: no viewport".takeIf { viewport(vector) == null },
                "$name: no path".takeIf { paths(vector).isEmpty() },
            ) + paths(vector).flatMap { (path, _) ->
                listOfNotNull(
                    "$name: a path without pathData".takeIf { path.attr("pathData").isNullOrBlank() },
                    "$name: a path with no fillColor, strokeColor or tint".takeIf {
                        !tinted && path.attr("fillColor") == null && path.attr("strokeColor") == null && gradient(path) == null
                    },
                )
            }
        }
        assertEquals(emptyList<String>(), problems)
    }

    @Test
    fun `every path lies in its viewport, and each icon spans at least a quarter of it`() {
        val problems = vectors.flatMap { (name, vector) ->
            val viewport = viewport(vector) ?: return@flatMap listOf("$name: no viewport")
            val boxes = paths(vector).map { (path, offset) -> bounds(path.attr("pathData").orEmpty())?.shifted(offset) }
            val drawn = boxes.filterNotNull().reduceOrNull(Box::plus)
            listOfNotNull(
                "$name: a path with no points".takeIf { boxes.any { it == null } },
                "$name: a path not inside the viewport $viewport".takeIf { boxes.any { it != null && it !in viewport } },
                "$name: draws $drawn, under a quarter of the viewport $viewport".takeIf {
                    drawn != null && max(drawn.width / viewport.width, drawn.height / viewport.height) < 0.25f
                },
            )
        }
        assertEquals(emptyList<String>(), problems)
    }

    // Note pocket

    /** [file]'s shapes as drawn: each path's data, with the translation of the groups around it. */
    private fun shapes(file: File): List<Pair<String, Pair<Float, Float>>> = paths(parse(file)).map { (path, offset) -> path.attr("pathData").orEmpty() to offset }

    /**
     * Whether every point of each of [shapes] (the ends of its lines, and of its curves with their control points, which
     * hold the curve) lies within the adaptive icon's 66 dp safe circle (108-unit canvas). For paths of absolute
     * commands, as the icon's are.
     */
    private fun inSafeCircle(shapes: List<Pair<String, Pair<Float, Float>>>): Boolean = shapes.all { (data, offset) ->
        points(data).isNotEmpty() && points(data).all { (x, y) -> hypot(x + offset.first - 54f, y + offset.second - 54f) <= 33f }
    }

    /** The absolute points of a path made only of absolute commands ("M1,2L3,4C5,6 7,8 9,10Z"). */
    private fun points(data: String): List<Pair<Float, Float>> =
        Regex("""(-?[\d.]+),(-?[\d.]+)""").findAll(data).map { it.groupValues[1].toFloat() to it.groupValues[2].toFloat() }.toList()

    private fun fills(file: File): List<String?> = paths(parse(file)).map { it.first.attr("fillColor") }

    private fun data(file: File): List<String> = shapes(file).map { it.first }

    /** A themed icon or notification icon: [count] paths in [color], flat, with the note's and grooves' holes cut evenOdd. */
    private fun assertOneColour(file: File, color: String, count: Int = 1) {
        val all = paths(parse(file)).map { it.first }
        assertEquals(file.path, count, all.size)
        assertTrue(file.path, all.all { it.attr("fillColor") == color && it.attr("fillType") == "evenOdd" && gradient(it) == null })
    }

    @Test
    fun `the launcher icon is Note pocket inside the 66 dp safe circle on warm black, its themed icon one colour`() {
        val foreground = File(drawables, "ic_launcher_foreground.xml")
        assertEquals(NOTE_POCKET, fills(foreground))
        assertTrue(shapes(foreground).all { it.second == 0f to 0f })
        assertTrue(inSafeCircle(shapes(foreground)))
        // The note on the sleeve is the last shape, drawn in the ground's black.
        assertTrue(data(foreground).last().startsWith(EIGHTH_NOTE))
        assertEquals(listOf("#FF17130F"), fills(File(drawables, "ic_launcher_background.xml")))
        // The in-app tiles take the same ground.
        assertEquals("#FF17130F", "#%08X".format(BrandBlack.toArgb()))

        val monochrome = File(drawables, "ic_launcher_monochrome.xml")
        assertOneColour(monochrome, "#FF000000")
        assertTrue(inSafeCircle(shapes(monochrome)))
        listOf("ic_launcher.xml", "ic_launcher_round.xml").forEach { name ->
            val layers = File("src/main/res/mipmap-anydpi", name).readText()
            listOf("background", "foreground", "monochrome").forEach { layer ->
                assertTrue("$name $layer", "<$layer android:drawable=\"@drawable/ic_launcher_$layer\" />" in layers)
            }
        }
    }

    @Test
    fun `the in-app mark is the launcher's Note pocket, cut to its own box, and default cover A is the launcher icon`() {
        val foreground = File(drawables, "ic_launcher_foreground.xml")
        val mark = File(drawables, "ic_brand_k.xml")
        assertEquals(data(foreground), data(mark))
        assertEquals(fills(foreground), fills(mark))
        val viewport = viewport(parse(mark))!!
        val drawn = shapes(mark).map { (path, offset) -> bounds(path)!!.shifted(offset) }.reduce(Box::plus)
        assertEquals(0f, drawn.left, 0.01f)
        assertEquals(0f, drawn.top, 0.01f)
        assertEquals(viewport.width, drawn.right, 0.01f)
        assertEquals(viewport.height, drawn.bottom, 0.01f)

        val cover = File(drawables, "kjb_default_cover.xml")
        assertEquals(data(File(drawables, "ic_launcher_background.xml")) + data(foreground), data(cover))
        assertEquals(fills(File(drawables, "ic_launcher_background.xml")) + fills(foreground), fills(cover))
    }

    @Test
    fun `wherever the app shows its logo it draws Note pocket on black, never the karaoke line on ink`() {
        val ui = File("src/main/java/app/lyrify/ui").listFiles { file -> file.extension == "kt" }.orEmpty().associate { it.name to it.readText() }
        val components = ui.getValue("Components.kt")
        // The bare mark draws the in-app mark; the brand mark puts it on a black tile.
        assertTrue(Regex("""fun BrandK\([^\n]*\n[^\n]*R\.drawable\.ic_brand_k""").containsMatchIn(components))
        assertTrue(Regex("""fun BrandMark\([\s\S]*?background\(BrandBlack\)[\s\S]*?BrandK\(""").containsMatchIn(components))
        // Companion Now's top bar, onboarding, About, empty states and the AI ring's centre.
        listOf("CompanionNowScreen.kt", "OnboardingScreen.kt", "SettingsScreen.kt", "AiScreen.kt").forEach { name ->
            assertTrue(name, Regex("""BrandMark\(|BrandK\(|R\.drawable\.ic_brand_k""").containsMatchIn(ui.getValue(name)))
        }
        assertTrue(Regex("""EmptyArt\.Glyph -> BrandK\(""").containsMatchIn(components))
        // The karaoke line stays only as the "Looking up" signature and the missing cover's stand-in.
        assertEquals(emptyList<String>(), ui.filterValues { "onInk" in it || "background(BrandInk)" in it }.keys.toList())
    }

    @Test
    fun `every notification shows the Note pocket small icon, one colour on a 24 unit canvas`() {
        val small = File(drawables, "ic_stat_kjb.xml")
        assertEquals("24", parse(small).attr("viewportWidth"))
        assertOneColour(small, "#FFFFFFFF")
        // The add-ons' notices show the same icon.
        ADDONS.forEach { addon -> assertEquals(addon, data(small), data(File("../$addon/src/main/res/drawable/ic_stat_kjb.xml"))) }

        val calls = (listOf("src/main/java", "src/debug/java") + SHARED_SOURCE_ROOTS).flatMap { root ->
            File(root).walkTopDown().filter { it.isFile && it.extension == "kt" }.flatMap { SMALL_ICON.findAll(it.readText()).map { call -> call.groupValues[1] } }.toList()
        }
        // The AI's night run, the model download, the debug build's AI notice, the player's media notification, the
        // downloads' two (the one under way and how each ended), the Covers & tags check's, Huddle's song files, and
        // Huddle's four (a Camp invite, a friend's card and its friend's summary, a wake-up's sync on Android 11),
        // "Your weekly mix is ready" (4.2), read-along's run, and the reader's background reading of a book (5.4).
        assertEquals(List(15) { "R.drawable.ic_stat_kjb" }, calls)
    }

    @Test
    fun `the debug build's launcher icon is told apart from the release one by a DEV tab, on the same ground`() {
        assertFalse(File(debugDrawables, "ic_launcher_background.xml").exists())
        // The release Note pocket, then a cream tab tucked under the record with DEV in dark letters, readable at 48 px.
        val release = File(drawables, "ic_launcher_foreground.xml")
        val debug = File(debugDrawables, "ic_launcher_foreground.xml")
        assertEquals(data(release), data(debug).dropLast(2))
        assertEquals(fills(release) + listOf("#FF17130F", "#FFE4E1DC"), fills(debug))
        assertTrue(data(debug).last().contains("Z") && data(debug).last().count { it == 'M' } >= 4)
        assertTrue(inSafeCircle(shapes(debug)))
        // The themed icon keeps the tab, its letters cut out.
        val monochrome = File(debugDrawables, "ic_launcher_monochrome.xml")
        assertOneColour(monochrome, "#FF000000")
        assertTrue(inSafeCircle(shapes(monochrome)))
    }

    @Test
    fun `each add-on's launcher icon is Note pocket with its own symbol on the sleeve, on the app's ground`() {
        val release = File(drawables, "ic_launcher_foreground.xml")
        ADDONS.forEach { addon ->
            val res = File("../$addon/src/main/res")
            assertEquals(addon, File(drawables, "ic_launcher_background.xml").readText(), File(res, "drawable/ic_launcher_background.xml").readText())
            val foreground = File(res, "drawable/ic_launcher_foreground.xml")
            // The same sleeve and record, only the symbol (the last shape, in the ground's black) differs.
            assertEquals(addon, data(release).dropLast(1), data(foreground).dropLast(1))
            assertEquals(addon, fills(release), fills(foreground))
            assertFalse(addon, data(foreground).last().startsWith(EIGHTH_NOTE))
            assertTrue(addon, inSafeCircle(shapes(foreground)))
            val monochrome = File(res, "drawable/ic_launcher_monochrome.xml")
            assertOneColour(monochrome, "#FF000000")
            assertTrue(addon, inSafeCircle(shapes(monochrome)))
            listOf("ic_launcher.xml", "ic_launcher_round.xml").forEach { name ->
                val layers = File(res, "mipmap-anydpi/$name").readText()
                listOf("background", "foreground", "monochrome").forEach { layer ->
                    assertTrue("$addon $name $layer", "<$layer android:drawable=\"@drawable/ic_launcher_$layer\" />" in layers)
                }
            }
        }
        // Each add-on's symbol is its own.
        assertEquals(ADDONS.size, ADDONS.map { data(File("../$it/src/main/res/drawable/ic_launcher_foreground.xml")).last() }.toSet().size)
    }

    @Test
    fun `the Queue icon is the Up next list the user picked, in strokes that tint as every icon does`() {
        val queues = parse(File(drawables, "ic_queues.xml"))
        assertEquals(listOf("24dp", "24dp", "24", "24"), listOf("width", "height", "viewportWidth", "viewportHeight").map { queues.attr(it) })
        assertEquals(UP_NEXT, paths(queues).map { it.first.attr("pathData") })
        paths(queues).forEach { (path, offset) ->
            assertEquals(0f to 0f, offset)
            assertEquals("#FF000000", path.attr("strokeColor"))
            assertEquals("2", path.attr("strokeWidth"))
            assertEquals("round", path.attr("strokeLineCap"))
            assertEquals("round", path.attr("strokeLineJoin"))
            assertEquals(null, path.attr("fillColor"))
        }
    }

    @Test
    fun `every queue shows the Queue icon, and Playlists keep theirs`() {
        val ui = File("src/main/java/app/lyrify/ui").listFiles { file -> file.extension == "kt" }.orEmpty().associate { it.name to it.readText() }
        // The bar's Queues item in both states, Playlists' its own.
        assertEquals(R.drawable.ic_queues, DockTab.QUEUES.icon)
        assertEquals(R.drawable.ic_queue_music, DockTab.PLAYLISTS.icon)
        // The player's Queue button, the Queue sheet and every queue page.
        assertTrue(Regex("""PlayerButton\.QUEUE -> RoundButton\(R\.drawable\.ic_queues,""").containsMatchIn(ui.getValue("PlayerControls.kt")))
        assertFalse("ic_queue_music" in ui.getValue("QueueScreens.kt"))
        // Playlists' row for Queues, Add to's queues, a new queue's name, and the toasts of songs added to a queue.
        assertTrue(Regex("""R\.string\.lib_queues\), [^\n]*Tile\(R\.drawable\.ic_queues,""").containsMatchIn(ui.getValue("LibraryScreen.kt")))
        assertTrue(Regex("""is AddTarget\.Queue -> NavRow\([\s\S]*?lead = \{ Tile\(R\.drawable\.ic_queues\) \}""").containsMatchIn(ui.getValue("SongSheets.kt")))
        assertTrue(Regex("""OpenSheet\.NewQueue -> NameDialog\([^\n]*R\.drawable\.ic_queues,""").containsMatchIn(ui.getValue("SongActions.kt")))
        assertTrue("Said.AddedToQueue, is Said.AlreadyIn -> R.drawable.ic_queues" in ui.getValue("SongActions.kt"))
        // Companion Now's line for getting lyrics for the queue playing.
        assertTrue("if (sweep.paused) R.drawable.ic_pause else R.drawable.ic_queues" in ui.getValue("CompanionNowScreen.kt"))
        // A playlist with no covers yet keeps the playlists' icon, in the mosaic's size and corner (fx7).
        assertTrue(Regex("""0 -> Tile\(R\.drawable\.ic_queue_music, size = size, corner = corner\)""").containsMatchIn(ui.getValue("LibraryParts.kt")))
    }

    @Test
    fun `the chapter icons are the skip arrow and KJB's book as the skip icons are drawn, Previous the mirror of Next`() {
        val next = parse(File(drawables, "ic_chapter_next.xml"))
        val previous = parse(File(drawables, "ic_chapter_previous.xml"))
        listOf(next, previous).forEach { vector ->
            assertEquals("24dp", vector.attr("width"))
            assertEquals("24dp", vector.attr("height"))
            assertEquals(2, paths(vector).size)
            assertTrue(paths(vector).all { (path, offset) -> path.attr("fillColor") == "#FF000000" && offset == 0f to 0f })
        }
        // The same shapes, every x turned round the middle: the arrow points back at the book.
        val pairs = { vector: Element -> paths(vector).map { (path, _) -> path.attr("pathData").orEmpty() } }
        pairs(next).zip(pairs(previous)).forEach { (forward, back) ->
            assertEquals(forward.filter(Char::isLetter), back.filter(Char::isLetter))
            val a = points(forward)
            val b = points(back)
            assertEquals(a.size, b.size)
            a.zip(b).forEach { (p, q) ->
                assertEquals(24f - p.first, q.first, 0.002f)
                assertEquals(p.second, q.second, 0.002f)
            }
        }
        // Next: the arrow on the left, pointing at the book on the right.
        val (arrow, book) = paths(next).map { (path, _) -> bounds(path.attr("pathData").orEmpty())!! }
        assertTrue("$arrow before $book", arrow.right < book.left + 1f)
    }

    @Test
    fun `a path's bounds take relative moves, curves and arcs into account`() {
        assertEquals(Box(10f, 20f, 30f, 40f), bounds("M10,20L30,40Z"))
        assertEquals(Box(10f, 20f, 30f, 40f), bounds("m10,20 l20,20 z"))
        assertEquals(Box(100f, 100f, 300f, 200f), bounds("M100,100H300V200H100Z"))
        assertEquals(Box(0f, -5f, 20f, 10f), bounds("M0,0Q5,-5 10,0T20,10"))
        assertEquals(Box(33f, 35f, 67f, 41f), bounds("M33,35 h34 a3,3 0 0 1 0,6 h-34 a3,3 0 0 1 0,-6 z"))
        assertEquals(Box(1.5f, 0.5f, 2f, 1f), bounds("M2,1L1.5.5"))
        assertEquals(null, bounds(""))
    }

    /** A box in viewport units. */
    private data class Box(val left: Float, val top: Float, val right: Float, val bottom: Float) {
        val width: Float get() = right - left
        val height: Float get() = bottom - top

        operator fun plus(other: Box): Box = Box(min(left, other.left), min(top, other.top), max(right, other.right), max(bottom, other.bottom))

        operator fun contains(other: Box): Boolean = left <= other.left && top <= other.top && other.right <= right && other.bottom <= bottom

        fun shifted(by: Pair<Float, Float>): Box = Box(left + by.first, top + by.second, right + by.first, bottom + by.second)
    }

    private fun Element.attr(name: String): String? = getAttributeNS(ANDROID, name).takeIf { it.isNotEmpty() }

    /** The `<gradient>` [path] is filled with (`<aapt:attr name="android:fillColor">`), if any. */
    private fun gradient(path: Element): Element? =
        (0 until path.childNodes.length).map { path.childNodes.item(it) }.filterIsInstance<Element>()
            .firstOrNull { it.localName == "attr" && it.getAttribute("name") == "android:fillColor" }
            ?.getElementsByTagName("gradient")?.item(0) as? Element

    private fun viewport(vector: Element): Box? {
        val width = vector.attr("viewportWidth")?.toFloatOrNull() ?: return null
        val height = vector.attr("viewportHeight")?.toFloatOrNull() ?: return null
        return if (width > 0 && height > 0) Box(0f, 0f, width, height) else null
    }

    /** Every `<path>`, with the translation of the groups around it; a group's scale or rotation is not handled here. */
    private fun paths(element: Element, offset: Pair<Float, Float> = 0f to 0f): List<Pair<Element, Pair<Float, Float>>> =
        (0 until element.childNodes.length).map { element.childNodes.item(it) }.filterIsInstance<Element>().flatMap { child ->
            when (child.tagName) {
                "path" -> listOf(child to offset)
                "group" -> {
                    val unhandled = listOf("scaleX", "scaleY", "rotation").filter { child.attr(it) != null }
                    check(unhandled.isEmpty()) { "a group with $unhandled: teach VectorIconsTest about it" }
                    val x = child.attr("translateX")?.toFloat() ?: 0f
                    val y = child.attr("translateY")?.toFloat() ?: 0f
                    paths(child, offset.first + x to offset.second + y)
                }
                else -> emptyList()
            }
        }

    /**
     * The box around [data]'s points: every end point and curve control point, absolute or
     * relative (an arc counts by its end points). Rough, but enough to tell where a path draws.
     */
    private fun bounds(data: String): Box? {
        val scan = PathScanner(data)
        val xs = mutableListOf<Float>()
        val ys = mutableListOf<Float>()
        var x = 0f
        var y = 0f
        var startX = 0f
        var startY = 0f
        fun point(px: Float, py: Float) {
            xs += px
            ys += py
        }
        while (true) {
            val command = scan.command() ?: break
            val relative = command.isLowerCase()
            var first = true
            do {
                val ox = if (relative) x else 0f
                val oy = if (relative) y else 0f
                when (command.uppercaseChar()) {
                    'Z' -> {
                        x = startX
                        y = startY
                    }
                    'H' -> x = ox + scan.number()
                    'V' -> y = oy + scan.number()
                    'C' -> {
                        point(ox + scan.number(), oy + scan.number())
                        point(ox + scan.number(), oy + scan.number())
                        x = ox + scan.number()
                        y = oy + scan.number()
                    }
                    'S', 'Q' -> {
                        point(ox + scan.number(), oy + scan.number())
                        x = ox + scan.number()
                        y = oy + scan.number()
                    }
                    'A' -> {
                        repeat(3) { scan.number() }
                        repeat(2) { scan.flag() }
                        x = ox + scan.number()
                        y = oy + scan.number()
                    }
                    else -> {
                        // M, L, T: a point; the pairs after a move's first are lines.
                        x = ox + scan.number()
                        y = oy + scan.number()
                        if (command.uppercaseChar() == 'M' && first) {
                            startX = x
                            startY = y
                        }
                    }
                }
                point(x, y)
                first = false
            } while (command.uppercaseChar() != 'Z' && scan.hasNumber())
        }
        if (xs.isEmpty()) return null
        return Box(xs.min(), ys.min(), xs.max(), ys.max())
    }

    /** Reads SVG path data: commands, numbers ("1.5.5" is 1.5 then .5) and arc flags ("01" is 0 then 1). */
    private class PathScanner(private val data: String) {
        private var at = 0

        fun command(): Char? {
            skipSeparators()
            return data.getOrNull(at)?.takeIf { it.isLetter() }?.also { at++ }
        }

        fun hasNumber(): Boolean {
            skipSeparators()
            return data.getOrNull(at)?.let { it.isDigit() || it in "+-." } == true
        }

        fun number(): Float {
            skipSeparators()
            val match = NUMBER.find(data, at)?.takeIf { it.range.first == at } ?: error("no number at $at in \"$data\"")
            at = match.range.last + 1
            return match.value.toFloat()
        }

        fun flag(): Float {
            skipSeparators()
            return data.getOrNull(at++)?.digitToIntOrNull()?.toFloat() ?: error("no arc flag at ${at - 1} in \"$data\"")
        }

        private fun skipSeparators() {
            while (at < data.length && (data[at].isWhitespace() || data[at] == ',')) at++
        }

        private companion object {
            val NUMBER = Regex("""[-+]?(\d+\.?\d*|\.\d+)([eE][-+]?\d+)?""")
        }
    }

    private companion object {
        const val ANDROID = "http://schemas.android.com/apk/res/android"

        /**
         * Note pocket's colours on the 108-unit canvas, back to front: the record (rim, face, sheen, grooves, label, its
         * gold half and the spindle hole), then the coral sleeve (its back, front, shaded edge, lit and shaded faces) and
         * the eighth note on it in the ground's black.
         */
        val NOTE_POCKET = listOf(
            "#FFA8967E", "#FF292725", "#FF48423B", "#FFA69A87", "#FFF7883A", "#FFFFB547", "#FF17130F",
            "#FFBC452A", "#FFF26B3A", "#FFDC542F", "#FFFF9157", "#FFE66032", "#FF17130F",
        )

        /** Where the eighth note on the sleeve starts: the tip of its flag. */
        const val EIGHTH_NOTE = "M42.654,50.869L49.984,51.293"

        /** The add-ons, from the app module's folder. */
        val ADDONS = listOf("ai-addon", "dl-addon")

        val SMALL_ICON = Regex("""setSmallIcon\(([^)]*)\)""")

        /** Queues' "Up next" (the user's pick, 2026-11-18): two lines, then a third turning into an arrow at its end. */
        val UP_NEXT = listOf("M4 5h15", "M4 10h15", "M6 14v1.5A2.5 2.5 0 0 0 8.5 18H19", "M16 15l3 3-3 3")
    }
}
