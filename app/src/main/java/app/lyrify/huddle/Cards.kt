package app.lyrify.huddle

import android.graphics.BitmapFactory
import androidx.compose.ui.graphics.ImageBitmap
import androidx.compose.ui.graphics.asImageBitmap
import app.lyrify.backup.ImportSong
import app.lyrify.backup.SectionJson.flag
import app.lyrify.backup.SectionJson.int
import app.lyrify.backup.SectionJson.jsonObject
import app.lyrify.backup.SectionJson.long
import app.lyrify.backup.SectionJson.text
import app.lyrify.backup.SongMatcher
import app.lyrify.downloads.CardAnswer
import app.lyrify.downloads.DownloadItem
import app.lyrify.downloads.DownloadState
import app.lyrify.library.Song
import app.lyrify.lyrics.TrackNames
import app.lyrify.player.coverSample
import kotlinx.serialization.Serializable
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlin.math.abs

/** A song as Huddle sends it: what a friend's KJB needs to find it in their own library, never the file. */
@Serializable
data class CardSong(val title: String, val artist: String?, val album: String?, val durationMs: Long)

@Serializable
enum class CardKind { SONG, ALBUM, PLAYLIST }

/** What a friend sends: one song, an album or a playlist ([songs] in order), the album's or playlist's [name], and a [note]. */
@Serializable
data class Card(val kind: CardKind, val songs: List<CardSong>, val name: String? = null, val note: String? = null)

/** What a friend's player does now: plays, is paused, or stopped (KJB closed, or the queue emptied). */
enum class NowState { PLAYING, PAUSED, STOPPED }

/** One message between two friends, sealed in its mailbox: [id] is random (a copy the server sends again is dropped), [at] when it was made. */
sealed interface Message {
    val id: String
    val at: Long

    /** A song, an album or a playlist, with its note. */
    data class Share(override val id: String, override val at: Long, val card: Card) : Message

    /** The friend played [song] (from [at]), a [favourite] of theirs or not, shared only when they chose to share their plays with you. */
    data class Play(override val id: String, override val at: Long, val song: CardSong, val favourite: Boolean = false) : Message

    /** The friend removed you: your KJB removes them too. */
    data class Bye(override val id: String, override val at: Long) : Message

    /**
     * The friend's [name], sent whenever they set it, and whether yours is the name of another of their friends
     * ([taken]: pick another, so they can tell you apart). The server keeps only the newest one waiting. [self]: who they
     * are ([HuddleState.self], from KJB 4.1; none from an older KJB), so a new invite or join from them is known as theirs.
     */
    data class Profile(override val id: String, override val at: Long, val name: String, val taken: Boolean = false, val self: String? = null) : Message

    /**
     * What the friend's player does now ([state]), at [positionMs] in [song], told [at]: at each play, pause, resume, skip,
     * seek and stop, and every [SharedPlays.HEARTBEAT_MS] while it plays. The server keeps only the newest one waiting,
     * and the phone only in memory. [cover]: the song's, once it kept playing [Huddle.COVER_AFTER_MS], with a now of its
     * own (or, read late, the song's next now that plays); the others carry none, and the friend's KJB keeps the one it
     * has for the same song.
     */
    data class Now(override val id: String, override val at: Long, val song: CardSong, val state: NowState, val positionMs: Long, val favourite: Boolean = false, val cover: NowCover? = null) : Message
}

/**
 * The cover of the song a friend plays, as their now brings it ([Message.Now.cover]): a JPEG of at most
 * [Messages.COVER_MAX_BYTES], cut square to about [Messages.COVER_PX].
 */
