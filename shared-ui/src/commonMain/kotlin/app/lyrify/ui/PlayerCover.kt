@file:OptIn(ExperimentalObjCRefinement::class)

package app.lyrify.ui

import androidx.compose.animation.Crossfade
import androidx.compose.animation.core.Animatable
import androidx.compose.animation.core.LinearEasing
import androidx.compose.animation.core.StartOffset
import androidx.compose.animation.core.StartOffsetType
import androidx.compose.animation.core.animate
import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.animation.core.infiniteRepeatable
import androidx.compose.animation.core.snap
import androidx.compose.animation.core.tween
import androidx.compose.foundation.MarqueeAnimationMode
import androidx.compose.foundation.background
import androidx.compose.foundation.basicMarquee
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.gestures.awaitEachGesture
import androidx.compose.foundation.gestures.awaitFirstDown
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxScope
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.offset
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.wrapContentHeight
import androidx.compose.foundation.layout.wrapContentWidth
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.material3.minimumInteractiveComponentSize
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.derivedStateOf
import androidx.compose.runtime.getValue
import androidx.compose.runtime.key
import androidx.compose.runtime.mutableFloatStateOf
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.MotionDurationScale
import androidx.compose.ui.draw.BlurredEdgeTreatment
import androidx.compose.ui.draw.alpha
import androidx.compose.ui.draw.blur
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.clipToBounds
import androidx.compose.ui.draw.drawWithContent
import androidx.compose.ui.draw.shadow
import androidx.compose.ui.focus.focusProperties
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.BlendMode
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.CompositingStrategy
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.input.pointer.PointerEventPass
import androidx.compose.ui.input.pointer.changedToUp
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.input.pointer.positionChange
import androidx.compose.ui.layout.LayoutCoordinates
import androidx.compose.ui.layout.onGloballyPositioned
import androidx.compose.ui.layout.onSizeChanged
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.LocalLayoutDirection
import androidx.compose.ui.semantics.CustomAccessibilityAction
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.clearAndSetSemantics
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.customActions
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.semantics.text
import androidx.compose.ui.text.LinkAnnotation
import androidx.compose.ui.text.SpanStyle
import androidx.compose.ui.text.TextLinkStyles
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.buildAnnotatedString
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.rememberTextMeasurer
import androidx.compose.ui.text.style.ResolvedTextDirection
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextDirection
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.text.withLink
import androidx.compose.ui.text.withStyle
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.IntOffset
import androidx.compose.ui.unit.LayoutDirection
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import app.lyrify.books.BookNow
import app.lyrify.books.Chapter
import app.lyrify.library.albumKey
import app.lyrify.player.PlayerUi
import app.lyrify.player.QueueItem
import app.lyrify.player.SourceKind
import app.lyrify.settings.LibrarySettings
import app.lyrify.sharedui.Res
import app.lyrify.sharedui.book_chapter
import app.lyrify.sharedui.book_chapter_of
import app.lyrify.sharedui.book_cover
import app.lyrify.sharedui.open_queue
import app.lyrify.sharedui.player_cover
import app.lyrify.sharedui.player_lyrics_chip
import app.lyrify.sharedui.player_menu_album
import app.lyrify.sharedui.player_menu_artist
import app.lyrify.sharedui.player_no_album
import app.lyrify.sharedui.player_no_artist
import app.lyrify.sharedui.player_not_on_phone
import app.lyrify.sharedui.player_show_lyrics
import app.lyrify.sinceBootNanos
import kotlin.experimental.ExperimentalObjCRefinement
import kotlin.math.ceil
import kotlin.math.roundToInt
import kotlin.native.HiddenFromObjC
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import org.jetbrains.compose.resources.stringResource

// The top of the player: the cover with its swipe and its Lyrics chip, the title and links under it, and the cover's glow
// behind them. PlayerView (PlayerScreen.kt) lays them out; the swipe's rules are PlayerRules.kt's.

