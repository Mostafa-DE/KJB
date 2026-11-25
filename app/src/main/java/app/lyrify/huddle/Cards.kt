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
import app.lyrify.library.Song
import app.lyrify.player.coverSample
import kotlinx.serialization.Serializable
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive

/** A song as Huddle sends it: what a friend's KJB needs to find it in their own library, never the file. */
@Serializable
data class CardSong(val title: String, val artist: String?, val album: String?, val durationMs: Long)

@Serializable
enum class CardKind { SONG, ALBUM, PLAYLIST }

/**
 * What a friend sends: one song, an album or a playlist ([songs] in order), the album's or playlist's [name], and a [note].
 * [file]: a song's own file sent with it (spec 3.1, from KJB 4.2); a KJB before reads the card as the song alone.
 */
@Serializable
data class Card(val kind: CardKind, val songs: List<CardSong>, val name: String? = null, val note: String? = null, val file: SongFile? = null)

/**
 * A song's file sent with its card ([Card.file], spec 3.1): sealed on the sender's phone with [key] (32 random bytes,
 * base64url), kept on KJB's storage at [host] as [fileId] in [parts] until [expiresAt], [size] bytes before sealing, its
 * audio's [hash] (ContentHasher.full, dupes/DuplicateScan.kt) and extension [ext]. [token] is this friend's own right to
 * read and acknowledge it; [campId] the Camp it was sent for. A backup keeps the card without [key] and [token] (spec 6).
 */
@Serializable
data class SongFile(
    val hash: String,
    val ext: String,
    val fileId: String,
    val host: String,
    val size: Long,
    val parts: Int,
    val expiresAt: Long,
    val key: String? = null,
    val token: String? = null,
    val campId: String? = null,
)

/** Who controls a Camp's player (spec 2.2): only its host, or every member. */
enum class CampControl { HOST, EVERYONE }

/** Where a Camp's member is, as its host tells the others (spec 2.1): listening along, or stepped out for a while. */
enum class CampMemberState { LISTENING, STEPPED_OUT }

/** A Camp's member as its state lists them: the [name] the host knows them by, and where they are. */
data class CampMember(val name: String, val state: CampMemberState)

/** A song a Camp plays next ([Message.CampState.next]), with its audio's [hash]. */
data class CampSong(val song: CardSong, val hash: String)

/** What a Camp's signal says (spec 2.3): each type with its own extras ([Message.CampSignal]). */
enum class CampSignalType { INVITE, JOIN, LEAVE, STEP_OUT, REJOIN, END, ASK_SKIP, ADD, NEED, CONTROL, RESEND }

/** What a member's control asks the host's player to do, while everyone controls ([CampSignalType.CONTROL]). */
enum class CampAction { PLAY, PAUSE, SEEK, NEXT, PREVIOUS }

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
     * [push]: their phone's wake-up address (its Firebase token, spec 4), none without one; [level]: what their KJB
     * speaks ([Messages.LEVEL]; 1 from a KJB before 4.2).
     */
    data class Profile(
        override val id: String,
        override val at: Long,
        val name: String,
        val taken: Boolean = false,
        val self: String? = null,
        val push: String? = null,
        val level: Int = 1,
    ) : Message

    /**
     * What the friend's player does now ([state]), at [positionMs] in [song], told [at]: at each play, pause, resume, skip,
     * seek and stop, and every [SharedPlays.HEARTBEAT_MS] while it plays. The server keeps only the newest one waiting,
     * and the phone only in memory. [cover]: the song's, once it kept playing [Huddle.COVER_AFTER_MS], with a now of its
     * own (or, read late, the song's next now that plays); the others carry none, and the friend's KJB keeps the one it
     * has for the same song.
     */
    data class Now(override val id: String, override val at: Long, val song: CardSong, val state: NowState, val positionMs: Long, val favourite: Boolean = false, val cover: NowCover? = null) : Message

    /**
     * A Camp's state, from its host to each member (spec 2.3, server kind `camp`, newest only, never acknowledged): the
     * Camp [campId] at its [seq]th change, [positionMs] in [song] (its audio's [hash], and the [fileId] of the copy the
     * host sent, if any) at [serverMs] on the server's clock, [playing] or not; none of a song while the host plays a book
     * or a podcast. The next [next] songs, who controls, whether members add songs ([membersAdd]) and the host sends songs
     * members lack ([autoSend]), its [members], and [ended] once it is over.
     */
    data class CampState(
        override val id: String,
        override val at: Long,
        val campId: String,
        val seq: Long,
        val serverMs: Long,
        val positionMs: Long,
        val playing: Boolean,
        val song: CardSong?,
        val hash: String?,
        val fileId: String? = null,
        val next: List<CampSong> = emptyList(),
        val control: CampControl = CampControl.HOST,
        val membersAdd: Boolean = false,
        val autoSend: Boolean = true,
        val members: List<CampMember> = emptyList(),
        val ended: Boolean = false,
    ) : Message

    /**
     * A Camp's signal (spec 2.3, server kind `signal`, kept until acknowledged): its [type] in the Camp [campId] (none for
     * a [CampSignalType.RESEND]), with the extras its type takes: an INVITE's [song] and [startedAt]; an ASK_SKIP's
     * [seq]; an ADD's [song] and [hash]; a NEED's [hash]; a CONTROL's [action] and [positionMs]; a RESEND's [fileId],
     * [song] and [hash]. One without the extras its type takes does not open.
     */
    data class CampSignal(
        override val id: String,
        override val at: Long,
        val campId: String?,
        val type: CampSignalType,
        val song: CardSong? = null,
        val hash: String? = null,
        val startedAt: Long? = null,
        val seq: Long? = null,
        val action: CampAction? = null,
        val positionMs: Long? = null,
        val fileId: String? = null,
    ) : Message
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

    /**
     * What this KJB speaks, told in its profile, invite link and join ([Message.Profile.level]): 2 from KJB 4.2 (song
     * files, Camp). Only a friend at 2 or more gets a song's file or a Camp invite.
     */
    const val LEVEL: Int = 2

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
                is Message.CampState -> put(KIND_KEY, JsonPrimitive(CAMP))
                is Message.CampSignal -> put(KIND_KEY, JsonPrimitive(SIGNAL))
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
    private const val CAMP = "camp"
    private const val SIGNAL = "signal"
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
     * Only a loose match: by its title and length on another album or by another artist, or by its title and artist at
     * another length or as one of two copies. KJB asks "Is this the song?" first.
     */
    data class Maybe(val song: Song) : Match

    /** Not in this library, or several songs fit: never a guess. */
    data object Missing : Match
}

/**
 * [song] in this phone's library, through the import matcher ([SongMatcher.find]: title, artist, album as far as known,
 * a length within 2 s, never a guess when several fit): found with all its tags, else a maybe without the album, then
 * by its title and artist at any length, the nearest of several ([SongMatcher.nearest]: your copy of it, user
 * 2026-11-25), then without the artist (hd-research-check.md U7), else missing (Search on YouTube).
 */
fun SongMatcher.match(song: CardSong): Match {
    fun find(artist: String?, album: String?): Song? = find(ImportSong(location = song.title, path = null, title = song.title, artist = artist, album = album, durationMs = song.durationMs))
    find(song.artist, song.album)?.let { return Match.Found(it) }
    return (find(song.artist, null) ?: song.artist?.let { nearest(song.title, it, song.durationMs) } ?: find(null, null))?.let { Match.Maybe(it) } ?: Match.Missing
}
