package app.lyrify.huddle

import android.graphics.BitmapFactory
import androidx.compose.ui.graphics.ImageBitmap
import androidx.compose.ui.graphics.asImageBitmap
import app.lyrify.downloads.CardAnswer
import app.lyrify.downloads.DownloadItem
import app.lyrify.downloads.DownloadState
import app.lyrify.downloads.DownloadsUi
import app.lyrify.library.LibraryState
import app.lyrify.library.Song
import app.lyrify.stats.LoggedPlay
import app.lyrify.player.coverSample
import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.flow.mapLatest
import kotlinx.coroutines.flow.mapNotNull
import kotlinx.coroutines.withContext
import java.util.WeakHashMap

/** Each cover's [picture], decoded once; an entry goes with its cover ([NowCover] keeps no equals of its own). */
private val pictures = WeakHashMap<NowCover, Lazy<ImageBitmap?>>()

/**
 * The cover to draw, decoded at its first read and then kept; null when it does not decode. At the largest halving
 * still at least [Messages.COVER_PX] on its longer side ([coverSample]), whatever size its header claims. Read on IO and
 * on main, so the cache takes a lock.
 */
val NowCover.picture: ImageBitmap?
    get() {
        // The decode holds the bytes, never the cover, so the weak key can go.
        val jpeg = jpeg
        return synchronized(pictures) {
            pictures.getOrPut(this) {
                lazy {
                    val bounds = BitmapFactory.Options().apply { inJustDecodeBounds = true }
                    BitmapFactory.decodeByteArray(jpeg, 0, jpeg.size, bounds)
                    val sample = coverSample(bounds.outWidth, bounds.outHeight, Messages.COVER_PX) ?: return@lazy null
                    BitmapFactory.decodeByteArray(jpeg, 0, jpeg.size, BitmapFactory.Options().apply { inSampleSize = sample })?.asImageBitmap()
                }
            }
        }.value
    }

/**
 * A [CardMatcher] over [songs] with what KJB keeps beside it: each friend's song saved from its Search on YouTube
 * ([downloads], KJB Downloads' list: [DownloadItem.card]), from the song file they sent once saved ([received], fx8: the
 * saved file is the card's, whatever its tags), or said Yes to in "Is this the song?" ([answers], kept beside it, item
 * 142); saved twice, the newer one, and the friend's own file before a YouTube save, being the song itself; a Yes on a
 * copy still here comes before it. Each keeps only the paths still in [songs] before they merge, so a Yes on a copy since
 * deleted never hides a download still here. A No's copies are never offered for that song again.
 */
fun cardMatcher(songs: List<Song>, downloads: List<DownloadItem> = emptyList(), answers: List<CardAnswer> = emptyList(), received: List<IncomingFile> = emptyList()): CardMatcher {
    val paths = songs.mapTo(HashSet()) { it.path }
    return CardMatcher(
        songs,
        downloads.asReversed().mapNotNull { item -> item.card?.let { card -> (item.state as? DownloadState.Done)?.path?.takeIf(paths::contains)?.let { card to it } } }.toMap() +
            received.mapNotNull { file -> file.saved?.takeIf(paths::contains)?.let { file.song to it } } +
            answers.asReversed().filter { it.yes }.mapNotNull { answer -> answer.path.takeIf(paths::contains)?.let { answer.song to it } },
        answers.filterNot { it.yes }.groupBy({ it.song }, { it.path }).mapValues { it.value.toSet() },
    )
}

/**
 * One [CardMatcher] for each read of the library, each change to what it takes from KJB Downloads (the songs saved
 * for friends' songs, and the answers to "Is this the song?"; a download's progress or the list being read makes none)
 * and each song file a friend sent being saved ([received], Huddle's; one still on its way makes none, fx8),
 * built on [compute], the newest replacing one still building (fx5, item 16; perf audit findings 1 and 2: every sheet and
 * page built its own, 0.1 to 0.3 s at 7,000 songs, and a second once Downloads' list came). HuddleGraph shares it.
 */
@OptIn(ExperimentalCoroutinesApi::class)
fun cardMatchers(
    libraries: Flow<LibraryState>,
    downloads: Flow<DownloadsUi>,
    received: Flow<List<IncomingFile>>,
    compute: CoroutineDispatcher = Dispatchers.Default,
    build: (List<Song>, List<DownloadItem>, List<CardAnswer>, List<IncomingFile>) -> CardMatcher = ::cardMatcher,
): Flow<CardMatcher> = combine(
    libraries.mapNotNull { (it as? LibraryState.Ready)?.library?.songs }.distinctUntilChanged { old, new -> old === new },
    downloads.map { ui -> ui.items.filter { it.card != null && it.state is DownloadState.Done } to ui.answers }.distinctUntilChanged(),
    // Saved only: a name written down as it lands (c5) is no song yet (council).
    received.map { files -> files.filter { it.saved != null && it.stage == FileStage.SAVED } }.distinctUntilChanged { old, new -> old.map { it.song to it.saved } == new.map { it.song to it.saved } },
) { songs, links, saved -> Triple(songs, links, saved) }
    .mapLatest { (songs, links, saved) -> withContext(compute) { build(songs, links.first, links.second, saved) } }

/**
 * The ids of [cards] (friends' cards not played yet) that a counted play of the song at [path] played: their song file as
 * it is here (`kjbfile://<fileId>`, a Listen first copy) or where it was saved ([incoming]: kept, Always keep, or this
 * phone's own copy of its audio), any card with that audio (two friends sent one song), or one of their songs as this
 * library has it ([matcher], a sure match only).
 */
fun playedCards(path: String, cards: List<Received>, incoming: Map<String, IncomingFile>, matcher: CardMatcher?): List<String> {
    val audio = incoming.values.filter { path == "${SongFiles.SCHEME}://${it.fileId}" || it.saved == path }.mapTo(HashSet()) { it.file.hash }
    return cards.filter { received ->
        val file = received.card.file
        (file != null && (path == "${SongFiles.SCHEME}://${file.fileId}" || file.hash in audio)) ||
            received.card.songs.any { (matcher?.match(it) as? Match.Found)?.song?.path == path }
    }.map { it.id }
}

/** [playedCards] for the counted [plays] of the play log, each only for the cards that came before it ended: those Huddle missed. */
fun playedCards(plays: List<LoggedPlay>, cards: List<Received>, incoming: Map<String, IncomingFile>, matcher: CardMatcher?): List<String> =
    plays.filter { it.counted }.flatMap { play -> playedCards(play.song.path, cards.filter { it.at <= play.startedAt + play.heardMs }, incoming, matcher) }.distinct()
