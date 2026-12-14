@file:kotlin.jvm.JvmName("HuddleStoreShared")

package app.lyrify.huddle

import app.lyrify.SecureRandom
import app.lyrify.backup.JsonFields.int
import app.lyrify.backup.JsonFields.jsonObject
import app.lyrify.backup.JsonFields.text
import app.lyrify.backup.ZipLimits
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.serialization.Serializable
import kotlinx.serialization.SerializationException
import kotlinx.serialization.Transient
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import okio.Buffer
import okio.ForwardingSource
import okio.GzipSink
import okio.GzipSource
import okio.IOException
import okio.buffer
import okio.use

/**
 * A friend: the [name] they gave (and changed since, through their profile), the one you gave them ([rename]), and the
 * friendship's mailboxes and keys (base64url). [id] is KJB's own, random. [joinId]: the join mailbox of the invite that
 * made the friendship.
 */
@Serializable
data class Friend(
    val id: String,
    val name: String,
    val outBox: String,
    val inBox: String,
    val outKey: String,
    val inKey: String,
    val joinId: String,
    val addedAt: Long,
    val rename: String? = null,
    /** You share each play with them (Friends sharing): on from the join, until you stop sharing with them. */
    val sharePlays: Boolean = true,
    val lastSentAt: Long? = null,
    /** The ids of their latest messages: a copy the server sends again is dropped. */
    val seen: List<String> = emptyList(),
    /** The ids of their latest plays, as many as the server keeps in a box: one it hands again is dropped (D12). */
    val seenPlays: List<String> = emptyList(),
    /**
     * While their [name] is the name of another of your friends (names are one per friend list): the name KJB shows
     * instead ("Juniper 2"), as they were asked to pick another; null once they did.
     */
    val taken: String? = null,
    /** They told you your name is the name of another of their friends: KJB asks you to pick another. */
    val asksNewName: Boolean = false,
    /**
     * Reads of their mailbox in a row that found a message that does not open: it waits on the server, unacknowledged, for
     * [Huddle.NOT_OPENED_RETRIES] more reads, then is let go. 0 again once the server took that acknowledgement, or after
     * a read that found none.
     */
    val notOpenedReads: Int = 0,
    /**
     * Who they are ([HuddleState.self]) once their KJB told it (their invite, their join, or a profile): a new invite or
     * join from them is theirs, never a second friend (user 2026-11-25). Null from a KJB before 4.1.
     */
    val self: String? = null,
    /**
     * Their phone's wake-up address ([Message.Profile.push], spec 4): sent with a card so their phone hears of it at once;
     * none without one, and dropped once Firebase says it is gone, until their next profile.
     */
    val push: String? = null,
    /** What their KJB speaks ([Messages.LEVEL]), from their invite, join or profile: 1 for a KJB before 4.2. */
    val level: Int = 1,
    /**
     * When they last played (ho1, the friends row's order of those not playing): when their KJB says playing last stopped
     * or paused ([Message.Now.lastPlayed], 4.3), else when this phone last saw them play (a now that plays, as the server
     * got it). Null until either. Written once they stop; while they play, Huddle holds the newest in memory.
     */
    val lastPlayed: Long? = null,
) {
    val shownName: String get() = rename ?: taken ?: name
}

/**
 * A friend who left (their goodbye, or you removed them) [leftAt], under the [name] you saw them by then
 * ([Friend.shownName]). Their keys and mailboxes went; your history with them stays on the phone ([HuddleLog]) until you
 * delete it.
 */
@Serializable
data class PastFriend(val id: String, val name: String, val leftAt: Long)

/**
 * An invite no friend joined yet: its key pair and token (base64url), its [owner] id on the server (only this phone
 * knows it: it reads and deletes the invite), when it was made, and a [card] to send once joined; [linked]: the card the
 * link itself carries, kept in the history as sent once a friend joins. A friend request in a Camp (F2) is one for the
 * member [forSelf] only ([Friend.self]) in the Camp [campId]; [ended] once that Camp stay is over, kept until the server
 * says its slot is gone.
 */
