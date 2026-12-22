package app.lyrify.ui

import android.app.ActivityManager
import android.content.ContentUris
import android.content.Context
import android.content.res.Resources
import android.provider.MediaStore
import androidx.activity.ComponentActivity
import androidx.activity.compose.setContent
import androidx.annotation.StringRes
import androidx.compose.foundation.Image
import androidx.compose.foundation.border
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.RowScope
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.statusBarsPadding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.getValue
import androidx.compose.runtime.remember
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.layout.SubcomposeLayout
import androidx.compose.ui.platform.LocalAccessibilityManager
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.heading
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import app.lyrify.R
import app.lyrify.addon.AddonState
import app.lyrify.addon.KjbAddons
import app.lyrify.addon.packageChanges
import app.lyrify.downloads.DlAddon
import app.lyrify.library.LibraryGraph
import app.lyrify.library.LibraryState
import app.lyrify.player.OpenedFiles
import app.lyrify.settings.DockTab
import app.lyrify.tags.CoverVersions
import coil3.ImageLoader
import coil3.asImage
import coil3.compose.AsyncImage
import coil3.decode.DataSource
import coil3.fetch.FetchResult
import coil3.fetch.Fetcher
import coil3.fetch.ImageFetchResult
import coil3.key.Keyer
import coil3.memory.MemoryCache
import coil3.request.ImageRequest
import coil3.request.Options
import coil3.request.crossfade
import coil3.serviceLoaderEnabled
import coil3.size.Precision
import coil3.size.Scale
import coil3.size.pxOrElse
import java.io.IOException
import kotlin.math.min
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.flow.onStart
import kotlinx.coroutines.withContext
import org.jetbrains.compose.resources.StringResource
import org.jetbrains.compose.resources.stringResource

// The main pages' header, say and messageToast, Android's covers (AndroidCovers and its Coil loader), rememberDockOffers
// and OffBarButtons: the parts of Chrome.kt, Components.kt and BottomBar.kt that still need :app. The header moves at
// U2c with HuddleParts; say moves with the screens that call it; SongCover is shared, its Android loader stays here.

@Composable
fun rememberDockOffers(): DockOffers {
    val context = LocalContext.current
    val downloads by remember(context) {
        packageChanges(context.applicationContext, KjbAddons.DOWNLOADS.packageName).onStart { emit(Unit) }
            .map { withContext(Dispatchers.IO) { DlAddon.peek(context) != AddonState.Missing } }
    }.collectAsStateWithLifecycle(initialValue = null)
    val library by remember(context) { LibraryGraph.repository(context).state }.collectAsStateWithLifecycle()
    val books = when (val read = library) {
        is LibraryState.Ready -> read.library.books.isNotEmpty()
        LibraryState.Unreadable -> false
        LibraryState.Loading -> null
    }
    return DockOffers(downloads, books)
}

/**
 * Library's top bar buttons for Search and Tools while the bar leaves them off ([offBar]), so both, and Settings in
 * Tools, stay in reach; Tools' button carries its dot, and TalkBack hears it as on the bar. The tour points at them.
 */
@Composable
fun OffBarButtons(bar: DockBar, onSelect: (DockTab) -> Unit) {
    offBar(bar.items).forEach { tab ->
        val dot = tab == DockTab.TOOLS && bar.toolsDot
        val name = dockItemName(stringResource(tab.label), if (dot) stringResource(R.string.nav_attention) else null)
        Box(Modifier.tourTarget(dockStop(tab))) {
            ChromeIconButton(tab.icon, name, { onSelect(tab) })
            if (dot) DotBadge(Modifier.align(Alignment.TopEnd).padding(top = 6.dp, end = 6.dp))
        }
    }
}

// Top bars

