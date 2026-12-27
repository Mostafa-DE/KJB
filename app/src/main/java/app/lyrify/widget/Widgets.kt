package app.lyrify.widget

import android.app.Activity
import android.appwidget.AppWidgetManager
import android.content.ComponentName
import android.content.Context
import android.content.Intent
import android.graphics.Bitmap
import android.net.Uri
import android.os.Bundle
import android.os.SystemClock
import android.util.Log
import androidx.annotation.OptIn
import androidx.compose.runtime.Composable
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.core.content.ContextCompat
import androidx.glance.ColorFilter
import androidx.glance.GlanceId
import androidx.glance.GlanceModifier
import androidx.glance.Image
import androidx.glance.ImageProvider
import androidx.glance.LocalContext
import androidx.glance.LocalSize
import androidx.glance.action.ActionParameters
import androidx.glance.action.actionParametersOf
import androidx.glance.action.clickable
import androidx.glance.action.mutableActionParametersOf
import androidx.glance.appwidget.GlanceAppWidget
import androidx.glance.appwidget.GlanceAppWidgetManager
import androidx.glance.appwidget.GlanceAppWidgetReceiver
import androidx.glance.appwidget.SizeMode
import androidx.glance.appwidget.action.ActionCallback
import androidx.glance.appwidget.action.actionRunCallback
import androidx.glance.appwidget.action.actionStartActivity
import androidx.glance.appwidget.appWidgetBackground
import androidx.glance.appwidget.components.CircleIconButton
import androidx.glance.appwidget.cornerRadius
import androidx.glance.appwidget.lazy.LazyColumn
import androidx.glance.appwidget.lazy.items
import androidx.glance.appwidget.provideContent
import androidx.glance.appwidget.updateAll
import androidx.glance.background
import androidx.glance.color.ColorProvider
import androidx.glance.layout.Alignment
import androidx.glance.layout.Box
import androidx.glance.layout.Column
import androidx.glance.layout.ContentScale
import androidx.glance.layout.Row
import androidx.glance.layout.Spacer
import androidx.glance.layout.fillMaxSize
import androidx.glance.layout.fillMaxWidth
import androidx.glance.layout.height
import androidx.glance.layout.padding
import androidx.glance.layout.size
import androidx.glance.layout.width
import androidx.glance.state.GlanceStateDefinition
import androidx.glance.text.FontWeight
import androidx.glance.text.Text
import androidx.glance.text.TextStyle
import androidx.glance.unit.ColorProvider
import androidx.media3.common.Player
import androidx.media3.common.util.UnstableApi
import androidx.media3.common.util.Util
import androidx.media3.session.MediaController
import androidx.media3.session.MediaLibraryService
import androidx.media3.session.SessionToken
import app.lyrify.LOG_TAG
import app.lyrify.Lyrify
import app.lyrify.R
import app.lyrify.auto.CarCovers
import app.lyrify.library.LibraryGraph
import app.lyrify.library.LibraryState
import app.lyrify.library.SongRef
import app.lyrify.logFailures
import app.lyrify.player.CampPart
import app.lyrify.player.CoverFound
import app.lyrify.player.PlaybackService
import app.lyrify.player.PlayerGraph
import app.lyrify.player.RESUME_WAIT_MS
import app.lyrify.player.ReceivedFiles
import app.lyrify.player.ServicePart
import app.lyrify.settings.WidgetControl
import app.lyrify.settings.WidgetSettings
import app.lyrify.settings.WidgetTheme
import app.lyrify.tags.CoverVersions
import app.lyrify.ui.BrandInk
import app.lyrify.ui.BrandLilac
import app.lyrify.ui.DESTINATION_PLAYER
import app.lyrify.ui.DESTINATION_WIDGET_SETTINGS
import app.lyrify.ui.DarkBrandColors
import app.lyrify.ui.DarkColors
import app.lyrify.ui.EXTRA_DESTINATION
import app.lyrify.ui.LauncherCoral
import app.lyrify.ui.LightBrandColors
import app.lyrify.ui.LightColors
import app.lyrify.ui.MainActivity
import app.lyrify.ui.WidgetAddActivity
import app.lyrify.ui.clock
import app.lyrify.ui.heartLabelId
import app.lyrify.ui.queueDestination
import com.google.common.util.concurrent.ListenableFuture
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.flowOf
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.launch
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.suspendCancellableCoroutine
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeoutOrNull
import java.util.concurrent.ExecutionException
import kotlin.coroutines.cancellation.CancellationException
import kotlin.coroutines.resume

/**
 * What the widgets draw: [state] in the [look] Settings give every widget, and its own cover read once: sharp for the
 * cover's slot ([cover]) and its background behind each layout ([glow]: the glow, or the tint when [tint]), null without
 * one (KJB's default cover is drawn, on its glow or on KJB's plain colour). [coverOf] is the cover it was read for
 * ([WidgetState.Loaded.coverKey]: its path, and its version once Covers & tags changed it), the key both are kept by:
 * null while no widget is placed, or after a read that failed, so the next update reads it again. [noArtAt] is when a read
 * found no art for it (SystemClock.elapsedRealtime), until it is read once more ([NO_ART_RECHECK_MS]); else null.
 */
internal data class Shown(
    val state: WidgetState,
    val cover: Bitmap? = null,
    val glow: Map<GlowLayout, Bitmap>? = null,
    val coverOf: String? = null,
    val noArtAt: Long? = null,
    val tint: Boolean = false,
    val look: WidgetSettings = WidgetSettings(),
)

/** A cover read for the widgets ([Widgets.withCover]): its own, or none; a read that failed gives null. */
internal sealed interface CoverRead {
    /** A song's embedded art, or the cover of a file another app opened: sharp for its slot, and its background for each layout. */
    class Own(val cover: Bitmap, val glow: Map<GlowLayout, Bitmap>) : CoverRead

