package app.lyrify.huddle

import android.graphics.BitmapFactory
import androidx.compose.ui.graphics.ImageBitmap
import androidx.compose.ui.graphics.asImageBitmap
import app.lyrify.backup.ImportSong
import app.lyrify.backup.JsonFields.text
import app.lyrify.backup.SongMatcher
import app.lyrify.downloads.CardAnswer
import app.lyrify.downloads.DownloadItem
import app.lyrify.downloads.DownloadState
import app.lyrify.downloads.DownloadsUi
import app.lyrify.library.LibraryState
import app.lyrify.library.Song
import app.lyrify.lyrics.TrackNames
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
import kotlin.math.abs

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

/** How a friend's song was found in this phone's library. */
sealed interface Match {
    /** By its title, artist, album (when the card has one) and length: it plays. */
    data class Found(val song: Song) : Match

    /**
     * Only a loose match: by its title and length on another album or by another artist, by its title and artist at
     * another length or as one of two copies, or as a video saved from YouTube names it. KJB asks "Is this the song?"
     * first.
     */
    data class Maybe(val song: Song) : Match

    /** Not in this library, or several songs fit: never a guess. */
    data object Missing : Match
}

/**
 * Friends' songs in this phone's library ([songs]), made off the main thread once per library read, once per download
 * saved for a friend's song ([downloads], KJB Downloads' list: [DownloadItem.card]), once per answer to "Is this the
 * song?" ([answers], kept beside it) and once per song file a friend sent that was saved ([received], fx8). Several
 * composables each hold one.
 */
class CardMatcher(songs: List<Song>, downloads: List<DownloadItem> = emptyList(), answers: List<CardAnswer> = emptyList(), received: List<IncomingFile> = emptyList()) {
    private val matcher = SongMatcher(songs)

    /**
     * The owner's own music (item 139): the songs in the kjb folder ([SongFiles.inKjbFolder], where received songs are
     * saved too), asked first, so of several they win (item 105).
     */
    private val kjb = SongMatcher(songs.filter { SongFiles.inKjbFolder(it.path) })

    /**
     * Each friend's song saved from its Search on YouTube, or from the song file they sent (fx8: the saved file is the
     * card's, whatever its tags), with that file when the library has it; saved twice, the newer one still here, and the
     * friend's own file before a YouTube save, being the song itself. A Yes to "Is this the song?" on a copy still here
     * comes before it (item 142).
     */
    private val saved: Map<CardSong, Song> = run {
        val files = songs.associateBy { it.path }
        downloads.asReversed().mapNotNull { item -> item.card?.let { card -> (item.state as? DownloadState.Done)?.let { files[it.path] }?.let { card to it } } }.toMap() +
            received.mapNotNull { file -> file.saved?.let(files::get)?.let { file.song to it } } +
            answers.asReversed().filter { it.yes }.mapNotNull { answer -> files[answer.path]?.let { answer.song to it } }
    }

    /** Each friend's song and the copies a No to "Is this the song?" said it is not: never offered for it again (item 142). */
    private val notIt: Map<CardSong, Set<String>> = answers.filterNot { it.yes }.groupBy({ it.song }, { it.path }).mapValues { it.value.toSet() }

    /** Each song under the titles a video's title and tags may give it ([names]), with the artist that goes with each. */
    private val byName: Map<String, List<Pair<String?, Song>>> =
        songs.flatMap { song -> names(song.title, song.artist).map { (artist, title) -> title to (artist to song) } }.groupBy({ it.first }, { it.second })

    /**
     * [song] in this phone's library. A song saved for it from YouTube plays at once, whatever its tags (item 138). Else
     * through the import matcher ([SongMatcher.find]: title, artist, album as far as known, a length within 2 s, never a
     * guess when several fit), each pass asking the songs in kjb first ([kjb]): found with all its tags, or with them all
     * but a remaster or an edition, or what a video adds ([videos], [same]); else a maybe without the album, then by its title and
     * artist at any length, the nearest of several ([SongMatcher.nearest]: your copy of it, user 2026-11-25), then as a
     * video saved from YouTube names it, then without the artist (hd-research-check.md U7), else missing (Search on
     * YouTube). A copy the user said No to ([notIt]) is never it, in any pass: the next one is asked about.
     */
    fun match(song: CardSong): Match {
        saved[song]?.let { return Match.Found(it) }
        val no = notIt[song].orEmpty()
        fun find(artist: String?, album: String?): Song? =
            listOf(kjb, matcher).firstNotNullOfOrNull { it.find(ImportSong(location = song.title, path = null, title = song.title, artist = artist, album = album, durationMs = song.durationMs))?.takeUnless { found -> found.path in no } }
        find(song.artist, song.album)?.let { return Match.Found(it) }
        val videos = videos(song).filterNot { it.path in no }
        videos.filter { same(song, it) }.let { fits -> fits.singleOrNull() ?: fits.singleOrNull { SongFiles.inKjbFolder(it.path) } }?.let { return Match.Found(it) }
        return (
            find(song.artist, null) ?: song.artist?.let { artist -> listOf(kjb, matcher).firstNotNullOfOrNull { it.nearest(song.title, artist, song.durationMs, no) } }
                ?: videos.firstOrNull() ?: find(null, null)
            )?.let { Match.Maybe(it) } ?: Match.Missing
    }