/**
 * Behind the top of the player: the cover blurred into a glow that fades into the page by 60% of the height, one
 * seamless gradient with no edge anywhere (the glow and its tint are masked to nothing, never cut at a box's edge), light
 * or dark. It cross-fades from song to song (a song read ahead shows at once) and to a cover Covers & tags changed; it
 * is drawn from a small image (the blur hides it) kept apart from the cover's own sizes (`backdropRequest` in :app), and only
 * once the player has finished growing out of the Now bar, so the transform never re-blurs on every frame. By the
 * library's [mediaStoreId] when it has one. Android 11 has no blur: there it is a soft gradient from the primary
 * container, as Companion Now's (`CoverBackdrop`), never the small cover sharp at the screen's width (u2fix).
 */
@Composable
fun Backdrop(path: String, mediaStoreId: Long?) {
    val surface = MaterialTheme.colorScheme.background
    val reduced = LocalReducedMotion.current
    val container = LocalContainer.current
    val arriving = container != null && container.visibility.transition.run { currentState != targetState }
    val shown by animateFloatAsState(if (arriving) 0f else 1f, motion(tween(Motion.FADE_IN_MS * 2), reduced), label = "backdrop")
    // Keyed by the cover's version too: a cover Covers & tags changed cross-fades in, never the old glow from memory. A
    // song whose small cover is in memory (read ahead before a skip, PW3) shows at once, as the player's cover does.
    val art = backdropArt(path, mediaStoreId)
    val colors = MaterialTheme.colorScheme
    Crossfade(art.takeIf { blurs }, Modifier.fillMaxWidth().fillMaxHeight(BACKDROP_SHARE).graphicsLayer { alpha = shown }, animationSpec = if (coverPort.backdropReady(art)) snap() else tween(if (reduced) Motion.REDUCED_MS else Motion.OPEN_MS), label = "backdrop") { cover ->
        Box(
            Modifier
                .fillMaxSize()
                .graphicsLayer { compositingStrategy = CompositingStrategy.Offscreen }
                .drawWithContent {
                    drawContent()
                    // The prototype's tint keeps the top bar readable over any cover.
                    drawRect(Brush.verticalGradient(0f to surface.copy(alpha = 0.72f), 0.3f to surface.copy(alpha = 0.24f), 0.66f to surface.copy(alpha = 0.34f), 1f to surface.copy(alpha = 0.6f)))
                    // Then all of it fades to nothing, smoothly, so the page shows through with no line.
                    drawRect(Brush.verticalGradient(0f to Color.Black, 0.4f to Color.Black, 0.7f to Color.Black.copy(alpha = 0.55f), 0.88f to Color.Black.copy(alpha = 0.15f), 1f to Color.Transparent), blendMode = BlendMode.DstIn)
                },
        ) {
            if (cover != null) {
                coverPort.Cover(
                    cover,
                    CoverAt.BACKDROP,
                    Modifier
                        .fillMaxSize()
                        .graphicsLayer {
                            scaleX = 1.5f
                            scaleY = 1.5f
                        }
                        .blur(46.dp, BlurredEdgeTreatment.Unbounded)
                        .alpha(0.7f),
                )
            } else {
                Box(Modifier.fillMaxSize().background(Brush.verticalGradient(listOf(colors.primaryContainer, colors.surface))))
            }
        }
    }
}

/** The song sliding in after a completed skip: the cover stays aside until the player plays it. */
private data class Landing(val way: SkipWay, val item: QueueItem)

/**
 * The cover and its swipe ([swipeAxis] to [settleShift]): it follows the finger and tilts; the next or previous song's
 * cover rides in beside it from the screen's edge; past [SWIPE_SKIP_DP] it finishes the way (the prototype's 0.2 s ease)
 * and only then plays that song, with the incoming cover already in place, so nothing jumps. Short of it, or with no
 * song to slide in (Previous starting the song over, the end of the queue), it springs back. In a [book] it goes by
 * chapter, as [onNext] and [onPrevious] do there: the part they go to slides in, and for a chapter in the same file the
 * cover springs back. A tap flips to the lyrics
 * ([onFlip]; null for a book: no tap, no chip). The turn starts at once, never waiting for a second tap: one soon after
 * turns it back ([onFlipBack]) and makes the song a favourite ([doubleTapFavourite]; a book's part too, as its heart
 * does). A drag down is the player's own (`PlayerFrame`): the cover lets it go, and settles back if it was still moving.
 */