    /** None: MediaStore has no art for the song (or the song is gone), or the copy has no cover. The default is drawn. */
    data object NoArt : CoverRead
}

/** Whether [look]'s theme draws the cover's tint over KJB's colours (Light, Dark, Match system), not its glow. */
private fun tinted(look: WidgetSettings): Boolean = look.theme != WidgetTheme.ART

/**
 * The widgets' state in this process, and the updates pushed to them. In memory only: without a player (the service
 * stopped, or a fresh process after a restart of the phone or once KJB was killed) the widgets show the song the saved
 * queue holds, paused ([saved]), until the service runs again.
 */
internal object Widgets {
    // Guards the state and its cover only, never an update: provideGlance takes it too ([reconcile]). [stopped] never
    // takes it, as it blocks the main thread a holder may wait for (a cover's read).
    private val lock = Mutex()
    private val current = MutableStateFlow(Shown(WidgetState.Empty))
    val shown: StateFlow<Shown> = current.asStateFlow()

    /** The player's session lives in this process: the playback service's widget part runs. */
    @Volatile
    var playerAlive: Boolean = false
        private set

    /** The session's covers ([PlaybackService.sessionCover]), while the service runs. */
    @Volatile
    private var sessionCovers: ((Uri) -> ListenableFuture<Bitmap?>)? = null

    fun started(covers: (Uri) -> ListenableFuture<Bitmap?>) {
        sessionCovers = covers
        playerAlive = true
    }

    /** [state] in [look] to every KJB widget on the home screen. While none is placed, nothing is drawn and no cover read. */
    suspend fun show(context: Context, state: WidgetState, look: WidgetSettings) {
        val placed = placed(context)
        lock.withLock {
            val shown = if (placed) withCover(state, current.value, SystemClock.elapsedRealtime(), tinted(look)) { thumbnails(context, it, state, tinted(look)) } else Shown(state)
            current.value = shown.copy(look = look)
        }
        if (placed) update(context)
    }

    /**
     * The playback service stops, on the main thread: the song it held stays, paused, at once, then the song the saved
     * queue holds ([afterStop]: the empty state when the queue was cleared). Without the lock and without reading a
     * cover; a draw that started before is not shown ([reconcile]). The update is handed to Glance before this returns
     * (it waits at most [STOP_WAIT_MS]), as the process may go soon after; a widget session still running redraws from
     * [shown].
     */
    fun stopped(context: Context) {
        playerAlive = false
        sessionCovers = null
        runBlocking(Dispatchers.Default) {
            stop(null)
            withTimeoutOrNull(STOP_WAIT_MS) {
                stop(saved(context))
                if (placed(context)) update(context)
            }
        }
    }

    /** [afterStop] on what is shown now, set only if nothing else was set meanwhile, else on that. */
    private suspend fun stop(saved: WidgetState?) {
        while (true) {
            val before = current.value
            if (current.compareAndSet(before, afterStop(before, saved, SystemClock.elapsedRealtime()))) return
        }
    }

    /**
     * A widget is drawn: in the look Settings give now, without a live player (the service stopped, or the process was
     * killed and started again since) the song the saved queue holds, paused ([saved]), else the song playing; with its
     * cover, read now if it was not yet (the widget was placed after the song started, or the theme changed between the
     * glow and the tint).
     */
    suspend fun reconcile(context: Context) {
        val look = Lyrify.settings(context).settings.first().widget
        val saved = if (playerAlive) null else saved(context)
        lock.withLock {
            val before = current.value
            val shown = reconciled(before, saved, { playerAlive }, SystemClock.elapsedRealtime(), tinted(look)) { thumbnails(context, it, saved ?: before.state, tinted(look)) }
            // The service stopped meanwhile ([stopped] sets the state outside the lock): what it set stays.
            current.compareAndSet(before, shown.copy(look = look))
        }
    }

    /**
     * The widgets' states from the player's queues and the library ([widgetStates]), as the player [playing] says: the
     * playback service's while it runs ([WidgetPart]), and the saved queue's without it ([saved]).
     */
    fun states(context: Context, playing: Flow<Boolean>): Flow<WidgetState> {
        val settings = Lyrify.settings(context).settings
        return widgetStates(
            book = PlayerGraph.core(context).book,
            library = LibraryGraph.repository(context).state.map { (it as? LibraryState.Ready)?.library },
            playing = playing,
            favourites = ReceivedFiles.favourites(context),
            settings = settings.map { it.library },
            versions = CoverVersions.versions,
            playback = settings.map { it.playback },
            repeat = PlayerGraph.core(context).repeat,
            liveCamp = CampPart.liveCamp,
        )
    }

    /**
     * The song the saved queue holds, paused, as the player shows it once started ([states]): read in this process, as
     * the player reads it on a cold start (the queues, then the library); the empty state when there is nothing to
     * resume or the library cannot be read; null when they are not read within [RESUME_WAIT_MS], when a Play would not
     * resume it either.
     */
    private suspend fun saved(context: Context): WidgetState? = withTimeoutOrNull(RESUME_WAIT_MS) {
        PlayerGraph.core(context).ready.first { it }
        LibraryGraph.repository(context).state.first { it != LibraryState.Loading }
        states(context, flowOf(false)).first()
    }

    /** The widgets drawn again: after a tap that no player answers (the heart on a widget left from before a kill), or a new look. */
    suspend fun refresh(context: Context) {
        reconcile(context)
        if (placed(context)) update(context)
    }

    private suspend fun update(context: Context) {
        SimpleWidget().updateAll(context)
        SmallWidget().updateAll(context)
        LargeWidget().updateAll(context)
    }

    private suspend fun placed(context: Context): Boolean {
        val manager = GlanceAppWidgetManager(context)
        return listOf(SimpleWidget::class.java, SmallWidget::class.java, LargeWidget::class.java).any { manager.getGlanceIds(it).isNotEmpty() }
    }

