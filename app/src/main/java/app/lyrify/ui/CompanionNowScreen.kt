package app.lyrify.ui

import android.content.pm.PackageManager
import android.os.Build
import androidx.annotation.DrawableRes
import androidx.annotation.StringRes
import androidx.compose.animation.AnimatedContent
import androidx.compose.animation.Crossfade
import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.animation.core.tween
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.animation.togetherWith
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.RowScope
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Scaffold
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.produceState
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.alpha
import androidx.compose.ui.draw.blur
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.shadow
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.ImageBitmap
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.res.pluralStringResource
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.LiveRegionMode
import androidx.compose.ui.semantics.clearAndSetSemantics
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.liveRegion
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import androidx.core.graphics.drawable.toBitmap
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import app.lyrify.R
import app.lyrify.data.LedgerState
import app.lyrify.data.LyricsStatus
import app.lyrify.media.CurrentTrack
import app.lyrify.media.NowPlaying
import app.lyrify.media.PlayingStatus
import app.lyrify.media.SweepProgress
import app.lyrify.media.playingStatus
import coil3.compose.AsyncImage
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext

/** The Now tab's status pill: "does this song have lyrics?" */
sealed interface NowPill {
    /** Nothing playing: no pill; the hero shows the empty state. */
    data object Idle : NowPill

    /** A neutral pill with the moving glyph while the file is found or lyrics are looked up. */
    data class Busy(@StringRes val label: Int) : NowPill

    /** A neutral pill for a song whose file was not found (a streamed song, or a file music apps are not shown); its sheet says why. */
    data object NoFile : NowPill {
        @StringRes val label: Int = R.string.playing_no_file

        @DrawableRes val icon: Int = R.drawable.ic_music_note

        @StringRes val sentence: Int = R.string.playing_no_file_detail
    }

    /** A neutral pill while the song list cannot be read: nothing is known about the song; the banner says why. */
    data object Unreadable : NowPill {
        @StringRes val label: Int = R.string.ledger_unreadable_title

        @DrawableRes val icon: Int = R.drawable.ic_warning
    }

    /** The song's status, as everywhere; it opens the song sheet. */
    data class Done(val style: StatusStyle) : NowPill
}

fun nowPill(status: PlayingStatus): NowPill = when (status) {
    PlayingStatus.Idle -> NowPill.Idle
    PlayingStatus.FindingFile -> NowPill.Busy(R.string.playing_finding_file)
    PlayingStatus.LookingUp -> NowPill.Busy(R.string.playing_looking_up)
    PlayingStatus.NotInLibrary -> NowPill.NoFile
    PlayingStatus.Unreadable -> NowPill.Unreadable
    is PlayingStatus.Done -> NowPill.Done(status.status.style)
}

/** The playing song's cover: the player's picture, else the first copy's own; null for a song that is no file. */
fun nowCover(track: CurrentTrack?): Any? = track?.art ?: track?.paths?.firstOrNull()?.let(::SongArt)

/**
 * Companion Now, over everything from the Now bar while another app plays: the song playing there over its blurred
 * cover, with one pill that answers "does it have lyrics?", "Wrong lyrics" and the queue; then what needs the user (to
 * check, the AI) and Retry failed. A pill or a song opens the song sheet; the down arrow and back close it.
 */