class NowCover(val jpeg: ByteArray) {
    /**
     * The cover to draw, decoded at its first read and then kept; null when it does not decode. At the largest halving
     * still at least [Messages.COVER_PX] on its longer side ([coverSample]), whatever size its header claims.
     */
    val picture: ImageBitmap? by lazy {
        val bounds = BitmapFactory.Options().apply { inJustDecodeBounds = true }
        BitmapFactory.decodeByteArray(jpeg, 0, jpeg.size, bounds)
        val sample = coverSample(bounds.outWidth, bounds.outHeight, Messages.COVER_PX) ?: return@lazy null
        BitmapFactory.decodeByteArray(jpeg, 0, jpeg.size, BitmapFactory.Options().apply { inSampleSize = sample })?.asImageBitmap()
    }
}

/**
 * Messages as their sealed boxes hold them: JSON, then 0x80 and zero bytes up to one of a few sizes ([SIZES]), so the
 * server learns little from a box's length. Keys are short to fit long playlists: "v" format, "i" id, "t" time, "k" kind,
 * "c" card, "s" song or songs, "n" name, "m" note, "f" a favourite, "x" your name taken, "e" a now's state, "p" its place
 * in millis, "j" its cover (a JPEG, base64url); a song is "t" title, "a" artist, "l" album, "d" length in millis.
 * A message of an unknown kind or format (a newer KJB's) reads as null and is dropped.
 */
object Messages {
    /** The most songs a card carries, as Share's limit ([app.lyrify.ui.SHARE_SONGS_MAX]); fewer when they do not fit [SIZES]'s largest. */
    const val SONGS_MAX: Int = 500

    /** The longest title, artist, album or list name a card keeps, in characters. */
    const val TEXT_MAX: Int = 200

    /** The longest note, in characters. */
    const val NOTE_MAX: Int = 500

    /** A now's cover is cut square to this many pixels a side: a friend's face on the friends row. */
    const val COVER_PX: Int = 96

    /** The largest cover a now carries, in bytes: a larger one from a friend reads as none. */
    const val COVER_MAX_BYTES: Int = 6 * 1024

    /** A card of [songs] from the library, their tags as they are (a friend's KJB matches by tags, not by KJB's renames), trimmed to the limits. */
    fun card(kind: CardKind, songs: List<Song>, name: String? = null, note: String? = null): Card =
        Card(kind = kind, songs = songs.take(SONGS_MAX).map(::song), name = clip(name, TEXT_MAX), note = clip(note, NOTE_MAX))

    /** [song] as a card or a shared play carries it: its tags, trimmed to [TEXT_MAX], and its length. */
    fun song(song: Song): CardSong = CardSong(clip(song.title, TEXT_MAX).orEmpty(), clip(song.artist, TEXT_MAX), clip(song.album, TEXT_MAX), song.durationMs)

    /**
     * [message] padded to its size; a share too long for the largest keeps its first songs, as many as fit. A play and a now
     * have the smallest size only, a now with a cover [COVER_SIZE] (the server keeps a play of 2 KB at most, a now of 12):
     * long tags in a script of several bytes a character are cut, each half as long again, until they fit the smallest
     * size, beside the cover.
     */
    fun encode(message: Message): ByteArray {
        val cover = (message as? Message.Now)?.cover
        require(cover == null || cover.jpeg.size <= COVER_MAX_BYTES) { "a cover of ${cover?.jpeg?.size} bytes" }
        var plain = json(message)
        // The tags' room: the smallest size, and a now's cover on top of it.
        val room = SIZES.first() + if (cover == null) 0 else plain.size - json(message.copy(cover = null)).size
        var keep = TEXT_MAX
        while ((message is Message.Play || message is Message.Now) && plain.size >= room && keep > 1) {
            keep /= 2
            plain = json(
                when (message) {
                    is Message.Play -> message.copy(song = message.song.let { CardSong(clip(it.title, keep).orEmpty(), clip(it.artist, keep), clip(it.album, keep), it.durationMs) })
                    is Message.Now -> message.copy(song = message.song.let { CardSong(clip(it.title, keep).orEmpty(), clip(it.artist, keep), clip(it.album, keep), it.durationMs) })
                },
            )
        }
        if (plain.size > MAX_PLAIN && message is Message.Share) {
            // The most songs that fit: a few tries, as each try writes the whole card.
            var fits = 0
            var over = message.card.songs.size
            while (over - fits > 1) {
                val middle = (fits + over) / 2
                if (json(message.withSongs(middle)).size <= MAX_PLAIN) fits = middle else over = middle
            }
            require(fits > 0) { "one song does not fit a message" }
            plain = json(message.withSongs(fits))
        }
        require(plain.size <= MAX_PLAIN) { "a message of ${plain.size} bytes" }
        val size = if (cover == null) SIZES.first { it > plain.size } else COVER_SIZE
        return plain + END + ByteArray(size - plain.size - 1)
    }