    /**
     * [state] with its cover: [before]'s when it was read for the same cover (the song's, at the same version) and the
     * same kind of background ([tint]), else [read] now ([thumbnails]); a read that failed (null) records no cover, so the
     * next update reads it again. No art is kept for the song with the time it was read ([now]), and read once more at the
     * first update [NO_ART_RECHECK_MS] on; what that read finds stays.
     */
    internal suspend fun withCover(state: WidgetState, before: Shown, now: Long, tint: Boolean, read: suspend (String) -> CoverRead?): Shown {
        val loaded = state as? WidgetState.Loaded
        val path = loaded?.cover ?: return Shown(state, tint = tint)
        val key = loaded.coverKey
        if (before.tint == tint && coverToRead(state, before.coverOf, before.noArtAt, now) == null) return Shown(state, before.cover, before.glow, key, before.noArtAt, tint)
        return when (val cover = read(path)) {
            null -> Shown(state, tint = tint)
            is CoverRead.Own -> Shown(state, cover.cover, cover.glow, key, tint = tint)
            // The same cover as before: this was the read once more, so no art stays for the song; read again only for
            // another background, the minute goes on.
            CoverRead.NoArt -> Shown(
                state,
                coverOf = key,
                noArtAt = when {
                    key != before.coverOf -> now
                    before.tint != tint -> before.noArtAt
                    else -> null
                },
                tint = tint,
            )
        }
    }

    /**
     * The own cover at [path] for [state] (a song's, or a file another app opened), from the session's covers
     * ([SessionCovers]: the song playing and those either side are read ahead and kept for the lock screen), or read here
     * as the session reads it ([CarCovers.read]) when no player runs, at the uri the session has for it: sharp at the
     * cover's slot on this screen ([sharpCover]), and its background for each layout ([glowBitmap]: the glow, or the tint
     * with [tint]), off the main thread. [CoverRead.NoArt] when it has none (the session answers the default cover); null
     * when it could not be read now.
     */
    private suspend fun thumbnails(context: Context, path: String, state: WidgetState, tint: Boolean): CoverRead? {
        val uri = CarCovers.uris(context).of(path, (state as? WidgetState.Loaded)?.coverVersion ?: 0)
        val covers = sessionCovers
        val own = if (covers == null) {
            when (val found = withContext(Dispatchers.IO) { CarCovers.read<CoverFound<Bitmap>>(context, uri, { CoverFound.Own(it) }) { CoverFound.NoArt } }) {
                null -> return null
                CoverFound.NoArt -> return CoverRead.NoArt
                is CoverFound.Own -> found.cover
            }
        } else {
            val future = covers(uri)
            suspendCancellableCoroutine<Result<Bitmap?>> { done ->
                future.addListener({
                    if (!done.isActive) return@addListener
                    try {
                        done.resume(Result.success(future.get()))
                    } catch (e: ExecutionException) {
                        Log.w(LOG_TAG, "widget: no cover (${e.cause?.javaClass?.simpleName})")
                        done.resume(Result.failure(e))
                    }
                }, ContextCompat.getMainExecutor(context))
                done.invokeOnCancellation { future.cancel(false) }
            }.getOrElse { return null } ?: return CoverRead.NoArt
        }
        return withContext(Dispatchers.IO) {
            val px = coverPx(context.resources.displayMetrics.density)
            CoverRead.Own(sharpCover(own, px), GlowLayout.entries.associateWith { glowBitmap(own, it, tint) })
        }
    }

    /**
     * What a widget drawn now shows ([reconcile]), from what it showed [before]: [onScreen]'s song (the one playing with a
     * live player ([alive]), else the [saved] queue's, paused) with its cover ([withCover], at [now], its background the
     * tint with [tint]). The service may stop while the cover is [read]: then that song paused, never playing.
     */
    internal suspend fun reconciled(before: Shown, saved: WidgetState?, alive: () -> Boolean, now: Long, tint: Boolean, read: suspend (String) -> CoverRead?): Shown {
        val state = onScreen(before.state, alive(), saved)
        if (state == WidgetState.Empty) return Shown(state)
        val shown = withCover(state, before, now, tint, read)
        return shown.copy(state = onScreen(shown.state, alive(), saved))
    }

    /**
     * What the widgets show once the service stopped ([stopped]), from what they showed [before]: [onScreen]'s song (the
     * [saved] queue's, paused; the song shown, paused, before that is read) in [before]'s look, its cover kept when it is
     * the same song's ([withCover] at [now]), else none until the next draw reads it: a cover is never read here.
     */
    internal suspend fun afterStop(before: Shown, saved: WidgetState?, now: Long): Shown =
        withCover(onScreen(before.state, playerAlive = false, saved), before, now, before.tint) { null }.copy(look = before.look)

    /** Long enough for Glance to take the update, short enough for the service's onDestroy on the main thread. */
    private const val STOP_WAIT_MS: Long = 1_000
}

/**
 * The widgets' part of the playback service: while the service runs, the widgets show the song the player holds in the
 * look Settings give them, pushed only when the song, the play state, the favourite, the queue, Shuffle, Repeat or that
 * look changes ([Widgets.states]); when it stops, the song the saved queue holds, paused ([Widgets.stopped]). Playing is
 * what the notification shows: Pause while the player means to play, buffering included. Covers come from the session's
 * own ([PlaybackService.sessionCover]). An update that fails is logged by its exception's name, and the next one goes on.
 */
@OptIn(UnstableApi::class)
class WidgetPart : ServicePart {
    private var onStop: () -> Unit = {}