@Composable
fun CompanionNowScreen(
    ledger: LedgerState,
    track: CurrentTrack?,
    connected: Boolean,
    timing: PlainTiming,
    checks: Int,
    aiTile: AiTile?,
    removal: RemovalState,
    banner: @Composable () -> Unit,
    onRetryFailed: () -> Unit,
    onOpenChecks: (String?) -> Unit,
    onOpenAi: () -> Unit,
    onClose: () -> Unit,
) {
    // The queue sweep read here, not in the shell: its progress changes once per song it looks up.
    val sweep by NowPlaying.sweep.collectAsStateWithLifecycle()
    val retrying = sweep?.retrying == true
    val failed = ledger.counts()[LyricsStatus.ERROR] ?: 0
    var sheet by rememberSaveable { mutableStateOf<String?>(null) }
    val status = playingStatus(track, ledger)
    // The entry the pill speaks for: the first copy of the song with a status.
    val playingEntry = track?.paths?.firstOrNull { ledger.entries[it] != null }
    val removableNow = track?.paths.orEmpty().filter { removal.canRemove(ledger.entries[it]) }
    Scaffold(
        containerColor = MaterialTheme.colorScheme.background,
        topBar = {
            LyrifyTopBar(
                title = {
                    Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(12.dp)) {
                        BrandMark(size = 28.dp)
                        Text(stringResource(R.string.app_name), maxLines = 1, overflow = TextOverflow.Ellipsis)
                    }
                },
                navigation = { ChromeIconButton(R.drawable.ic_keyboard_arrow_down, stringResource(R.string.companion_close), onClose) },
            )
        },
        // Messages dock at the bottom, above the gesture area.
        bottomBar = { ToastSlot(Modifier.navigationBarsPadding().padding(horizontal = ScreenPadding), padding = PaddingValues(bottom = 12.dp)) },
    ) { contentPadding ->
        val reduced = LocalReducedMotion.current
        LazyColumn(
            state = rememberLazyListState(),
            modifier = Modifier.fillMaxSize(),
            contentPadding = PaddingValues(bottom = contentPadding.calculateBottomPadding() + 24.dp),
            verticalArrangement = Arrangement.spacedBy(16.dp),
        ) {
            item(key = "hero", contentType = "hero") {
                Box(rowMotion(reduced)) {
                    NowHero(
                        track = track,
                        pill = nowPill(status),
                        sweep = sweep,
                        canRemove = removableNow.isNotEmpty(),
                        top = contentPadding.calculateTopPadding(),
                        banner = banner,
                        onPill = { playingEntry?.let { sheet = it } },
                        onWrongLyrics = { removal.ask(removableNow) },
                    )
                }
            }
            val ai = aiTile
            if (checks > 0 || ai != null) {
                item(key = "tiles", contentType = "tiles") {
                    Row(horizontalArrangement = Arrangement.spacedBy(12.dp), modifier = rowMotion(reduced).padding(horizontal = ScreenPadding)) {
                        if (checks > 0) CheckTile(checks, Modifier.weight(1f)) { onOpenChecks(null) }
                        if (ai != null) AiTileCard(ai, Modifier.weight(1f), onOpenAi)
                    }
                }
            }
            if (failed > 0) {
                item(key = "retry", contentType = "retry") {
                    LyrifyCard(rowMotion(reduced).fillMaxWidth().padding(horizontal = ScreenPadding)) {
                        Box(Modifier.padding(horizontal = 16.dp, vertical = 8.dp)) { RetryRow(failed, retrying, canRetry = connected, onRetryFailed) }
                    }
                }
            }
        }
    }

    sheet?.let { ledger.entries[it] }?.let { entry ->
        LyricsSheet(
            entry = entry,
            song = null,
            onPickLyrics = {
                sheet = null
                onOpenChecks(entry.path)
            },
            onDismiss = { sheet = null },
        )
    }
}

@Composable
private fun NowHero(
    track: CurrentTrack?,
    pill: NowPill,
    sweep: SweepProgress?,
    canRemove: Boolean,
    top: Dp,
    banner: @Composable () -> Unit,
    onPill: () -> Unit,
    onWrongLyrics: () -> Unit,
) {
    val cover = nowCover(track)
    var why by remember { mutableStateOf(false) }
    Box {
        CoverBackdrop(cover, top + BACKDROP_HEIGHT)
        Column(
            horizontalAlignment = Alignment.CenterHorizontally,
            verticalArrangement = Arrangement.spacedBy(12.dp),
            modifier = Modifier.fillMaxWidth().padding(start = ScreenPadding, end = ScreenPadding, top = top + 4.dp),
        ) {
            banner()
            if (pill == NowPill.Idle) {
                EmptyState(EmptyArt.Glyph, stringResource(R.string.playing_idle), text = stringResource(R.string.playing_idle_detail))
                return@Column
            }
            PlayerChip(track)
            Crossfade(targetState = cover, animationSpec = tween(COVER_FADE_MS), label = "cover") {
                val shape = RoundedCornerShape(28.dp)
                SongCover(it, size = 208.dp, shape = shape, modifier = Modifier.shadow(16.dp, shape))
            }
            if (track != null) {
                Column(horizontalAlignment = Alignment.CenterHorizontally) {
                    Text(track.title, style = MaterialTheme.typography.headlineSmall, textAlign = TextAlign.Center, maxLines = 2, overflow = TextOverflow.Ellipsis)
                    track.artist?.let {
                        Text(it, style = MaterialTheme.typography.bodyLarge, color = MaterialTheme.colorScheme.onSurfaceVariant, textAlign = TextAlign.Center, maxLines = 1, overflow = TextOverflow.Ellipsis)
                    }
                }
            }
            FlowRow(horizontalArrangement = Arrangement.spacedBy(8.dp, Alignment.CenterHorizontally), verticalArrangement = Arrangement.spacedBy(8.dp)) {
                AnimatedContent(
                    targetState = pill,
                    transitionSpec = { fadeIn(tween(PILL_MS)) togetherWith fadeOut(tween(PILL_MS)) },
                    label = "pill",
                ) { shown ->
                    // The live region is the pill itself, clickable or not, so what TalkBack hears includes its label.
                    val live = Modifier.semantics(mergeDescendants = true) { liveRegion = LiveRegionMode.Polite }
                    when (shown) {
                        NowPill.Idle -> Unit
                        is NowPill.Busy -> StatusPill(stringResource(shown.label), tone = null, modifier = live, large = true, leading = { BrandGlyph(width = 20.dp, sweeping = true) })
                        NowPill.NoFile -> StatusPill(stringResource(NowPill.NoFile.label), tone = null, modifier = live, large = true, icon = NowPill.NoFile.icon, onClick = { why = true })
                        NowPill.Unreadable -> StatusPill(stringResource(NowPill.Unreadable.label), tone = null, modifier = live, large = true, icon = NowPill.Unreadable.icon)
                        is NowPill.Done -> StatusPill(shown.style.status, live, onClick = onPill, large = true)
                    }
                }
                if (canRemove) {
                    LyrifyButton(stringResource(R.string.wrong_lyrics), onClick = onWrongLyrics, kind = ButtonKind.SECONDARY, icon = R.drawable.ic_flag, compact = true)
                }
            }
            sweep?.takeIf { it.total > 0 }?.let { QueueLine(it) }
        }
    }
    if (why) {
        HelpSheet(stringResource(NowPill.NoFile.label), stringResource(NowPill.NoFile.sentence)) { why = false }
    }
}

