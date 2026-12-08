package app.lyrify.ui

import android.graphics.Paint
import android.os.Build
import android.os.SystemClock
import android.text.SpannableString
import android.text.Spanned
import android.text.style.LineHeightSpan
import android.util.TypedValue
import android.view.ActionMode
import android.view.Gravity
import android.view.InputDevice
import android.view.Menu
import android.view.MenuItem
import android.view.MotionEvent
import android.widget.TextView
import androidx.compose.foundation.Image
import androidx.compose.foundation.border
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.aspectRatio
import androidx.compose.foundation.layout.calculateEndPadding
import androidx.compose.foundation.layout.calculateStartPadding
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.MutableState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.snapshotFlow
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.drawBehind
import androidx.compose.ui.draw.drawWithContent
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.layer.drawLayer
import androidx.compose.ui.graphics.rememberGraphicsLayer
import androidx.compose.ui.graphics.toArgb
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.LocalFontFamilyResolver
import androidx.compose.ui.platform.LocalLayoutDirection
import androidx.compose.ui.platform.LocalResources
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.heading
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.font.resolveAsTypeface
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.TextUnitType
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.isSpecified
import androidx.compose.ui.viewinterop.AndroidView
import androidx.core.view.ViewCompat
import androidx.core.view.doOnLayout
import androidx.core.widget.NestedScrollView
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import app.lyrify.Lyrify
import app.lyrify.R
import app.lyrify.data.LedgerEntry
import app.lyrify.player.PlayerUi
import app.lyrify.settings.LibrarySettings
import kotlinx.coroutines.CoroutineStart
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.flow.drop
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

// The lyrics' own text menu (user feedback 2026-11-25, items 94 and 123): selected lyrics get your phone's text menu,
// Copy, Share, Select all and its translator (Android's PROCESS_TEXT, offered when a translator app is installed;
// AndroidManifest.xml's <queries> lets KJB see it), and KJB's Quote (the words as a picture with the song) and Copy all
// lyrics (the words as Share's "As text" has them). The text is a platform TextView: Compose's text menu (foundation
// 1.12) has no Share, and an item of KJB's own there is not handed the words selected. KJB translates nothing itself
// and nothing goes online. Lyrics text is never logged.

/**
 * A synced line held to select its words ([SyncedLyrics]): its index, how far from the top its words showed (px), and
 * where the finger held (px in the lines' frame), null for TalkBack's hold, which has no finger.
 */
internal data class HeldLine(val line: Int, val top: Int, val finger: Offset?)

/** Quote's [words] with the song they are from: its file ([path], the cover), [title] and [artist]. */
data class Quote(val words: String, val path: String, val title: String, val artist: String?)

/**
 * [lines] of the song [ui] plays as one selectable text in a scroll of its own, drawn with [style] and [align] and [gap]
 * under each line, inside [padding]: holding a word selects it with your phone's text menu, plus Quote (its card in
 * [quote], the lyrics view's above its kinds of lyrics, fx12) and Copy all lyrics ([entry], the song's ledger entry, finds
 * the words as "As text" does). Not [enabled]: nothing to select (the
 * panel turning away). The edges dissolve when [fade]s, as the synced lines' do. A [held] synced line opens where its
 * words showed, with the held word selected; then the text is done ([onDone]) once nothing is selected and no Quote is
 * open, on a tap, or when the next song's lyrics come. TalkBack: Quote and Copy all lyrics are actions of the text.
 */