    override fun start(service: PlaybackService, session: MediaLibraryService.MediaLibrarySession) {
        val context = service.applicationContext
        val player = session.player
        val playing = MutableStateFlow(!Util.shouldShowPlayButton(player))
        val listener = object : Player.Listener {
            override fun onEvents(player: Player, events: Player.Events) {
                playing.value = !Util.shouldShowPlayButton(player)
            }
        }
        player.addListener(listener)
        Widgets.started(service::sessionCover)
        val scope = CoroutineScope(SupervisorJob() + Dispatchers.Main.immediate + logFailures)
        scope.launch {
            combine(Widgets.states(context, playing), Lyrify.settings(context).settings.map { it.widget }.distinctUntilChanged(), ::Pair).collect { (state, look) ->
                try {
                    Widgets.show(context, state, look)
                } catch (e: CancellationException) {
                    throw e
                } catch (e: RuntimeException) {
                    Log.w(LOG_TAG, "widget: an update failed (${e.javaClass.simpleName})")
                }
            }
        }
        onStop = {
            player.removeListener(listener)
            scope.cancel()
            Widgets.stopped(context)
        }
    }

    override fun stop() = onStop()
}

// The widgets

/** "KJB simple", placed at 3×1: the Simple layout at any size. */
class SimpleWidget : GlanceAppWidget() {
    // The state lives in memory ([Widgets]), not in a file per widget.
    override val stateDefinition: GlanceStateDefinition<*>? = null

    // Drawn at each size the home screen gives it (portrait, landscape), so its buttons follow the real width
    // ([widgetControls]).
    override val sizeMode: SizeMode = SizeMode.Exact

    override suspend fun provideGlance(context: Context, id: GlanceId) = provideGlow(context, simple = true)
}

/** "KJB", placed at 4×1: Advanced on one row, Simple's one row when too short for it, Large taller ([glowLayout]), as "KJB large"'s. */
class SmallWidget : GlanceAppWidget() {
    override val stateDefinition: GlanceStateDefinition<*>? = null

    override val sizeMode: SizeMode = SizeMode.Exact

    override suspend fun provideGlance(context: Context, id: GlanceId) = provideGlow(context, simple = false)
}

/** "KJB large", placed at 4×3: the same widget; kept apart so widgets placed before 3.1 go on working. */
class LargeWidget : GlanceAppWidget() {
    override val stateDefinition: GlanceStateDefinition<*>? = null

    override val sizeMode: SizeMode = SizeMode.Exact

    override suspend fun provideGlance(context: Context, id: GlanceId) = provideGlow(context, simple = false)
}

class SimpleWidgetReceiver : GlanceAppWidgetReceiver() {
    override val glanceAppWidget: GlanceAppWidget = SimpleWidget()
}

class SmallWidgetReceiver : GlanceAppWidgetReceiver() {
    override val glanceAppWidget: GlanceAppWidget = SmallWidget()
}

class LargeWidgetReceiver : GlanceAppWidgetReceiver() {
    override val glanceAppWidget: GlanceAppWidget = LargeWidget()
}

/**
 * The widget drawn from [Widgets.shown], and again whenever it changes while Glance keeps the widget's session, at each
 * of its sizes: Simple for "KJB simple" ([simple]). A song without its own cover shows KJB's default cover: on the
 * default cover's glow, made off the main thread here once per process ([defaultGlow], [defaultCover]), or on KJB's
 * plain colour without a tint.
 */
private suspend fun GlanceAppWidget.provideGlow(context: Context, simple: Boolean): Nothing {
    Widgets.reconcile(context)
    val fallback = withContext(Dispatchers.IO) { defaultGlow(context) }
    val fallbackCover = withContext(Dispatchers.IO) { defaultCover(context) }
    provideContent {
        val shown by Widgets.shown.collectAsState()
        val size = LocalSize.current
        val layout = glowLayout(simple, size.height.value, LocalContext.current.resources.configuration.fontScale)
        val look = shown.look
        val ink = inkOf(look)
        when (val state = shown.state) {
            WidgetState.Empty -> Empty(layout, size.width.value, size.height.value, look, ink)
            is WidgetState.Loaded -> Playing(
                state, layout, size.width.value, size.height.value, look, ink,
                glow = shown.glow?.get(layout) ?: fallback[layout].takeUnless { shown.tint },
                cover = shown.cover ?: fallbackCover,
            )
        }
    }
}

// The looks (the mockup's style A, "Glow"): KJB's own colours with the cover's tint (Light, Dark, Match system), or the
// cover's glow behind white words (From album art).

/**
 * A theme's colours on the widget: its background colour (under the glow or the tint), the words and the softer words,
 * Play's fill and its icon, the heart while on (and the song playing in Large's list), and a button that is on (its fill
 * and icon). Match system's change with the phone's light or dark mode as the home screen draws the widget.
 */
private class WidgetInk(
    val base: ColorProvider,
    val text: ColorProvider,
    val soft: ColorProvider,
    val play: ColorProvider,
    val onPlay: ColorProvider,
    val heart: ColorProvider,
    val chip: ColorProvider,
    val accent: ColorProvider,
)

/** One theme's colours, light or dark, before [inkOf] picks them by the theme. */
private class Palette(val base: Color, val text: Color, val soft: Color, val play: Color, val onPlay: Color, val heart: Color, val chip: Color, val accent: Color)

private val LightPalette = Palette(
    LightColors.surfaceContainerLow, LightColors.onSurface, LightColors.onSurfaceVariant, BrandInk, BrandLilac,
    LightBrandColors.highlight, BrandInk.copy(alpha = 0.1f), LightColors.primary,
)
private val DarkPalette = Palette(
    DarkColors.surfaceContainerLow, DarkColors.onSurface, DarkColors.onSurfaceVariant, DarkColors.primaryFixed, DarkColors.onPrimaryFixed,
    DarkBrandColors.highlight, Color.White.copy(alpha = 0.12f), DarkColors.primary,
)