/**
 * Behind the top bar and the cover: the cover, blurred (Android 12 and later), fading into the surface before the
 * title, so text never sits on the image. Without a cover, or on Android 11, a soft gradient from the primary container.
 */
@Composable
private fun CoverBackdrop(cover: Any?, height: Dp) {
    val colors = MaterialTheme.colorScheme
    val context = LocalContext.current
    Box(Modifier.fillMaxWidth().height(height)) {
        Crossfade(targetState = cover?.takeIf { Build.VERSION.SDK_INT >= Build.VERSION_CODES.S }, animationSpec = tween(COVER_FADE_MS), label = "backdrop") { shown ->
            if (shown != null) {
                // A song on the phone gets the player's backdrop's small cover: blurred this much, a full-width one would
                // only cost decoding and memory (PW1). Another app's picture is already in memory as it is.
                val request = remember(shown, context) { (shown as? SongArt)?.let { backdropRequest(context, it) } ?: shown }
                AsyncImage(model = request, contentDescription = null, contentScale = ContentScale.Crop, modifier = Modifier.fillMaxSize().blur(48.dp).alpha(BACKDROP_ALPHA))
            } else {
                Box(Modifier.fillMaxSize().background(Brush.verticalGradient(listOf(colors.primaryContainer, colors.surface))))
            }
        }
        Box(
            Modifier.fillMaxSize().background(
                Brush.verticalGradient(
                    0f to colors.surface.copy(alpha = 0.8f),
                    0.3f to colors.surface.copy(alpha = 0.3f),
                    0.75f to colors.surface.copy(alpha = 0.55f),
                    1f to colors.surface,
                ),
            ),
        )
    }
}

/** "Playing in <app>" with the app's icon when the phone gives it, else a generic play icon. */
@Composable
private fun PlayerChip(track: CurrentTrack?) {
    val player = track?.player
    val icon = rememberAppIcon(player?.packageName)
    Surface(
        shape = CircleShape,
        color = MaterialTheme.colorScheme.surface.copy(alpha = 0.72f),
        contentColor = MaterialTheme.colorScheme.onSurface,
        border = BorderStroke(1.dp, MaterialTheme.colorScheme.outlineVariant),
    ) {
        Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(8.dp), modifier = Modifier.heightIn(min = 28.dp).padding(start = 6.dp, end = 12.dp)) {
            if (icon != null) {
                Image(icon, contentDescription = null, modifier = Modifier.size(16.dp).clip(RoundedCornerShape(5.dp)))
            } else {
                Icon(painterResource(R.drawable.ic_play_circle), contentDescription = null, modifier = Modifier.size(16.dp))
            }
            Text(
                if (player != null) stringResource(R.string.playing_in, player.name) else stringResource(R.string.now_playing),
                style = MaterialTheme.typography.labelMedium,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis,
            )
        }
    }
}

/**
 * The player's app icon at [size], drawn off the main thread (area council u1); null when the phone does not show KJB
 * that app, and until it is drawn: another app's name never shows beside the last app's icon.
 */
@Composable
fun rememberAppIcon(packageName: String?, size: Dp = 16.dp): ImageBitmap? {
    val context = LocalContext.current
    val px = with(LocalDensity.current) { size.roundToPx() }
    // Kept with the app it is of: a state keeps its last value until the new one is drawn.
    val icon by produceState<Pair<String, ImageBitmap?>?>(null, packageName, px) {
        value = packageName?.let {
            it to withContext(Dispatchers.IO) {
                try {
                    context.packageManager.getApplicationIcon(it).toBitmap(px, px).asImageBitmap()
                } catch (e: PackageManager.NameNotFoundException) {
                    null
                }
            }
        }
    }
    return icon?.takeIf { it.first == packageName }?.second
}