/**
 * The header of the main pages, the bar's roots (Library, Playlists, Search, Tools and what else the bar holds): the KJB
 * logo at the start, then the page's title in the title style, the page's own actions (user decision 2026-11-11), and at
 * the very end Huddle ([HuddleButton]: in reach from every one but Huddle's own, user 2026-11-23; a pill at the end, user
 * 2026-11-24). One line measured as the list header's: Huddle shows its word only while the title still fits whole
 * beside it ([huddleWord]), else its glyph alone, and the title takes what is left. The logo is decorative, so TalkBack
 * reads one heading, the title alone, then the page's buttons, then Huddle. [below]: more of the band under the line, as
 * Search's field. Inner pages keep [LyrifyTopBar] with Back and their own title.
 */
@Composable
fun MainTopBar(tab: DockTab, under: Boolean, backdrop: GlassBackdrop?, actions: @Composable RowScope.() -> Unit = {}, below: (@Composable () -> Unit)? = null) {
    val title = stringResource(headerPage(tab))
    TopBand(under, backdrop) {
        Column(Modifier.statusBarsPadding()) {
            SubcomposeLayout(Modifier.heightIn(min = BAR_HEIGHT).padding(start = 20.dp, end = 12.dp)) { constraints ->
                val loose = constraints.copy(minWidth = 0, minHeight = 0)
                val titlePart = subcompose("title") {
                    Row(verticalAlignment = Alignment.CenterVertically, modifier = Modifier.semantics(mergeDescendants = true) { heading() }) {
                        HeaderLogo()
                        Spacer(Modifier.width(12.dp))
                        Text(title, style = MaterialTheme.typography.headlineSmall, maxLines = 1, overflow = TextOverflow.Ellipsis)
                    }
                }
                val own = subcompose("actions") { Row(verticalAlignment = Alignment.CenterVertically, content = actions) }.map { it.measure(loose) }
                val buttons = own.sumOf { it.width }
                val huddle = if (tab == DockTab.HUDDLE) emptyList() else {
                    // Huddle with its word, measured only for its width: a copy never shown, so it runs no clocks of its own.
                    val withWord = subcompose("huddle width") { CompositionLocalProvider(LocalLayerHeaded provides false) { HuddleButton(word = true) {} } }.sumOf { it.measure(loose).width }
                    val word = huddleWord(constraints.maxWidth, titlePart.sumOf { it.maxIntrinsicWidth(constraints.maxHeight) }, buttons, withWord)
                    subcompose("huddle") {
                        // Opened as Tools' Huddle row opens it (so on its name step until one is picked); Back comes back here.
                        val nav = LocalNavigator.current
                        HuddleButton(word) { nav.open(Page.Huddle(), keepOrigin = true) }
                    }.map { it.measure(loose) }
                }
                val end = buttons + huddle.sumOf { it.width }
                // The title shortens (ending in "...") only once Huddle is down to its glyph and the line is still too short.
                val shownTitle = titlePart.map { it.measure(loose.copy(maxWidth = (constraints.maxWidth - end).coerceAtLeast(0))) }
                val height = maxOf((shownTitle + own + huddle).maxOf { it.height }, constraints.minHeight)
                layout(constraints.maxWidth, height) {
                    shownTitle.forEach { it.placeRelative(0, (height - it.height) / 2) }
                    own.forEach { it.placeRelative(constraints.maxWidth - end, (height - it.height) / 2) }
                    huddle.forEach { it.placeRelative(constraints.maxWidth - it.width, (height - it.height) / 2) }
                }
            }
            below?.invoke()
        }
    }
}

/**
 * Whether the main pages' header shows Huddle with its word, from what is measured, never from the font scale alone:
 * only while the [title] whole (the logo, its gap and the words), the page's own [buttons] and Huddle with its word
 * ([huddle]) all fit [maxWidth], so the title keeps priority over the word (user 2026-11-24). Else the glyph alone.
 */
fun huddleWord(maxWidth: Int, title: Int, buttons: Int, huddle: Int): Boolean = title + buttons + huddle <= maxWidth

/** The name a dock destination's header shows after the logo: the dock's own word for it. */
fun headerPage(tab: DockTab): StringResource = tab.label

/** The header's logo: the launcher's black tile with the Note arm K, as default cover A. */
val HEADER_LOGO = 30.dp