@Composable
fun CoverFace(
    ui: PlayerUi,
    side: Dp,
    area: Dp,
    enabled: Boolean,
    onFlip: (() -> Unit)?,
    onNext: () -> Unit,
    onPrevious: () -> Unit,
    book: BookNow? = null,
    onFlipBack: () -> Unit = {},
) {
    val density = LocalDensity.current
    val reduced = LocalReducedMotion.current
    val chrome = LocalChromeColors.current
    val scope = rememberCoroutineScope()
    val travel = with(density) { coverTravel(area.toPx(), side.toPx(), PLAYER_EDGE.toPx()) }
    val shape = RoundedCornerShape(COVER_CORNER)
    val shadow = with(density) { COVER_SHADOW.toPx() }
    val settle = motion(tween<Float>(Motion.SETTLE_MS, easing = Motion.Ease), reduced)
    // The cover's place in px: the finger's while it drags, then the settling animation's.
    val shift = remember { Animatable(0f) }
    var dragging by remember { mutableStateOf<Float?>(null) }
    var landing by remember { mutableStateOf<Landing?>(null) }
    val arrived = landing?.item?.uid == ui.item.uid
    LaunchedEffect(arrived) {
        if (arrived) {
            shift.snapTo(0f)
            landing = null
        }
    }
    // A song the player did not move to (one it could not play): the cover comes back after a moment.
    LaunchedEffect(landing) {
        if (landing == null) return@LaunchedEffect
        delay(LANDING_WAIT_MS)
        landing = null
        shift.animateTo(0f, settle)
    }
    val latest by rememberUpdatedState(ui)
    val actions by rememberUpdatedState(listOf(onNext, onPrevious))
    val latestBook by rememberUpdatedState(book)
    val place = { if (arrived) 0f else dragging ?: shift.value }
    // Which side the cover is moving to changes rarely; reading it so does not recompose on every pixel.
    val moving by remember { derivedStateOf { comingFrom(dragging ?: shift.value) } }
    val way = if (arrived) null else landing?.way ?: moving
    val beside = remember(moving, ui.item.uid, ui.queue, ui.repeat, book) {
        moving?.let { incoming(ui, it, ui.positionAt(sinceBootNanos() / 1_000_000), book) }
    }
    val neighbour = if (arrived) null else landing?.item ?: beside
    val label = stringResource(if (onFlip != null) Res.string.player_cover else Res.string.book_cover, ui.named?.title ?: ui.item.song.path.substringAfterLast('/'))
    val graph = LocalUiGraph.current
    val incoming by remember(graph) { graph.songFiles.incoming }.collectAsStateWithLifecycle()
    val streaming by remember(graph) { graph.songFiles.streaming }.collectAsStateWithLifecycle()
    val reason = campWaitWords(ui.item.song, incoming, streaming, rememberCampView())
    val wait = campWaitText(reason)
    // A double tap on a temporary copy the host lets this phone keep asks to save it, then loves the saved song (fx14); asked
    // of this song only.
    var saving by remember(ui.item.song) { mutableStateOf(false) }
    val taps = LocalDoubleTaps.current
    Box(Modifier.fillMaxSize()) {
        if (neighbour != null && way != null) {
            val from = if (way == SkipWay.NEXT) travel else -travel
            Box(
                Modifier
                    .fillMaxSize()
                    .graphicsLayer {
                        translationX = place() + from
                        shadowElevation = shadow
                        this.shape = shape
                        ambientShadowColor = chrome.shadowStrong
                        spotShadowColor = chrome.shadowStrong
                    },
            ) { SongCover(SongArt(neighbour.song.path, ui.library?.resolver?.find(neighbour.song)?.ref?.mediaStoreId), size = side, shape = shape) }
        }
        Box(
            Modifier
                .fillMaxSize()
                .graphicsLayer {
                    val x = place()
                    translationX = x
                    rotationZ = coverTilt(x / COVER_FOLLOW / density.density)
                    shadowElevation = shadow
                    this.shape = shape
                    ambientShadowColor = chrome.shadowStrong
                    spotShadowColor = chrome.shadowStrong
                }
                .clip(shape)
                .pointerInput(enabled) {
                    if (!enabled) return@pointerInput
                    awaitEachGesture {
                        val down = awaitFirstDown(requireUnconsumed = false)
                        val startedOn = latest.item.uid
                        val start = shift.value
                        scope.launch { shift.stop() }
                        var axis: SwipeAxis? = null
                        var moved = Offset.Zero
                        var lifted = false
                        while (true) {
                            val change = awaitPointerEvent().changes.firstOrNull { it.id == down.id } ?: break
                            if (change.changedToUp()) {
                                lifted = true
                                break
                            }
                            moved += change.positionChange()
                            if (axis == null) axis = swipeAxis(moved.x / density.density, moved.y / density.density)
                            if (axis == SwipeAxis.SIDEWAYS) {
                                change.consume()
                                dragging = start + coverShift(moved.x)
                                continue
                            }
                            if (axis == null) {
                                // Not clear yet: wait and see, unless the player's drag down took this move first.
                                awaitPointerEvent(PointerEventPass.Final)
                                if (!change.isConsumed) continue
                            }
                            // Down: the player's drag (`PlayerFrame`), never a skip. A cover the finger caught on its way
                            // goes back, as after a tap.
                            if (landing == null && shift.value != 0f) scope.launch { shift.animateTo(0f, settle) }
                            return@awaitEachGesture
                        }
                        val outcome = if (lifted) swipeOutcome(axis, moved.x / density.density) else SwipeOutcome.Return
                        val from = dragging ?: shift.value
                        val now = latest
                        val coming = (outcome as? SwipeOutcome.Skip)?.let { incoming(now, it.way, now.positionAt(sinceBootNanos() / 1_000_000), latestBook) }
                        val (next, previous) = actions
                        scope.launch {
                            shift.snapTo(from)
                            dragging = null
                            shift.animateTo(settleShift(outcome, slides = coming != null, travel = travel), settle)
                            if (outcome !is SwipeOutcome.Skip) return@launch
                            // The song changes only now, with its cover in place, and only if nothing else moved it meanwhile.
                            when (settledSwipe(startedOn, latest.item.uid, coming?.uid)) {
                                Settled.SKIP -> {
                                    if (coming != null) landing = Landing(outcome.way, coming)
                                    if (outcome.way == SkipWay.NEXT) next() else previous()
                                }
                                Settled.LANDED -> landing = coming?.let { Landing(outcome.way, it) }
                                Settled.RETURN -> shift.animateTo(0f, settle)
                            }
                        }
                    }
                }
                // This phone's own copy (a Camp song still arriving has none yet: no heart, the reason said; fx5).
                .doubleTapFavourite((campOwnSong(ui.item.song, incoming)?.let(FavouriteTarget::Song) ?: FavouriteTarget.Unavailable(wait, if (reason == CampWait.DOWNLOAD) glyph(Glyph.DOWNLOAD) else glyph(Glyph.INFO), ask = { saving = true }.takeIf { reason == CampWait.SAVE_ASK || reason == CampWait.KEEP_ASK })).takeIf { enabled }, onSecond = onFlipBack.takeIf { onFlip != null })
                .then(if (onFlip != null) Modifier.clickable(enabled = enabled, role = Role.Button, onClick = onFlip) else Modifier)
                .semantics { contentDescription = label },
        ) {
            // Its corners follow its size, so growing out of the Now bar's orb or shrinking into it, it rounds smoothly.
            SongCover(SongArt(ui.item.song.path, ui.song?.ref?.mediaStoreId), containerCover(LocalContainer.current), size = side, shape = remember(side) { CoverShape(COVER_CORNER, side) }, at = CoverAt.PLAYER)
        }
        if (onFlip != null) FlipChip(Modifier.align(Alignment.BottomEnd).padding(12.dp), enabled, onFlip)
    }
    if (saving) CampSaveAsk(ui.item.song, onDismiss = { saving = false }) { saved -> taps?.favourite(FavouriteTarget.Song(saved)) }
}