/** From album art: white words and icons on the darkened cover, the same in light and dark mode ([GLOW_MAX_LUMINANCE]). */
private val GlowPalette = Palette(
    Color(0xFF1A1426), Color.White, Color.White.copy(alpha = 0.82f), Color.White, Color(0xFF1A1426), LauncherCoral, Color.White.copy(alpha = 0.16f), Color.White,
)

/** [look]'s colours, its background faded by its transparency (the words and buttons stay). */
private fun inkOf(look: WidgetSettings): WidgetInk {
    val solid = 1f - look.transparency / 100f
    fun pick(of: (Palette) -> Color): ColorProvider = when (look.theme) {
        WidgetTheme.LIGHT -> ColorProvider(of(LightPalette))
        WidgetTheme.DARK -> ColorProvider(of(DarkPalette))
        WidgetTheme.SYSTEM -> ColorProvider(day = of(LightPalette), night = of(DarkPalette))
        WidgetTheme.ART -> ColorProvider(of(GlowPalette))
    }
    return WidgetInk(
        base = pick { it.base.copy(alpha = it.base.alpha * solid) },
        text = pick { it.text },
        soft = pick { it.soft },
        play = pick { it.play },
        onPlay = pick { it.onPlay },
        heart = pick { it.heart },
        chip = pick { it.chip },
        accent = pick { it.accent },
    )
}

/**
 * The widget's frame: the whole cell, its corners the home screen's own on Android 12 and later; a tap anywhere opens
 * KJB on the player (item 83), only the buttons do something else.
 */
private fun frame(context: Context): GlanceModifier {
    val modifier = GlanceModifier.fillMaxSize().appWidgetBackground().clickable(actionStartActivity(opening(context, DESTINATION_PLAYER)))
    return if (homeRoundsCorners) modifier.cornerRadius(android.R.dimen.system_app_widget_background_radius) else modifier
}

/**
 * The background colour under the picture: drawn by Glance from Android 12, which rounds it with the widget. Android 11
 * draws no widget corners: a rounded shape tinted with it, or nothing under a glow, which is opaque and carries its own
 * ([glowCorners]).
 */
private fun backdrop(ink: WidgetInk, glowCorners: Boolean): GlanceModifier = when {
    homeRoundsCorners -> GlanceModifier.background(ink.base)
    glowCorners -> GlanceModifier
    else -> GlanceModifier.background(ImageProvider(R.drawable.widget_empty_light), colorFilter = ColorFilter.tint(ink.base))
}

/**
 * The song playing in [layout] on a widget [widthDp] by [heightDp], in [look]: its background picture over the whole
 * widget ([glow]: the glow, or the faint tint; none when there is none), faded by the transparency; the sharp [cover] on
 * the left when the cover is on (KJB's default cover's drawable when null); the words and buttons as [widgetControls]
 * fits them, no button taller than the row has room for ([rowButtonDp]).
 */
@Composable
private fun Playing(state: WidgetState.Loaded, layout: GlowLayout, widthDp: Float, heightDp: Float, look: WidgetSettings, ink: WidgetInk, glow: Bitmap?, cover: Bitmap?) {
    val context = LocalContext.current
    val controls = widgetControls(state, layout, widthDp, heightDp, look)
    val fontScale = context.resources.configuration.fontScale
    val buttonDp = rowButtonDp(layout, heightDp, fontScale)
    val solid = 1f - look.transparency / 100f
    Box(modifier = frame(context).then(backdrop(ink, glowCorners = glow != null && !tinted(look)))) {
        if (glow != null) {
            Image(ImageProvider(glow), contentDescription = null, alpha = solid * if (tinted(look)) TINT_ALPHA else 1f, modifier = GlanceModifier.fillMaxSize(), contentScale = ContentScale.FillBounds)
        }
        val coverDp = glowCoverDp(layout, heightDp)
        when (layout) {
            GlowLayout.SIMPLE -> Row(
                modifier = GlanceModifier.fillMaxSize().padding(start = layout.paddingDp.dp, end = ROW_END_DP.dp),
                verticalAlignment = Alignment.CenterVertically,
            ) {
                if (look.cover) SharpCover(cover, coverDp, layout)
                Words(state, ink, GlanceModifier.defaultWeight().padding(horizontal = layout.gapDp.dp))
                controls.row.forEachIndexed { i, control ->
                    if (i > 0) Spacer(GlanceModifier.width(CONTROL_GAP_DP.dp))
                    Control(control, state, layout, ink, buttonDp)
                }
            }
            GlowLayout.ADVANCED -> Row(
                modifier = GlanceModifier.fillMaxSize().padding(start = layout.paddingDp.dp, end = ROW_END_DP.dp),
                verticalAlignment = Alignment.CenterVertically,
            ) {
                if (look.cover) {
                    SharpCover(cover, coverDp, layout)
                    Spacer(GlanceModifier.width(layout.gapDp.dp))
                }
                Column(modifier = GlanceModifier.defaultWeight().height(advancedColumnDp(heightDp, fontScale).dp)) {
                    // The title over the room the row leaves: should a phone's font run taller, its artist gives way, never Play (item 135).
                    Box(modifier = GlanceModifier.defaultWeight().fillMaxWidth()) {
                        Row(modifier = GlanceModifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
                            Words(state, ink, GlanceModifier.defaultWeight())
                            controls.top.forEach { Control(it, state, layout, ink, buttonDp) }
                        }
                    }
                    Spread(controls.row, state, layout, ink, buttonDp)
                }
            }
            GlowLayout.LARGE -> Column(modifier = GlanceModifier.fillMaxSize().padding(layout.paddingDp.dp)) {
                Row(modifier = GlanceModifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
                    if (look.cover) {
                        SharpCover(cover, coverDp, layout)
                        Spacer(GlanceModifier.width(layout.gapDp.dp))
                    }
                    Column(modifier = GlanceModifier.defaultWeight()) {
                        Words(state, ink, GlanceModifier.fillMaxWidth())
                        Spread(controls.row, state, layout, ink, buttonDp)
                    }
                }
                Spacer(GlanceModifier.height(layout.gapDp.dp))
                CurrentQueue(state, ink, GlanceModifier.defaultWeight())
            }
        }
    }
}