/** The KJB logo at [HEADER_LOGO], its corners rounded as the launcher's; in dark theme a hairline keeps it off the page. Decorative. */
@Composable
private fun HeaderLogo() {
    val shape = RoundedCornerShape(HEADER_LOGO * 10 / 36)
    val edge = if (LocalDarkTheme.current) Modifier.border(1.dp, BrandBlackBorder, shape) else Modifier
    Image(painterResource(R.drawable.kjb_default_cover), contentDescription = null, modifier = Modifier.size(HEADER_LOGO).clip(shape).then(edge))
}

// Toasts

/**
 * KJB's one Compose root on Android: each activity sets its content here, under LocalToasts ([toasts], or a live
 * [ToastState] when none is given). AndroidChromeTest's root rule keeps the raw root APIs to this file and the iPhone's.
 */
fun ComponentActivity.setKjbContent(toasts: ToastState? = null, content: @Composable () -> Unit) = setContent {
    CompositionLocalProvider(LocalToasts provides (toasts ?: rememberToastState(LocalAccessibilityManager.current))) { content() }
}

/** Shows the string [message] with the icon and tone that fit it ([messageToast]). */
suspend fun ToastState.say(resources: Resources, @StringRes message: Int, vararg args: Any): Boolean =
    show(messageToast(message, resources.getString(message, *args)))

/** [text], the words of the string or plural [message], with the icon and tone that fit it: failures in the error tone. */
fun messageToast(message: Int, text: String): Toast = when (message) {
    R.string.check_done_synced -> Toast(text, R.drawable.ic_lyrics, Tone.SYNCED)
    R.string.removal_done, R.string.removal_done_samsung, R.plurals.dupes_moved, R.plurals.dupes_moved_some, R.string.tones_deleted,
    R.plurals.trash_deleted, R.plurals.trash_deleted_some,
    -> Toast(text, R.drawable.ic_delete, Tone.NONE)
    R.string.dupes_restored -> Toast(text, R.drawable.ic_restore_from_trash, Tone.SYNCED)
    R.string.check_not_saved, R.string.check_busy, R.string.dupes_trash_unconfirmed -> Toast(text, R.drawable.ic_sync_problem, Tone.ERROR)
    R.string.removal_failed, R.string.dupes_trash_failed, R.plurals.dupes_moved_none, R.plurals.dupes_trash_refused,
    R.plurals.trash_deleted_none, R.plurals.trash_delete_refused,
    R.string.tones_not_saved, R.string.tones_song_unreadable, R.string.tones_not_deleted, R.string.tones_not_renamed,
    R.string.tones_not_played, R.string.tones_clock_not_opened,
    -> Toast(text, R.drawable.ic_error, Tone.ERROR)
    else -> Toast(text)
}

// Covers

/**
 * Loads a [SongArt] through MediaStore, or a file another app opened from KJB's copy of it ([OpenedFiles.cover]); a song
 * without a cover fails, and the default cover under it shows.
 */
class SongArtFetcher(private val art: SongArt, private val options: Options) : Fetcher {
    override suspend fun fetch(): FetchResult? {
        val context = options.context
        val px = options.size.width.pxOrElse { DEFAULT_PX }
        val uri = art.mediaStoreId?.let { ContentUris.withAppendedId(MediaStore.Audio.Media.EXTERNAL_CONTENT_URI, it) } ?: audioUri(context, art.path)
            ?: return OpenedFiles.cover(context, art.path, px)?.let { ImageFetchResult(it.asImage(), isSampled = coverSampled(it.width, it.height, px), dataSource = DataSource.DISK) }
        val bitmap = try {
            context.contentResolver.loadThumbnail(uri, android.util.Size(px, px), null)
        } catch (e: IOException) {
            // No embedded cover: the default cover shows.
            return null
        }
        return ImageFetchResult(bitmap.asImage(), isSampled = coverSampled(bitmap.width, bitmap.height, px), dataSource = DataSource.DISK)
    }