/**
 * The "Lyrics" chip on the cover's corner: the visible twin of a tap on the cover. One line, as wide as its word, even on
 * a cover too small for it (fx5: over the Camp's small cover on 4.2 r4 it broke into "Lyri / cs").
 */
@Composable
private fun FlipChip(modifier: Modifier, enabled: Boolean, onFlip: () -> Unit) {
    val chrome = LocalChromeColors.current
    val label = stringResource(Res.string.player_show_lyrics)
    Row(
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(6.dp),
        modifier = modifier
            .wrapContentWidth(Alignment.End, unbounded = true)
            .minimumInteractiveComponentSize()
            .heightIn(min = 36.dp)
            .shadow(6.dp, CircleShape, ambientColor = chrome.shadow, spotColor = chrome.shadow)
            .clip(CircleShape)
            .background(chrome.glassSolid, CircleShape)
            .border(1.dp, chrome.glassEdge, CircleShape)
            .clickable(enabled = enabled, role = Role.Button, onClick = onFlip)
            .semantics { contentDescription = label }
            .padding(start = 10.dp, end = 14.dp, top = 8.dp, bottom = 8.dp),
    ) {
        Icon(painterOf(glyph(Glyph.LYRICS)), contentDescription = null, tint = LocalBrandColors.current.highlight, modifier = Modifier.size(18.dp))
        Text(stringResource(Res.string.player_lyrics_chip), style = MaterialTheme.typography.labelLarge, fontWeight = FontWeight.SemiBold, maxLines = 1)
    }
}