/** The title, then the artist softer, one line each; a song without an artist shows its title only. */
@Composable
private fun Words(state: WidgetState.Loaded, ink: WidgetInk, modifier: GlanceModifier) {
    Column(modifier = modifier) {
        Text(state.title, style = TextStyle(color = ink.text, fontSize = 15.sp, fontWeight = FontWeight.Medium), maxLines = 1)
        state.artist?.let { Text(it, style = TextStyle(color = ink.soft, fontSize = 13.sp), maxLines = 1) }
    }
}

/** A row of buttons across the room it has, with even room between them, none taller than [mostDp]. */
@Composable
private fun Spread(controls: List<WidgetControl>, state: WidgetState.Loaded, layout: GlowLayout, ink: WidgetInk, mostDp: Int) {
    Row(modifier = GlanceModifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
        controls.forEachIndexed { i, control ->
            if (i > 0) Spacer(GlanceModifier.defaultWeight())
            Control(control, state, layout, ink, mostDp)
        }
    }
}

/**
 * Large's current queue in its own panel, the rest of the widget's height ([modifier]): "Current queue (n/m)", then the
 * songs ([WidgetState.Loaded.rows]) numbered, each with its artist and length, the one playing marked in the coral with
 * a Play icon in place of its number. It scrolls; a tap on a row plays it ([WidgetRow]).
 */
@Composable
private fun CurrentQueue(state: WidgetState.Loaded, ink: WidgetInk, modifier: GlanceModifier) {
    val context = LocalContext.current
    val queue = state.queue ?: return
    Column(modifier = modifier.fillMaxWidth().cornerRadius(QUEUE_CORNER_DP.dp).background(ink.chip)) {
        Text(
            context.getString(R.string.widget_queue_header, state.queueAt, state.queueSize),
            style = TextStyle(color = ink.text, fontSize = 13.sp, fontWeight = FontWeight.Medium),
            maxLines = 1,
            modifier = GlanceModifier.padding(start = 12.dp, top = 9.dp, end = 12.dp, bottom = 5.dp),
        )
        LazyColumn(modifier = GlanceModifier.defaultWeight().fillMaxWidth().padding(horizontal = 4.dp)) {
            items(state.rows, itemId = { it.uid }) { row ->
                val playing = if (row.playing) context.getString(R.string.widget_row_playing, row.number, row.title) else null
                Row(
                    modifier = GlanceModifier.fillMaxWidth().height(QUEUE_ROW_DP.dp).padding(end = 8.dp)
                        .clickable(actionRunCallback<WidgetRow>(actionParametersOf(QUEUE_ID to queue, ROW_UID to row.uid))),
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    Box(modifier = GlanceModifier.width(28.dp), contentAlignment = Alignment.Center) {
                        if (row.playing) {
                            Image(ImageProvider(R.drawable.ic_play_arrow_fill), contentDescription = playing, colorFilter = ColorFilter.tint(ink.heart), modifier = GlanceModifier.size(16.dp))
                        } else {
                            Text(row.number.toString(), style = TextStyle(color = ink.soft, fontSize = 12.sp), maxLines = 1)
                        }
                    }
                    Column(modifier = GlanceModifier.defaultWeight()) {
                        Text(row.title, style = TextStyle(color = if (row.playing) ink.heart else ink.text, fontSize = 13.sp, fontWeight = FontWeight.Medium), maxLines = 1)
                        row.artist?.let { Text(it, style = TextStyle(color = ink.soft, fontSize = 12.sp), maxLines = 1) }
                    }
                    if (row.durationMs > 0) Text(clock(row.durationMs), style = TextStyle(color = ink.soft, fontSize = 12.sp), maxLines = 1)
                }
            }
        }
    }
}

/** The song's [cover], sharp, [sizeDp] square, or KJB's default cover's drawable without one. */
@Composable
private fun SharpCover(cover: Bitmap?, sizeDp: Int, layout: GlowLayout) {
    Image(
        provider = cover?.let { ImageProvider(it) } ?: ImageProvider(R.drawable.kjb_default_cover),
        contentDescription = null,
        modifier = GlanceModifier.size(sizeDp.dp).cornerRadius(layout.coverCornerDp.dp),
        contentScale = ContentScale.Crop,
    )
}

/** KJB opened at [destination] (Nav.kt), on top of what it shows, as a notification's tap opens it. */
private fun opening(context: Context, destination: String): Intent = Intent(context, MainActivity::class.java)
    .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_CLEAR_TOP or Intent.FLAG_ACTIVITY_SINGLE_TOP)
    .putExtra(EXTRA_DESTINATION, destination)

/**
 * One of the widget's buttons, [controlDp] on [layout] or [mostDp] where its row has less room ([rowButtonDp]): the
 * session's ([Transport]), the heart, Queue (KJB opened on the page of the queue playing), or Add to playlist (KJB's
 * small window over the home screen, [WidgetAddActivity]).
 */