@Serializable
data class PendingInvite(
    val publicKey: String,
    val privateKey: String,
    val token: String,
    val owner: String,
    val madeAt: Long,
    val card: Card? = null,
    val linked: Card? = null,
    val forSelf: String? = null,
    val campId: String? = null,
    val ended: Boolean = false,
)

/**
 * An invite this phone is joining: its join mailbox [joinId], the exact accept [data] posted there (sent again as it is
 * when the answer was lost, so the server knows it), the friendship's keys from this side, and the inviter's [name],
 * first [card], who they are ([self]) and what their KJB speaks ([level]); [madeAt] when it was kept (0 for one kept
 * before KJB 4.4, read as older than a week). Kept before the accept goes, gone once it is answered. A Camp join
 * (F2), one with a member's friend request [code], is sent again at each sync until the server answers.
 */
@Serializable
data class PendingJoin(
    val joinId: String,
    val data: String,
    val outBox: String,
    val inBox: String,
    val outKey: String,
    val inKey: String,
    val name: String,
    val card: Card? = null,
    val self: String? = null,
    val level: Int = 1,
    val madeAt: Long = 0,
    val code: String? = null,
)

/**
 * A card between you and a friend, kept on the phone for good (Huddle's history in plays.db, [HuddleLog]): one they sent
 * you ([Received]) or one you sent them ([Sent]).
 */
sealed interface KeptCard {
    /** Its message's id: a card is kept once. */
    val id: String

    /** The friend (their id) who sent it, or to whom it went. */
    val friend: String
    val at: Long
    val card: Card
}

/**
 * A card [friend] (their id) sent, [at] when, under its message [id]; [opened] once you played it, looked at it or put it
 * away, [dismissed] once you put it away from the start screen. [played] once a play of its song counted ("Not played yet"
 * till then): false only for a card that comes now, so every card kept before, or in a backup from before, reads played.
 */
@Serializable
data class Received(
    override val id: String,
    override val friend: String,
    override val at: Long,
    override val card: Card,
    val opened: Boolean = false,
    val dismissed: Boolean = false,
    val played: Boolean = true,
) : KeptCard

/**
 * A card you sent [friend] (their id), [at] when, under its message [id], kept once the server took it; [delivered] false
 * when it never got there (no answer, or refused, until the server would have dropped it).
 */
@Serializable
data class Sent(override val id: String, override val friend: String, override val at: Long, override val card: Card, val delivered: Boolean = true) : KeptCard

/** A play [friend] (their id) shared, started [at]; [favourite] when the song was one of theirs. */
@Serializable
data class FriendPlay(val friend: String, val at: Long, val song: CardSong, val favourite: Boolean = false)

/**
 * A message's kind as the server knows it (huddle-server/API.md): it keeps a card and a profile 30 days until read (a new
 * profile in its place), a play a day, a now 10 minutes (the newest only); from 4.2 a Camp's state 10 minutes (the newest
 * only, never acknowledged) and its signal 12 hours until read (spec 1.5).
 */
@Serializable
enum class Kind { CARD, PLAY, PROFILE, NOW, CAMP, SIGNAL }

/**
 * A sealed message ([data], base64url) of [kind] waiting to go to [box], made [at], going no earlier than [notBefore] (Undo);
 * [id] is its message's. [card]: a card's own, kept in the history as [Sent] once it went (or was let go).
 */
@Serializable
data class Outgoing(val id: String, val box: String, val data: String, val kind: Kind, val at: Long, val notBefore: Long = at, val card: Card? = null)

/** The backup passphrase's key, never the passphrase: its [salt] and [rounds] go into each backup beside the sealed friends. */
@Serializable
data class BackupKey(val salt: String, val rounds: Int, val key: String)