/**
 * The title, across the player's whole width, centred (fx5, the owner's 4.2 r4 test: Share and Send squeezed it; they are
 * the "⋯" sheet's first tiles, and a Camp's More), then "Artist · Album" as one line of words, the artist first: each tag
 * opens its page (a tag of several artists asks which first), in the secondary ink and without an underline; a missing
 * tag shows its placeholder ("No artist", "No album") in the quieter ink and does nothing ([metaLine]). A song that is
 * not on the phone says so. In a Camp (4.5, the owner's mockup) the [react] button ends the title's row (laid out at
 * [onTitleRow]), as much room kept at its start, so the title keeps the middle, and with it the [face] of who added the
 * song starts the row in that room (design 1B); both reach past the row's top and foot, so the row is no taller than the
 * title and the cover keeps its size. Each is one line, and one too long for its width scrolls the way its words read
 * while the player is [onTop], each song from its start; with Reduce motion it ends in dots instead, the title on up to
 * two lines out of a Camp.
 */
@Composable
fun TitleAndLinks(ui: PlayerUi, settings: LibrarySettings, book: BookNow?, react: (@Composable () -> Unit)? = null, face: (@Composable BoxScope.() -> Unit)? = null, onTop: Boolean = true, onTitleRow: (LayoutCoordinates) -> Unit = {}, onChapters: () -> Unit) {
    val nav = LocalNavigator.current
    val colors = MaterialTheme.colorScheme
    val song = ui.song
    // Covered or closing, long lines hold still at their start, laid out the same; with Reduce motion they end in dots.
    val moves = !LocalReducedMotion.current
    val scrolls = huddleMoves() && onTop
    Box(Modifier.onGloballyPositioned(onTitleRow).fillMaxWidth().padding(top = 12.dp)) {
        // A book: the chapter playing, else the book's title.
        val title = book?.let { now -> if (now.chapter >= 0) chapterTitle(now.chapters, now.chapter) else now.book.title } ?: shownTitle(ui, settings)
        // A new marquee for each song, so it waits from its start again.
        key(ui.item.uid, title) {
            CompositionLocalProvider(LocalLayoutDirection provides wordsDirection(title)) {
                Text(
                    title,
                    style = MaterialTheme.typography.headlineSmall,
                    textAlign = TextAlign.Center,
                    // Two lines only with Reduce motion, and not in a Camp, as the mockup draws it: in its narrower row they would shrink the cover (fx10).
                    maxLines = if (react != null || moves) 1 else 2,
                    overflow = TextOverflow.Ellipsis,
                    modifier = Modifier
                        .fillMaxWidth()
                        .padding(horizontal = if (react != null) TOUCH else 0.dp)
                        // Clipped as the marquee draws, so its bounds (TalkBack's box) are the room it shows in, not its whole words.
                        // Not on top it waits for focus, which a title never takes, so it rests at its start.
                        .then(if (moves) Modifier.clipToBounds().basicMarquee(iterations = Int.MAX_VALUE, animationMode = if (scrolls) MarqueeAnimationMode.Immediately else MarqueeAnimationMode.WhileFocused, repeatDelayMillis = MARQUEE_PAUSE_MS, initialDelayMillis = MARQUEE_START_MS, velocity = MARQUEE_SPEED) else Modifier),
                )
            }
        }
        if (react != null) {
            Box(Modifier.matchParentSize().wrapContentHeight(unbounded = true), contentAlignment = Alignment.CenterEnd) {
                react()
                face?.invoke(this)
            }
        }
    }
    Row(horizontalArrangement = Arrangement.Center, verticalAlignment = Alignment.CenterVertically, modifier = Modifier.fillMaxWidth().heightIn(min = TOUCH)) {
        val opened = ui.opened
        if (song == null && opened != null && (opened.artist != null || opened.album != null)) {
            // A file another app opened that the library lacks (player/OpenedFiles.kt): its own tags, which open no page.
            val meta = metaLine(opened.artist, opened.album)
            val words = "${meta.artist.text ?: stringResource(Res.string.player_no_artist)} · ${meta.album.text ?: stringResource(Res.string.player_no_album)}"
            key(ui.item.uid, words) {
                CompositionLocalProvider(LocalLayoutDirection provides wordsDirection(words)) {
                    Text(
                        words,
                        style = MetaStyle,
                        color = colors.outline,
                        textAlign = TextAlign.Center,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis,
                        modifier = if (moves) Modifier.clipToBounds().basicMarquee(iterations = Int.MAX_VALUE, animationMode = if (scrolls) MarqueeAnimationMode.Immediately else MarqueeAnimationMode.WhileFocused, repeatDelayMillis = MARQUEE_PAUSE_MS, initialDelayMillis = MARQUEE_START_MS, velocity = MARQUEE_SPEED) else Modifier,
                    )
                }
            }
            return@Row
        }
        if (song == null) {
            // Without tags of its own, it says where it came from.
            PlayerLink(stringResource(if (ui.queue.source.kind == SourceKind.OPENED) Res.string.open_queue else Res.string.player_not_on_phone), onClick = null, Modifier)
            return@Row
        }
        if (book != null) {
            // "Chapter 7 of 22" opens the chapter sheet; a book without chapters shows its title.
            PlayerLink(chapterOf(book) ?: book.book.title, onChapters.takeIf { book.chapters.isNotEmpty() }, Modifier.weight(1f, fill = false))
            book.book.author?.let { author ->
                Text("·", style = MetaStyle, color = colors.onSurfaceVariant, modifier = Modifier.padding(horizontal = 8.dp))
                PlayerLink(author, onClick = null, Modifier.weight(1f, fill = false))
            }
            return@Row
        }
        val meta = metaLine(song.artist, song.album)
        // A tag of several artists asks which one first (ArtistNames.kt).
        val artists = remember(ui.library, song) { ui.library?.artistsOf(song)?.map { it.name }.orEmpty() }
        val album = albumKey(song)?.takeIf { meta.album.tappable }
        ArtistLink(artists, { nav.open(Page.Artist(it)) }) { go ->
            val tapped = TextLinkStyles(SpanStyle(color = colors.onSurfaceVariant, fontWeight = FontWeight.Medium), pressedStyle = SpanStyle(background = colors.onSurface.copy(alpha = 0.12f)))
            val line = buildAnnotatedString {
                val artist = meta.artist.text ?: stringResource(Res.string.player_no_artist)
                val onArtist = go?.takeIf { meta.artist.tappable }
                if (onArtist != null) withLink(LinkAnnotation.Clickable("artist", tapped) { onArtist() }) { append(artist) } else withStyle(SpanStyle(color = colors.outline)) { append(artist) }
                withStyle(SpanStyle(color = colors.onSurfaceVariant)) { append(" · ") }
                val name = meta.album.text ?: stringResource(Res.string.player_no_album)
                if (album != null) withLink(LinkAnnotation.Clickable("album", tapped) { nav.open(Page.Album(album)) }) { append(name) } else withStyle(SpanStyle(color = colors.outline)) { append(name) }
            }
            if (!moves) {
                CompositionLocalProvider(LocalLayoutDirection provides wordsDirection(line.text)) {
                    Text(line, style = MetaStyle, textAlign = TextAlign.Center, maxLines = 1, overflow = TextOverflow.Ellipsis, modifier = Modifier.padding(horizontal = 4.dp))
                }
                return@ArtistLink
            }
            // basicMarquee moves only the drawing, so a tap would open the name drawn there before: this line moves its
            // layout at the title's pace instead, and comes again a third of its room after its end to loop on.
            key(ui.item.uid, line.text) {
                val density = LocalDensity.current
                var room by remember { mutableIntStateOf(0) }
                var wide by remember { mutableIntStateOf(0) }
                var at by remember { mutableFloatStateOf(0f) }
                val gap = (room / 3f).roundToInt()
                val toArtist = stringResource(Res.string.player_menu_artist)
                val toAlbum = stringResource(Res.string.player_menu_album)
                LaunchedEffect(room, wide, scrolls) {
                    at = 0f
                    if (wide <= room || !scrolls) return@LaunchedEffect
                    val loop = wide + gap
                    // As basicMarquee's: endless, at the same pace whatever the phone's animation scale, the pause leading each
                    // loop and fast-forwarded to 1.5 s on the first.
                    withContext(object : MotionDurationScale { override val scaleFactor = 1f }) {
                        animate(
                            0f,
                            loop.toFloat(),
                            animationSpec = infiniteRepeatable(
                                tween(ceil(loop / with(density) { MARQUEE_SPEED.toPx() } * 1_000).toInt(), MARQUEE_PAUSE_MS, LinearEasing),
                                initialStartOffset = StartOffset(MARQUEE_PAUSE_MS - MARQUEE_START_MS, StartOffsetType.FastForward),
                            ),
                        ) { value, _ -> at = value }
                    }
                }
                CompositionLocalProvider(LocalLayoutDirection provides wordsDirection(line.text)) {
                    // TalkBack has the line here, in the room it shows in, with an action to each name's page (an action is run by its
                    // label, and a self-titled album has the artist's name); the moving words say nothing.
                    Box(
                        Modifier.padding(horizontal = 4.dp).onSizeChanged { room = it.width }.clipToBounds().clearAndSetSemantics {
                            text = line
                            customActions = line.getLinkAnnotations(0, line.length).map { range ->
                                val link = range.item as LinkAnnotation.Clickable
                                CustomAccessibilityAction(if (link.tag == "artist") toArtist else toAlbum) { link.linkInteractionListener?.onClick(link); true }
                            }
                        },
                    ) {
                        Row(Modifier.wrapContentWidth(Alignment.Start, unbounded = true).offset { IntOffset(-at.roundToInt(), 0) }) {
                            Text(line, style = MetaStyle, maxLines = 1, onTextLayout = { wide = it.size.width })
                            if (wide > room) {
                                Spacer(Modifier.width(with(density) { gap.toDp() }))
                                // A finger opens its names too; a keyboard has them in the first.
                                Text(line, style = MetaStyle, maxLines = 1, modifier = Modifier.focusProperties { canFocus = false })
                            }
                        }
                    }
                }
            }
        }
    }
}