    /** The message [bytes] hold; null for anything else. */
    fun decode(bytes: ByteArray): Message? {
        var end = bytes.size
        while (end > 0 && bytes[end - 1] == ZERO) end--
        if (end == 0 || bytes[end - 1] != END) return null
        val root = jsonObject(bytes.decodeToString(0, end - 1)) ?: return null
        if (root.int(FORMAT_KEY) != FORMAT) return null
        val id = root.text(ID_KEY) ?: return null
        val at = root.long(TIME_KEY) ?: return null
        return when (root.text(KIND_KEY)) {
            SHARE -> (root[CARD_KEY] as? JsonObject)?.let(::cardOf)?.let { Message.Share(id, at, it) }
            PLAY -> (root[SONG_KEY] as? JsonObject)?.let(::songOf)?.let { Message.Play(id, at, it, favourite = root.flag(FAVOURITE_KEY) == true) }
            BYE -> Message.Bye(id, at)
            PROFILE -> root.text(NAME_KEY)?.let(Invites::cleanName)?.let { Message.Profile(id, at, it, taken = root.flag(TAKEN_KEY) == true, self = root.text(SELF_KEY)?.takeIf(Invites.SELF::matches)) }
            NOW -> {
                val song = (root[SONG_KEY] as? JsonObject)?.let(::songOf) ?: return null
                // A state a newer KJB tells, or no place: not this version's.
                val state = NowState.entries.firstOrNull { it.name.lowercase() == root.text(STATE_KEY) } ?: return null
                Message.Now(
                    id, at, song, state, root.long(POSITION_KEY)?.takeIf { it >= 0 } ?: return null, favourite = root.flag(FAVOURITE_KEY) == true,
                    // A cover that is not base64url, or larger than any this KJB sends: the now reads without it.
                    cover = root.text(COVER_KEY)?.let(HuddleCrypto::decode)?.takeIf { it.size in 1..COVER_MAX_BYTES }?.let(::NowCover),
                )
            }
            else -> null
        }
    }

    /** [card] as JSON, as a message and an invite link carry it. */
    internal fun cardJson(card: Card): JsonObject = JsonObject(
        buildMap {
            put(KIND_KEY, JsonPrimitive(card.kind.name.lowercase()))
            card.name?.let { put(NAME_KEY, JsonPrimitive(it)) }
            card.note?.let { put(NOTE_KEY, JsonPrimitive(it)) }
            put(SONG_KEY, JsonArray(card.songs.map(::songJson)))
        },
    )

    /** The card [json] holds: of a known kind, with one song at least; null else. Its texts as [shown]. */
    internal fun cardOf(json: JsonObject): Card? {
        val kind = CardKind.entries.firstOrNull { it.name.lowercase() == json.text(KIND_KEY) } ?: return null
        val songs = (json[SONG_KEY] as? JsonArray)?.map { (it as? JsonObject)?.let(::songOf) ?: return null }?.takeIf { it.isNotEmpty() } ?: return null
        return Card(kind, songs, json.text(NAME_KEY)?.let(::shown), json.text(NOTE_KEY)?.let(::shown))
    }