/** Everything Huddle keeps on the phone (`huddle.json`). */
@Serializable
data class HuddleState(
    /** Your name, as friends see it: typed once. */
    val name: String? = null,
    val friends: List<Friend> = emptyList(),
    val invites: List<PendingInvite> = emptyList(),
    /**
     * Cards friends sent that the history ([HuddleLog]) does not hold yet: what KJB kept here before it, and the card an
     * accepted invite brought, written with the friend. Moved there at its next read (Huddle.moved).
     */
    val inbox: List<Received> = emptyList(),
    /**
     * Each friend's latest play: now playing, and what they played last. Every play of the last year is in the history
     * ([HuddleLog]); KJB kept them all here before, and moves them there once.
     */
    val plays: List<FriendPlay> = emptyList(),
    val outbox: List<Outgoing> = emptyList(),
    /** Invites this phone is joining, until the server answered ([PendingJoin]). */
    val joins: List<PendingJoin> = emptyList(),
    /** Listen privately: no play is shared before this time (wall-clock millis); [FOREVER] until turned back on. */
    val privateUntil: Long? = null,
    val backupKey: BackupKey? = null,
    /** Friends who joined your invites, by id, not yet greeted ("<name> joined your Huddle!", once each). */
    val joined: List<String> = emptyList(),
    /** Friends who left, the oldest first: the Huddle page's Past friends, each with their history kept ([PastFriend]). */
    val past: List<PastFriend> = emptyList(),
    /**
     * Who this phone is in Huddle: random, made once (its first invite or join, or its first sync with friends) and told
     * to every friend, so a new invite or join from you is known as yours, never by name. A backup takes it to a new phone.
     */
    val self: String? = null,
    /**
     * What friends were told this KJB speaks ([Messages.LEVEL]): below it, the first sync tells every friend in a profile
     * ([Message.Profile.level]), as for [self].
     */
    val level: Int = 1,
    /**
     * This phone's own wake-up address (its Firebase token, spec 4), as told to friends: kept to tell them only when it
     * changes, never in a backup.
     */
    val push: String? = null,
    /** Mailboxes of friends who went, dropped from the server once it answers (Huddle.dropBoxes); never in a backup. */
    val dropping: List<String> = emptyList(),
    /**
     * Each friend's newest now ([Message.Now], its time as received), by friend id: worth seconds, so kept in memory only
     * ([Huddle.state] adds it), never in huddle.json or a backup.
     */
    @Transient val live: Map<String, Message.Now> = emptyMap(),
    /**
     * When this phone first saw each friend start playing, for their stretch of playing (its clock), by friend id: the
     * friends row puts those playing in this order. A new song keeps it; a stop, a pause or a now let go and then playing
     * again starts a new one. Read only while they play; in memory only, as [live].
     */
    @Transient val playingSince: Map<String, Long> = emptyMap(),
    /** Who ([Friend.self]) may not send you a friend request in a Camp any more (Stop requests), the newest last. */
    val stopped: List<String> = emptyList(),
    /** The play log's write (its own count, not a time) up to which plays were read for the cards not played yet (Huddle.playsRead); never in a backup. */
    val playsRead: Long? = null,
) {
    companion object {
        /** Listen privately until turned back on. */
        const val FOREVER: Long = Long.MAX_VALUE

        /** The most [stopped] kept: the oldest go. */
        const val STOPPED_MAX: Int = 200
    }
}

/**
 * Whether [live], a friend's newest now, says they play at [now] (this phone's clock): playing, at most [LIVE_MS] old,
 * and not more than [END_GRACE_MS] past their song's end. What every screen shows (app.lyrify.ui.friendsNow) and when
 * each began playing ([HuddleState.playingSince]) both go by it.
 */
fun playsAt(live: Message.Now, now: Long): Boolean = live.state == NowState.PLAYING && now - live.at <= LIVE_MS &&
    (live.song.durationMs <= 0 || now <= live.at + live.song.durationMs - live.positionMs + END_GRACE_MS)

/** A friend's "playing" is let go this long after it was told: two heartbeats missed (SharedPlays.HEARTBEAT_MS) and a little. */
private const val LIVE_MS: Long = 150_000

/** How long past their song's end a friend still shows as playing: the next song's now on its way, a clock a little off. */
private const val END_GRACE_MS: Long = 30_000

/** Each friend's latest of [plays], as [HuddleState.plays] keeps them: the first of two at the same time. */
fun latestPlays(plays: List<FriendPlay>): List<FriendPlay> = plays.groupBy { it.friend }.map { (_, its) -> its.maxBy { it.at } }