    class Factory : Fetcher.Factory<SongArt> {
        override fun create(data: SongArt, options: Options, imageLoader: ImageLoader): Fetcher = SongArtFetcher(data, options)
    }

    private companion object {
        const val DEFAULT_PX = 256
    }
}

/**
 * Whether a cover read for a [px] request, [width] by [height], was cut down from more (Coil's isSampled): only when
 * its longer side reached [px]. MediaStore's thumbnail never grows a cover and cuts one down only to at least the size
 * asked, as an opened copy's does ([OpenedFiles.cover]), so a smaller one is all there is: Coil then hands it to any
 * larger request of the song from memory (MemoryCacheService.isCacheValueValidForSize) instead of reading the same
 * picture again, and a cover read ahead at the player's size is found after the skip whatever its size (PW3).
 */
fun coverSampled(width: Int, height: Int, px: Int): Boolean = maxOf(width, height) >= px

class SongArtKeyer : Keyer<SongArt> {
    override fun key(data: SongArt, options: Options): String = coverKey(data)
}

/** A cover's key in the image loader: its path, and its version once Covers & tags changed the song (apply or Undo). */
fun coverKey(art: SongArt): String = if (art.version == 0) art.path else "${art.path}#${art.version}"

/**
 * The key the Now bar keeps [art]'s cover under in memory: the song's ([coverKey]) marked as the bar's, never the key
 * Coil makes itself for the song (the same, with no extras), so a size loaded elsewhere and the bar's small one never
 * take each other's place.
 */
fun barCoverKey(art: SongArt): MemoryCache.Key = MemoryCache.Key(coverKey(art), mapOf(BAR_EXTRA to "1"))

/**
 * A [SongCover]'s request for [model], drawn [at] the bar, in the player or elsewhere. Coil keeps a cover under its own
 * key for the song at the size it was loaded at, and a smaller one in memory never stands in for a larger request; the
 * bar's is kept apart ([barCoverKey]). A size not loaded yet starts on one already there, never on the default: the
 * player's on the bar's (as it grows out of the bar), any other on the song's own key. A song's cover is asked to fit:
 * [SongArtFetcher] sizes it by its longer side, as MediaStore cuts it down, so Coil's memory check measures that side
 * too and a wide or tall cover is found by every size up to the one read; the screen still crops it (PW3).
 */
fun songCoverRequest(context: Context, model: Any, at: CoverAt = CoverAt.ELSEWHERE): ImageRequest {
    val request = ImageRequest.Builder(context).data(model)
    val art = model as? SongArt ?: return request.build()
    val own = MemoryCache.Key(coverKey(art))
    return when (at) {
        CoverAt.BAR -> request.memoryCacheKey(barCoverKey(art)).placeholderMemoryCacheKey(own)
        CoverAt.PLAYER -> request.placeholderMemoryCacheKey(barCoverKey(art))
        CoverAt.ELSEWHERE -> request.placeholderMemoryCacheKey(own)
        CoverAt.BACKDROP -> return backdropRequest(context, art)
    }.scale(Scale.FIT).build()
}

/** The extra on [barCoverKey] that sets the bar's bitmap apart. */
private const val BAR_EXTRA = "kjb#bar"

/**
 * The key the player's backdrop keeps [art]'s small cover under in memory: the song's ([coverKey], so a cover Covers &
 * tags changed is a new key) marked as the backdrop's, so its small bitmap never takes the place of a size the player or
 * a row shows.
 */
fun backdropCoverKey(art: SongArt): MemoryCache.Key = MemoryCache.Key(coverKey(art), mapOf(BACKDROP_EXTRA to "1"))

/**
 * The player's backdrop's request for [art]: [BACKDROP_PX] square (blurred, a larger one would only cost decoding),
 * kept under its own key ([backdropCoverKey]), and starting on whatever size of the song's cover is already in memory
 * while it loads: the blur hides the size. Asked to fit, as [songCoverRequest] asks.
 */