/** One name of the line under the title: a tappable tag in the secondary ink, or a placeholder in the quieter one. */
@Composable
private fun PlayerLink(text: String, onClick: (() -> Unit)?, modifier: Modifier) {
    val colors = MaterialTheme.colorScheme
    Box(
        contentAlignment = Alignment.Center,
        // At least 48 dp to touch whatever room the line is given; the words look the same.
        modifier = modifier
            .minimumInteractiveComponentSize()
            .heightIn(min = TOUCH)
            .clip(RoundedCornerShape(12.dp))
            .then(if (onClick != null) Modifier.clickable(role = Role.Button, onClick = onClick) else Modifier)
            .padding(horizontal = 4.dp),
    ) {
        Text(
            text,
            style = if (onClick != null) MetaStyle.copy(fontWeight = FontWeight.Medium) else MetaStyle,
            color = if (onClick != null) colors.onSurfaceVariant else colors.outline,
            maxLines = 1,
            overflow = TextOverflow.Ellipsis,
        )
    }
}

/**
 * The way [words] read, by their first strong letter, else the phone's, as their text lays them out. A marquee scrolls the
 * layout's way, so an Arabic title on an English phone is given its own to start at its first word.
 */
@Composable
fun wordsDirection(words: String): LayoutDirection {
    val measurer = rememberTextMeasurer()
    return remember(measurer, words) {
        if (measurer.measure(words, TextStyle(textDirection = TextDirection.Content)).getParagraphDirection(0) == ResolvedTextDirection.Rtl) LayoutDirection.Rtl else LayoutDirection.Ltr
    }
}