/**
 * The stored form of [HuddleState]: JSON with a schema version; unknown fields are ignored, missing ones take their
 * defaults. A state from before [SHARING_ON] (user 2026-11-22) has sharing turned on for every friend, once.
 */
object HuddleJson {
    const val SCHEMA_VERSION: Int = 2

    /** The version from which Share what I play is on by default: friends of an older state get it on as they are read. */
    private const val SHARING_ON: Int = 2

    private const val SCHEMA_VERSION_KEY: String = "schemaVersion"

    /** Huddle's JSON: unknown fields ignored, every field written. The backup's history lines are written with it too. */
    internal val json = Json {
        ignoreUnknownKeys = true
        encodeDefaults = true
    }

    fun encode(state: HuddleState): String {
        val body = json.encodeToJsonElement(HuddleState.serializer(), state) as JsonObject
        return JsonObject(mapOf(SCHEMA_VERSION_KEY to JsonPrimitive(SCHEMA_VERSION)) + body).toString()
    }

    /** Throws a SerializationException for text that is not Huddle's state. */
    fun decode(text: String): HuddleState {
        val root = json.parseToJsonElement(text) as? JsonObject ?: throw SerializationException("not Huddle's state: no JSON object")
        val state = json.decodeFromJsonElement(HuddleState.serializer(), root)
        return if ((root.int(SCHEMA_VERSION_KEY) ?: 1) < SHARING_ON) state.copy(friends = state.friends.map { it.copy(sharePlays = true) }) else state
    }

    /** Written by a newer KJB, whose state this one must leave as it is. */
    fun fromNewer(text: String): Boolean = (jsonObject(text)?.int(SCHEMA_VERSION_KEY) ?: 0) > SCHEMA_VERSION
}

/**
 * The backup's Huddle section (plan Q3.3), in every backup (user 2026-11-23): everything Huddle keeps but what waits to
 * go, this phone's own wake-up address, and a song file's key and token (KJB 4.2 spec 6: the right to fetch it is this
 * phone's, and it is gone from KJB's storage within 3 days). With a passphrase the user chose it is sealed with that passphrase's key ([BackupKey], PBKDF2), beside the key's
 * salt and rounds: the passphrase is never stored, its key stays on the phone, so automatic backups need no typing, and
 * a new phone brings the friends back with the passphrase (without it the rest of the backup restores and Huddle starts
 * over). Without a passphrase it is plain: the same lines, not sealed, readable by anyone who has the file; a new phone
 * brings the friends back with nothing to type.
 *
 * Format 2 holds the history too (user 2026-11-23): gzipped lines, the state first, then every card and then the
 * plays, the newest first, packed into [HISTORY_BYTES] at most (one zip entry any KJB reads; a year of ten friends'
 * plays and every card take a fraction of it). Sealed bytes, and a plain section's base64, do not shrink in the zip and
 * count in full towards what a backup may hold unpacked, so the history is packed first, and a friend sending far more
 * than anyone plays only loses their oldest plays from the backup, never from the phone. Format 1 (KJB v4 test builds)
 * sealed the state alone, with its newest cards and plays in it, and still opens.
 */
object HuddleBackup {
    /** PBKDF2 rounds for a new passphrase: OWASP's 600,000 for HMAC-SHA256, under a second on a phone. */
    const val ROUNDS: Int = 600_000

    /** The shortest passphrase, in characters. */
    const val PASSPHRASE_MIN: Int = 8

    /** [passphrase]'s key under a new random salt; slow on purpose ([ROUNDS]), so off the main thread. */
    fun newKey(passphrase: CharArray, random: SecureRandom, rounds: Int = ROUNDS): BackupKey {
        val salt = ByteArray(SALT_BYTES).also(random::nextBytes)
        return BackupKey(HuddleCrypto.encode(salt), rounds, HuddleCrypto.encode(HuddleCrypto.passphraseKey(passphrase, salt, rounds)))
    }

    /** Your own photo's key in a section, never a friend's id (base64url of Huddle's friend id bytes); HuddlePhotos keys by it too. */
    const val OWN: String = "own"