    private fun json(message: Message): ByteArray = JsonObject(
        buildMap {
            put(FORMAT_KEY, JsonPrimitive(FORMAT))
            put(ID_KEY, JsonPrimitive(message.id))
            put(TIME_KEY, JsonPrimitive(message.at))
            when (message) {
                is Message.Share -> {
                    put(KIND_KEY, JsonPrimitive(SHARE))
                    put(CARD_KEY, cardJson(message.card))
                }
                is Message.Play -> {
                    put(KIND_KEY, JsonPrimitive(PLAY))
                    put(SONG_KEY, songJson(message.song))
                    if (message.favourite) put(FAVOURITE_KEY, JsonPrimitive(true))
                }
                is Message.Bye -> put(KIND_KEY, JsonPrimitive(BYE))
                is Message.Profile -> {
                    put(KIND_KEY, JsonPrimitive(PROFILE))
                    put(NAME_KEY, JsonPrimitive(message.name))
                    if (message.taken) put(TAKEN_KEY, JsonPrimitive(true))
                    message.self?.let { put(SELF_KEY, JsonPrimitive(it)) }
                }
                is Message.Now -> {
                    put(KIND_KEY, JsonPrimitive(NOW))
                    put(SONG_KEY, songJson(message.song))
                    put(STATE_KEY, JsonPrimitive(message.state.name.lowercase()))
                    put(POSITION_KEY, JsonPrimitive(message.positionMs))
                    if (message.favourite) put(FAVOURITE_KEY, JsonPrimitive(true))
                    message.cover?.let { put(COVER_KEY, JsonPrimitive(HuddleCrypto.encode(it.jpeg))) }
                }
            }
        },
    ).toString().encodeToByteArray()

    private fun Message.Share.withSongs(count: Int): Message.Share = copy(card = card.copy(songs = card.songs.take(count)))

    private fun songJson(song: CardSong): JsonElement = JsonObject(
        buildMap {
            put(TITLE_KEY, JsonPrimitive(song.title))
            song.artist?.let { put(ARTIST_KEY, JsonPrimitive(it)) }
            song.album?.let { put(ALBUM_KEY, JsonPrimitive(it)) }
            put(LENGTH_KEY, JsonPrimitive(song.durationMs))
        },
    )

    private fun songOf(json: JsonObject): CardSong? = CardSong(
        json.text(TITLE_KEY)?.let(::shown) ?: return null,
        json.text(ARTIST_KEY)?.let(::shown),
        json.text(ALBUM_KEY)?.let(::shown),
        json.long(LENGTH_KEY)?.takeIf { it >= 0 } ?: return null,
    )

    /**
     * A friend's [text] as KJB shows it: without control characters, nor the marks that reorder what follows (embeddings,
     * overrides, isolates), so a title or a note never shows as another than the one Play and Ask use.
     */
    private fun shown(text: String): String = text.filterNot { it.isISOControl() || it in REORDERING }

    /** The sizes a message is padded to: most are one song (1 KB); a long playlist takes the largest. */
    private val SIZES: IntArray = intArrayOf(1024, 4 * 1024, 16 * 1024, 48 * 1024)

    /** The one size of a now with a cover: the smallest size for its tags, and the largest cover in base64url beside them. */
    private const val COVER_SIZE: Int = 10 * 1024

    /** The longest JSON a message holds: the largest size, less the 0x80 that ends it. */
    private val MAX_PLAIN: Int = SIZES.last() - 1
    private const val END: Byte = 0x80.toByte()
    private const val ZERO: Byte = 0
    private const val FORMAT: Int = 1
    private const val FORMAT_KEY = "v"
    private const val ID_KEY = "i"
    private const val TIME_KEY = "t"
    private const val KIND_KEY = "k"
    private const val CARD_KEY = "c"
    private const val SONG_KEY = "s"
    private const val NAME_KEY = "n"
    private const val NOTE_KEY = "m"
    private const val FAVOURITE_KEY = "f"
    private const val TAKEN_KEY = "x"
    private const val STATE_KEY = "e"
    private const val POSITION_KEY = "p"
    private const val COVER_KEY = "j"
    private const val SELF_KEY = "w"
    private const val TITLE_KEY = "t"
    private const val ARTIST_KEY = "a"
    private const val ALBUM_KEY = "l"
    private const val LENGTH_KEY = "d"
    private const val REORDERING = "\u202A\u202B\u202C\u202D\u202E\u2066\u2067\u2068\u2069"
    private const val SHARE = "share"
    private const val PLAY = "play"
    private const val BYE = "bye"
    private const val PROFILE = "profile"
    private const val NOW = "now"
}