fun backdropRequest(context: Context, art: SongArt): ImageRequest = ImageRequest.Builder(context)
    .data(art)
    .size(BACKDROP_PX)
    .scale(Scale.FIT)
    .memoryCacheKey(backdropCoverKey(art))
    .placeholderMemoryCacheKey(MemoryCache.Key(coverKey(art)))
    .build()

/**
 * The requests that read [art]'s cover into memory ahead of a skip, as the screens will ask for it, so each finds its
 * own key at a size it takes and draws it in its first frame, with no fade (Coil fades no memory hit): the player's
 * cover and the swipe's neighbour at [playerPx] (Coil's own key for the song), the Now bar's at [barPx]
 * ([barCoverKey]), and the backdrop's ([backdropRequest]). [playerPx] is never smaller than the player draws its cover;
 * inexact, as AsyncImage asks for theirs, so a larger bitmap of the song already in memory is not read again (PW3).
 */
fun coverAheadRequests(context: Context, art: SongArt, playerPx: Int, barPx: Int): List<ImageRequest> = listOf(
    songCoverRequest(context, art, CoverAt.PLAYER).newBuilder().size(playerPx),
    songCoverRequest(context, art, CoverAt.BAR).newBuilder().size(barPx),
    backdropRequest(context, art).newBuilder(),
).map { it.precision(Precision.INEXACT).build() }

/** The extra on [backdropCoverKey] that sets the backdrop's bitmap apart. */
private const val BACKDROP_EXTRA = "kjb#backdrop"

/**
 * The image loader of the whole app: song covers from MediaStore, cross-fading in. No network. The covers it keeps in
 * memory take at most [COVERS_IN_MEMORY] of the phone's ordinary heap for an app (its memory class): Coil's own share,
 * which its default takes of the large heap KJB asks for (the manifest's largeHeap), some 100 MB on most phones (PW1).
 * Nothing joins its parts by Coil's service loader: coil-gif's AnimatedImageDecoder would play every GIF or animated
 * WebP, a cover preview in Covers and tags too; only a Camp reaction's own request asks for it ([reactionArtRequest]).
 */
fun songImageLoader(context: Context): ImageLoader =
    ImageLoader.Builder(context)
        .serviceLoaderEnabled(false)
        .components {
            add(SongArtKeyer())
            add(SongArtFetcher.Factory())
        }
        .memoryCache { MemoryCache.Builder().maxSizeBytes((context.getSystemService(ActivityManager::class.java).memoryClass * BYTES_PER_MB * COVERS_IN_MEMORY).toLong()).build() }
        .crossfade(true)
        .build()

/** The share of the ordinary heap the covers in memory may take ([songImageLoader]): a fifth, Coil's default share. */
private const val COVERS_IN_MEMORY = 0.2

private const val BYTES_PER_MB = 1_048_576L

/** The audio file's MediaStore uri, by its path (readable for all audio with All files access). Blocking. */
private fun audioUri(context: Context, path: String): android.net.Uri? {
    @Suppress("DEPRECATION")
    val data = MediaStore.Audio.Media.DATA
    return try {
        context.contentResolver.query(MediaStore.Audio.Media.EXTERNAL_CONTENT_URI, arrayOf(MediaStore.Audio.Media._ID), "$data = ?", arrayOf(path), null)
            ?.use { cursor -> if (cursor.moveToFirst()) ContentUris.withAppendedId(MediaStore.Audio.Media.EXTERNAL_CONTENT_URI, cursor.getLong(0)) else null }
    } catch (e: SecurityException) {
        null
    }
}

/** The covers of [SongCover] and [backdropArt] on Android: Coil's loader ([songImageLoader]) and Covers & tags' versions. */
object AndroidCovers : CoverPort {
    override val versions: StateFlow<Map<String, Int>> get() = CoverVersions.versions

    @Composable
    override fun Cover(model: Any, at: CoverAt, modifier: Modifier) {
        val context = LocalContext.current
        val request = remember(model, context, at) { songCoverRequest(context, model, at) }
        AsyncImage(model = request, contentDescription = null, contentScale = ContentScale.Crop, modifier = modifier)
    }
}