@Composable
internal fun SelectableLyrics(
    lines: List<String>,
    style: TextStyle,
    align: TextAlign,
    gap: Dp,
    padding: PaddingValues,
    ui: PlayerUi,
    entry: LedgerEntry?,
    quote: MutableState<Quote?>,
    enabled: Boolean = true,
    fade: Boolean = false,
    held: HeldLine? = null,
    onHighlight: ((from: Int, to: Int) -> Unit)? = null,
    onDone: (() -> Unit)? = null,
) {
    val context = LocalContext.current
    val resources = LocalResources.current
    val toasts = LocalToasts.current
    val scope = rememberCoroutineScope()
    val density = LocalDensity.current
    val direction = LocalLayoutDirection.current
    val store = remember(context) { Lyrify.settings(context) }
    val library = store.settings.collectAsStateWithLifecycle(initialValue = null).value?.library ?: LibrarySettings()
    val path = ui.item.song.path
    val title = shownTitle(ui, library)
    val artist = ui.named?.artist
    val typeface by LocalFontFamilyResolver.current.resolveAsTypeface(style.fontFamily, style.fontWeight ?: FontWeight.Normal)
    val ink = MaterialTheme.colorScheme.onSurface.toArgb()
    val accent = LocalBrandColors.current.highlight
    val done by rememberUpdatedState(onDone)
    // A Camp's Highlight for everyone (cu1), in the text menu and TalkBack's: the first and last line the selection touches,
    // or the held line if TalkBack invokes the action with no selection.
    val highlight by rememberUpdatedState(onHighlight)
    val heldLine by rememberUpdatedState(held?.line)
    val highlightSelected = { text: TextView ->
        val action = highlight
        when {
            action == null -> false
            text.selectionStart < 0 || text.selectionEnd < 0 -> heldLine?.let { line -> action(line, line); true } ?: false
            else -> {
                val from = minOf(text.selectionStart, text.selectionEnd)
                val to = maxOf(text.selectionStart, text.selectionEnd)
                val words = text.text
                action(words.subSequence(0, from).count { it == '\n' }, words.subSequence(0, maxOf(from, to - 1)).count { it == '\n' })
                true
            }
        }
    }
    // Quote's card ([quote], the lyrics view's, so it outlives these lines; it keeps its song when the next one starts)
    // closed: it ended the selection, and a held line's text is done with it.
    LaunchedEffect(quote) { snapshotFlow { quote.value == null }.drop(1).collect { closed -> if (closed) done?.invoke() } }
    // The text menu's and TalkBack's Quote and Copy all lyrics, with the song shown now.
    val quoteSelected by rememberUpdatedState { text: TextView ->
        val from = minOf(text.selectionStart, text.selectionEnd).coerceAtLeast(0)
        quoteOf(text.text.subSequence(from, maxOf(text.selectionStart, text.selectionEnd).coerceAtLeast(from)))?.also { quote.value = Quote(it, path, title, artist) } != null
    }
    // The menu closing ends a held line's text, and this scope with it: started at once, the words are copied all the same.
    val copyAll by rememberUpdatedState {
        scope.launch(start = CoroutineStart.UNDISPATCHED) {
            withContext(NonCancellable) {
                val all = lyricsTextOf(context, path, title, artist, entry)
                if (all == null) {
                    toasts.say(resources, Shared.NoLyrics)
                } else {
                    copy(context.applicationContext, resources.getString(R.string.lyrics_copy_all), all)
                    // Android 13 and later show their own note when something is copied.
                    if (Build.VERSION.SDK_INT < Build.VERSION_CODES.TIRAMISU) toasts.say(resources, R.string.lyrics_copied)
                }
            }
        }
    }
    AndroidView(
        factory = { made ->
            NestedScrollView(made).apply {
                // The player's drag down takes a pull at the top, as from the synced lines (Compose's nested scroll interop).
                ViewCompat.setNestedScrollingEnabled(this, true)
                val text = TextView(made).apply text@{
                    setTextIsSelectable(true)
                    highlightColor = accent.copy(alpha = SELECTED_ALPHA).toArgb()
                    textSelectHandleLeft?.let { setTextSelectHandleLeft(it.mutate().apply { setTint(accent.toArgb()) }) }
                    textSelectHandleRight?.let { setTextSelectHandleRight(it.mutate().apply { setTint(accent.toArgb()) }) }
                    textSelectHandle?.let { setTextSelectHandle(it.mutate().apply { setTint(accent.toArgb()) }) }
                    customSelectionActionModeCallback = object : ActionMode.Callback {
                        override fun onCreateActionMode(mode: ActionMode, menu: Menu): Boolean {
                            // After your phone's own Copy, Share and Select all, before the apps it lists (a translator).
                            menu.add(Menu.NONE, QUOTE_ITEM, KJB_ITEMS_ORDER, R.string.lyrics_quote)
                            menu.add(Menu.NONE, COPY_ALL_ITEM, KJB_ITEMS_ORDER + 1, R.string.lyrics_copy_all)
                            if (highlight != null) menu.add(Menu.NONE, HIGHLIGHT_ITEM, KJB_ITEMS_ORDER + 2, R.string.camp_cue_highlight)
                            return true
                        }

                        override fun onPrepareActionMode(mode: ActionMode, menu: Menu): Boolean = false

                        override fun onActionItemClicked(mode: ActionMode, item: MenuItem): Boolean {
                            when (item.itemId) {
                                QUOTE_ITEM -> quoteSelected(this@text)
                                COPY_ALL_ITEM -> copyAll()
                                HIGHLIGHT_ITEM -> highlightSelected(this@text)
                                else -> return false
                            }
                            mode.finish()
                            return true
                        }

                        // The selection is gone once the menu is (a tap elsewhere, Back, an item): a held line's text is done,
                        // unless Quote's card is open over it. Asked after the platform has cleared the selection.
                        override fun onDestroyActionMode(mode: ActionMode) {
                            post { if (!hasSelection() && quote.value == null) done?.invoke() }
                        }
                    }
                    ViewCompat.addAccessibilityAction(this, made.getString(R.string.lyrics_quote)) { view, _ -> quoteSelected(view as TextView) }
                    ViewCompat.addAccessibilityAction(this, made.getString(R.string.lyrics_copy_all)) { _, _ ->
                        copyAll()
                        true
                    }
                    if (onHighlight != null) {
                        ViewCompat.addAccessibilityAction(this, made.getString(R.string.camp_cue_highlight)) { view, _ -> highlightSelected(view as TextView) }
                    }
                    // A tap on a held line's text, nothing selected: back to the lines that follow the song.
                    if (onDone != null) setOnClickListener { done?.invoke() }
                }
                addView(text)
                held?.let { (index, top, finger) ->
                    doOnLayout {
                        val layout = text.layout ?: return@doOnLayout
                        val line = layout.getLineForOffset(lines.take(index).sumOf { it.length + 1 })
                        scrollTo(0, text.totalPaddingTop + layout.getLineTop(line) - top)
                        // The word under the finger (TalkBack's hold: the middle of the line), selected as a hold on the text
                        // selects it, with your phone's text menu. The finger itself stays with the lines it held.
                        val x = finger?.x ?: (text.totalPaddingLeft + (layout.getLineLeft(line) + layout.getLineRight(line)) / 2)
                        val y = finger?.let { it.y + scrollY } ?: (text.totalPaddingTop + (layout.getLineTop(line) + layout.getLineBottom(line)) / 2f)
                        val at = SystemClock.uptimeMillis()
                        listOf(MotionEvent.ACTION_DOWN, MotionEvent.ACTION_UP).forEach { action ->
                            val event = MotionEvent.obtain(at, SystemClock.uptimeMillis(), action, x, y, 0).apply { source = InputDevice.SOURCE_TOUCHSCREEN }
                            text.dispatchTouchEvent(event)
                            event.recycle()
                            if (action == MotionEvent.ACTION_DOWN) {
                                // The hold, at once: the platform's own would wait for a second one.
                                text.cancelLongPress()
                                text.performLongClick(x, y)
                            }
                        }
                    }
                }
            }
        },
        update = { scroll ->
            val text = scroll.getChildAt(0) as TextView
            scroll.isVerticalFadingEdgeEnabled = fade
            scroll.setFadingEdgeLength(with(density) { LYRICS_FADE.roundToPx() })
            text.isEnabled = enabled
            text.typeface = typeface
            text.setTextSize(TypedValue.COMPLEX_UNIT_PX, with(density) { style.fontSize.toPx() })
            if (style.lineHeight.isSpecified) text.setLineHeight(with(density) { style.lineHeight.roundToPx() })
            text.letterSpacing = if (style.letterSpacing.type == TextUnitType.Em) style.letterSpacing.value else 0f
            text.setTextColor(ink)
            text.gravity = if (align == TextAlign.Center) Gravity.CENTER_HORIZONTAL else Gravity.START
            with(density) {
                text.setPaddingRelative(
                    padding.calculateStartPadding(direction).roundToPx(),
                    padding.calculateTopPadding().roundToPx(),
                    padding.calculateEndPadding(direction).roundToPx(),
                    padding.calculateBottomPadding().roundToPx(),
                )
            }
            val words = lines.joinToString("\n")
            if (text.text.toString() != words) {
                // The next song's lyrics: a held line's text is done, after Quote's card if one is open over it.
                if (held != null && text.text.isNotEmpty() && quote.value == null) scroll.post { done?.invoke() }
                val gapPx = with(density) { gap.roundToPx() }
                val spans = SpannableString(words)
                var start = 0
                lines.forEach { line ->
                    val end = minOf(start + line.length + 1, words.length)
                    spans.setSpan(LineGap(gapPx), start, end, Spanned.SPAN_EXCLUSIVE_EXCLUSIVE)
                    start = end
                }
                text.setText(spans, TextView.BufferType.SPANNABLE)
                // Another song's lyrics start at their top.
                if (held == null) scroll.scrollTo(0, 0)
            }
        },
        modifier = Modifier.fillMaxSize(),
    )
}