/** [text] trimmed and at most [max] characters, never cutting a character of two halves; null when blank. */
internal fun clip(text: String?, max: Int): String? {
    val trimmed = text?.trim()?.takeIf(String::isNotEmpty) ?: return null
    if (trimmed.length <= max) return trimmed
    val cut = if (Character.isHighSurrogate(trimmed[max - 1])) max - 1 else max
    return trimmed.substring(0, cut).trimEnd()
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
 * saved for a friend's song ([downloads], KJB Downloads' list: [DownloadItem.card]) and once per answer to "Is this the
 * song?" ([answers], kept beside it). Several composables each hold one.
 */
class CardMatcher(songs: List<Song>, downloads: List<DownloadItem> = emptyList(), answers: List<CardAnswer> = emptyList()) {
    private val matcher = SongMatcher(songs)

    /** The owner's own music (item 139): the songs in a folder named kjb, any case, asked first, so of several they win. */
    private val kjb = SongMatcher(songs.filter(::inKjb))

    /**
     * Each friend's song saved from its Search on YouTube, with that file when the library has it; saved twice, the newer
     * one still here. A Yes to "Is this the song?" on a copy still here comes before it (item 142).
     */
    private val saved: Map<CardSong, Song> = run {
        val files = songs.associateBy { it.path }
        downloads.asReversed().mapNotNull { item -> item.card?.let { card -> (item.state as? DownloadState.Done)?.let { files[it.path] }?.let { card to it } } }.toMap() +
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
        videos.filter { same(song, it) }.let { fits -> fits.singleOrNull() ?: fits.filter(::inKjb).singleOrNull() }?.let { return Match.Found(it) }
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
        .sortedWith(compareBy({ it.first == null }, { !inKjb(it.second) }, { abs(it.second.durationMs - song.durationMs) }))
        .map { it.second }
        .distinct()

    private companion object {
        /** How much longer or shorter a video may be than the song: its intro and outro, at most a minute and a half. */
        const val VIDEO_LENGTH_MS: Long = 90_000

        /** The folder of the owner's own music, any case (item 139). */
        const val KJB_FOLDER: String = "kjb"

        /** A remaster said at the end of a title with no brackets or dash: "Remaster", "2015 Remastered", "Remastered 2015". */
        val BARE_REMASTER = Regex("""\s+(?:\d{4}\s+)?(?:digital(?:ly)?\s+)?remaster(?:ed)?(?:\s+(?:\d{4}|version|edition))*$""", RegexOption.IGNORE_CASE)

        /** A remaster or an edition, in brackets or after a dash: "(2015 Remaster)", "- Deluxe Edition", "[Expanded Edition]". */
        val EDITION = Regex("""\s*[(\[][^()\[\]]*\b(?:remaster(?:ed)?|deluxe|edition)\b[^()\[\]]*[)\]]|\s+[-–—]\s+[^-–—]*\b(?:remaster(?:ed)?|deluxe|edition)\b[^-–—]*$""", RegexOption.IGNORE_CASE)

        /** A live recording, said in brackets or after a dash ("(Live)", "- Live at Harbour Hall"): only another live one is it. */
        val LIVE = Regex("""[(\[][^()\[\]]*\b(?:live|unplugged)\b[^()\[\]]*[)\]]|\s[-–—]\s.*\b(?:live|unplugged)\b""", RegexOption.IGNORE_CASE)

        fun inKjb(song: Song): Boolean = song.folder.split('/').any { it.equals(KJB_FOLDER, ignoreCase = true) }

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
