package app.lyrify.ui

import android.app.ActivityManager
import android.content.ContentUris
import android.content.Context
import android.content.res.Resources
import android.provider.MediaStore
import androidx.activity.ComponentActivity
import androidx.activity.compose.setContent
import androidx.annotation.StringRes
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.remember
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.platform.LocalAccessibilityManager
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.contentDescription
import androidx.lifecycle.compose.LifecycleResumeEffect
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import app.lyrify.R
import app.lyrify.addon.AddonState
import app.lyrify.addon.KjbAddons
import app.lyrify.addon.packageChanges
import app.lyrify.downloads.DlAddon
import app.lyrify.library.LibraryGraph
import app.lyrify.library.LibraryState
import app.lyrify.player.OpenedFiles
import app.lyrify.settings.SettingsSection
import app.lyrify.tags.CoverVersions
import coil3.ImageLoader
import coil3.asImage
import coil3.compose.AsyncImage
import coil3.decode.DataSource
import coil3.fetch.FetchResult
import coil3.fetch.Fetcher
import coil3.fetch.ImageFetchResult
import coil3.imageLoader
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
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.flow.onStart
import kotlinx.coroutines.withContext
import org.jetbrains.compose.resources.stringResource

// say and messageToast, Android's covers (AndroidCovers and its Coil loader), rememberDockOffers and LibraryUnavailable:
// the parts of Chrome.kt, Components.kt, BottomBar.kt and LibraryScreen.kt that still need :app. say moves with the
// screens that call it; SongCover is shared, its Android loader stays here.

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

/** While the songs are read, nothing; when they cannot be, why, and the way to Settings. */
@Composable
internal fun LibraryUnavailable(state: LibraryState, modifier: Modifier) {
    val nav = LocalNavigator.current
    val context = LocalContext.current
    LifecycleResumeEffect(state) {
        // All files access may have been turned on meanwhile.
        if (state == LibraryState.Unreadable) LibraryGraph.repository(context).refresh()
        onPauseOrDispose {}
    }
    if (state != LibraryState.Unreadable) return
    Box(modifier.fillMaxSize(), contentAlignment = Alignment.Center) {
        EmptyState(
            EmptyArt.Icon(R.drawable.ic_folder_off),
            stringResource(R.string.lib_unreadable_title),
            text = stringResource(R.string.lib_unreadable),
            action = stringResource(R.string.settings_title),
            // All files access is under Lyrics, which starts closed.
            onAction = { nav.open(Page.Settings(SettingsSection.LYRICS)) },
        )
    }
}

// Top bars

// Toasts

/**
 * KJB's one Compose root on Android: each activity sets its content here, under LocalToasts ([toasts], or a live
 * [ToastState] when none is given). AndroidChromeTest's root rule keeps the raw root APIs to this file and the iPhone's.
 */
fun ComponentActivity.setKjbContent(toasts: ToastState? = null, content: @Composable () -> Unit) = setContent {
    CompositionLocalProvider(LocalToasts provides (toasts ?: rememberToastState(LocalAccessibilityManager.current))) { content() }
}

/** A song's heart for TalkBack as an R id, for the widget and the notification; the screens read [heartLabel]'s words. */
@StringRes
internal fun heartLabelId(on: Boolean): Int = if (on) R.string.lib_unfavourite else R.string.lib_favourite_song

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
 * A [SongCover]'s request for [model], drawn [at] the bar, in the player, elsewhere or blurred behind
 * ([backdropRequest]). Coil keeps a cover under its own key for the song at the size it was loaded at, and a smaller one
 * in memory never stands in for a larger request; the bar's is kept apart ([barCoverKey]). A size not loaded yet starts
 * on one already there, never on the default: the player's on the bar's (as it grows out of the bar), any other on the
 * song's own key. A song's cover is asked to fit: [SongArtFetcher] sizes it by its longer side, as MediaStore cuts it
 * down, so Coil's memory check measures that side too and a wide or tall cover is found by every size up to the one
 * read; the screen still crops it (PW3).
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

    @Composable
    override fun backdropReady(art: SongArt): Boolean = LocalContext.current.imageLoader.memoryCache?.get(backdropCoverKey(art)) != null

    @Composable
    override fun ReadAhead(covers: List<SongArt>, playerPx: Int, barPx: Int) {
        val context = LocalContext.current
        LaunchedEffect(covers, playerPx, barPx) {
            covers.forEach { art -> coverAheadRequests(context, art, playerPx, barPx).forEach { context.imageLoader.execute(it) } }
        }
    }
}