    /** Whether [section] is sealed (it names its kdf), so its restore asks for the passphrase and only that opens it; a plain one is not. */
    fun locked(section: String): Boolean = jsonObject(section)?.text(KDF_KEY) != null

    /**
     * What a section holds, opened: Huddle's state, its history ([HuddleLog]): cards both ways and friends' plays, and
     * the [photos] (4.3, av1: yours ([OWN]) and friends').
     */
    data class Opened(val state: HuddleState, val cards: List<KeptCard>, val plays: List<FriendPlay>, val photos: Map<String, NowCover> = emptyMap())

    /**
     * [state]'s section with its [history] (whole lines, the newest first, every card before any play, within [bytes]
     * packed) and [photos] (yours and those of its friends, before the history): sealed with its [HuddleState.backupKey], plain without one; null when the history cannot be read, as a
     * backup leaves out any store that cannot be (BackupStores.snapshot).
     */
    suspend fun seal(state: HuddleState, history: HuddleLog, random: SecureRandom, bytes: Int = HISTORY_BYTES, photos: Map<String, NowCover> = emptyMap()): String? {
        val key = state.backupKey
        val packed = Buffer()
        GzipSink(packed).buffer().use { out ->
            out.writeUtf8(HuddleJson.encode(state.copy(inbox = emptyList(), outbox = emptyList(), backupKey = null, push = null, dropping = emptyList(), playsRead = null))).writeByte('\n'.code)
            // Your photo and those of the friends in it (4.3, av1), a line each: a KJB before passes over them.
            photos.filterKeys { id -> id == OWN || state.friends.any { it.id == id } }.forEach { (id, photo) ->
                out.writeUtf8(JsonObject(mapOf(PHOTO_LINE to JsonObject(mapOf(PHOTO_ID to JsonPrimitive(id), PHOTO_JPEG to JsonPrimitive(HuddleCrypto.encode(photo.jpeg)))))).toString()).writeByte('\n'.code)
            }
            // The plays only while there is room after every card.
            val room = pages({ packed.size >= bytes }, { history.cards(it, PAGE) }) { card ->
                val bare = card.card.file?.let { card.card.copy(file = it.copy(key = null, token = null)) } ?: card.card
                out.writeUtf8(
                    when (card) {
                        is Received -> JsonObject(mapOf(RECEIVED_LINE to HuddleJson.json.encodeToJsonElement(Received.serializer(), card.copy(card = bare)))).toString()
                        is Sent -> JsonObject(mapOf(SENT_LINE to HuddleJson.json.encodeToJsonElement(Sent.serializer(), card.copy(card = bare)))).toString()
                    },
                ).writeByte('\n'.code)
            } ?: return null
            if (room) {
                pages({ packed.size >= bytes }, { history.plays(null, it, PAGE) }) { play ->
                    out.writeUtf8(JsonObject(mapOf(PLAY_LINE to HuddleJson.json.encodeToJsonElement(FriendPlay.serializer(), play))).toString()).writeByte('\n'.code)
                } ?: return null
            }
        }
        return JsonObject(
            mapOf(FORMAT_KEY to JsonPrimitive(FORMAT)) + if (key == null) {
                // Plain without a passphrase: the packed lines as they are.
                mapOf(LINES_KEY to JsonPrimitive(HuddleCrypto.encode(packed.readByteArray())))
            } else {
                mapOf(
                    KDF_KEY to JsonPrimitive(KDF),
                    ROUNDS_KEY to JsonPrimitive(key.rounds),
                    SALT_KEY to JsonPrimitive(key.salt),
                    BOX_KEY to JsonPrimitive(HuddleCrypto.encode(HuddleCrypto.seal(HuddleCrypto.decode(key.key) ?: return null, packed.readByteArray(), aad(FORMAT), random))),
                )
            },
        ).toString()
    }