@Composable
private fun Control(control: WidgetControl, state: WidgetState.Loaded, layout: GlowLayout, ink: WidgetInk, mostDp: Int) {
    val context = LocalContext.current
    val size = minOf(controlDp(control, layout), mostDp).dp
    when (control) {
        WidgetControl.LOVE -> Heart(state, size, ink)
        WidgetControl.QUEUE -> state.queue?.let { queue ->
            CircleIconButton(
                imageProvider = ImageProvider(R.drawable.ic_queues),
                contentDescription = context.getString(R.string.widget_open_queue),
                onClick = actionStartActivity(opening(context, queueDestination(queue))),
                modifier = GlanceModifier.size(size),
                backgroundColor = null,
                contentColor = ink.text,
            )
        }
        WidgetControl.ADD -> {
            val add = Intent(context, WidgetAddActivity::class.java)
                .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_CLEAR_TASK)
                .putExtra(WidgetAddActivity.EXTRA_PATH, state.song.path)
            state.song.mediaStoreId?.let { add.putExtra(WidgetAddActivity.EXTRA_ID, it) }
            CircleIconButton(
                imageProvider = ImageProvider(R.drawable.ic_playlist_add),
                contentDescription = context.getString(R.string.widget_add),
                onClick = actionStartActivity(add),
                modifier = GlanceModifier.size(size),
                backgroundColor = null,
                contentColor = ink.text,
            )
        }
        else -> widgetButton(control, state)?.let { Transport(it, size, ink) }
    }
}

/**
 * A button of the session's: Play or Pause filled, the others with no fill, Shuffle and Repeat on a soft fill while on.
 * TalkBack reads its label, the jumps' with their seconds.
 */
@Composable
private fun Transport(button: WidgetButton, size: Dp, ink: WidgetInk) {
    val resources = LocalContext.current.resources
    val main = button.command == WidgetCommand.PLAY || button.command == WidgetCommand.PAUSE
    CircleIconButton(
        imageProvider = ImageProvider(button.icon),
        contentDescription = button.seconds?.let { resources.getQuantityString(button.label, it, it) } ?: resources.getString(button.label),
        onClick = actionRunCallback<WidgetTransport>(actionParametersOf(COMMAND to button.command.name)),
        modifier = GlanceModifier.size(size),
        backgroundColor = when {
            main -> ink.play
            button.on -> ink.chip
            else -> null
        },
        contentColor = when {
            main -> ink.onPlay
            button.on -> ink.accent
            else -> ink.text
        },
    )
}

/** The heart: the song into Favourites, or out of them; coral while it is in. */
@Composable
private fun Heart(state: WidgetState.Loaded, size: Dp, ink: WidgetInk) {
    val parameters = mutableActionParametersOf(SONG_PATH to state.song.path, FAVOURITE to state.favourite)
    state.song.mediaStoreId?.let { parameters[SONG_ID] = it }
    CircleIconButton(
        imageProvider = ImageProvider(if (state.favourite) R.drawable.ic_favorite_fill else R.drawable.ic_favorite),
        contentDescription = LocalContext.current.getString(heartLabelId(state.favourite)),
        onClick = actionRunCallback<WidgetHeart>(parameters),
        modifier = GlanceModifier.size(size),
        backgroundColor = null,
        contentColor = if (state.favourite) ink.heart else ink.text,
    )
}

// Nothing playing: the K on its black tile, as before, in the look's colours.

/**
 * Nothing to resume (KJB never played, or the queue was cleared): the K on its black tile (when the cover is on), "KJB"
 * and "Nothing playing", and Play, which resumes the last queue; a tap anywhere else opens the player. In [look]'s colours
 * with its transparency; From album art, with no cover to glow, on the glow's dark base. From Android 12 the home screen
 * picks Match system's light or dark colours as it draws the widget; Android 11 takes them when the widget is made.
 */
