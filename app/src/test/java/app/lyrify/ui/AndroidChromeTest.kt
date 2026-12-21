package app.lyrify.ui

import androidx.compose.animation.core.CubicBezierEasing
import app.lyrify.R
import app.lyrify.huddle.HuddleState
import app.lyrify.settings.DockTab
import app.lyrify.uiSources
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class AndroidChromeTest {
    @Test
    fun `messages gain an icon and a tone where one fits, failures in the error tone`() {
        assertEquals(Toast("a", R.drawable.ic_lyrics, Tone.SYNCED), messageToast(R.string.check_done_synced, "a"))
        assertEquals(Toast("a", R.drawable.ic_delete, Tone.NONE), messageToast(R.string.removal_done, "a"))
        assertEquals(Toast("a", R.drawable.ic_delete, Tone.NONE), messageToast(R.plurals.dupes_moved, "a"))
        assertEquals(Toast("a", R.drawable.ic_restore_from_trash, Tone.SYNCED), messageToast(R.string.dupes_restored, "a"))
        assertEquals(Toast("a", R.drawable.ic_sync_problem, Tone.ERROR), messageToast(R.string.check_not_saved, "a"))
        listOf(R.string.removal_failed, R.string.dupes_trash_failed, R.string.tones_not_saved, R.string.tones_clock_not_opened).forEach {
            assertEquals(Toast("a", R.drawable.ic_error, Tone.ERROR), messageToast(it, "a"))
        }
        assertEquals(Toast("a"), messageToast(R.string.check_changed, "a"))
    }

    @Test
    fun `every Compose root provides LocalToasts, whose default fails loud in any build`() {
        // Every source set but the tests', in :app, :shared and :shared-ui.
        val sources = listOf("src", "../shared/src", "../shared-ui/src")
            .flatMap { src ->
                java.io.File(src).listFiles().orEmpty().filterNot { it.name.contains("test", ignoreCase = true) }
            }
            .flatMap { set -> set.walkTopDown().filter { it.extension == "kt" } }
            .associate { it.invariantSeparatorsPath to it.readText() }
        // A file joins this list once each root in its code provides LocalToasts: a live ToastState or, with no ToastSlot,
        // Detached. A file naming a root only in a comment or a string joins too (PlatformUi.ios.kt, its KDoc).
        val roots = setOf(
            "src/main/java/app/lyrify/ui/LockLyricsActivity.kt",
            "src/main/java/app/lyrify/ui/MainActivity.kt",
            "src/main/java/app/lyrify/ui/SaveToKjbActivity.kt",
            "src/main/java/app/lyrify/ui/WidgetAddActivity.kt",
            "../shared-ui/src/iosMain/kotlin/app/lyrify/ui/MainViewController.kt",
            "../shared-ui/src/iosMain/kotlin/app/lyrify/ui/PlatformUi.ios.kt",
        )
        assertEquals(emptySet<String>(), roots - sources.keys)
        assertEquals(emptyList<String>(), rootRuleBreaks(sources, roots))
    }

    @Test
    fun `the root rule fails every file that names a root off the list, and a listed one whose provider is not code`() {
        val probe = mapOf(
            "Wrapped.kt" to "fun ComponentActivity.wrapped() = setContent(\n    parent = null,\n) { Screen() }",
            "Later.kt" to "fun ComponentActivity.later() = setContent\n    { Screen() }",
            "Aliased.kt" to "import androidx.activity.compose.setContent as show\nfun ComponentActivity.aliased() = show { Screen() }",
            "Referenced.kt" to "val host = ComponentActivity::setContent",
            "Viewed.kt" to "fun Context.view() = ComposeView(this)",
            "Configured.kt" to "fun configured() = ComposeUIViewController(configure = { opaque = false }) { Screen() }",
            "Primary.kt" to "class PrimaryView(c: Context) : LifecycleOwner, AbstractComposeView(c) {\n" +
                "    @Composable override fun Content() = Screen()\n}",
            "Secondary.kt" to "class SecondaryView : AbstractComposeView {\n    constructor(c: Context) : super(c)\n" +
                "    @Composable override fun Content() = Screen()\n}",
            "Qualified.kt" to "abstract class QualifiedView(c: Context) : androidx.compose.ui.platform.AbstractComposeView(c)",
            "AliasedBase.kt" to "import androidx.compose.ui.platform.AbstractComposeView as Base\nclass AliasedView(c: Context) : Base(c)",
            "CardBase.kt" to """
                abstract class CardBase(c: Context) : AbstractComposeView(c) {
                    @Composable override fun Content() = CompositionLocalProvider(LocalToasts provides ToastState.Detached) { Card() }
                    @Composable abstract fun Card()
                }
            """,
            "LyricsCard.kt" to "class LyricsCard(c: Context) : CardBase(c) {\n    @Composable override fun Content() = ToastSlot()\n}",
            "Nested.kt" to "fun ComponentActivity.nested() = setContent {\n" +
                "    /* old /* note */ CompositionLocalProvider(LocalToasts provides t) {} */ Screen()\n}",
            "Quoted.kt" to """fun ComponentActivity.quoted() = setContent { Text("LocalToasts provides") }""",
            "Unclosed.kt" to "fun ComponentActivity.cut() = setContent { Screen() } /* LocalToasts provides",
            "Provided.kt" to """
                import androidx.activity.compose.setContent
                fun ComponentActivity.provided() = setContent {
                    CompositionLocalProvider(LocalToasts provides toasts) { Screen() ?: return@setContent }
                }
            """,
            "Plain.kt" to "fun Activity.plain() { setContentView(view); builder.setContentTitle(\"ComposeViewer\") }",
            "Mentioned.kt" to "// setContent { Screen() }\nval label = \"ComposeView\"",
            "Templated.kt" to "fun ComponentActivity.templated() = \"\${setContent(content = { Screen() })}\"",
            "Slashed.kt" to "val a = \"x\${\"/*\"}\"\nfun ComponentActivity.slashed() = setContent { Screen() }\nval b = \"*/\"",
            "TemplateRoot.kt" to "fun ComponentActivity.t() = \"\${setContent { Screen() }}\"",
            "Mime.kt" to """
                fun pick(m: String?) = log("picked ${'$'}{m ?: "audio/*"}")
                fun ComponentActivity.shown() = setContent { CompositionLocalProvider(LocalToasts provides t) { Screen() } }
                /** The bare one. */
                fun ComponentActivity.bare() = setContent { Screen() }
            """,
            "Char.kt" to "fun ComponentActivity.q(c: Char) = if (c == '\"' || c == '\\'') setContent { Screen() } else Unit",
            "Raw.kt" to "val note = \"\"\"a \" LocalToasts provides \${setContent { Screen() }} \"\"\"\n" +
                "fun ComponentActivity.r() = setContent { Screen() }",
            "AliasedRoot.kt" to "import androidx.activity.compose.setContent as show\nfun ComponentActivity.a() = show { Screen() }",
            "AliasedView.kt" to """
                import androidx.compose.ui.platform.AbstractComposeView as Base
                class PanelView(c: Context) : Base(c) {
                    @Composable override fun Content() = Screen()
                }
            """,
            "Hosted.kt" to "typealias Host = androidx.compose.ui.platform.ComposeView\n" +
                "fun Context.shown() = Host(this).also { CompositionLocalProvider(LocalToasts provides t) {} }\nfun Context.bare() = Host(this)",
            "Quotes.kt" to "val s = \"\"\"say \"hi\"\"\"\"; fun ComponentActivity.q() = setContent { Screen() }",
            "Dollars.kt" to "fun ComponentActivity.d() = setContent { " +
                "Text(\$\$\"\"\"\${ LocalToasts provides x } \$\${setContent { Screen() }}\"\"\") }",
            "Backtick.kt" to "fun ComponentActivity.`user's page`() = setContent { Screen() }",
            "Wrapper.kt" to """
                private fun ComponentActivity.host(c: @Composable () -> Unit) = setContent(content = c)
                fun ComponentActivity.main() = host { CompositionLocalProvider(LocalToasts provides t) { Main() } }
                fun ComponentActivity.error() = host { ErrorScreen() }
            """,
            "Reference.kt" to """
                val show = ComponentActivity::setContent
                fun ComponentActivity.a() = show(this, null) { CompositionLocalProvider(LocalToasts provides t) { A() } }
                fun ComponentActivity.b() = show(this, null) { B() }
            """,
            "CommentAs.kt" to "import androidx.activity.compose.setContent /* host */ as show\nfun ComponentActivity.c() = show { Screen() }",
            "SplitAs.kt" to "import androidx.activity.compose.setContent\n    as show\nfun ComponentActivity.s() = show { Screen() }",
            "SplitAlias.kt" to "typealias Host\n    = androidx.compose.ui.platform.ComposeView\n" +
                "fun Context.shown() = Host(this).also { CompositionLocalProvider(LocalToasts provides t) {} }",
            "RootAs.kt" to "import androidx.compose.ui.window.ComposeUIViewController as Root\nfun root() = Root { Screen() }",
            "ImportLine.kt" to "import androidx.activity.compose.setContent; fun ComponentActivity.go() = setContent { Screen() }",
            "CardHost.kt" to "class CardHost(c: Context) : ComposeView(c) {\n" +
                "    init { setContent { CompositionLocalProvider(LocalToasts provides t) { Screen() } } }\n}",
            "BareCard.kt" to "class BareCard(c: Context) : CardHost(c) {\n    @Composable override fun Content() = ToastSlot()\n}",
            "Argued.kt" to "fun ComponentActivity.argued() = setContent(parent = null) {\n" +
                "    CompositionLocalProvider(LocalToasts provides t) { Screen() }\n}",
            "Mixed.kt" to """
                class MainActivity : ComponentActivity() {
                    override fun onCreate(b: Bundle?) {
                        super.onCreate(b)
                        setContent { CompositionLocalProvider(LocalToasts provides toasts) { App() } }
                    }
                }
                class MiniPlayerView(c: Context) : AbstractComposeView(c) {
                    @Composable override fun Content() = MiniPlayer()
                }
            """,
            "Overlay.kt" to """
                @Composable
                fun OverlayRoot(content: @Composable () -> Unit) {
                    CompositionLocalProvider(LocalToasts provides rememberToastState(null)) { content() }
                }
                class Overlay(c: Context) : AbstractComposeView(c) {
                    @Composable override fun Content() { ToastSlot() }
                }
            """,
            "BareFirst.kt" to "fun ComponentActivity.a() = setContent { Bare() }\n" +
                "fun ComponentActivity.b() = setContent { CompositionLocalProvider(LocalToasts provides t) { A() } }",
            "Named.kt" to "fun ComponentActivity.n() = setContent(content = { CompositionLocalProvider(LocalToasts provides t) { Screen() } })",
            "OwnAlias.kt" to "import app.lyrify.ui.CardBase as Base\nclass Mini(c: Context) : Base(c) {\n" +
                "    @Composable override fun Content() = ToastSlot()\n}",
            "Commented.kt" to "// class Ghost(c: Context) : ComposeView(c) is gone\nclass Helper\n" +
                "fun Context.v() = ComposeView(this).apply { setContent { CompositionLocalProvider(LocalToasts provides t) { Screen() } } }",
            "TwoViews.kt" to "class A(c: Context) : AbstractComposeView(c) {\n    @Composable override fun Content() = Screen()\n}\n" +
                "class B(c: Context) : AbstractComposeView(c) {\n" +
                "    @Composable override fun Content() = CompositionLocalProvider(LocalToasts provides t) { Screen() }\n}",
            "Ghostly.kt" to "val g = Ghost()\nval h = Helper()",
            "Stale.kt" to "fun ComponentActivity.stale() = CompositionLocalProvider(LocalToasts provides t) { Screen() }",
        )
        assertEquals(
            listOf(
                "Wrapped.kt names setContent", "Later.kt names setContent",
                "Aliased.kt line 1 renames setContent", "Aliased.kt names setContent",
                "Referenced.kt names setContent", "Viewed.kt names ComposeView", "Configured.kt names ComposeUIViewController",
                "Primary.kt names PrimaryView", "Secondary.kt names SecondaryView", "Qualified.kt names QualifiedView",
                "AliasedBase.kt line 1 renames AbstractComposeView", "AliasedBase.kt names AbstractComposeView",
                "LyricsCard.kt names LyricsCard",
                "Nested.kt line 1 setContent's lambda provides no LocalToasts", "Quoted.kt line 1 setContent's lambda provides no LocalToasts",
                "Unclosed.kt line 1 setContent's lambda provides no LocalToasts",
                "Mentioned.kt names setContent", "Templated.kt names setContent", "Slashed.kt names setContent",
                "TemplateRoot.kt line 1 setContent's lambda provides no LocalToasts", "Mime.kt line 5 setContent's lambda provides no LocalToasts",
                "Char.kt line 1 setContent's lambda provides no LocalToasts",
                "Raw.kt line 1 setContent's lambda provides no LocalToasts", "Raw.kt line 2 setContent's lambda provides no LocalToasts",
                "AliasedRoot.kt line 1 renames setContent", "AliasedView.kt line 2 renames AbstractComposeView",
                "AliasedView.kt line 4 Content()'s body provides no LocalToasts",
                "Hosted.kt line 1 renames ComposeView",
                "Quotes.kt line 1 setContent's lambda provides no LocalToasts",
                "Dollars.kt line 1 setContent's lambda provides no LocalToasts", "Dollars.kt line 1 setContent's lambda provides no LocalToasts",
                "Backtick.kt line 1 setContent's lambda provides no LocalToasts",
                "Wrapper.kt line 2 setContent has no lambda of its own", "Reference.kt line 2 setContent has no lambda of its own",
                "CommentAs.kt line 1 renames setContent", "SplitAs.kt line 1 renames setContent", "SplitAlias.kt line 1 renames ComposeView",
                "RootAs.kt line 1 renames ComposeUIViewController", "ImportLine.kt line 1 setContent's lambda provides no LocalToasts",
                "BareCard.kt names BareCard", "Mixed.kt line 9 Content()'s body provides no LocalToasts",
                "Overlay.kt line 7 Content()'s body provides no LocalToasts", "BareFirst.kt line 1 setContent's lambda provides no LocalToasts",
                "OwnAlias.kt line 1 renames CardBase", "OwnAlias.kt line 3 Content()'s body provides no LocalToasts",
                "TwoViews.kt line 2 Content()'s body provides no LocalToasts",
                "Stale.kt is on the list but names no root",
            ),
            rootRuleBreaks(
                probe,
                setOf("CardBase.kt", "Nested.kt", "Quoted.kt", "Unclosed.kt", "Provided.kt", "TemplateRoot.kt", "Mime.kt", "Char.kt") +
                    setOf("Raw.kt", "AliasedRoot.kt", "AliasedView.kt", "Hosted.kt", "Quotes.kt", "Dollars.kt", "Backtick.kt", "Wrapper.kt") +
                    setOf("Reference.kt", "CommentAs.kt", "SplitAs.kt", "SplitAlias.kt", "RootAs.kt", "ImportLine.kt", "CardHost.kt") +
                    setOf("Argued.kt", "Mixed.kt", "Overlay.kt", "BareFirst.kt", "Named.kt", "OwnAlias.kt", "Commented.kt") +
                    setOf("TwoViews.kt", "Stale.kt"),
            ).map { it.substringBefore(":") },
        )
    }

    /**
     * What breaks the root rule in [files] (path to source): a file whose text names a Compose root (setContent,
     * ComposeUIViewController, ComposeView, AbstractComposeView, or a class whose supertypes name a view root) and is not
     * in [roots], a file in [roots] that names none, or one whose code has a setContent or ComposeUIViewController call,
     * or a view's Content() override, whose own lambda or body provides no LocalToasts. Names are read in the raw text,
     * comments and strings too; the calls and bodies read code only. Any file renaming a root (an import alias or a
     * typealias) breaks it too, at that line. Accepted limits: a provider in dead code counts, a provider anywhere in the
     * lambda or body counts (even in a branch or beside the content it should wrap), and a backtick name is code.
     */
    private fun rootRuleBreaks(files: Map<String, String>, roots: Set<String>): List<String> {
        val opener = Regex("""\$*"(?:"")?""")
        val code = files.mapValues { (_, source) ->
            val text = source.toCharArray()
            // The strings and template code open at [at], innermost last. Code holds its count of open braces; a string
            // holds minus twice the dollars its templates take ($$"..." takes $${), one less when raw.
            val modes = ArrayDeque(listOf(0))
            var at = 0
            fun blank(end: Int) {
                for (i in at until end) if (text[i] != '\n') text[i] = ' '
                at = end
            }
            while (at < source.length) {
                val mode = modes.last()
                val raw = mode < 0 && mode % 2 != 0
                val dollars = -mode / 2
                val opened = if (mode >= 0) opener.matchAt(source, at) else null
                when {
                    mode < 0 && source.startsWith("\$".repeat(dollars) + "{", at) -> { blank(at + dollars + 1); modes.addLast(0) }
                    raw && source.startsWith("\"\"\"", at) -> {
                        blank((at..source.length).first { it == source.length || source[it] != '"' })
                        modes.removeLast()
                    }
                    mode < 0 && !raw && (source[at] == '"' || source[at] == '\n') -> { blank(at + 1); modes.removeLast() }
                    mode < 0 && !raw && source[at] == '\\' -> blank(minOf(at + 2, source.length))
                    mode < 0 -> blank(at + 1)
                    source.startsWith("//", at) -> blank(source.indexOf('\n', at).takeIf { it >= 0 } ?: source.length)
                    source.startsWith("/*", at) -> {
                        var depth = 0
                        var i = at
                        while (i < source.length) {
                            when {
                                source.startsWith("/*", i) -> { depth++; i += 2 }
                                source.startsWith("*/", i) -> { i += 2; if (--depth == 0) break }
                                else -> i++
                            }
                        }
                        blank(i)
                    }
                    opened != null -> {
                        val quotes = opened.value.count { it == '"' }
                        blank(opened.range.last + 1)
                        modes.addLast(-2 * maxOf(opened.value.length - quotes, 1) - quotes / 3)
                    }
                    source[at] == '\'' -> {
                        var i = at + 1
                        while (i < source.length && source[i] != '\'' && source[i] != '\n') i += if (source[i] == '\\') 2 else 1
                        blank(minOf(i + 1, source.length))
                    }
                    // A backtick name is code, quotes in it too.
                    source[at] == '`' -> at = source.indexOf('`', at + 1).let { if (it < 0) source.length else it + 1 }
                    source[at] == '}' && mode == 0 && modes.size > 1 -> { blank(at + 1); modes.removeLast() }
                    else -> {
                        if (source[at] == '{') modes[modes.lastIndex] = mode + 1
                        if (source[at] == '}') modes[modes.lastIndex] = maxOf(mode - 1, 0)
                        at++
                    }
                }
            }
            String(text)
        }
        // A class whose own supertypes name a view root is one too, so a subclass of it elsewhere names a root.
        val supertypes =
            Regex("""\bclass\s+(\w+)\s*(?:<[^>]*>)?\s*(?:\((?:[^()]++|\([^()]*+\))*+\))?\s*:([^{\n]*)|\btypealias\s+(\w+)[^=]*=([^\n]*)""")
        val calls = listOf("setContent", "ComposeUIViewController")
        var views = setOf("ComposeView", "AbstractComposeView")
        while (true) {
            val view = Regex("""\b(${views.joinToString("|")})\b""")
            val more = views + code.values.flatMap { text ->
                supertypes.findAll(text).filter { view.containsMatchIn(it.groupValues[2] + it.groupValues[4]) }
                    .map { it.groupValues[1].ifEmpty { it.groupValues[3] } }
            }
            if (more == views) break
            views = more
        }
        val token = Regex("""\b(${(calls + views).joinToString("|")})\b""")
        // The rule never reads an alias, so a renamed root would hide from it.
        val named = """(?:[\w`]+\s*\.\s*)*`?(${(calls + views).joinToString("|")})\b"""
        val renamed = Regex("""\bimport\s+$named`?\s+as\b|\btypealias\s+\w+[^=]*=\s*$named""")
        val provides = Regex("""\bLocalToasts\s+provides\b""")
        return files.flatMap { (path, source) ->
            val text = code.getValue(path).replace(Regex("""(?m)^[ \t]*import\b[^;\n]*""")) { " ".repeat(it.value.length) }
            fun line(at: Int) = text.take(at).count { it == '\n' } + 1
            fun next(from: Int) = (from until text.length).firstOrNull { !text[it].isWhitespace() } ?: text.length
            fun close(open: Int): Int {
                var depth = 0
                for (i in open until text.length) {
                    if (text[i] == text[open]) depth++
                    if (text[i] == (if (text[open] == '(') ')' else '}') && --depth == 0) return i + 1
                }
                return text.length
            }
            // Each call needs its own lambda (content = { } or one past any (...) arguments) providing inside it; a label
            // (return@setContent) is none.
            val lambdas = Regex("""(?<!@)\b(${calls.joinToString("|")})\b""").findAll(text).mapNotNull { call ->
                val at = "$path line ${line(call.range.first)} ${call.value}"
                val paren = next(call.range.last + 1)
                val lambda = if (text.getOrNull(paren) != '(') paren else {
                    Regex("""\bcontent\s*=\s*(?=\{)""").find(text, paren)?.takeIf { it.range.first < close(paren) }?.let { it.range.last + 1 }
                        ?: next(close(paren))
                }
                when {
                    text.getOrNull(lambda) != '{' -> "$at has no lambda of its own: call it with { } in this file"
                    !provides.containsMatchIn(text.substring(lambda, close(lambda))) ->
                        "$at's lambda provides no LocalToasts: provide it inside that lambda"
                    else -> null
                }
            }.toList()
            // Each view's Content() provides in its own body: a block, or an expression up to the end of its line outside brackets.
            val bodies = Regex("""\boverride\s+fun\s+Content\s*\(\s*\)(?:\s*:\s*Unit)?""").findAll(text).mapNotNull { content ->
                val start = next(content.range.last + 1)
                val end = if (text.getOrNull(start) == '{') close(start) else {
                    var i = if (text.getOrNull(start) == '=') next(start + 1) else start
                    var depth = 0
                    while (i < text.length && depth >= 0 && !(depth == 0 && text[i] in "\n;")) {
                        if (text[i] in "([{") depth++
                        if (text[i] in ")]}") depth--
                        i++
                    }
                    i
                }
                if (provides.containsMatchIn(text.substring(start, end))) null
                else "$path line ${line(content.range.first)} Content()'s body provides no LocalToasts: provide it inside Content()"
            }.toList()
            renamed.findAll(code.getValue(path)).map {
                "$path line ${line(it.range.first)} renames ${it.groupValues[1].ifEmpty { it.groupValues[2] }}: write it without an alias"
            }.toList() + when {
                path !in roots -> listOfNotNull(
                    token.find(source)?.let { "$path names ${it.value}: provide LocalToasts at that root, then add the file to the list" },
                )
                token.find(source) == null -> listOf("$path is on the list but names no root: take it off the list")
                else -> lambdas + bodies
            }
        }
    }

    // The dock

    @Test
    fun `the dock has four destinations, Library, Playlists, Search and Tools`() {
        assertEquals(listOf(DockTab.LIBRARY, DockTab.PLAYLISTS, DockTab.SEARCH, DockTab.TOOLS), DOCK_TABS)
        assertEquals(listOf(R.string.nav_library, R.string.nav_playlists, R.string.nav_search, R.string.nav_tools), DOCK_TABS.map { it.label })
        // Unit tests run in the module's folder.
        val strings = java.io.File("src/main/res/values/strings.xml").readText()
        assertTrue("""<string name="nav_playlists">Playlists</string>""" in strings)
    }

    @Test
    fun `every item the bar can hold has a name of its own, Queues, Favourites, Downloads and Books among them`() {
        assertEquals(
            listOf(R.string.nav_queues, R.string.nav_favourites, R.string.nav_downloads, R.string.nav_books),
            listOf(DockTab.QUEUES, DockTab.FAVOURITES, DockTab.DOWNLOADS, DockTab.BOOKS).map { it.label },
        )
        assertEquals(DockTab.entries.size, DockTab.entries.map { it.label }.distinct().size)
        val strings = java.io.File("src/main/res/values/strings_bar.xml").readText()
        listOf("Queues", "Favourites", "Downloads", "Books").forEach { assertTrue(it, ">$it</string>" in strings) }
    }

    // The main pages' header (user decision 2026-11-11, changed the same day): the KJB logo, then the page's title

    @Test
    fun `each dock destination's header is the KJB logo then its own name, the logo silent, the heading only the title`() {
        assertEquals(DOCK_TABS.map { it.label }, DOCK_TABS.map { headerPage(it) })
        val chrome = java.io.File("src/main/java/app/lyrify/ui/AndroidChrome.kt").readText()
        val logo = chrome.substringAfter("private fun HeaderLogo(").substringBefore("\n}\n")
        // The launcher's black tile with the Note arm K, default cover A, decorative.
        assertTrue(logo, "R.drawable.kjb_default_cover" in logo && "contentDescription = null" in logo)
        val strings = java.io.File("src/main/res/values/strings.xml").readText()
        // No brand words in the header any more, and the visible app name stays KJB.
        assertFalse("header_brand" in strings)
        assertTrue("""<string name="app_name">KJB</string>""" in strings)
        assertTrue(HEADER_LOGO.value in 28f..32f)
    }

    @Test
    fun `only the bar's pages carry the logo, every inner page keeps Back and its own title`() {
        val ui = uiSources().associate { it.name to it.readText() }
        val uses = ui.mapValues { (_, text) -> Regex("MainTopBar\\(").findAll(text).count() }.filterValues { it > 0 } - "AndroidChrome.kt"
        // KJB 3.1: Queues, Favourites, Downloads and Books are roots too when the user puts them on the bar; Insights in
        // 3.2 (changed on purpose, IN1).
        assertEquals(
            mapOf(
                "LibraryScreen.kt" to 2, "SearchScreen.kt" to 1, "ToolsScreen.kt" to 1, "QueueScreens.kt" to 1, "CollectionScreens.kt" to 1, "DownloadsScreen.kt" to 1, "BooksScreen.kt" to 1,
                "ListeningScreen.kt" to 1, "HuddleScreen.kt" to 1,
            ),
            uses,
        )
        // Each from its root: Library, Playlists, Search and Tools, then the new ones.
        listOf(
            "LibraryScreen.kt" to "DockTab.LIBRARY", "LibraryScreen.kt" to "DockTab.PLAYLISTS", "SearchScreen.kt" to "DockTab.SEARCH", "ToolsScreen.kt" to "DockTab.TOOLS",
            "QueueScreens.kt" to "DockTab.QUEUES", "DownloadsScreen.kt" to "DockTab.DOWNLOADS", "BooksScreen.kt" to "DockTab.BOOKS", "ListeningScreen.kt" to "DockTab.INSIGHTS",
            "HuddleScreen.kt" to "DockTab.HUDDLE",
        ).forEach { (file, tab) -> assertTrue("$file $tab", "MainTopBar($tab" in ui.getValue(file)) }
        // The inner pages' bars keep their Back.
        assertTrue(Regex("LyrifyTopBar\\(").findAll(ui.getValue("CollectionScreens.kt") + ui.getValue("SettingsScreen.kt") + ui.getValue("CoversTagsScreen.kt")).count() >= 4)
        assertTrue("navigation = { ChromeIconButton(R.drawable.ic_arrow_back" in ui.getValue("CoversTagsScreen.kt"))
    }

    // Huddle in every main page's header (user 2026-11-23, r4: "reachable everywhere"), HH1; at the end of the line as a
    // pill with its word (user 2026-11-24, item 68), HH2

    /** MainTopBar's body, which every bar root's header is (the test above) and no inner page's. */
    private fun mainHeader(): String = java.io.File("src/main/java/app/lyrify/ui/AndroidChrome.kt").readText().substringAfter("fun MainTopBar(").substringBefore("\n}\n")

    @Test
    fun `every bar root's header ends with Huddle, after the page's own buttons, the title in what is left, Huddle's own root none`() {
        val header = mainHeader()
        // One measured line, as the list header's: the title (logo and words), the page's own buttons, then Huddle.
        assertTrue(header, "SubcomposeLayout(Modifier.heightIn(min = BAR_HEIGHT).padding(start = 20.dp, end = 12.dp))" in header)
        assertTrue(header, "subcompose(\"actions\") { Row(verticalAlignment = Alignment.CenterVertically, content = actions) }" in header)
        assertTrue(header, "val huddle = if (tab == DockTab.HUDDLE) emptyList() else {" in header)
        // The page's buttons, then Huddle at the very end; the title from the start in what they leave, shortened if it must.
        assertTrue(header, "val end = buttons + huddle.sumOf { it.width }" in header)
        assertTrue(header, "Text(title, style = MaterialTheme.typography.headlineSmall, maxLines = 1, overflow = TextOverflow.Ellipsis)" in header)
        assertTrue(header, "titlePart.map { it.measure(loose.copy(maxWidth = (constraints.maxWidth - end).coerceAtLeast(0))) }" in header)
        val placed = header.substringAfter("layout(constraints.maxWidth, height) {")
        listOf(
            "shownTitle.forEach { it.placeRelative(0, (height - it.height) / 2) }",
            "own.forEach { it.placeRelative(constraints.maxWidth - end, (height - it.height) / 2) }",
            "huddle.forEach { it.placeRelative(constraints.maxWidth - it.width, (height - it.height) / 2) }",
        ).forEach { assertTrue(placed, it in placed) }
        // TalkBack: one heading, the title alone (the logo is silent), then the page's buttons, then Huddle.
        assertTrue(header, "Row(verticalAlignment = Alignment.CenterVertically, modifier = Modifier.semantics(mergeDescendants = true) { heading() })" in header)
        // Only there: an inner page's bar (Back and its own title, Settings among them) and the player have none. Huddle's
        // history pages (Page.HuddleCards and the others) are other pages, opened from Huddle's own.
        val ui = uiSources().associate { it.name to it.readText() }
        assertEquals(setOf("AndroidChrome.kt"), ui.filterValues { Regex("(?<!fun )HuddleButton[ ({]").containsMatchIn(it) }.keys)
        // Besides the headers, only What's new's Try it opens Huddle's page (a Camp starts there, fx9).
        assertEquals(setOf("AndroidChrome.kt", "WhatsNew.kt"), ui.filterValues { Regex("nav\\.open\\(Page\\.Huddle\\b").containsMatchIn(it) }.keys)
        assertFalse("MainTopBar(" in ui.getValue("PlayerScreen.kt") || "MainTopBar(" in ui.getValue("SettingsScreen.kt"))
    }

    @Test
    fun `the header's Huddle keeps its word only while the title fits whole beside it and the page's buttons, else its glyph alone`() {
        // Measured from the app's fonts at the largest font (Android 14's 200%) on a 360 dp phone: 328 dp between the
        // header's paddings, the pill with its word 137 dp; a title is the logo, its gap and the words whole.
        val line = 328
        val pill = 137
        assertTrue("Tools", huddleWord(line, title = 130, buttons = 0, huddle = pill))
        assertTrue("Library", huddleWord(line, title = 161, buttons = 0, huddle = pill))
        assertTrue("Insights", huddleWord(line, title = 176, buttons = 0, huddle = pill))
        // Favourites' long title, or Library with a button of its own: the word goes before a letter of the title does.
        assertFalse("Favourites", huddleWord(line, title = 220, buttons = 0, huddle = pill))
        assertFalse("Library with Search off the bar", huddleWord(line, title = 161, buttons = 48, huddle = pill))
        // At the edge: the word while all of it fits, not a dp more.
        assertTrue(huddleWord(line, title = 191, buttons = 0, huddle = pill))
        assertFalse(huddleWord(line, title = 192, buttons = 0, huddle = pill))
        // The same font, title and buttons on a 412 dp phone keep the word: measured width decides, never the font scale.
        assertTrue("Library with Search off the bar, 412 dp", huddleWord(380, title = 161, buttons = 48, huddle = pill))
        // The header asks with the title whole (its widest), the page's buttons as measured and the pill with its word, then
        // draws the one form that fits. The pill with its word is measured from a copy never shown, so it runs no clocks of
        // its own while a friend plays (Grok, hh2): only the Huddle on screen moves.
        val header = mainHeader()
        assertTrue(header, "subcompose(\"huddle width\") { CompositionLocalProvider(LocalLayerHeaded provides false) { HuddleButton(word = true) {} } }" in header)
        assertTrue(header, "huddleWord(constraints.maxWidth, titlePart.sumOf { it.maxIntrinsicWidth(constraints.maxHeight) }, buttons, withWord)" in header)
        assertTrue(header, header.indexOf("huddleWord(") < header.indexOf("subcompose(\"huddle\") {"))
        assertEquals(1, Regex("HuddleButton\\(word\\)").findAll(header).count())
        assertTrue("internal fun huddleMoves(): Boolean = !LocalReducedMotion.current && LocalLayerHeaded.current" in java.io.File("src/main/java/app/lyrify/ui/HuddleParts.kt").readText())
        assertFalse(header, "fontScale" in header)
        // The glyph alone keeps the chip's tap of at least 48 dp.
        val chip = java.io.File("../shared-ui/src/commonMain/kotlin/app/lyrify/ui/Controls.kt").readText().substringAfter("fun LyrifyChip(").substringBefore("\n}\n")
        assertTrue(chip, ".minimumInteractiveComponentSize()" in chip)
    }

    @Test
    fun `the header's Huddle opens the page Tools' Huddle row opens, from every bar root, so it asks for a name there first`() {
        // Back from it comes back to the header's page (NavTest); Tools' row keeps going back to Tools.
        assertTrue(mainHeader(), "HuddleButton(word) { nav.open(Page.Huddle(), keepOrigin = true) }" in mainHeader())
        assertEquals(Page.Huddle(), Tool.HUDDLE.page)
        // Huddle on the bar too (its optional item) changes nothing: the header still opens Tools' Huddle page.
        val bar = listOf(DockTab.LIBRARY, DockTab.HUDDLE, DockTab.SEARCH, DockTab.TOOLS)
        DockTab.entries.filter { it != DockTab.HUDDLE }.forEach { root ->
            listOf(DOCK_TABS, bar).forEach { docked ->
                val opened = NavState.start(root).open(Page.Huddle(), docked = docked, keepOrigin = true)
                assertEquals("$root", DockTab.TOOLS, opened.tab)
                assertEquals("$root", listOf<Page>(Page.Huddle()), opened.pages)
            }
        }
        // That page asks for a name before anything else until one is picked, then shows Huddle.
        assertEquals(NameGate.NAME, nameGate(HuddleState()))
        assertNull(nameGate(HuddleState(name = "Juniper")))
    }

    /** The headers' Huddle's body (HuddleParts.kt): its whole look, in one place so another can take its place. */
    private fun huddleButton(): String = java.io.File("src/main/java/app/lyrify/ui/HuddleParts.kt").readText().substringAfter("internal fun HuddleButton(").substringBefore("\n}\n")

    @Test
    fun `the header's Huddle is the sort chip's tonal pill with the Huddle glyph and its word, live with the bars and a ring round the pill`() {
        val button = huddleButton()
        val parts = java.io.File("src/main/java/app/lyrify/ui/HuddleParts.kt").readText()
        val chrome = java.io.File("../shared-ui/src/commonMain/kotlin/app/lyrify/ui/Chrome.kt").readText()
        val chip = java.io.File("../shared-ui/src/commonMain/kotlin/app/lyrify/ui/Controls.kt").readText().substringAfter("fun LyrifyChip(").substringBefore("\n}\n")
        val sort = java.io.File("src/main/java/app/lyrify/ui/LibraryParts.kt").readText().substringAfter("private fun SortChip(").substringBefore("\n}\n")
        // The user's pick (2026-11-24): a tonal pill like Library's "Title" sort chip, the same LyrifyChip at rest, the glyph
        // (idea B: two friends round a note) where its icon goes, padded as one, the sort icon's ink, and the word Huddle
        // unless the line is too narrow; the glass circle's own form went with it.
        assertTrue(parts, "internal fun HuddleButton(word: Boolean, onClick: () -> Unit)" in parts)
        assertTrue(sort, "LyrifyChip(selected = false, onClick = onClick, role = Role.Button, icon = R.drawable.ic_sort, iconTint = MaterialTheme.colorScheme.onSurfaceVariant" in sort)
        listOf("LyrifyChip(", "selected = false,", "onClick = onClick,", "role = Role.Button,", "leading = {", "val ink = colors.onSurfaceVariant").forEach { assertTrue(button, it in button) }
        assertTrue(button, "if (word) Text(stringResource(R.string.huddle_title), maxLines = 1, modifier = Modifier.clearAndSetSemantics {})" in button)
        assertTrue(chip, "start = if (icon != null || leading != null) 11.dp else 14.dp" in chip && "leading?.invoke()" in chip)
        assertTrue(button, "ImageVector.vectorResource(R.drawable.ic_huddle)" in button && "ChromeIconButton(" !in button)
        // The glass circle's drawing form stays for Insights' Play your story (in2u), not for Huddle.
        assertEquals(2, Regex("fun ChromeIconButton\\(").findAll(chrome).count())
        val story = java.io.File("src/main/java/app/lyrify/ui/ListeningScreen.kt").readText().substringAfter("private fun StoryButton(").substringBefore("\n}\n")
        assertTrue(story, "ChromeIconButton(stringResource(R.string.insights_story_play_yours), onClick) {" in story)
        val glyph = java.io.File("src/main/res/drawable/ic_huddle.xml").readText()
        assertTrue(glyph, """android:viewportWidth="24"""" in glyph && """android:name="friends"""" in glyph && """android:name="note"""" in glyph)
        // The note, the bars and the plus are cut out of the pill's own colour, a chip's at rest.
        assertTrue(button, "val ground = colors.surfaceContainerHigh" in button && "!selected -> colors.surfaceContainerHigh" in chip)
        // A friend playing: the note gives way to Huddle's three coral bars, cut out of the friends, and a ring pulses out
        // round the pill (drawn on the capsule itself, under it), resting with Remove animations and on a hidden root;
        // several playing, their count; no name yet, an ink plus.
        val bars = button.substringAfter("Equaliser(").substringBefore("\n                        )")
        assertTrue(bars, bars.trimStart().startsWith("brand.highlight,") && "count = 3," in bars && "gap = ground," in bars)
        assertTrue(button, "val pulse = if (lit <= 0f) null else if (huddleMoves()) rememberInfiniteTransition(label = \"huddle ring\")" in button)
        // The ring pulses on the mockup's curve, a Motion token as every screen's motion is (Grok round 2, reuse).
        assertTrue(button, "tween(RING_PULSE_MS, easing = Motion.Pulse)" in button)
        assertEquals(CubicBezierEasing(0.2f, 0.6f, 0.4f, 1f), Motion.Pulse)
        val ring = button.substringAfter("capsule = if (lit > 0f) Modifier.drawBehind {").substringBefore("} else Modifier,")
        assertTrue(ring, "drawRoundRect(" in ring && "CornerRadius(size.height / 2 + out)" in ring && "?: 0.6f" in ring)
        assertTrue(chip, ".minimumInteractiveComponentSize()\n            .then(capsule)\n            .indication(" in chip)
        // The glyph's two paths, parsed once and drawn by name: the friends, then the note in front of them.
        assertTrue(button, "drawPath(friends, ink)" in button && "drawPath(note, ink, shown)" in button && "getValue(" !in button)
        assertTrue(button, "AnimatedVisibility(live.joined && live.playing.size > 1" in button && "CountBadge(count.value, ring = ground)" in button)
        assertTrue(button, "AnimatedVisibility(!live.joined" in button && "R.drawable.ic_add" in button && "chrome.action" in button)
        // The count is cut out of the pill as the plus is (Grok, hh2); the bar's and Tools' counts keep the glass round them.
        val badge = chrome.substringAfter("fun CountBadge(").substringBefore("\n}\n")
        assertTrue(badge, badge.startsWith("count: Int, modifier: Modifier = Modifier, ring: Color = MaterialTheme.colorScheme.surfaceContainer)") && ".background(ring, CircleShape)" in badge)
        assertFalse(parts, "CubicBezierEasing(" in parts)
        assertTrue("internal fun Equaliser(color: Color, modifier: Modifier = Modifier, count: Int = EQ_MS.size, gap: Color? = null)" in parts)
        // One state for the bar's dot and every header: the shell's, never a second clock that could disagree with the bar.
        assertTrue(button, "val live = LocalDockBar.current.huddleLive?.value ?: HuddleLive()" in button)
        val ui = uiSources().map { it.readText() }
        assertEquals(1, ui.sumOf { text -> Regex("(?<!fun )rememberHuddleLive\\(\\)").findAll(text).count() })
        val shell = java.io.File("src/main/java/app/lyrify/ui/AppShell.kt").readText()
        assertTrue("LocalDockBar provides DockBar(items, dot, offers, huddleLive)" in shell && "live = huddleLive.value.playing.isNotEmpty()" in shell)
        assertNull(DockBar().huddleLive)
    }

    @Test
    fun `TalkBack hears Huddle, then not joined yet, who is playing now or how many, once, with or without the word`() {
        assertEquals("Huddle, Wren is playing now", dockItemName("Huddle", null, "Wren is playing now"))
        val strings = java.io.File("src/main/res/values/strings_huddle.xml").readText()
        listOf(
            """<string name="huddle_title">Huddle</string>""",
            """<string name="huddle_header_not_joined">not joined yet</string>""",
            """<string name="huddle_header_playing">%1${'$'}s is playing now</string>""",
            """<item quantity="other">%d friends playing now</item>""",
        ).forEach { assertTrue(it, it in strings) }
        val button = huddleButton()
        assertTrue(button, "if (!live.joined) stringResource(R.string.huddle_header_not_joined) else null" in button)
        assertTrue(button, "1 -> stringResource(R.string.huddle_header_playing, live.playing.single())" in button)
        assertTrue(button, "else -> pluralStringResource(R.plurals.huddle_header_playing_count, live.playing.size, live.playing.size)" in button)
        // The pill is one Button named so; its word is shown, not read a second time.
        assertTrue(button, "modifier = Modifier.semantics { contentDescription = name }," in button)
        assertTrue(button, "modifier = Modifier.clearAndSetSemantics {})" in button)
    }

    @Test
    fun `every device test that draws a bar root's page gives it the navigator its header's Huddle opens with`() {
        // AppShell provides it to every real page; a device test drawing a root without it would crash in its header.
        val roots = Regex("""\b(LibraryPage|PlaylistsPage|SearchPage|BooksPage|ToolsScreen)\(|\b(QueuePage|CollectionPage|ListeningPage)\([^\n]*root = true|\b(DownloadsPage|HuddlePage)\(onBack = null""")
        val tests = java.io.File("src/androidTest/java/app/lyrify").walk().filter { it.extension == "kt" }.associate { it.name to it.readText() }.filterValues { roots.containsMatchIn(it) }
        assertTrue(tests.keys.toString(), "ToolsScreenDeviceTest.kt" in tests && "M3uScreensDeviceTest.kt" in tests)
        tests.forEach { (name, text) -> assertTrue(name, "LocalNavigator provides" in text) }
    }

    @Test
    fun `Tools gets a dot when Check these, Duplicates or the AI need the user`() {
        assertFalse(toolsDot(checks = 0, duplicates = 0, aiAttention = false))
        assertTrue(toolsDot(checks = 3, duplicates = 0, aiAttention = false))
        assertTrue(toolsDot(checks = 0, duplicates = 4, aiAttention = false))
        assertTrue(toolsDot(checks = 0, duplicates = 0, aiAttention = true))
    }

    @Test
    fun `a dock item's name folds in its dot`() {
        assertEquals("Tools, Something needs you", dockItemName("Tools", "Something needs you"))
        assertEquals("Library", dockItemName("Library", null))
    }
}