    /**
     * What [section] holds: a plain one as it is, with no key, so a restore keeps the phone's own; a sealed one ([locked])
     * opened with [passphrase], its box only, with the key that opened it ([HuddleState.backupKey]) for the next backups.
     * Null for another passphrase, a changed section, none, or one that unpacks past [limits] (a zip bomb, or not KJB's),
     * as the play log's parts do: [ZipLimits.partsBytes] in all, [ZipLimits.entryBytes] in one line. A line of the
     * history this version cannot read (a newer KJB's) is left out. A sealed one is slow, as [newKey].
     */
    fun open(section: String, passphrase: CharArray, limits: ZipLimits = ZipLimits()): Opened? {
        val root = jsonObject(section) ?: return null
        val format = root.int(FORMAT_KEY)?.takeIf { it in 1..FORMAT } ?: return null
        val plain: ByteArray
        val backupKey: BackupKey?
        // Sealed whenever it names its kdf, as the restore row is told ([locked]): then lines beside the box are no
        // matter. Format 1 was always sealed.
        if (root.text(KDF_KEY) == null && format > 1) {
            plain = root.text(LINES_KEY)?.let(HuddleCrypto::decode) ?: return null
            backupKey = null
        } else {
            if (root.text(KDF_KEY) != KDF) return null
            val rounds = root.int(ROUNDS_KEY)?.takeIf { it in 1..MAX_ROUNDS } ?: return null
            val saltText = root.text(SALT_KEY) ?: return null
            val salt = HuddleCrypto.decode(saltText)?.takeIf { it.size == SALT_BYTES } ?: return null
            val sealed = root.text(BOX_KEY)?.let(HuddleCrypto::decode) ?: return null
            val key = HuddleCrypto.passphraseKey(passphrase, salt, rounds)
            plain = HuddleCrypto.open(key, sealed, aad(format)) ?: return null
            backupKey = BackupKey(saltText, rounds, HuddleCrypto.encode(key))
        }
        return try {
            if (format == 1) {
                HuddleJson.decode(plain.decodeToString()).let { Opened(it.copy(inbox = emptyList(), backupKey = backupKey), it.inbox, it.plays) }
            } else {
                // Counted as they unpack, before a line is read whole (the reader takes blocks): past the limits, reading
                // stops (an IOException, as a damaged one), so one endless line never fills the memory. Bytes after the
                // gzip trailer are an IOException too.
                object : ForwardingSource(GzipSource(Buffer().write(plain))) {
                    private var unpacked = 0L
                    private var line = 0L

                    override fun read(sink: Buffer, byteCount: Long): Long = super.read(sink, byteCount).also { read ->
                        for (i in sink.size - maxOf(read, 0) until sink.size) {
                            line = if (sink[i] == '\n'.code.toByte()) 0 else line + 1
                            if (line > limits.entryBytes) throw IOException("a line past ${limits.entryBytes}")
                        }
                        unpacked += maxOf(read, 0)
                        if (unpacked > limits.partsBytes) throw IOException("past ${limits.partsBytes}")
                    }
                }.buffer().use { text ->
                    val state = HuddleJson.decode(text.readUtf8Line() ?: return null).copy(backupKey = backupKey)
                    val cards = ArrayList<KeptCard>()
                    val plays = ArrayList<FriendPlay>()
                    val photos = HashMap<String, NowCover>()
                    while (true) {
                        val item = jsonObject(text.readUtf8Line() ?: break) ?: continue
                        try {
                            item[RECEIVED_LINE]?.let { cards += HuddleJson.json.decodeFromJsonElement(Received.serializer(), it) }
                            item[SENT_LINE]?.let { cards += HuddleJson.json.decodeFromJsonElement(Sent.serializer(), it) }
                            item[PLAY_LINE]?.let { plays += HuddleJson.json.decodeFromJsonElement(FriendPlay.serializer(), it) }
                            (item[PHOTO_LINE] as? JsonObject)?.let { photo ->
                                val id = photo.text(PHOTO_ID) ?: return@let
                                photo.text(PHOTO_JPEG)?.let(HuddleCrypto::decode)?.takeIf { it.size in 1..Messages.PHOTO_MAX_BYTES }?.let { photos[id] = NowCover(it) }
                            }
                        } catch (_: SerializationException) {
                            // Not what this version reads in that line: left out, the rest restores.
                        }
                    }
                    Opened(state, cards, plays, photos)
                }
            }
        } catch (_: SerializationException) {
            null
        } catch (_: IOException) {
            null
        }
    }