    /**
     * [song] as YouTube names it (item 138), by any of its [names] with an artist: the songs by that artist, or by none,
     * at a length within [VIDEO_LENGTH_MS] (a video's intro and outro); those by the artist first, then those in kjb, then
     * the nearest length. One look-up in [byName] for each name. None for a title alone: it could be anyone's song.
     */
    private fun videos(song: CardSong): List<Song> = names(song.title, song.artist).filter { it.first != null }
        .flatMap { (artist, title) -> byName[title].orEmpty().filter { (by, found) -> (by == null || by == artist) && abs(found.durationMs - song.durationMs) <= VIDEO_LENGTH_MS } }
        .sortedWith(compareBy({ it.first == null }, { !SongFiles.inKjbFolder(it.second.path) }, { abs(it.second.durationMs - song.durationMs) }))
        .map { it.second }
        .distinct()

    private companion object {
        /** How much longer or shorter a video may be than the song: its intro and outro, at most a minute and a half. */
        const val VIDEO_LENGTH_MS: Long = 90_000

        /** A remaster said at the end of a title with no brackets or dash: "Remaster", "2015 Remastered", "Remastered 2015". */
        val BARE_REMASTER = Regex("""\s+(?:\d{4}\s+)?(?:digital(?:ly)?\s+)?remaster(?:ed)?(?:\s+(?:\d{4}|version|edition))*$""", RegexOption.IGNORE_CASE)

        /** A remaster or an edition, in brackets or after a dash: "(2015 Remaster)", "- Deluxe Edition", "[Expanded Edition]". */
        val EDITION = Regex("""\s*[(\[][^()\[\]]*\b(?:remaster(?:ed)?|deluxe|edition)\b[^()\[\]]*[)\]]|\s+[-–—]\s+[^-–—]*\b(?:remaster(?:ed)?|deluxe|edition)\b[^-–—]*$""", RegexOption.IGNORE_CASE)

        /** A live recording, said in brackets or after a dash ("(Live)", "- Live at Harbour Hall"): only another live one is it. */
        val LIVE = Regex("""[(\[][^()\[\]]*\b(?:live|unplugged)\b[^()\[\]]*[)\]]|\s[-–—]\s.*\b(?:live|unplugged)\b""", RegexOption.IGNORE_CASE)

        /**
         * Whether [found] is [song] but for a remaster or an edition, or what a video adds ([edition]): the same title,
         * artist and album that way, and a length within [SongMatcher.LENGTH_TOLERANCE_MS]. Any other bracket ("(Reprise)",
         * "(Disc 2)") is another song, so it asks.
         */
        fun same(song: CardSong, found: Song): Boolean {
            val artist = TrackNames.cleanArtist(song.artist)?.let(::key) ?: return false
            val title = edition(song.title) ?: return false
            val album = song.album?.let(::edition) ?: return false
            return abs(found.durationMs - song.durationMs) <= SongMatcher.LENGTH_TOLERANCE_MS && artist == TrackNames.cleanArtist(found.artist)?.let(::key) &&
                title == edition(found.title) && album == found.album?.let(::edition)
        }

        /**
         * The (artist, title) pairs a song's [title] and [artist] may mean as YouTube writes them, as comparison keys: the
         * title without what videos add ([TrackNames.cleanTitle]) by the artist without its channel's " - Topic" or VEVO
         * (null when there is none), and an "Artist - Title" title read both ways round, split before its versions go, so
         * "Artist - Live Forever" keeps its title. Each title without any version in brackets, after a dash or bare at its
         * end; a live one says so, so it is only another live one. feat. aside on both.
         */
        fun names(title: String, artist: String?): List<Pair<String?, String>> {
            val clean = TrackNames.cleanTitle(title)
            val split = TrackNames.splitArtistTitle(clean)
            return listOfNotNull(artist to clean, split, split?.let { (first, second) -> second to first }).mapNotNull { (by, name) ->
                key(TrackNames.withoutVersionTags(name).replace(BARE_REMASTER, "")).takeIf(String::isNotEmpty)
                    ?.let { TrackNames.cleanArtist(by)?.let(::key)?.takeIf(String::isNotEmpty) to it + if (LIVE.containsMatchIn(name)) LIVE_KEY else "" }
            }
        }

        /**
         * A title or an album as [same] compares it: without what videos add ([TrackNames.cleanTitle]), a remaster or an
         * edition ([EDITION], [BARE_REMASTER]) and feat.; a live one says so, so it is only another live one. Null when
         * nothing is left of it.
         */
        fun edition(title: String): String? =
            key(TrackNames.cleanTitle(title).replace(EDITION, "").replace(BARE_REMASTER, "")).takeIf(String::isNotEmpty)?.plus(if (LIVE.containsMatchIn(title)) LIVE_KEY else "")

        fun key(text: String): String = TrackNames.normalize(TrackNames.withoutFeat(text))

        /** Kept on a live title's key: no title's key holds a "|". */
        const val LIVE_KEY: String = "|live"
    }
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
    build: (List<Song>, List<DownloadItem>, List<CardAnswer>, List<IncomingFile>) -> CardMatcher = ::CardMatcher,
): Flow<CardMatcher> = combine(
    libraries.mapNotNull { (it as? LibraryState.Ready)?.library?.songs }.distinctUntilChanged { old, new -> old === new },
    downloads.map { ui -> ui.items.filter { it.card != null && it.state is DownloadState.Done } to ui.answers }.distinctUntilChanged(),
    // Saved only: a name written down as it lands (c5) is no song yet (council).
    received.map { files -> files.filter { it.saved != null && it.stage == FileStage.SAVED } }.distinctUntilChanged { old, new -> old.map { it.song to it.saved } == new.map { it.song to it.saved } },
) { songs, links, saved -> Triple(songs, links, saved) }
    .mapLatest { (songs, links, saved) -> withContext(compute) { build(songs, links.first, links.second, saved) } }