@Composable
private fun Empty(layout: GlowLayout, widthDp: Float, heightDp: Float, look: WidgetSettings, ink: WidgetInk) {
    val context = LocalContext.current
    Row(
        modifier = frame(context).then(backdrop(ink, glowCorners = false)).padding(horizontal = layout.paddingDp.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        if (look.cover) {
            val size = glowCoverDp(if (layout == GlowLayout.LARGE) GlowLayout.ADVANCED else layout, heightDp).dp
            Box(modifier = GlanceModifier.size(size).cornerRadius(layout.coverCornerDp.dp).background(ImageProvider(R.drawable.widget_k_tile)), contentAlignment = Alignment.Center) {
                Image(ImageProvider(R.drawable.ic_brand_k), context.getString(R.string.widget_open_player), GlanceModifier.size(size / 2))
            }
        }
        Column(modifier = GlanceModifier.defaultWeight().padding(horizontal = layout.gapDp.dp)) {
            Text(context.getString(R.string.app_name), style = TextStyle(color = ink.text, fontSize = 15.sp, fontWeight = FontWeight.Medium), maxLines = 1)
            Text(context.getString(R.string.playing_idle), style = TextStyle(color = ink.soft, fontSize = 13.sp), maxLines = 1)
        }
        widgetControls(WidgetState.Empty, layout, widthDp, heightDp, look).row.forEach { control ->
            // One row at every size: Play as tall as the widget less a little room at most (item 135).
            widgetButton(control, WidgetState.Empty)?.let { Transport(it, minOf(controlDp(control, layout), heightDp.toInt() - 2 * ROW_MARGIN_MIN_DP).dp, ink) }
        }
    }
}

/** Large's queue panel's corners, and the height of one of its rows. */
private const val QUEUE_CORNER_DP: Int = 18
private const val QUEUE_ROW_DP: Int = 42

// The buttons' actions

private val COMMAND = ActionParameters.Key<String>("command")
private val SONG_PATH = ActionParameters.Key<String>("path")
private val SONG_ID = ActionParameters.Key<Long>("id")
private val FAVOURITE = ActionParameters.Key<Boolean>("favourite")
private val QUEUE_ID = ActionParameters.Key<String>("queue")
private val ROW_UID = ActionParameters.Key<Long>("uid")

/**
 * A button of the session's: its command through a MediaController, which starts the playback service when it does not
 * run (a tap on a widget may start a foreground service). It is sent once the session offers it ([WidgetCommand.offered]:
 * on a cold start Next, the jumps and the rest wait for the saved queue to be loaded, at most [START_MS]), and the
 * controller is let go only once the player shows it took the command, or after a short wait: Play keeps it until the
 * player plays, so on a cold start the service is in the foreground before it is unbound (and on nothing loaded, Play
 * resumes the last queue).
 */
class WidgetTransport : ActionCallback {
    override suspend fun onAction(context: Context, glanceId: GlanceId, parameters: ActionParameters) {
        val command = WidgetCommand.of(parameters[COMMAND]) ?: return
        withContext(Dispatchers.Main) {
            // A receiver's context may not bind a service; the app's may.
            val controller = connect(context.applicationContext) ?: return@withContext
            try {
                if (withTimeoutOrNull(START_MS) { offered(controller, command) } == null) {
                    Log.w(LOG_TAG, "widget: ${command.name} not offered")
                    return@withContext
                }
                val took = withTimeoutOrNull(if (command == WidgetCommand.PLAY) START_MS else DELIVERED_MS) { send(controller, command) } != null
                if (command == WidgetCommand.PLAY && took) delay(SETTLE_MS)
            } finally {
                controller.release()
            }
        }
    }

    private suspend fun connect(context: Context): MediaController? {
        val future = MediaController.Builder(context, SessionToken(context, ComponentName(context, PlaybackService::class.java))).buildAsync()
        return suspendCancellableCoroutine<MediaController?> { done ->
            future.addListener({
                // Cancelled meanwhile: releaseFuture lets the controller go.
                if (!done.isActive) return@addListener
                try {
                    done.resume(future.get())
                } catch (e: ExecutionException) {
                    Log.w(LOG_TAG, "widget: no connection to the player (${e.cause?.javaClass?.simpleName})")
                    done.resume(null)
                }
            }, ContextCompat.getMainExecutor(context))
            done.invokeOnCancellation { MediaController.releaseFuture(future) }
        }
    }

    /** Returns once the session offers [command] ([WidgetCommand.offered]): at once while the player runs with a queue. */
    private suspend fun offered(controller: MediaController, command: WidgetCommand) = suspendCancellableCoroutine<Unit> { done ->
        val listener = object : Player.Listener {
            override fun onAvailableCommandsChanged(availableCommands: Player.Commands) {
                if (availableCommands.contains(command.offered) && done.isActive) {
                    controller.removeListener(this)
                    done.resume(Unit)
                }
            }
        }
        controller.addListener(listener)
        if (controller.isCommandAvailable(command.offered)) {
            controller.removeListener(listener)
            done.resume(Unit)
        }
    }

    /** [command] sent, until the player shows it took it ([WidgetCommand.took]); the listener is in place before it is sent. */
    private suspend fun send(controller: MediaController, command: WidgetCommand) = suspendCancellableCoroutine<Unit> { done ->
        val listener = object : Player.Listener {
            override fun onEvents(player: Player, events: Player.Events) {
                if (command.took(player.isPlaying, events::contains) && done.isActive) {
                    player.removeListener(this)
                    done.resume(Unit)
                }
            }
        }
        controller.addListener(listener)
        command.sendTo(controller)
        // Play on a player that plays already.
        if (command == WidgetCommand.PLAY && controller.isPlaying) {
            controller.removeListener(listener)
            done.resume(Unit)
        }
    }

    private companion object {
        /** Long enough for a cold start: the queues and the library read before the last queue resumes. */
        const val START_MS: Long = 5_000

        /** Pause, Next, Previous, the jumps, Shuffle and Repeat: the session answers within this, or there was nothing to do. */
        const val DELIVERED_MS: Long = 1_000

        /** Media3 puts the service in the foreground just after the player starts, on the main thread: a moment to let it. */
        const val SETTLE_MS: Long = 500
    }
}

/** The heart: the song shown into Favourites, or out of them; the playback service pushes the new heart. */
class WidgetHeart : ActionCallback {
    override suspend fun onAction(context: Context, glanceId: GlanceId, parameters: ActionParameters) {
        val path = parameters[SONG_PATH] ?: return
        val favourite = parameters[FAVOURITE] ?: return
        val stored = ReceivedFiles.setFavourite(context.applicationContext, SongRef(path, parameters[SONG_ID]), !favourite)
        if (!stored) Log.w(LOG_TAG, "widget: the heart could not be stored")
        // No player pushes (the service stopped, or a widget left from before a kill): it is drawn again from the saved queue.
        if (!Widgets.playerAlive) Widgets.refresh(context.applicationContext)
    }
}

/**
 * A tap on a row of Large's current queue (item 118): that song plays, found by its id where it is in the queue now
 * ([rowIndex]), as a tap on it in KJB's queue page plays it; nothing when it left the queue since.
 */
class WidgetRow : ActionCallback {
    override suspend fun onAction(context: Context, glanceId: GlanceId, parameters: ActionParameters) {
        val queue = parameters[QUEUE_ID] ?: return
        val uid = parameters[ROW_UID] ?: return
        withContext(Dispatchers.Main) {
            val app = context.applicationContext
            val core = PlayerGraph.core(app)
            val index = rowIndex(core.ready, core.book, queue, uid) ?: return@withContext
            PlayerGraph.connection(app).jump(queue, index)
        }
    }
}

/**
 * The widget's "Reconfigure" on the home screen (a long press, Android 12 and later; on Android 11 the home screen opens
 * it as the widget is placed): KJB opens on Settings > Widget, whose look every KJB widget takes, and the widget is kept
 * as it is.
 */
class WidgetSettingsActivity : Activity() {
    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        val id = intent?.getIntExtra(AppWidgetManager.EXTRA_APPWIDGET_ID, AppWidgetManager.INVALID_APPWIDGET_ID) ?: AppWidgetManager.INVALID_APPWIDGET_ID
        setResult(RESULT_OK, Intent().putExtra(AppWidgetManager.EXTRA_APPWIDGET_ID, id))
        startActivity(opening(this, DESTINATION_WIDGET_SETTINGS))
        finish()
    }
}