    /**
     * Writes each of [read]'s pages (from the first, by where the next starts) with [write], until a page comes empty or
     * the section is [full] before an item: false when it was full, null when a page could not be read.
     */
    private suspend fun <T> pages(full: () -> Boolean, read: suspend (from: Int) -> List<T>?, write: (T) -> Unit): Boolean? {
        var from = 0
        while (true) {
            val page = read(from) ?: return null
            if (page.isEmpty()) return true
            for (item in page) {
                if (full()) return false
                write(item)
            }
            from += page.size
        }
    }

    /** What each format's box is bound to: a box of one format never opens as another. */
    private fun aad(format: Int): ByteArray = "KJB Huddle $format backup".encodeToByteArray()

    /**
     * How much of the history a section holds, packed before it is sealed: half of what any KJB reads of one entry, its
     * text a third more once sealed (base64), so the whole backup stays well within what a backup may hold unpacked.
     */
    const val HISTORY_BYTES: Int = 16 * 1024 * 1024

    /** Rows of the history read at a time while a section is made. */
    private const val PAGE = 2_000

    /** The key's salt: 16 random bytes per passphrase set. */
    private const val SALT_BYTES = 16

    /** A section asking for more rounds than this is not KJB's: it would keep the phone busy for minutes. */
    private const val MAX_ROUNDS = 10_000_000
    private const val FORMAT = 2
    private const val KDF = "pbkdf2-sha256"
    private const val FORMAT_KEY = "format"
    private const val KDF_KEY = "kdf"
    private const val ROUNDS_KEY = "rounds"
    private const val SALT_KEY = "salt"
    private const val BOX_KEY = "box"
    private const val LINES_KEY = "lines"
    private const val RECEIVED_LINE = "received"
    private const val SENT_LINE = "sent"
    private const val PLAY_LINE = "play"
    private const val PHOTO_LINE = "photo"
    private const val PHOTO_ID = "id"
    private const val PHOTO_JPEG = "jpeg"
}

/**
 * This phone's state with [backup]'s restored into it: friends, invites and joins it does not have yet (a join whose
 * answer was lost, sent again as it was, makes the same friend on both phones), each friend's latest play of the two,
 * its own name and Listen privately kept when set, the members stopped on either ([HuddleState.stopped]), and [key] (the passphrase the restore was opened with) kept for the
 * next backups. The backup's past friends it does not know come back as past friends, and a friend who left this phone
 * stays left, their latest play too (a backup made before). The backup's cards and plays go to the history
 * (Huddle.restore).
 */
fun HuddleState.restored(backup: HuddleState, key: BackupKey?): HuddleState {
    val boxes = friends.map { it.inBox }.toSet()
    val tokens = invites.map { it.token }.toSet()
    val left = past.map { it.id }.toSet()
    val joinIds = joins.map { it.joinId }.toSet()
    return copy(
        name = name ?: backup.name,
        self = self ?: backup.self,
        friends = friends + backup.friends.filter { it.inBox !in boxes && it.id !in left },
        past = past + backup.past.filter { gone -> gone.id !in left && friends.none { it.id == gone.id } },
        // A Camp is kept in memory only: none of a backup's friend requests is current.
        invites = invites + backup.invites.filter { it.token !in tokens }.map { if (it.forSelf != null) it.copy(ended = true) else it },
        joins = joins + backup.joins.filter { it.joinId !in joinIds },
        plays = latestPlays(plays + backup.plays.filter { it.friend !in left }),
        privateUntil = privateUntil ?: backup.privateUntil,
        stopped = (backup.stopped.filter { it !in stopped } + stopped).takeLast(HuddleState.STOPPED_MAX),
        // A plain backup brings no key: the phone keeps its own.
        backupKey = key ?: backupKey,
    )
}

/** Where Huddle's state is kept: `huddle.json` (HuddleFiles), memory in tests. */
interface HuddleStorage {
    val state: Flow<HuddleState>

    /** [change] applied and written; false when it could not be written, never throws for that. [change] may run more than once. */
    suspend fun change(change: (HuddleState) -> HuddleState): Boolean
}