/** A chapter's title, or "Chapter 7" when the file names none. */
@Composable
fun chapterTitle(chapters: List<Chapter>, index: Int): String =
    chapters.getOrNull(index)?.title ?: stringResource(Res.string.book_chapter, plainNumber(index + 1L))

/** "Chapter 7 of 22" for the book playing; null without chapters. */
@Composable
fun chapterOf(now: BookNow): String? = now.chapter.takeIf { it >= 0 }?.let { stringResource(Res.string.book_chapter_of, plainNumber(it + 1L), plainNumber(now.chapters.size.toLong())) }

/** The artist and album line (.pmeta, 15/22). */
private val MetaStyle = body(15f, 22)

/** A long title or artist line: still 1.5 s after the song starts, 2 s again at each loop's start, 30 dp a second. */
private const val MARQUEE_START_MS = 1_500
private const val MARQUEE_PAUSE_MS = 2_000
private val MARQUEE_SPEED = 30.dp

/** The backdrop's height, as a share of the player's: by there the glow has faded into the page. */
private const val BACKDROP_SHARE = 0.6f

/** A blurred backdrop's cover, in px: blurred some 50 dp, a larger one would only cost decoding and upload time. */
@HiddenFromObjC
const val BACKDROP_PX: Int = 192

/** The player's cover at its largest, on a wide screen; covers read ahead load at most this size (`rememberOwnNow`). */
@HiddenFromObjC
val COVER_MAX: Dp = 360.dp

/** The player's side margin, past which the next cover waits. */
private val PLAYER_EDGE = 24.dp
private val COVER_CORNER = 28.dp

/** The prototype's cover shadow (0 10px 18px -10px, the strong shadow). */
private val COVER_SHADOW = 10.dp

/** How long a completed skip waits for the player to play the song before the cover comes back. */
private const val LANDING_WAIT_MS = 1_500L