/** Room under a line's last row ([px]), as the separate lines of the lyrics views have between them. */
private class LineGap(private val px: Int) : LineHeightSpan {
    override fun chooseHeight(text: CharSequence, start: Int, end: Int, spanstartv: Int, lineHeight: Int, fm: Paint.FontMetricsInt) {
        if (end >= (text as Spanned).getSpanEnd(this)) {
            fm.descent += px
            fm.bottom += px
        }
    }
}

/** The selection's tint: the accent, light enough for the words to read through it. */
private const val SELECTED_ALPHA = 0.32f

/** Quote and Copy all lyrics in the text menu: their ids, and their place after your phone's own items. */
private const val QUOTE_ITEM = 1
private const val COPY_ALL_ITEM = 2
private const val HIGHLIGHT_ITEM = 3
private const val KJB_ITEMS_ORDER = 50

/**
 * Quote: the [quote] as a picture to share (Insights' pictures' look, 9:16): KJB's mark, the words large ([quoteSize]),
 * the song's cover, title and artist, and "Made with KJB"; drawn here as it is shared, with Share under it.
 */
@Composable
internal fun QuoteSheet(quote: Quote, onDismiss: () -> Unit) {
    val context = LocalContext.current
    val resources = LocalResources.current
    val toasts = LocalToasts.current
    val scope = rememberCoroutineScope()
    val layer = rememberGraphicsLayer()
    val size = quoteSize(quote.words)
    LyrifySheet(
        onDismiss = onDismiss,
        spacing = 12.dp,
        footer = {
            LyrifyButton(
                stringResource(R.string.insights_share),
                onClick = { scope.launch { toasts.say(resources, sharePicture(context, layer, "quote", quote.title)) } },
                Modifier.fillMaxWidth(),
                icon = R.drawable.ic_share,
            )
        },
    ) {
        Text(stringResource(R.string.lyrics_quote), style = MaterialTheme.typography.titleLarge, modifier = Modifier.semantics { heading() })
        Column(
            Modifier
                .align(Alignment.CenterHorizontally)
                .width(QUOTE_CARD_WIDTH)
                .aspectRatio(9f / 16f)
                .drawWithContent {
                    layer.record { this@drawWithContent.drawContent() }
                    drawLayer(layer)
                }
                .clip(RoundedCornerShape(26.dp))
                .drawBehind { introGround() }
                .semantics(mergeDescendants = true) {}
                .padding(start = 16.dp, end = 16.dp, top = 18.dp, bottom = 14.dp),
        ) {
            Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                Image(painterResource(R.drawable.kjb_default_cover), contentDescription = null, modifier = Modifier.size(24.dp).clip(RoundedCornerShape(7.dp)).border(1.dp, BrandBlackBorder, RoundedCornerShape(7.dp)))
                Text(stringResource(R.string.lyrics_quote_kicker).uppercase(), style = CardKicker, color = StoryKicker, maxLines = 1, overflow = TextOverflow.Ellipsis)
            }
            Box(Modifier.weight(1f).fillMaxWidth().padding(vertical = 14.dp), contentAlignment = Alignment.CenterStart) {
                Text(quote.words, style = display(size, size * 4 / 3, -0.02, weight = 650), color = BrandLilac, overflow = TextOverflow.Ellipsis)
            }
            Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(10.dp)) {
                SongCover(SongArt(quote.path), size = 40.dp, shape = RoundedCornerShape(10.dp))
                Column(Modifier.weight(1f)) {
                    Text(quote.title, style = body(13f, 17, 600), color = BrandLilac, maxLines = 1, overflow = TextOverflow.Ellipsis)
                    quote.artist?.takeIf(String::isNotBlank)?.let { Text(it, style = body(12f, 15), color = BrandLilac.copy(alpha = 0.75f), maxLines = 1, overflow = TextOverflow.Ellipsis) }
                }
            }
            Text(stringResource(R.string.insights_picture_footer), style = body(11f, 14, 600), color = BrandLilac.copy(alpha = 0.78f), modifier = Modifier.padding(top = 12.dp))
        }
    }
}

/** Quote's card on screen, as wide as Insights' pictures. */
private val QUOTE_CARD_WIDTH = 260.dp