/**
 * Huddle's photos (4.3, av1): yours ([OWN]) and each friend's by their [Friend.id], as their profile brought it
 * ([Message.Profile.photo]), kept on the phone apart from huddle.json. Read once off the main thread ([load]); [shown]
 * holds them, empty until then.
 */
interface HuddlePhotos {
    /** Every photo held, yours under [OWN]: what the faces draw. */
    val shown: StateFlow<Map<String, NowCover>>

    /** Every photo, read at the first call. */
    suspend fun load(): Map<String, NowCover>

    /** [id]'s photo kept, or let go for none; false when it could not be written, or [id] is not a key KJB makes, and the one before stays. */
    suspend fun put(id: String, photo: NowCover?): Boolean

    /** The photos of friends not among [ids] let go: friends who left or were removed. Yours stays. */
    suspend fun keep(ids: Set<String>)

    companion object {
        /** Your own photo's key, never a friend's id (base64url of [Huddle]'s friend id bytes). */
        const val OWN: String = HuddleBackup.OWN
    }
}

/**
 * Huddle's history, kept on the phone only, in `plays.db` beside the plays (PlaysSchema version 6): every card between
 * you and your friends, both ways, for good, and friends' plays of the last year. In backups only in Huddle's own
 * section, sealed ([HuddleBackup]). Never throws: a write that fails is false, a read that fails null.
 */
interface HuddleLog {
    /**
     * Keeps [cards] (each once, by its id: one there already stays as it is) and [plays] (each once: a play with all the
     * same values is the same play, sent again), then lets go of the plays from before [playsFrom] and of a friend's
     * oldest past [PLAYS_PER_FRIEND]; all in one go or none.
     */
    suspend fun keep(cards: List<KeptCard> = emptyList(), plays: List<FriendPlay> = emptyList(), playsFrom: Long): Boolean

    /** The card [id], either way; null for none, or when the history cannot be read. */
    suspend fun card(id: String): KeptCard?

    /** The cards between you and [friend], both ways, the newest first: [limit] of them from the [from]th. */
    suspend fun thread(friend: String, from: Int, limit: Int): List<KeptCard>?

    /** The cards friends sent you, the newest first: [limit] of them from the [from]th. */
    suspend fun received(from: Int, limit: Int): List<Received>?

    suspend fun received(friend: String, from: Int, limit: Int): List<Received>?

    /** Every card, both ways, the newest first: [limit] of them from the [from]th (a backup). */
    suspend fun cards(from: Int, limit: Int): List<KeptCard>?

    /** [friend]'s plays (every friend's for null: a backup), the newest first: [limit] of them from the [from]th. */
    suspend fun plays(friend: String?, from: Int, limit: Int): List<FriendPlay>?

    /** Every friend's plays from [from] (wall-clock millis, inclusive), the oldest first: what Suggestions read. */
    suspend fun playsSince(from: Long): List<FriendPlay>?

    /** The card [id] a friend sent was played or looked at; [dismissed]: put away from the start screen too. */
    suspend fun opened(id: String, dismissed: Boolean): Boolean

    suspend fun opened(ids: List<String>): Boolean

    /** The cards friends sent not played yet ([Received.played]), the newest first. */
    suspend fun unplayed(): List<Received>?

    /** The cards [ids] friends sent were played: a play of their song counted. */
    suspend fun cardsPlayed(ids: List<String>): Boolean

    /**
     * Every card and play of [friend] let go, and who they were in Camps: their time in each, their name on reactions, as
     * host, in moments and dedications to them (with their notes), and in each recap ([CampRecap.without]; one that cannot
     * be read goes), the counts kept. Delete history on a past friend's page, or a friend who could not be written. False
     * when part of it could not be done: asked again, it finishes.
     */
    suspend fun forget(friend: String): Boolean

    companion object {
        /**
         * The most plays kept of one friend: a year of 12 hours a day of 3-minute songs is about 90,000, so a year of
         * anyone's listening fits; only a friend's KJB gone wrong (the server takes 240 messages an hour from it) reaches
         * it, and then their oldest plays go, never another friend's.
         */
        const val PLAYS_PER_FRIEND: Int = 100_000
    }
}