/** The queue as a sung line and "34/120"; paused shows a pause icon, "Paused" and a grey bar. */
@Composable
private fun QueueLine(sweep: SweepProgress) {
    val muted = MaterialTheme.colorScheme.onSurfaceVariant
    val progress by animateFloatAsState(sweep.checked.toFloat() / sweep.total.coerceAtLeast(1), label = "queue")
    val description = stringResource(if (sweep.paused) R.string.sweep_paused else R.string.sweep_progress, sweep.checked, sweep.total)
    Row(
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(8.dp),
        modifier = Modifier.clearAndSetSemantics { contentDescription = description },
    ) {
        Icon(painterResource(if (sweep.paused) R.drawable.ic_pause else R.drawable.ic_queues), contentDescription = null, tint = muted, modifier = Modifier.size(18.dp))
        if (sweep.paused) Text(stringResource(R.string.sweep_paused_short), style = MaterialTheme.typography.labelMedium, color = muted)
        SungBar(progress, Modifier.width(120.dp), paused = sweep.paused)
        Text(stringResource(R.string.sweep_count, sweep.checked, sweep.total), style = MaterialTheme.typography.labelMedium.tabular(), color = muted)
    }
}

/** "2 To check": opens Check these. */
@Composable
private fun CheckTile(count: Int, modifier: Modifier, onOpen: () -> Unit) {
    val tone = LocalStatusColors.current[Tone.CHECK]
    val description = pluralStringResource(R.plurals.check_card, count, count)
    LyrifyCard(modifier.semantics { contentDescription = description }, color = tone.container, contentColor = tone.onContainer, onClick = onOpen) {
        TileContent(chevron = true) {
            ToneCircle(R.drawable.ic_help_fill, Tone.CHECK)
            Column(Modifier.weight(1f)) {
                Text(formatCount(count), style = MaterialTheme.typography.titleLarge.tabular(), maxLines = 1)
                Text(stringResource(R.string.group_to_check), style = MaterialTheme.typography.labelMedium, maxLines = 1)
            }
        }
    }
}

/** The AI at a glance: a mini ring, a big value and a two-word label; opens the AI tab. */
@Composable
private fun AiTileCard(tile: AiTile, modifier: Modifier, onOpen: () -> Unit) {
    LyrifyCard(modifier, color = MaterialTheme.colorScheme.surfaceContainerHigh, onClick = onOpen) {
        TileContent(chevron = true) {
            AiRing(tile.ring, Centre.Glyph, size = 40.dp)
            Column(Modifier.weight(1f)) {
                Text(tileText(tile.value), style = MaterialTheme.typography.titleLarge.tabular(), maxLines = 1, overflow = TextOverflow.Ellipsis)
                Text(stringResource(tile.label), style = MaterialTheme.typography.labelMedium, color = MaterialTheme.colorScheme.onSurfaceVariant, maxLines = 1)
            }
        }
    }
}

@Composable
private fun TileContent(chevron: Boolean, content: @Composable RowScope.() -> Unit) {
    Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(12.dp), modifier = Modifier.heightIn(min = 72.dp).padding(start = 12.dp, end = 8.dp)) {
        content()
        if (chevron) Icon(painterResource(R.drawable.ic_chevron_right), contentDescription = null, modifier = Modifier.size(20.dp))
    }
}

/** "3 lookups failed · Retry": KJB retries by itself, this does it at once; on Companion Now and on Tools. */
@Composable
internal fun RetryRow(failed: Int, retrying: Boolean, canRetry: Boolean, onRetryFailed: () -> Unit) {
    Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(12.dp)) {
        Icon(painterResource(R.drawable.ic_sync_problem), contentDescription = null, tint = LocalStatusColors.current[Tone.ERROR].accent, modifier = Modifier.size(20.dp))
        Text(pluralStringResource(R.plurals.retry_title, failed, failed), style = MaterialTheme.typography.bodyMedium, modifier = Modifier.weight(1f))
        LyrifyButton(
            stringResource(if (retrying) R.string.retrying else R.string.retry_failed),
            onClick = onRetryFailed,
            kind = ButtonKind.GHOST,
            icon = R.drawable.ic_refresh,
            enabled = canRetry && !retrying,
            compact = true,
        )
    }
}

private const val BACKDROP_ALPHA = 0.6f
private val BACKDROP_HEIGHT = 300.dp
private const val COVER_FADE_MS = 300
private const val PILL_MS = 220
