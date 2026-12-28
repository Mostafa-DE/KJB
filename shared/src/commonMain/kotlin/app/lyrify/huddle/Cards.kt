@file:kotlin.jvm.JvmName("CardsShared")

package app.lyrify.huddle

import app.lyrify.backup.ImportSong
import app.lyrify.backup.JsonFields.flag
import app.lyrify.backup.JsonFields.int
import app.lyrify.backup.JsonFields.jsonObject
import app.lyrify.backup.JsonFields.long
import app.lyrify.backup.JsonFields.text
import app.lyrify.backup.SongMatcher
import app.lyrify.cut.CutFormats
import app.lyrify.cutMatches
import app.lyrify.data.LyricsStatus
import app.lyrify.library.LibraryState
import app.lyrify.library.Song
import app.lyrify.lyrics.Conversion
import app.lyrify.lyrics.LrcFormat
import app.lyrify.lyrics.TrackNames
import app.lyrify.regexText
import app.lyrify.stats.PlayLogStore
import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.flow.mapLatest
import kotlinx.coroutines.flow.mapNotNull
import kotlinx.coroutines.withContext
import kotlinx.serialization.Serializable
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.longOrNull
import kotlin.math.abs

/** Who controls a Camp's player (spec 2.2): only its host, or every member. */
enum class CampControl { HOST, EVERYONE }

/**
 * Who joins a Camp (4.3, cm1): only the friends its host invites ([INVITE], every Camp before 4.3), any friend whose KJB
 * can join once the host lets them in ([ASK]), or any of them at once ([FREE]).
 */
enum class CampJoin { INVITE, ASK, FREE }

/**
 * A Camp's reactions, the only ones sent, and shown with Messages.CAMP_REACTIONS_RETIRED (4.3, rx1): a heart, fire,
 * laughing, wow, clapping and rock on; then (4.4, rx2) a pig face, a pig, angry, a guitar, dancing, loudly crying, a
 * tear, a drum (rp1, the owner: brighter than the music notes first in its place), mind blown, heart hands, sleepy and
 * cool. 4.3's six stay first: a 4.3 phone reads only those and leaves the others out (reactionsOf), so a friend on 4.3
 * just never sees the new ones.
 */
val CAMP_REACTION_EMOJIS: List<String> = listOf(
    "\u2764\uFE0F", "\uD83D\uDD25", "\uD83D\uDE02", "\uD83D\uDE2E", "\uD83D\uDC4F", "\uD83E\uDD18",
    "\uD83D\uDC37", "\uD83D\uDC16", "\uD83D\uDE21", "\uD83C\uDFB8", "\uD83D\uDC83", "\uD83D\uDE2D", "\uD83D\uDE22", "\uD83E\uDD41",
    "\uD83E\uDD2F", "\uD83E\uDEF6", "\uD83D\uDE34", "\uD83D\uDE0E",
)

/** The heart row (4.5, social), apart from [CAMP_REACTION_EMOJIS] so no place there moves; sent only while campSocial, and a KJB before reads them as none. */
val CAMP_HEART_EMOJIS: List<String> = listOf("\uD83D\uDE0D", "\uD83E\uDD70", "\uD83D\uDC9C", "\uD83D\uDDA4", "\uD83D\uDC94", "\uD83E\uDD79")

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
 * [onRequest] (u6, to a friend on 4.4): it goes up once this friend's phone answers it needs it, or after a while
 * ([CampSignalType.HAVE], [CampSignalType.WANT]); a KJB before reads past it and gets the file as ever.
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
    val onRequest: Boolean = false,
)

/**
 * A song file's synced lyrics, sent beside its card to a friend whose KJB reads them ([Message.Share.lyrics], 4.3,
 * [Messages.LYRICS_LEVEL]): the sender's `.lrc` as [LrcFormat] makes it Samsung-safe ([lrc]), and who made it there
 * ([status]): [LyricsStatus.SYNCED] (LRCLIB, the song's own tags, a file of the owner's), or KJB's AI
 * ([LyricsStatus.AI_ALIGNED], [LyricsStatus.AI_TRANSCRIBED]). Never in a card kept in the history or a backup.
 */
@Serializable
data class CardLyrics(val lrc: String, val status: LyricsStatus)

/** Where a Camp's member is, as its host tells the others (spec 2.1): listening along, or stepped out for a while. */
enum class CampMemberState { LISTENING, STEPPED_OUT }

/**
 * A Camp's member as its state lists them, the listening ones on time first, each group the longest present first: the
 * [name] they gave, or its stand-in at the host ([Friend.toldName]), where they are, and who they are
 * ([self], their [HuddleState.self]), so each phone finds itself and its friends among them when the Camp is handed over (spec Amendment 1); whether they are [getting] the
 * song playing, as their HERE told the host, and whether the host lets them control ([controls], [campControls]) (4.3,
 * cm1; a KJB before passes over both and reads the member as it was). Whether they are grabbing a [drink], as their HERE
 * told it, and whether the host [lost] them, quiet for a while and so listed away (4.5, social; a KJB before passes over
 * both). Whether they take friend requests in the Camp ([meets], F2): their KJB is at [Messages.MEET_LEVEL].
 */
data class CampMember(val name: String, val state: CampMemberState, val self: String? = null, val getting: Boolean = false, val controls: Boolean = false, val drink: Boolean = false, val lost: Boolean = false, val meets: Boolean = false)

/**
 * A song a Camp plays next ([Message.CampState.next]), with its audio's [hash]: who added it ([by], their
 * [HuddleState.self]), and whether it was one of their [favourite]s when they added it (4.3; none from a KJB before), and its
 * Timeline entry [id] from a Timeline host (4.4, tl2a; none in an ADD); its [dedication] (4.5, social).
 */
data class CampSong(val song: CardSong, val hash: String, val by: String? = null, val favourite: Boolean = false, val id: Long? = null, val dedication: CampDedication? = null)

/**
 * One tap on a Camp's reactions (4.3, rx1): its random [id], one of [Messages.CAMP_REACTIONS], when on the server's clock
 * ([at], ms), and who sent it ([self], their [HuddleState.self]; the host names each member's from who sent it, so a
 * member's own message carries none).
 */
data class CampReaction(val id: String, val emoji: String, val at: Long, val self: String? = null)

/**
 * A cue on a Camp's reactions channel (4.5, social): its random [id], one of [Messages.CAMP_CUES] (a phrase, Skip?, a
 * moment), when on the server's clock ([at]), and who sent it ([self], as a [CampReaction]'s). Each reader words it.
 */
data class CampCue(val id: String, val code: String, val at: Long, val self: String? = null)

/** A Camp song given to the member [to] (their [HuddleState.self]) with a one-line [note] (4.5, social); it is from whoever added it. */
data class CampDedication(val to: String, val note: String? = null)

/**
 * One who left a Camp, on its state's gone list for a while (4.5, social): who ([self]), the goodbye they left with
 * ([bye], one of [Messages.CAMP_BYES]; none for Just leave), and when on the server's clock ([at]).
 */
data class CampGone(val self: String, val bye: String? = null, val at: Long)

/**
 * Who moved a Camp's song for everyone, in its host's states for a moment (who moved): its random [id], when on the server's
 * clock ([at]), who ([self], their [HuddleState.self]), and what: a Next, a Previous or a seek to [positionMs] ([action]),
 * or none for a pick of [song] from the Camp queue. A skip the host let a member have names who [asked] for it, as the
 * host knew them.
 */
data class CampMove(val id: String, val at: Long, val self: String, val action: CampAction?, val positionMs: Long = 0, val song: CardSong? = null, val asked: String? = null)

/** The host's answer to a member's suggestion (4.5, social): the suggestion ADD's message [id], and whether it was [added] (else Not now). */
data class CampSuggestAnswer(val id: String, val added: Boolean)

/**
 * What a Camp's signal says (spec 2.3): each type with its own extras ([Message.CampSignal]). [HAND_OVER]: the host who
 * leaves hands the Camp to the member it goes to (spec Amendment 1). Of no Camp: [RESEND]; [WANT], "Get <name>'s copy"
 * (item 140), a friend asks this phone for its copy of a song, [NOT_HERE], the answer when it has none or none that can
 * go, and [NOT_NOW], the owner's Not now to it (fx13). To a card whose file comes on request ([SongFile.onRequest], u6): [HAVE], this phone has
 * the song, and a WANT with the file, it needs it; only ever to the 4.4 phone that sent the card. [HERE] (4.3, cm1): a
 * member tells its host it is still in the Camp, with the [hash] of the song it is getting, if any; only to a host at
 * [Messages.LYRICS_LEVEL], as a KJB before 4.3 cannot open it and would hold back what comes after it. [NOT_IN] (4.3, cm1): the host's Not now to a friend asking to join, at the same level.
 * [PICK] (4.3, pk1): a member who controls taps a song of the Camp queue, to play now for everyone, at the same level.
 * [REMOVE] (4.4, tl2a): a member takes a song out of the Camp queue, by its entry id.
 * [BRING] (F1): a member asks its host to invite a friend of theirs; [HEARD], the host's ack of a member's ask. Each only
 * to a phone at [Messages.BRING_LEVEL]. [MEET_ASK] (F2): a member asks its host to pass its friend request to another
 * member; [MEET], the host passing it on; the host's [HEARD] names that member. Each only to a phone at
 * [Messages.MEET_LEVEL].
 */
enum class CampSignalType { INVITE, JOIN, LEAVE, STEP_OUT, REJOIN, END, ASK_SKIP, ADD, NEED, CONTROL, RESEND, HAND_OVER, WANT, NOT_HERE, NOT_NOW, HERE, NOT_IN, PICK, HAVE, REMOVE, BRING, HEARD, MEET_ASK, MEET }

/** What a member's control asks the host's player to do, while everyone controls ([CampSignalType.CONTROL]). */
enum class CampAction { PLAY, PAUSE, SEEK, NEXT, PREVIOUS }

/** What a friend's player does now: plays, is paused, or stopped (KJB closed, or the queue emptied). */
enum class NowState { PLAYING, PAUSED, STOPPED }

/** One message between two friends, sealed in its mailbox: [id] is random (a copy the server sends again is dropped), [at] when it was made. */
sealed interface Message {
    val id: String
    val at: Long

    /** A song, an album or a playlist, with its note; a song's file with its synced [lyrics] (4.3), none from a KJB before. */
    data class Share(override val id: String, override val at: Long, val card: Card, val lyrics: CardLyrics? = null) : Message

    /** The friend played [song] (from [at]), a [favourite] of theirs or not, shared only when they chose to share their plays with you. */
    data class Play(override val id: String, override val at: Long, val song: CardSong, val favourite: Boolean = false) : Message

    /** The friend removed you: your KJB removes them too. */
    data class Bye(override val id: String, override val at: Long) : Message

    /**
     * The friend's [name], sent whenever they set it, and whether yours is the name of another of their friends
     * ([taken]: pick another, so they can tell you apart). The server keeps only the newest one waiting. [self]: who they
     * are ([HuddleState.self], from KJB 4.1; none from an older KJB), so a new invite or join from them is known as theirs.
     * [push]: their phone's wake-up address (its Firebase token, spec 4), none without one; [level]: what their KJB
     * speaks ([Messages.LEVEL]; 1 from a KJB before 4.2). [photo]: theirs (4.3, av1), a JPEG of at most
     * [Messages.PHOTO_MAX_BYTES], cut round from a square of [Messages.PHOTO_PX]; none once they removed it, from a KJB
     * before 4.3, and to a friend's KJB below [Messages.LYRICS_LEVEL], which cannot show it.
     */
    data class Profile(
        override val id: String,
        override val at: Long,
        val name: String,
        val taken: Boolean = false,
        val self: String? = null,
        val push: String? = null,
        val level: Int = 1,
        val photo: NowCover? = null,
    ) : Message

    /**
     * What the friend's player does now ([state]), at [positionMs] in [song], told [at]: at each play, pause, resume, skip,
     * seek and stop, and every [SharedPlays.HEARTBEAT_MS] while it plays. The server keeps only the newest one waiting,
     * and the phone only in memory. [cover]: the song's, once it kept playing [Huddle.COVER_AFTER_MS], with a now of its
     * own (or, read late, the song's next now that plays); the others carry none, and the friend's KJB keeps the one it
     * has for the same song. From 4.3 (ho1; a KJB before reads past them): when this stretch of playing began
     * ([playingSince], a now that plays) and when playing last stopped or paused ([lastPlayed], one that does not), on the
     * friend's clock; neither while they listen privately, nor from a KJB before. The [openCamp] they are in (4.3, cj1;
     * [Camp.openCampId]): its id while anyone may join or ask to, so a friend it invited joins from their face, through its
     * host; none for an Invite only Camp, out of one, while they listen privately, nor from a KJB before.
     */
    data class Now(
        override val id: String,
        override val at: Long,
        val song: CardSong,
        val state: NowState,
        val positionMs: Long,
        val favourite: Boolean = false,
        val cover: NowCover? = null,
        val playingSince: Long? = null,
        val lastPlayed: Long? = null,
        val openCamp: String? = null,
    ) : Message

    /**
     * A Camp's state, from its host to each member (spec 2.3, server kind `camp`, newest only, never acknowledged): the
     * Camp [campId] at its [seq]th change, [positionMs] in the [song] playing (its audio's [hash], and the [fileId] of the
     * copy the host sent, if any) at [serverMs] on the server's clock, [playing] or paused for everyone; none of a song
     * while the host plays a book or a podcast. Who added the song ([by]) and whether it is a [favourite] of theirs, as
     * each next song tells it ([CampSong], 4.3). The [next] songs, up to [Messages.CAMP_NEXT_MAX] (over an hour), each with
     * its length and hash: every phone works out from them when each starts, so the Camp plays on without its host, and a
     * new host has the queue (spec Amendments 1 and 2). Who controls, whether members add songs ([membersAdd]), the host
     * sends songs members lack ([autoSend]) and lets them keep those songs ([membersKeep]; else temporary copies, fx14), its
     * [members], and [ended] once it is over. To a member at [Messages.LYRICS_LEVEL], the [reactions] of the last moments
     * (4.3), everyone's; to any other, none. Who can [join] (4.3, cm1; a KJB before passes over it). A move of the host's
     * (another song, a seek) starts on every phone at [startMs] on the server's clock (4.4, ss1): its [positionMs] is the
     * place then, and [serverMs] is still when the state went; null for a state whose place is at [serverMs]. From a
     * Timeline host (4.4, tl2a, Timeline.Sent): the song's entry [c] in its start [cn], the [rev], and this member's last
     * answer [k]; none from a host on its own queue. From a host on 4.5 (social; a KJB before passes over them): the song's
     * [dedication], everyone's [cues] of the last moments, the [gone] list, an ended Camp's [closing] line
     * ([Messages.CAMP_CLOSERS]), and the host's answer to this member's suggestion ([suggestAnswer]). Whether members' asks to
     * invite go out at once ([membersInvite], F1; a KJB before passes over it). Who [moved] the song last (who moved; a KJB
     * 4.6 passes over it).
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
        val by: String? = null,
        val favourite: Boolean = false,
        val next: List<CampSong> = emptyList(),
        val control: CampControl = CampControl.HOST,
        val membersAdd: Boolean = false,
        val autoSend: Boolean = true,
        val membersKeep: Boolean = true,
        val members: List<CampMember> = emptyList(),
        val ended: Boolean = false,
        val join: CampJoin = CampJoin.INVITE,
        val reactions: List<CampReaction> = emptyList(),
        val startMs: Long? = null,
        val c: Long? = null,
        val cn: Long? = null,
        val rev: Long? = null,
        val k: Timeline.Answer? = null,
        val dedication: CampDedication? = null,
        val cues: List<CampCue> = emptyList(),
        val gone: List<CampGone> = emptyList(),
        val closing: String? = null,
        val suggestAnswer: CampSuggestAnswer? = null,
        val membersInvite: Boolean = false,
        val moved: CampMove? = null,
    ) : Message

    /**
     * A member's [reactions] to its host's Camp [campId] (4.3, server kind `camp`: the member's own Camp slot to its host,
     * which no state uses, never acknowledged and never kept on the phone), only to a host at [Messages.LYRICS_LEVEL]. The
     * host floats them and sends them on in its states. Its [cues] go only to a host at [Messages.SOCIAL_LEVEL] (4.5).
     */
    data class CampReact(override val id: String, override val at: Long, val campId: String, val reactions: List<CampReaction>, val cues: List<CampCue> = emptyList()) : Message

    /**
     * A Camp's signal (spec 2.3, server kind `signal`, kept until acknowledged): its [type] in the Camp [campId] (none for
     * a [CampSignalType.RESEND], a WANT, a NOT_HERE, a NOT_NOW or a HAVE), with the extras its type takes: an INVITE's
     * [song] and [startedAt]; an ASK_SKIP's [seq]; an ADD's [song] and [hash], and whether it is a [favourite] of the member who adds
     * it (4.3), or instead several [songs] at once in their order, each with its hash and favourite, up to
     * [Messages.CAMP_ADD_MAX] (4.3, ma1: only to a host at [Messages.LYRICS_LEVEL], as a KJB before reads one song an ADD);
     * a NEED's [hash], and from 4.7 as [startedAt] the mark of the member's stay, no time, so its host knows an ask made
     * again from one after a leave and a join (a KJB before passes over it); a CONTROL's [action] and [positionMs];
     * a RESEND's [fileId], [song] and [hash]; a WANT's, a NOT_HERE's and a NOT_NOW's [song], and a WANT's [fileId] when it
     * answers a card on request (u6); a HAVE's [fileId] alone; a HERE's [hash], the song
     * the member is getting, if any, and its [leadMs] (4.4, ss1): how long a move of the host's takes to reach the member
     * and start on its phone (its states' delivery and its player's put-on time), for how far ahead the host starts its
     * moves, and its [seekLeadMs] (4.4.1, sync441), the same for a seek in the song playing (its seek time, no put-on); an INVITE's [join], who can join its Camp (4.3, cm1: one of [CampJoin.ASK] or
     * [CampJoin.FREE] is to every friend, not by name; a KJB before passes over it); a PICK's [hash] and [nth], how many
     * of the next songs after it are of that hash too (4.3, pk1: the same song may come twice). A member's CONTROL, PICK
     * and REMOVE carry its tap [t], its unanswered tap before it [a], and a CONTROL's or a REMOVE's [face], the start its
     * screen showed; a CONTROL the [seq] it saw, a PICK's or a REMOVE's [entry], and a HERE the [length] it heard of a song
     * (4.4, tl2a). From 4.5 (social; a KJB before passes over them): an ADD's [dedication] of its first song and whether it
     * is a [suggest]ion (only to a host at [Messages.SOCIAL_LEVEL]); a LEAVE's or a HAND_OVER's [bye]
     * ([Messages.CAMP_BYES]); an END's [closing]; a HERE's [drink]. From 4.6 (F1): a BRING's [who], the friend asked for
     * (their [HuddleState.self]), and the HEARD that acks it names them too; it reads as none when it does not read,
     * never the signal. From 4.7 (F2): a MEET_ASK's or a MEET's [who], the member the request is for or from, and its
     * [code], the invite code ([Messages.MEET_CODE_MAX] at most), each read the same way; the HEARD that acks a MEET_ASK
     * names its code too, so a member never takes it for a BRING's, nor a late one for a newer request's. From A11b (F-26):
     * that HEARD's [kept], from a host its gate holds after a freeze, which keeps the request to pass on once the gate
     * clears, so the member asks a new host again; a KJB before reads the same ack. Any other without the extras its type
     * takes does not open.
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
        val join: CampJoin = CampJoin.INVITE,
        val favourite: Boolean = false,
        val nth: Int? = null,
        val songs: List<CampSong> = emptyList(),
        val leadMs: Long? = null,
        val seekLeadMs: Long? = null,
        val t: Long? = null,
        val a: Long? = null,
        val face: Timeline.Start? = null,
        val entry: Long? = null,
        val length: Timeline.Command.Length? = null,
        val dedication: CampDedication? = null,
        val suggest: Boolean = false,
        val bye: String? = null,
        val closing: String? = null,
        val drink: Boolean = false,
        val who: String? = null,
        val code: String? = null,
        val kept: Boolean = false,
    ) : Message
}

/**
 * The cover of the song a friend plays, as their now brings it ([Message.Now.cover]): a JPEG of at most
 * [Messages.COVER_MAX_BYTES], cut square to about [Messages.COVER_PX]. Also a photo, as a profile brings it
 * ([Message.Profile.photo], 4.3): at most [Messages.PHOTO_MAX_BYTES], about [Messages.PHOTO_PX] square.
 */
class NowCover(val jpeg: ByteArray)

/**
 * The photo your profile carries (4.3, av1) from the square the owner cut, [jpegOf] encoding it at a side of px (scaled
 * down only when larger) and a JPEG quality: at [Messages.PHOTO_PX], else [Messages.COVER_PX], at the best of
 * [Messages.COVER_QUALITIES] within [Messages.PHOTO_MAX_BYTES]; null when none fits.
 */
fun photoOf(jpegOf: (px: Int, quality: Int) -> ByteArray): NowCover? = listOf(Messages.PHOTO_PX, Messages.COVER_PX).asSequence().flatMap { px ->
    Messages.COVER_QUALITIES.asSequence().map { quality -> jpegOf(px, quality) }
}.firstOrNull { it.size in 1..Messages.PHOTO_MAX_BYTES }?.let(::NowCover)

/**
 * Messages as their sealed boxes hold them: JSON, then 0x80 and zero bytes up to one of a few sizes ([SIZES]), so the
 * server learns little from a box's length. Keys are short to fit long playlists: "v" format, "i" id, "t" time, "k" kind,
 * "c" card, "s" song or songs, "n" name, "m" note, "f" a favourite, "x" your name taken, "e" a now's state, "p" its place
 * in millis, "j" its cover (a JPEG, base64url), "w" who a friend is, "u" their wake-up address, "g" what their KJB speaks,
 * "ph" their photo (a JPEG, base64url; 4.3, av1);
 * a song is "t" title, "a" artist, "l" album, "d" length in millis. A Camp's state or signal is "q": "c" the Camp, "o" a
 * state's or an ask to skip's seq, "r" the server's time of a state or an invite's start, "p" place, "b" playing, "s"
 * song, "h" its audio's hash, "g" its file, "w" who added it and "f" a favourite of theirs (4.3), "n" the next songs ("s",
 * "h", "w", "f"), "y" who controls or the signal's type, "d" members add, "u" the host sends songs, "k" members keep them
 * (fx14), "m" members ("n" name, "e" state, "w" who, "o" getting the song, 4.3), "z" ended, "a" a control's action, "f" an
 * add's favourite (4.3), "n" how many of a pick's song come after it (4.3, pk1), "x" a state's or a member's reactions ("i" id, "e" emoji, "r" time, "w" who; 4.3, kind "react"
 * for a member's), "l" a HERE's lead (4.4, ss1), "ls" a HERE's seek lead (4.4.1, sync441), "st" when a state's move starts on every phone (4.4, ss1; "r" stays when it went);
 * from a Timeline host (4.4, tl2a) "i" the song's entry id (each next song's too), "cn" its start number, "rv" the rev and "ka" the
 * member's last answer ("t" its tap, "e" the outcome); a member's tap "t", the tap before it "tb", the face "fi" with its "cn", a
 * pick's or a remove's entry "i", a HERE's "dl" [entry id, length heard]. From 4.5 (social): a state's or a song's "dd"
 * dedication ("t" to whom, "m" its note), "xs" cues ("i" id, "c" code, "r" time, "w" who), "gn" the gone list ("w" who,
 * "b" goodbye, "r" time), "cl" the closing line (an END's too), "sa" the answer to a member's suggestion ("i" its ADD's
 * id, "o" added or not_now); an ADD's "sg", a LEAVE's or a HAND_OVER's "by", a HERE's "dk", a member's "dk" and "lc".
 * From 4.6 (F1): a BRING's or a HEARD's "wh", a state's "mi". From 4.7 (F2): a MEET_ASK's or a MEET's "wh" and "iv",
 * and a HEARD's that acks a MEET_ASK, a member's "mt". Who moved: a state's "mv" ("i" id, "r" time, "w" who, "a" a Next's, a
 * Previous' or a seek's action, "p" a seek's place, "s" a pick's song, "q" who asked for a skip the host let go).
 * A card's song file is "f": "h" hash, "x" extension, "g" id, "o" host, "z" size, "b" parts, "e" expiry, "k" key, "w"
 * token, "c" the Camp, "r" on request (u6); its synced lyrics beside the card "l": "t" the `.lrc`, "y" who made it when the AI did (4.3). A message of an unknown kind or format (a newer KJB's) reads as null and is dropped; a field it does not
 * know is passed over.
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
     * files, Camp, [FILE_LEVEL]), 3 from 4.3 (a song file's synced lyrics, [LYRICS_LEVEL]), 4 from 4.4 (a Camp's moves
     * start at one time on every phone, [CAMP_LEVEL]), 5 from 4.5 (a Camp's cues, dedications, suggestions and goodbyes,
     * [SOCIAL_LEVEL]), 6 from 4.6 (a member's asks to invite, [BRING_LEVEL]), 7 from 4.7 (friend requests in a Camp,
     * [MEET_LEVEL]). A friend's KJB tells its own.
     */
    const val LEVEL: Int = 7

    /** A friend's KJB at this level or more gets a song's file and Camp invites: KJB 4.2. */
    const val FILE_LEVEL: Int = 2

    /** A friend's KJB at this level or more gets a song file's synced lyrics with it ([Message.Share.lyrics]): KJB 4.3. */
    const val LYRICS_LEVEL: Int = 3

    /**
     * A Camp's phones are all at this level (KJB 4.4, ss1): each song change and seek its host makes starts on every one of
     * them at one time on the Camp's clock ([Message.CampState.startMs]). A host at it invites, lets in and
     * keeps only friends at it; a phone at it joins only a host at it ([campJoins]). Below it a friend reads "Needs KJB 4.4".
     */
    const val CAMP_LEVEL: Int = 4

    /**
     * A Camp's host at this level or more (KJB 4.5, social) reads its members' cues, dedications, suggestions and
     * goodbyes; a member gets today's Camp from one below it ([campSocial]), and a phone below it still joins.
     */
    const val SOCIAL_LEVEL: Int = 5

    /** A Camp's member asks a host at this level to invite a friend ([CampSignalType.BRING], F1). */
    const val BRING_LEVEL: Int = 6

    /** A Camp's member and its host at this level pass friend requests ([CampSignalType.MEET_ASK], F2). */
    const val MEET_LEVEL: Int = 7

    /**
     * The longest invite code a friend request carries, in characters: an honest one is about 440. A longer one reads as
     * none, so a hostile code never holds a mailbox.
     */
    const val MEET_CODE_MAX: Int = 512

    /**
     * The longest synced lyrics a song's file carries, in bytes of UTF-8 as sent and once rendered ([lyrics]): 16 KiB, five
     * times a long song's LRCLIB lyrics. JSON at most doubles them (a quote, a backslash or a line end), so a song's card
     * with them, its tags and its note stays within [SIZES]' largest, and the server's 64 KiB card.
     */
    const val LYRICS_MAX_BYTES: Int = 16 * 1024

    /** The largest song file sent, in bytes before sealing (spec 3.1): a card telling of a larger one reads without it. */
    const val FILE_MAX_BYTES: Long = 150L * 1024 * 1024

    /** A song file's part, in bytes before sealing (spec 3.1): 16 records of 65,536 bytes, one storage object each. */
    const val FILE_PART_BYTES: Long = 16 * 65_536L

    /** The songs after the one playing that a Camp's state carries, at most: over an hour (spec Amendment 2). */
    const val CAMP_NEXT_MAX: Int = 20

    /** The songs one Add to the Camp takes at most (4.3, ma1): a member's in one ADD, the host's in one step. */
    const val CAMP_ADD_MAX: Int = 10

    /** The one list, [CAMP_REACTION_EMOJIS], which :shared's Settings reads too. */
    val CAMP_REACTIONS: List<String> = CAMP_REACTION_EMOJIS

    /**
     * Reactions no phone offers any more that still read and show (rp1): music notes, which 4.4 test builds sent before
     * the owner swapped them for the drum. A friend's still floats up, as its plain emoji (ReactionEmoji in
     * CampScreen.kt has no art for it).
     */
    val CAMP_REACTIONS_RETIRED: List<String> = listOf("\uD83C\uDFB6")

    /** The one list, [CAMP_HEART_EMOJIS], which :shared's Settings reads too. */
    val CAMP_HEARTS: List<String> = CAMP_HEART_EMOJIS

    /** The reactions a Camp's state or a member's reactions carry at most, the newest: a few seconds' worth of everyone's. */
    const val CAMP_REACTIONS_MAX: Int = 12

    /**
     * A Camp's cues (4.5, social), each reader wording them: the lines, the loud lines, the clean lines (the loud ones' twins
     * for a reader with Clean words on), Skip?, and the moments (Say hi, a drink and back, Celebrate's two, Thanks).
     */
    val CAMP_CUES: List<String> = listOf(
        "riff", "solo", "up", "wait", "again", "who",
        "shit", "fuck", "fyeah", "holy", "damn",
        "whoa", "hellyeah", "noway",
        "skip",
        "hello", "drink", "back", "cheers", "rockout", "thanks",
    )

    /** The cues a Camp's state or a member's reactions carry at most, the newest. */
    const val CAMP_CUES_MAX: Int = 6

    /** A Camp's goodbyes (4.5, social): Rock on, Cheers, Peace out, Goodnight, rockers. */
    val CAMP_BYES: List<String> = listOf("rock", "cheers", "peace", "night")

    /** A Camp's closing lines (4.5, social): Thank you, goodnight!, That's the show, Encore next time. */
    val CAMP_CLOSERS: List<String> = listOf("goodnight", "show", "encore")

    /** The longest dedication note, in characters (4.5, social). */
    const val CAMP_NOTE_MAX: Int = 60

    /** The goodbyes a Camp's gone list holds at most (4.5, social). */
    const val CAMP_GONE_MAX: Int = 4

    /** A now's cover is cut square to this many pixels a side: a friend's face on the friends row. */
    const val COVER_PX: Int = 96

    /** The largest cover a now carries, in bytes: a larger one from a friend reads as none. */
    const val COVER_MAX_BYTES: Int = 6 * 1024

    /** A profile's photo is cut square to this many pixels a side (4.3, av1): sharp on the Huddle page's largest faces. */
    const val PHOTO_PX: Int = 128

    /** The JPEG qualities a now's cover or a photo is tried at, the best first. */
    val COVER_QUALITIES: List<Int> = listOf(85, 70, 55, 40)

    /**
     * The largest photo a profile carries, in bytes (4.3, av1): base64url beside the longest name and a wake-up address,
     * it stays within the profile's one size with a photo, [PROFILE_PHOTO_SIZE]. A larger one from a friend reads as none.
     */
    const val PHOTO_MAX_BYTES: Int = 2_560

    /** A card of [songs] from the library, their tags as they are (a friend's KJB matches by tags, not by KJB's renames), trimmed to the limits. */
    fun card(kind: CardKind, songs: List<Song>, name: String? = null, note: String? = null): Card =
        Card(kind = kind, songs = songs.take(SONGS_MAX).map(::song), name = clip(name, TEXT_MAX), note = clip(note, NOTE_MAX))

    /**
     * [lrc] as the synced lyrics a song's file carries ([CardLyrics]) for a song of [durationMs]: at most [LYRICS_MAX_BYTES]
     * as it is and as [LrcFormat] renders it, Samsung-safe ([LrcFormat.convert]); [status] the AI's, or else
     * [LyricsStatus.SYNCED]. Null for lyrics too long, or none Samsung Music would show.
     */
    fun lyrics(lrc: String, durationMs: Long, status: LyricsStatus?): CardLyrics? {
        if (LrcFormat.encode(lrc).size > LYRICS_MAX_BYTES) return null
        // A line of many stamps is that many lines once rendered: counted before they are, each with its stamp and end.
        if (LrcFormat.parseLrclib(lrc).sumOf { it.text.length + RENDERED_STAMP_CHARS } > LYRICS_MAX_BYTES) return null
        val ready = LrcFormat.convert(lrc, durationMs) as? Conversion.Ready ?: return null
        if (LrcFormat.encode(ready.text).size > LYRICS_MAX_BYTES) return null
        return CardLyrics(ready.text, status.takeIf { it == LyricsStatus.AI_ALIGNED || it == LyricsStatus.AI_TRANSCRIBED } ?: LyricsStatus.SYNCED)
    }

    /** [song] as a card or a shared play carries it: its tags, trimmed to [TEXT_MAX], and its length. */
    fun song(song: Song): CardSong = CardSong(clip(song.title, TEXT_MAX).orEmpty(), clip(song.artist, TEXT_MAX), clip(song.album, TEXT_MAX), song.durationMs)

    /**
     * [message] padded to its size; a share too long for the largest keeps its first songs, as many as fit. A play, a now,
     * a Camp's signal and a song's file card have the smallest size only, a now with a cover [COVER_SIZE], a Camp's state
     * [CAMP_SIZE] with its first [CAMP_NEXT_MAX] next songs and [CAMP_MEMBERS_MAX] members (the server keeps a play of 2 KB
     * at most, a now of 12, a signal of 4 and a state of 8): long tags in a
     * script of several bytes a character are cut, each half as long again, until they fit, beside the cover. A file
     * card whose note alone does not fit the smallest size keeps its tags and takes the next.
     */
    fun encode(message: Message): ByteArray {
        val cover = (message as? Message.Now)?.cover
        require(cover == null || cover.jpeg.size <= COVER_MAX_BYTES) { "a cover of ${cover?.jpeg?.size} bytes" }
        val photo = (message as? Message.Profile)?.photo
        require(photo == null || photo.jpeg.size <= PHOTO_MAX_BYTES) { "a photo of ${photo?.jpeg?.size} bytes" }
        var plain = json(message)
        // A profile whose wake-up address leaves no room for the photo in its one size goes without it.
        if (photo != null && plain.size >= PROFILE_PHOTO_SIZE) return encode((message as Message.Profile).copy(photo = null))
        // The tags' room: the smallest size (a Camp's state and an ADD of several songs their own), and a now's cover on top of it.
        val room = when {
            message is Message.CampState -> CAMP_SIZE
            message is Message.CampSignal && message.songs.isNotEmpty() -> CAMP_ADD_SIZE
            else -> SIZES.first()
        } + if (cover == null) 0 else plain.size - json(message.copy(cover = null)).size
        // A full state leaves who moved out first, then its reactions and cues, then its next songs' notes (each still naming
        // who it is for), before it cuts a song's tags; never the playing song's note nor the gone list.
        if (message is Message.CampState && plain.size >= room) {
            if (message.moved != null) return encode(message.copy(moved = null))
            if (message.reactions.isNotEmpty() || message.cues.isNotEmpty()) return encode(message.copy(reactions = emptyList(), cues = emptyList()))
            if (message.next.any { it.dedication?.note != null }) return encode(message.copy(next = message.next.map { it.copy(dedication = it.dedication?.copy(note = null)) }))
        }
        val oneSize = when (message) {
            is Message.Play, is Message.Now, is Message.CampState, is Message.CampSignal, is Message.CampReact -> true
            is Message.Share -> message.card.file != null && plain.size >= room && json(message.cut(1)).size < room
            is Message.Bye, is Message.Profile -> false
        }
        var keep = TEXT_MAX
        while (oneSize && plain.size >= room && keep > 1) {
            keep /= 2
            plain = json(message.cut(keep))
        }
        // Only a state with every entry, start and name at its longest gets here: its next songs' dedications go whole.
        if (message is Message.CampState && plain.size >= room && message.next.any { it.dedication != null }) return encode(message.copy(next = message.next.map { it.copy(dedication = null) }))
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
        val size = when {
            cover != null -> COVER_SIZE
            // Always within it: tags cut to one character leave the 20 songs' hashes and the members' names a few KB.
            message is Message.CampState -> CAMP_SIZE.also { require(plain.size < it) { "a Camp's state of ${plain.size} bytes" } }
            // Always within it: tags cut to one character leave the 10 songs' hashes under 2 KB.
            message is Message.CampSignal && message.songs.isNotEmpty() -> CAMP_ADD_SIZE.also { require(plain.size < it) { "an ADD of ${plain.size} bytes" } }
            // A profile with a photo, or past the smallest size: one size within the server's 4 KiB (av1).
            message is Message.Profile && (photo != null || plain.size >= SIZES.first()) && plain.size < PROFILE_PHOTO_SIZE -> PROFILE_PHOTO_SIZE
            else -> SIZES.first { it > plain.size }
        }
        return plain + END + ByteArray(size - plain.size - 1)
    }

    /** The message [bytes] hold; null for anything else. */
    fun decode(bytes: ByteArray): Message? {
        val end = unpaddedSize(bytes)
        if (end == 0 || bytes[end - 1] != END) return null
        val root = jsonObject(bytes.decodeToString(0, end - 1)) ?: return null
        if (root.int(FORMAT_KEY) != FORMAT) return null
        val id = root.text(ID_KEY) ?: return null
        val at = root.long(TIME_KEY) ?: return null
        return when (root.text(KIND_KEY)) {
            SHARE -> (root[CARD_KEY] as? JsonObject)?.let(::cardOf)?.let { card ->
                // A song file's lyrics only beside its file; too long, or none Samsung Music would show, they are dropped, never the card.
                val sent = (root[LYRICS_KEY] as? JsonObject)?.takeIf { card.file != null }
                val made = LyricsStatus.entries.firstOrNull { it.name.lowercase() == sent?.text(MADE_BY_KEY) }
                Message.Share(id, at, card, sent?.text(LRC_KEY)?.let { lyrics(it, card.songs.single().durationMs, made) })
            }
            PLAY -> (root[SONG_KEY] as? JsonObject)?.let(::songOf)?.let { Message.Play(id, at, it, favourite = root.flag(FAVOURITE_KEY) == true) }
            BYE -> Message.Bye(id, at)
            PROFILE -> root.text(NAME_KEY)?.let(Invites::cleanName)?.let {
                Message.Profile(
                    id, at, it, taken = root.flag(TAKEN_KEY) == true, self = root.text(SELF_KEY)?.takeIf(Invites.SELF::matches),
                    // An address not Firebase's reads as none; no level is a KJB before 4.2.
                    push = root.text(PUSH_KEY)?.takeIf(PUSH::matches), level = root.int(LEVEL_KEY)?.takeIf { level -> level >= 1 } ?: 1,
                    // A photo that is not base64url, or larger than any this KJB sends: the profile reads without it.
                    photo = root.text(PHOTO_KEY)?.let(HuddleCrypto::decode)?.takeIf { photo -> photo.size in 1..PHOTO_MAX_BYTES }?.let(::NowCover),
                )
            }
            NOW -> {
                val song = (root[SONG_KEY] as? JsonObject)?.let(::songOf) ?: return null
                // A state a newer KJB tells, or no place: not this version's.
                val state = NowState.entries.firstOrNull { it.name.lowercase() == root.text(STATE_KEY) } ?: return null
                Message.Now(
                    id, at, song, state, root.long(POSITION_KEY)?.takeIf { it >= 0 } ?: return null, favourite = root.flag(FAVOURITE_KEY) == true,
                    // A cover that is not base64url, or larger than any this KJB sends: the now reads without it.
                    cover = root.text(COVER_KEY)?.let(HuddleCrypto::decode)?.takeIf { it.size in 1..COVER_MAX_BYTES }?.let(::NowCover),
                    // A time that is not one reads as none: their KJB told neither, as one before 4.3.
                    playingSince = root.long(PLAYING_SINCE_KEY)?.takeIf { it > 0 },
                    lastPlayed = root.long(LAST_PLAYED_KEY)?.takeIf { it > 0 },
                    // An id that is not a Camp's reads as none.
                    openCamp = root.text(OPEN_CAMP_KEY)?.takeIf(RANDOM_ID::matches),
                )
            }
            CAMP -> {
                val camp = root[CAMP_KEY] as? JsonObject ?: return null
                Message.CampState(
                    id, at,
                    // No Camp, no place or no clock: not a state this KJB can follow.
                    campId = camp.text(CAMP_ID_KEY)?.takeIf(RANDOM_ID::matches) ?: return null,
                    seq = camp.long(SEQ_KEY)?.takeIf { it >= 0 } ?: return null,
                    serverMs = camp.long(SERVER_MS_KEY) ?: return null,
                    positionMs = camp.long(POSITION_KEY)?.takeIf { it >= 0 } ?: return null,
                    playing = camp.flag(PLAYING_KEY) ?: return null,
                    song = (camp[SONG_KEY] as? JsonObject)?.let(::songOf),
                    hash = camp.text(HASH_KEY)?.takeIf(HASH::matches),
                    fileId = camp.text(FILE_ID_KEY)?.takeIf(RANDOM_ID::matches),
                    by = camp.text(SELF_KEY)?.takeIf(Invites.SELF::matches),
                    favourite = camp.flag(FAVOURITE_KEY) == true,
                    next = (camp[NEXT_KEY] as? JsonArray)?.mapNotNull { campSongOf(it) }?.take(CAMP_NEXT_MAX).orEmpty(),
                    // Who controls as a newer KJB tells it: only the host, as far as this one knows.
                    control = CampControl.entries.firstOrNull { it.name.lowercase() == camp.text(CONTROL_KEY) } ?: CampControl.HOST,
                    membersAdd = camp.flag(MEMBERS_ADD_KEY) == true,
                    membersInvite = camp.flag(MEMBERS_INVITE_KEY) == true,
                    autoSend = camp.flag(AUTO_SEND_KEY) ?: true,
                    membersKeep = camp.flag(MEMBERS_KEEP_KEY) ?: true,
                    // A member in a state a newer KJB tells is left out.
                    members = (camp[MEMBERS_KEY] as? JsonArray)?.mapNotNull { element ->
                        val member = element as? JsonObject ?: return@mapNotNull null
                        val state = CampMemberState.entries.firstOrNull { it.name.lowercase() == member.text(STATE_KEY) } ?: return@mapNotNull null
                        member.text(NAME_KEY)?.let(Invites::cleanName)?.let {
                            CampMember(it, state, member.text(SELF_KEY)?.takeIf(Invites.SELF::matches), getting = member.flag(GETTING_KEY) == true, controls = member.flag(CONTROLS_KEY) == true, drink = member.flag(DRINK_KEY) == true, lost = member.flag(LOST_KEY) == true, meets = member.flag(MEETS_KEY) == true)
                        }
                    }?.take(CAMP_MEMBERS_MAX).orEmpty(),
                    ended = camp.flag(ENDED_KEY) == true,
                    // Who can join as a newer KJB tells it: those its host invites, as far as this one knows.
                    join = CampJoin.entries.firstOrNull { it.name.lowercase() == camp.text(JOIN_KEY) } ?: CampJoin.INVITE,
                    reactions = reactionsOf(camp[REACTIONS_KEY]),
                    startMs = camp.long(START_KEY),
                    c = camp.long(ENTRY_KEY)?.takeIf { it >= 1 },
                    cn = camp.long(START_N_KEY)?.takeIf { it >= 0 },
                    rev = camp.long(REV_KEY)?.takeIf { it >= 0 },
                    // An outcome a newer KJB tells reads as no answer: the member keeps its guess rule from before.
                    k = (camp[ANSWER_KEY] as? JsonObject)?.let { answer ->
                        val t = answer.long(TAP_KEY)?.takeIf { it >= 1 } ?: return@let null
                        Timeline.Outcome.entries.firstOrNull { it.name.lowercase() == answer.text(STATE_KEY) }?.let { Timeline.Answer(t, it) }
                    },
                    dedication = dedicationOf(camp[DEDICATION_KEY]),
                    cues = cuesOf(camp[CUES_KEY]),
                    gone = (camp[GONE_KEY] as? JsonArray)?.mapNotNull { element ->
                        val gone = element as? JsonObject ?: return@mapNotNull null
                        CampGone(gone.text(SELF_KEY)?.takeIf(Invites.SELF::matches) ?: return@mapNotNull null, gone.text(GONE_BYE_KEY)?.takeIf { it in CAMP_BYES }, gone.long(SERVER_MS_KEY) ?: return@mapNotNull null)
                    }?.takeLast(CAMP_GONE_MAX).orEmpty(),
                    closing = camp.text(CLOSING_KEY)?.takeIf { it in CAMP_CLOSERS },
                    // An answer a newer KJB tells reads as none: the member's suggestion waits on.
                    suggestAnswer = (camp[SUGGEST_ANSWER_KEY] as? JsonObject)?.let { answer ->
                        val added = when (answer.text(ANSWERED_KEY)) {
                            ADDED -> true
                            NOT_NOW -> false
                            else -> return@let null
                        }
                        CampSuggestAnswer(answer.text(ID_KEY)?.takeIf(RANDOM_ID::matches) ?: return@let null, added)
                    },
                    // A move a newer KJB tells, of no one or no time, a seek with no place or a pick with no song: none.
                    moved = (camp[MOVED_KEY] as? JsonObject)?.let move@{ move ->
                        val action = move.text(ACTION_KEY)?.let { name ->
                            CampAction.entries.firstOrNull { it.name.lowercase() == name && (it == CampAction.NEXT || it == CampAction.PREVIOUS || it == CampAction.SEEK) } ?: return@move null
                        }
                        CampMove(
                            move.text(ID_KEY)?.takeIf(RANDOM_ID::matches) ?: return@move null,
                            move.long(SERVER_MS_KEY) ?: return@move null,
                            move.text(SELF_KEY)?.takeIf(Invites.SELF::matches) ?: return@move null,
                            action,
                            if (action == CampAction.SEEK) move.long(POSITION_KEY)?.takeIf { it >= 0 } ?: return@move null else 0,
                            if (action == null) (move[SONG_KEY] as? JsonObject)?.let(::songOf) ?: return@move null else null,
                            move.text(ASKED_KEY)?.takeIf(Invites.SELF::matches),
                        )
                    },
                )
            }
            // A member's reactions to its host (4.3): a kind 4.2 does not know, never sent to it.
            REACT -> {
                val react = root[CAMP_KEY] as? JsonObject ?: return null
                Message.CampReact(id, at, react.text(CAMP_ID_KEY)?.takeIf(RANDOM_ID::matches) ?: return null, reactionsOf(react[REACTIONS_KEY]), cuesOf(react[CUES_KEY]))
            }
            SIGNAL -> {
                val signal = root[CAMP_KEY] as? JsonObject ?: return null
                // A type a newer KJB tells: not this version's.
                val type = CampSignalType.entries.firstOrNull { it.name.lowercase() == signal.text(TYPE_KEY) } ?: return null
                // Every signal but a RESEND, a WANT, a NOT_HERE, a NOT_NOW and a HAVE is of a Camp.
                val campId = if (type == CampSignalType.RESEND || type == CampSignalType.WANT || type == CampSignalType.NOT_HERE || type == CampSignalType.NOT_NOW || type == CampSignalType.HAVE) null else signal.text(CAMP_ID_KEY)?.takeIf(RANDOM_ID::matches) ?: return null
                val song = (signal[SONG_KEY] as? JsonObject)?.let(::songOf)
                val hash = signal.text(HASH_KEY)?.takeIf(HASH::matches)
                val t = signal.long(TAP_KEY)?.takeIf { it >= 1 }
                val a = signal.long(TAP_BEFORE_KEY)?.takeIf { it >= 1 }
                val face = signal.long(FACE_KEY)?.takeIf { it >= 1 }?.let { Timeline.Start(it, signal.long(START_N_KEY)?.takeIf { n -> n >= 0 } ?: 0) }
                val entry = signal.long(ENTRY_KEY)?.takeIf { it >= 1 }
                // Only the extras its type takes, each one it takes there.
                when (type) {
                    CampSignalType.INVITE -> Message.CampSignal(
                        id, at, campId, type, song = song ?: return null, startedAt = signal.long(STARTED_KEY) ?: return null,
                        join = CampJoin.entries.firstOrNull { it.name.lowercase() == signal.text(JOIN_KEY) } ?: CampJoin.INVITE,
                        // The new host's seq on its invite back to an old host (fx3 item 9); KJB 4.2.0 passes over it, as "j".
                        seq = signal.long(SEQ_KEY)?.takeIf { it >= 0 },
                    )
                    CampSignalType.JOIN, CampSignalType.STEP_OUT, CampSignalType.REJOIN, CampSignalType.NOT_IN -> Message.CampSignal(id, at, campId, type)
                    CampSignalType.LEAVE, CampSignalType.HAND_OVER -> Message.CampSignal(id, at, campId, type, bye = signal.text(BYE_KEY)?.takeIf { it in CAMP_BYES })
                    CampSignalType.END -> Message.CampSignal(id, at, campId, type, closing = signal.text(CLOSING_KEY)?.takeIf { it in CAMP_CLOSERS })
                    CampSignalType.ASK_SKIP -> Message.CampSignal(id, at, campId, type, seq = signal.long(SEQ_KEY)?.takeIf { it >= 0 } ?: return null)
                    // One song as 4.2 sends it, or several (ma1): the first 10 that read, each its sender's whatever the list says.
                    CampSignalType.ADD -> if (song != null && hash != null) {
                        Message.CampSignal(id, at, campId, type, song = song, hash = hash, favourite = signal.flag(FAVOURITE_KEY) == true, dedication = dedicationOf(signal[DEDICATION_KEY]), suggest = signal.flag(SUGGEST_KEY) == true)
                    } else {
                        val songs = (signal[NEXT_KEY] as? JsonArray)?.mapNotNull { campSongOf(it)?.copy(by = null, id = null) }?.take(CAMP_ADD_MAX)?.ifEmpty { null } ?: return null
                        Message.CampSignal(id, at, campId, type, songs = firstDedication(songs))
                    }
                    CampSignalType.NEED -> Message.CampSignal(id, at, campId, type, hash = hash ?: return null, startedAt = signal.long(STARTED_KEY))
                    CampSignalType.CONTROL -> Message.CampSignal(
                        id, at, campId, type,
                        action = CampAction.entries.firstOrNull { it.name.lowercase() == signal.text(ACTION_KEY) } ?: return null,
                        positionMs = signal.long(POSITION_KEY)?.takeIf { it >= 0 },
                        seq = signal.long(SEQ_KEY)?.takeIf { it >= 0 }, t = t, a = a, face = face,
                    )
                    CampSignalType.RESEND -> Message.CampSignal(
                        id, at, null, type, song = song ?: return null, hash = hash ?: return null,
                        fileId = signal.text(FILE_ID_KEY)?.takeIf(RANDOM_ID::matches) ?: return null,
                    )
                    CampSignalType.WANT -> Message.CampSignal(id, at, null, type, song = song ?: return null, fileId = signal.text(FILE_ID_KEY)?.takeIf(RANDOM_ID::matches))
                    CampSignalType.NOT_HERE, CampSignalType.NOT_NOW -> Message.CampSignal(id, at, null, type, song = song ?: return null)
                    CampSignalType.HERE -> Message.CampSignal(
                        id, at, campId, type, hash = hash, leadMs = signal.long(LEAD_KEY)?.takeIf { it >= 0 }, seekLeadMs = signal.long(SEEK_LEAD_KEY)?.takeIf { it >= 0 }, drink = signal.flag(DRINK_KEY) == true,
                        length = (signal[HEARD_LENGTH_KEY] as? JsonArray)?.map { (it as? JsonPrimitive)?.takeUnless(JsonPrimitive::isString)?.longOrNull }
                            ?.takeIf { it.size == 2 }?.let { (song, ms) -> if (song != null && song >= 1 && ms != null && ms >= 1) Timeline.Command.Length(song, ms) else null },
                    )
                    CampSignalType.HAVE -> Message.CampSignal(id, at, null, type, fileId = signal.text(FILE_ID_KEY)?.takeIf(RANDOM_ID::matches) ?: return null)
                    CampSignalType.PICK -> Message.CampSignal(id, at, campId, type, hash = hash ?: return null, nth = signal.long(NTH_KEY)?.takeIf { it in 0 until CAMP_NEXT_MAX }?.toInt() ?: return null, t = t, a = a, entry = entry)
                    CampSignalType.REMOVE -> Message.CampSignal(id, at, campId, type, entry = entry ?: return null, t = t ?: return null, a = a, face = face)
                    CampSignalType.BRING -> Message.CampSignal(id, at, campId, type, who = signal.text(WHO_KEY)?.takeIf(Invites.SELF::matches))
                    CampSignalType.MEET_ASK, CampSignalType.MEET, CampSignalType.HEARD -> Message.CampSignal(id, at, campId, type, who = signal.text(WHO_KEY)?.takeIf(Invites.SELF::matches), code = signal.text(MEET_CODE_KEY)?.takeIf(MEET_CODE::matches), kept = type == CampSignalType.HEARD && signal.flag(KEPT_KEY) == true)
                }
            }
            else -> null
        }
    }

    /** How much of [bytes] is left without the zeros at its end. Its own function: Java never compiles one as large as [decode]. */
    private fun unpaddedSize(bytes: ByteArray): Int {
        var end = bytes.size
        while (end > 0 && bytes[end - 1] == ZERO) end--
        return end
    }

    /** [card] as JSON, as a message and an invite link carry it. */
    fun cardJson(card: Card): JsonObject = JsonObject(
        buildMap {
            put(KIND_KEY, JsonPrimitive(card.kind.name.lowercase()))
            card.name?.let { put(NAME_KEY, JsonPrimitive(it)) }
            card.note?.let { put(NOTE_KEY, JsonPrimitive(it)) }
            put(SONG_KEY, JsonArray(card.songs.map(::songJson)))
            card.file?.let { file ->
                put(
                    FILE_KEY,
                    JsonObject(
                        buildMap {
                            put(HASH_KEY, JsonPrimitive(file.hash))
                            put(EXT_KEY, JsonPrimitive(file.ext))
                            put(FILE_ID_KEY, JsonPrimitive(file.fileId))
                            put(HOST_KEY, JsonPrimitive(file.host))
                            put(SIZE_KEY, JsonPrimitive(file.size))
                            put(PARTS_KEY, JsonPrimitive(file.parts))
                            put(EXPIRES_KEY, JsonPrimitive(file.expiresAt))
                            file.key?.let { put(SECRET_KEY, JsonPrimitive(it)) }
                            file.token?.let { put(TOKEN_KEY, JsonPrimitive(it)) }
                            file.campId?.let { put(CAMP_ID_KEY, JsonPrimitive(it)) }
                            if (file.onRequest) put(REQUEST_KEY, JsonPrimitive(true))
                        },
                    ),
                )
            }
        },
    )

    /**
     * The card [json] holds: of a known kind, with one song at least; null else. Its texts as [shown]. A song's file only
     * on a song's card; one this KJB cannot read (a newer KJB's, or broken) leaves the song's card, as a KJB before 4.2
     * reads it.
     */
    fun cardOf(json: JsonObject): Card? {
        val kind = CardKind.entries.firstOrNull { it.name.lowercase() == json.text(KIND_KEY) } ?: return null
        val songs = (json[SONG_KEY] as? JsonArray)?.map { (it as? JsonObject)?.let(::songOf) ?: return null }?.takeIf { it.isNotEmpty() } ?: return null
        val file = (json[FILE_KEY] as? JsonObject)?.takeIf { kind == CardKind.SONG && songs.size == 1 }?.let { file ->
            val size = file.long(SIZE_KEY)?.takeIf { it in 1..FILE_MAX_BYTES } ?: return@let null
            SongFile(
                hash = file.text(HASH_KEY)?.takeIf(HASH::matches) ?: return@let null,
                // Part of the name the song is saved under: letters and digits only, an audio's (u6: never an app or a page into Music).
                ext = file.text(EXT_KEY)?.takeIf { EXT.matches(it) && CutFormats.reads("song.$it") } ?: return@let null,
                fileId = file.text(FILE_ID_KEY)?.takeIf(RANDOM_ID::matches) ?: return@let null,
                host = file.text(HOST_KEY)?.takeIf(HOST::matches) ?: return@let null,
                size = size,
                // As many as its size takes (spec 3.1), never a count a friend's KJB made up.
                parts = file.int(PARTS_KEY)?.takeIf { it.toLong() == (size + FILE_PART_BYTES - 1) / FILE_PART_BYTES } ?: return@let null,
                expiresAt = file.long(EXPIRES_KEY) ?: return@let null,
                key = file.text(SECRET_KEY)?.takeIf(SECRET::matches),
                token = file.text(TOKEN_KEY)?.takeIf(SECRET::matches),
                campId = file.text(CAMP_ID_KEY)?.takeIf(RANDOM_ID::matches),
                onRequest = file.flag(REQUEST_KEY) == true,
            )
        }
        // Clipped as KJB sends them (c5), whatever came.
        return Card(kind, songs, json.text(NAME_KEY)?.let { clip(shown(it), TEXT_MAX) }, json.text(NOTE_KEY)?.let { clip(shown(it), NOTE_MAX) }, file)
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
                    message.lyrics?.let { lyrics ->
                        put(LYRICS_KEY, JsonObject(listOfNotNull(LRC_KEY to JsonPrimitive(lyrics.lrc), (MADE_BY_KEY to JsonPrimitive(lyrics.status.name.lowercase())).takeIf { lyrics.status != LyricsStatus.SYNCED }).toMap()))
                    }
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
                    message.push?.let { put(PUSH_KEY, JsonPrimitive(it)) }
                    if (message.level > 1) put(LEVEL_KEY, JsonPrimitive(message.level))
                    message.photo?.let { put(PHOTO_KEY, JsonPrimitive(HuddleCrypto.encode(it.jpeg))) }
                }
                is Message.Now -> {
                    put(KIND_KEY, JsonPrimitive(NOW))
                    put(SONG_KEY, songJson(message.song))
                    put(STATE_KEY, JsonPrimitive(message.state.name.lowercase()))
                    put(POSITION_KEY, JsonPrimitive(message.positionMs))
                    if (message.favourite) put(FAVOURITE_KEY, JsonPrimitive(true))
                    message.cover?.let { put(COVER_KEY, JsonPrimitive(HuddleCrypto.encode(it.jpeg))) }
                    message.playingSince?.let { put(PLAYING_SINCE_KEY, JsonPrimitive(it)) }
                    message.lastPlayed?.let { put(LAST_PLAYED_KEY, JsonPrimitive(it)) }
                    message.openCamp?.let { put(OPEN_CAMP_KEY, JsonPrimitive(it)) }
                }
                is Message.CampState -> {
                    put(KIND_KEY, JsonPrimitive(CAMP))
                    put(
                        CAMP_KEY,
                        JsonObject(
                            buildMap {
                                put(CAMP_ID_KEY, JsonPrimitive(message.campId))
                                put(SEQ_KEY, JsonPrimitive(message.seq))
                                put(SERVER_MS_KEY, JsonPrimitive(message.serverMs))
                                put(POSITION_KEY, JsonPrimitive(message.positionMs))
                                put(PLAYING_KEY, JsonPrimitive(message.playing))
                                message.song?.let { put(SONG_KEY, songJson(it)) }
                                message.hash?.let { put(HASH_KEY, JsonPrimitive(it)) }
                                message.fileId?.let { put(FILE_ID_KEY, JsonPrimitive(it)) }
                                message.by?.let { put(SELF_KEY, JsonPrimitive(it)) }
                                if (message.favourite) put(FAVOURITE_KEY, JsonPrimitive(true))
                                if (message.next.isNotEmpty()) {
                                    put(
                                        NEXT_KEY,
                                        JsonArray(
                                            message.next.take(CAMP_NEXT_MAX).map(::campSongJson),
                                        ),
                                    )
                                }
                                put(CONTROL_KEY, JsonPrimitive(message.control.name.lowercase()))
                                if (message.membersAdd) put(MEMBERS_ADD_KEY, JsonPrimitive(true))
                                if (message.membersInvite) put(MEMBERS_INVITE_KEY, JsonPrimitive(true))
                                if (!message.autoSend) put(AUTO_SEND_KEY, JsonPrimitive(false))
                                if (!message.membersKeep) put(MEMBERS_KEEP_KEY, JsonPrimitive(false))
                                if (message.members.isNotEmpty()) {
                                    put(
                                        MEMBERS_KEY,
                                        JsonArray(
                                            message.members.take(CAMP_MEMBERS_MAX).map { member ->
                                                JsonObject(
                                                    listOfNotNull(
                                                        NAME_KEY to JsonPrimitive(member.name), STATE_KEY to JsonPrimitive(member.state.name.lowercase()), member.self?.let { SELF_KEY to JsonPrimitive(it) },
                                                        (GETTING_KEY to JsonPrimitive(true)).takeIf { member.getting }, (CONTROLS_KEY to JsonPrimitive(true)).takeIf { member.controls },
                                                        (DRINK_KEY to JsonPrimitive(true)).takeIf { member.drink }, (LOST_KEY to JsonPrimitive(true)).takeIf { member.lost },
                                                        (MEETS_KEY to JsonPrimitive(true)).takeIf { member.meets },
                                                    ).toMap(),
                                                )
                                            },
                                        ),
                                    )
                                }
                                if (message.ended) put(ENDED_KEY, JsonPrimitive(true))
                                if (message.join != CampJoin.INVITE) put(JOIN_KEY, JsonPrimitive(message.join.name.lowercase()))
                                if (message.reactions.isNotEmpty()) put(REACTIONS_KEY, reactionsJson(message.reactions))
                                message.startMs?.let { put(START_KEY, JsonPrimitive(it)) }
                                message.c?.let { put(ENTRY_KEY, JsonPrimitive(it)) }
                                message.cn?.let { put(START_N_KEY, JsonPrimitive(it)) }
                                message.rev?.let { put(REV_KEY, JsonPrimitive(it)) }
                                message.k?.let { put(ANSWER_KEY, JsonObject(mapOf(TAP_KEY to JsonPrimitive(it.t), STATE_KEY to JsonPrimitive(it.outcome.name.lowercase())))) }
                                message.dedication?.let { put(DEDICATION_KEY, dedicationJson(it)) }
                                if (message.cues.isNotEmpty()) put(CUES_KEY, cuesJson(message.cues))
                                if (message.gone.isNotEmpty()) {
                                    put(GONE_KEY, JsonArray(message.gone.takeLast(CAMP_GONE_MAX).map { gone -> JsonObject(listOfNotNull(SELF_KEY to JsonPrimitive(gone.self), gone.bye?.let { GONE_BYE_KEY to JsonPrimitive(it) }, SERVER_MS_KEY to JsonPrimitive(gone.at)).toMap()) }))
                                }
                                message.closing?.let { put(CLOSING_KEY, JsonPrimitive(it)) }
                                message.suggestAnswer?.let { put(SUGGEST_ANSWER_KEY, JsonObject(mapOf(ID_KEY to JsonPrimitive(it.id), ANSWERED_KEY to JsonPrimitive(if (it.added) ADDED else NOT_NOW)))) }
                                message.moved?.let { move ->
                                    put(
                                        MOVED_KEY,
                                        JsonObject(
                                            listOfNotNull(
                                                ID_KEY to JsonPrimitive(move.id), SERVER_MS_KEY to JsonPrimitive(move.at), SELF_KEY to JsonPrimitive(move.self), move.action?.let { ACTION_KEY to JsonPrimitive(it.name.lowercase()) },
                                                (POSITION_KEY to JsonPrimitive(move.positionMs)).takeIf { move.action == CampAction.SEEK }, move.song?.let { SONG_KEY to songJson(it) },
                                                move.asked?.let { ASKED_KEY to JsonPrimitive(it) },
                                            ).toMap(),
                                        ),
                                    )
                                }
                            },
                        ),
                    )
                }
                is Message.CampSignal -> {
                    put(KIND_KEY, JsonPrimitive(SIGNAL))
                    put(
                        CAMP_KEY,
                        JsonObject(
                            buildMap {
                                message.campId?.let { put(CAMP_ID_KEY, JsonPrimitive(it)) }
                                put(TYPE_KEY, JsonPrimitive(message.type.name.lowercase()))
                                message.song?.let { put(SONG_KEY, songJson(it)) }
                                message.hash?.let { put(HASH_KEY, JsonPrimitive(it)) }
                                message.startedAt?.let { put(STARTED_KEY, JsonPrimitive(it)) }
                                message.seq?.let { put(SEQ_KEY, JsonPrimitive(it)) }
                                message.action?.let { put(ACTION_KEY, JsonPrimitive(it.name.lowercase())) }
                                message.positionMs?.let { put(POSITION_KEY, JsonPrimitive(it)) }
                                message.fileId?.let { put(FILE_ID_KEY, JsonPrimitive(it)) }
                                if (message.join != CampJoin.INVITE) put(JOIN_KEY, JsonPrimitive(message.join.name.lowercase()))
                                if (message.favourite) put(FAVOURITE_KEY, JsonPrimitive(true))
                                message.nth?.let { put(NTH_KEY, JsonPrimitive(it)) }
                                message.leadMs?.let { put(LEAD_KEY, JsonPrimitive(it)) }
                                message.seekLeadMs?.let { put(SEEK_LEAD_KEY, JsonPrimitive(it)) }
                                message.t?.let { put(TAP_KEY, JsonPrimitive(it)) }
                                message.a?.let { put(TAP_BEFORE_KEY, JsonPrimitive(it)) }
                                message.face?.let {
                                    put(FACE_KEY, JsonPrimitive(it.entryId))
                                    put(START_N_KEY, JsonPrimitive(it.n))
                                }
                                message.entry?.let { put(ENTRY_KEY, JsonPrimitive(it)) }
                                message.length?.let { put(HEARD_LENGTH_KEY, JsonArray(listOf(JsonPrimitive(it.id), JsonPrimitive(it.ms)))) }
                                if (message.songs.isNotEmpty()) put(NEXT_KEY, JsonArray(firstDedication(message.songs.take(CAMP_ADD_MAX)).map(::campSongJson)))
                                message.dedication?.let { put(DEDICATION_KEY, dedicationJson(it)) }
                                if (message.suggest) put(SUGGEST_KEY, JsonPrimitive(true))
                                message.bye?.let { put(BYE_KEY, JsonPrimitive(it)) }
                                message.closing?.let { put(CLOSING_KEY, JsonPrimitive(it)) }
                                if (message.drink) put(DRINK_KEY, JsonPrimitive(true))
                                message.who?.let { put(WHO_KEY, JsonPrimitive(it)) }
                                message.code?.let { put(MEET_CODE_KEY, JsonPrimitive(it)) }
                                if (message.kept) put(KEPT_KEY, JsonPrimitive(true))
                            },
                        ),
                    )
                }
                is Message.CampReact -> {
                    put(KIND_KEY, JsonPrimitive(REACT))
                    put(CAMP_KEY, JsonObject(listOfNotNull(CAMP_ID_KEY to JsonPrimitive(message.campId), REACTIONS_KEY to reactionsJson(message.reactions), (CUES_KEY to cuesJson(message.cues)).takeIf { message.cues.isNotEmpty() }).toMap()))
                }
            }
        },
    ).toString().encodeToByteArray()

    private fun Message.Share.withSongs(count: Int): Message.Share = copy(card = card.copy(songs = card.songs.take(count)))

    /** This message with each song's title, artist and album cut to [keep] characters ([encode]). */
    private fun Message.cut(keep: Int): Message {
        fun CardSong.cut() = CardSong(clip(title, keep).orEmpty(), clip(artist, keep), clip(album, keep), durationMs)
        return when (this) {
            is Message.Play -> copy(song = song.cut())
            is Message.Now -> copy(song = song.cut())
            is Message.Share -> copy(card = card.copy(songs = card.songs.map { it.cut() }))
            is Message.CampState -> copy(song = song?.cut(), next = next.map { it.copy(song = it.song.cut()) })
            is Message.CampSignal -> copy(song = song?.cut(), songs = songs.map { it.copy(song = it.song.cut()) })
            is Message.Bye, is Message.Profile, is Message.CampReact -> this
        }
    }

    private fun songJson(song: CardSong): JsonElement = JsonObject(
        buildMap {
            put(TITLE_KEY, JsonPrimitive(song.title))
            song.artist?.let { put(ARTIST_KEY, JsonPrimitive(it)) }
            song.album?.let { put(ALBUM_KEY, JsonPrimitive(it)) }
            put(LENGTH_KEY, JsonPrimitive(song.durationMs))
        },
    )

    /** A Camp's next song or a song of an ADD: its tags, hash, who added it, when it says so, their favourite and its dedication. */
    private fun campSongJson(song: CampSong): JsonElement = JsonObject(
        listOfNotNull(
            SONG_KEY to songJson(song.song), HASH_KEY to JsonPrimitive(song.hash), song.by?.let { SELF_KEY to JsonPrimitive(it) }, (FAVOURITE_KEY to JsonPrimitive(true)).takeIf { song.favourite },
            song.id?.let { ENTRY_KEY to JsonPrimitive(it) }, song.dedication?.let { DEDICATION_KEY to dedicationJson(it) },
        ).toMap(),
    )

    /** An ADD's [songs] with the first one dedicated keeping its dedication, the others none: one dedication an ADD (4.5). */
    private fun firstDedication(songs: List<CampSong>): List<CampSong> {
        val first = songs.indexOfFirst { it.dedication != null }
        return songs.mapIndexed { at, song -> if (at == first) song else song.copy(dedication = null) }
    }

    private fun dedicationJson(dedication: CampDedication): JsonElement =
        JsonObject(listOfNotNull(TO_KEY to JsonPrimitive(dedication.to), clip(dedication.note, CAMP_NOTE_MAX)?.let { NOTE_KEY to JsonPrimitive(it) }).toMap())

    /** The dedication [json] holds: to a member, its [campNote]; null for none, or to no one. */
    private fun dedicationOf(json: JsonElement?): CampDedication? = (json as? JsonObject)?.let { dedication ->
        CampDedication(dedication.text(TO_KEY)?.takeIf(Invites.SELF::matches) ?: return null, campNote(dedication.text(NOTE_KEY)))
    }

    /** A dedication's [note] as every phone reads it, the host's own too: one line of [CAMP_NOTE_MAX] at most, [shown]. */
    fun campNote(note: String?): String? = note?.let { clip(shown(it), CAMP_NOTE_MAX) }

    private fun cuesJson(cues: List<CampCue>): JsonElement = JsonArray(
        cues.takeLast(CAMP_CUES_MAX).map { cue ->
            JsonObject(listOfNotNull(ID_KEY to JsonPrimitive(cue.id), CODE_KEY to JsonPrimitive(cue.code), SERVER_MS_KEY to JsonPrimitive(cue.at), cue.self?.let { SELF_KEY to JsonPrimitive(it) }).toMap())
        },
    )

    /** The cues [json] holds that read, as [reactionsOf] reads reactions: a code not of [CAMP_CUES] is left out. */
    private fun cuesOf(json: JsonElement?): List<CampCue> = (json as? JsonArray)?.mapNotNull { element ->
        val cue = element as? JsonObject ?: return@mapNotNull null
        CampCue(
            cue.text(ID_KEY)?.takeIf(RANDOM_ID::matches) ?: return@mapNotNull null,
            cue.text(CODE_KEY)?.takeIf { it in CAMP_CUES } ?: return@mapNotNull null,
            cue.long(SERVER_MS_KEY) ?: return@mapNotNull null,
            cue.text(SELF_KEY)?.takeIf(Invites.SELF::matches),
        )
    }?.takeLast(CAMP_CUES_MAX).orEmpty()

    /** The song [json] holds ([campSongJson]); null without its tags or hash. */
    private fun campSongOf(json: JsonElement): CampSong? {
        val next = json as? JsonObject ?: return null
        val song = (next[SONG_KEY] as? JsonObject)?.let(::songOf) ?: return null
        return next.text(HASH_KEY)?.takeIf(HASH::matches)?.let { CampSong(song, it, next.text(SELF_KEY)?.takeIf(Invites.SELF::matches), next.flag(FAVOURITE_KEY) == true, next.long(ENTRY_KEY)?.takeIf { id -> id >= 1 }, dedicationOf(next[DEDICATION_KEY])) }
    }

    private fun songOf(json: JsonObject): CardSong? = CardSong(
        json.text(TITLE_KEY)?.let { clip(shown(it), TEXT_MAX).orEmpty() } ?: return null,
        json.text(ARTIST_KEY)?.let { clip(shown(it), TEXT_MAX) },
        json.text(ALBUM_KEY)?.let { clip(shown(it), TEXT_MAX) },
        json.long(LENGTH_KEY)?.takeIf { it >= 0 } ?: return null,
    )

    private fun reactionsJson(reactions: List<CampReaction>): JsonElement = JsonArray(
        reactions.takeLast(CAMP_REACTIONS_MAX).map { reaction ->
            JsonObject(listOfNotNull(ID_KEY to JsonPrimitive(reaction.id), EMOJI_KEY to JsonPrimitive(reaction.emoji), SERVER_MS_KEY to JsonPrimitive(reaction.at), reaction.self?.let { SELF_KEY to JsonPrimitive(it) }).toMap())
        },
    )

    /** The reactions [json] holds that read, each with its id, one of [CAMP_REACTIONS], [CAMP_HEARTS] or [CAMP_REACTIONS_RETIRED] and its time; a sender that is not one reads as none. */
    private fun reactionsOf(json: JsonElement?): List<CampReaction> = (json as? JsonArray)?.mapNotNull { element ->
        val reaction = element as? JsonObject ?: return@mapNotNull null
        CampReaction(
            reaction.text(ID_KEY)?.takeIf(RANDOM_ID::matches) ?: return@mapNotNull null,
            reaction.text(EMOJI_KEY)?.takeIf { it in CAMP_REACTIONS || it in CAMP_REACTIONS_RETIRED || it in CAMP_HEARTS } ?: return@mapNotNull null,
            reaction.long(SERVER_MS_KEY) ?: return@mapNotNull null,
            reaction.text(SELF_KEY)?.takeIf(Invites.SELF::matches),
        )
    }?.takeLast(CAMP_REACTIONS_MAX).orEmpty()

    /**
     * A friend's [text] as KJB shows it: without control characters, nor the marks that reorder what follows (embeddings,
     * overrides, isolates), so a title or a note never shows as another than the one Play and Ask use.
     */
    private fun shown(text: String): String = text.filterNot { it.isISOControl() || it in REORDERING }

    /** The sizes a message is padded to: most are one song (1 KB); a long playlist takes the largest. */
    private val SIZES: IntArray = intArrayOf(1024, 4 * 1024, 16 * 1024, 48 * 1024)

    /** The one size of a now with a cover: the smallest size for its tags, and the largest cover in base64url beside them. */
    private const val COVER_SIZE: Int = 10 * 1024

    /**
     * The one size of a Camp's state: its song, the next ones and its members, whatever they are. Sealed it is 29 bytes
     * more, within the 8 KiB huddle-server keeps of a `camp` message.
     */
    private const val CAMP_SIZE: Int = 8_000

    /** The one size of an ADD of several songs (ma1): sealed it is 29 bytes more, within the 4 KiB huddle-server keeps of a `signal`. */
    private const val CAMP_ADD_SIZE: Int = 4_000

    /**
     * The one size of a profile with a photo (4.3, av1): sealed it is 29 bytes more, within the 4 KiB huddle-server keeps
     * of a `profile`. One without a photo keeps the smallest size that fits it.
     */
    private const val PROFILE_PHOTO_SIZE: Int = 4_000

    /** A Camp's members besides the host, at most (spec 2.1). */
    const val CAMP_MEMBERS_MAX: Int = 9

    /** A member's asks to invite a friend ([CampSignalType.BRING]) its host acks in one Camp, one a friend, at most (F1). */
    const val CAMP_BRINGS_MAX: Int = 5

    /** A Camp's or a song file's id: 16 random bytes, base64url. */
    internal val RANDOM_ID = Regex("[A-Za-z0-9_-]{22}")

    /** A song file's key or a friend's token for it: 32 random bytes, base64url. */
    private val SECRET = Regex("[A-Za-z0-9_-]{43}")

    /** An audio's hash as ContentHasher.full makes it ("audio:<format>:<sha256>", "bytes:<size>:<sha256>"), or a test's. */
    private val HASH = Regex("[A-Za-z0-9:._-]{1,128}")

    /** A friend request's invite code (F2): base64url, as long as an honest one can be. */
    private val MEET_CODE = Regex("[A-Za-z0-9_-]{100,$MEET_CODE_MAX}")

    /** A wake-up address as Firebase's look (spec 4, the server's own check). */
    private val PUSH = Regex("[A-Za-z0-9_:-]{100,4096}")
    private val EXT = Regex("[A-Za-z0-9]{1,8}")
    private val HOST = Regex("[A-Za-z0-9.-]{1,253}")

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

    /** A now's two times (4.3, ho1): two letters, as every one letter is another key's somewhere. */
    private const val PLAYING_SINCE_KEY = "ps"
    private const val LAST_PLAYED_KEY = "pl"

    /** A now's open Camp (4.3, cj1): two letters as those, and never "c", PlayLog's mark of a Camp song (NOT_CAMP). */
    private const val OPEN_CAMP_KEY = "oc"
    private const val SELF_KEY = "w"
    private const val PUSH_KEY = "u"
    private const val LEVEL_KEY = "g"
    private const val PHOTO_KEY = "ph"
    private const val CAMP_KEY = "q"
    private const val CAMP_ID_KEY = "c"
    private const val SEQ_KEY = "o"
    private const val SERVER_MS_KEY = "r"

    /** A Camp state's start (4.4, ss1): two letters, as every one letter is another key's somewhere. */
    private const val START_KEY = "st"
    private const val STARTED_KEY = "r"
    private const val PLAYING_KEY = "b"
    private const val HASH_KEY = "h"
    private const val FILE_ID_KEY = "g"
    private const val NEXT_KEY = "n"
    private const val CONTROL_KEY = "y"
    private const val TYPE_KEY = "y"
    private const val MEMBERS_ADD_KEY = "d"
    private const val AUTO_SEND_KEY = "u"
    private const val MEMBERS_KEEP_KEY = "k"
    private const val MEMBERS_KEY = "m"
    private const val GETTING_KEY = "o"
    private const val CONTROLS_KEY = "c"
    private const val ENDED_KEY = "z"
    private const val JOIN_KEY = "j"
    private const val REACTIONS_KEY = "x"
    private const val EMOJI_KEY = "e"
    private const val ACTION_KEY = "a"
    private const val NTH_KEY = "n"
    private const val LEAD_KEY = "l"
    private const val SEEK_LEAD_KEY = "ls"
    private const val ENTRY_KEY = "i"
    private const val START_N_KEY = "cn"
    private const val REV_KEY = "rv"
    private const val ANSWER_KEY = "ka"
    private const val TAP_KEY = "t"
    private const val TAP_BEFORE_KEY = "tb"
    private const val FACE_KEY = "fi"
    private const val HEARD_LENGTH_KEY = "dl"

    /** The social keys (4.5): two letters, as every one letter is another key's somewhere. */
    private const val DEDICATION_KEY = "dd"
    private const val CUES_KEY = "xs"
    private const val GONE_KEY = "gn"
    private const val CLOSING_KEY = "cl"
    private const val SUGGEST_ANSWER_KEY = "sa"
    private const val SUGGEST_KEY = "sg"
    private const val BYE_KEY = "by"
    private const val DRINK_KEY = "dk"
    private const val LOST_KEY = "lc"

    /** A member's asks to invite (F1): who, and Friends can invite. */
    private const val WHO_KEY = "wh"
    private const val MEMBERS_INVITE_KEY = "mi"

    /** Who moved the song last (who moved). */
    private const val MOVED_KEY = "mv"

    /** In who moved: the member who asked for the skip the host let go. */
    private const val ASKED_KEY = "q"

    /** A friend request in a Camp (F2): its invite code, and a member who takes them. */
    private const val MEET_CODE_KEY = "iv"
    private const val KEPT_KEY = "kp"
    private const val MEETS_KEY = "mt"
    private const val TO_KEY = "t"
    private const val CODE_KEY = "c"
    private const val GONE_BYE_KEY = "b"
    private const val ANSWERED_KEY = "o"
    private const val ADDED = "added"
    private const val NOT_NOW = "not_now"
    private const val FILE_KEY = "f"
    private const val EXT_KEY = "x"
    private const val HOST_KEY = "o"
    private const val SIZE_KEY = "z"
    private const val PARTS_KEY = "b"
    private const val EXPIRES_KEY = "e"
    private const val SECRET_KEY = "k"
    private const val TOKEN_KEY = "w"
    private const val REQUEST_KEY = "r"
    private const val LYRICS_KEY = "l"
    private const val LRC_KEY = "t"
    private const val MADE_BY_KEY = "y"

    /** What a line's stamp and end add to it as [LrcFormat.render] writes it, at the least: `[mm:ss.SSS]` and `\n`. */
    private const val RENDERED_STAMP_CHARS = 12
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
    private const val REACT = "react"
}

/** [text] trimmed and at most [max] characters, never cutting a character of two halves; null when blank. */
fun clip(text: String?, max: Int): String? {
    val trimmed = text?.trim()?.takeIf(String::isNotEmpty) ?: return null
    if (trimmed.length <= max) return trimmed
    val cut = if (trimmed[max - 1].isHighSurrogate()) max - 1 else max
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
 * The user's answer to "Is this the song?" (Huddle, item 142) for a friend's [song] and the copy of it at [path] here:
 * [yes], their cards play that copy from then on; no, that copy is never offered for it again.
 */
@Serializable
data class CardAnswer(val song: CardSong, val path: String, val yes: Boolean)

/**
 * A [CardMatcher] over [songs] with what KJB keeps beside it: each friend's song saved from its Search on YouTube
 * ([downloads] on Android, with each one's file, the newest first), from the song file they sent once saved ([received], fx8: the
 * saved file is the card's, whatever its tags), or said Yes to in "Is this the song?" ([answers], kept beside it, item
 * 142); saved twice, the newer one, and the friend's own file before a YouTube save, being the song itself; a Yes on a
 * copy still here comes before it. Each keeps only the paths still in [songs] before they merge, so a Yes on a copy since
 * deleted never hides a download still here. A No's copies are never offered for that song again.
 */
fun cardMatcher(songs: List<Song>, downloads: List<Pair<CardSong, String>> = emptyList(), answers: List<CardAnswer> = emptyList(), received: List<IncomingFile> = emptyList()): CardMatcher {
    val paths = songs.mapTo(HashSet()) { it.path }
    return CardMatcher(
        songs,
        downloads.asReversed().filter { (_, path) -> path in paths }.toMap() +
            received.mapNotNull { file -> file.saved?.takeIf(paths::contains)?.let { file.song to it } } +
            answers.asReversed().filter { it.yes }.mapNotNull { answer -> answer.path.takeIf(paths::contains)?.let { answer.song to it } },
        answers.filterNot { it.yes }.groupBy({ it.song }, { it.path }).mapValues { it.value.toSet() },
    )
}

/**
 * One [CardMatcher] for each read of the library, each change to its [links] (the songs saved for friends'
 * songs, from KJB Downloads on Android, and the answers to "Is this the song?"; a download's progress makes none)
 * and each song file a friend sent being saved ([received], Huddle's; one still on its way makes none, fx8),
 * built on [compute], the newest replacing one still building (fx5, item 16; perf audit findings 1 and 2: every sheet and
 * page built its own, 0.1 to 0.3 s at 7,000 songs, and a second once Downloads' list came). Android's HuddleGraph shares it.
 */
@OptIn(ExperimentalCoroutinesApi::class)
fun cardMatchers(
    libraries: Flow<LibraryState>,
    links: Flow<Pair<List<Pair<CardSong, String>>, List<CardAnswer>>>,
    received: Flow<List<IncomingFile>>,
    compute: CoroutineDispatcher = Dispatchers.Default,
    build: (List<Song>, List<Pair<CardSong, String>>, List<CardAnswer>, List<IncomingFile>) -> CardMatcher = ::cardMatcher,
): Flow<CardMatcher> = combine(
    libraries.mapNotNull { (it as? LibraryState.Ready)?.library?.songs }.distinctUntilChanged { old, new -> old === new },
    links.distinctUntilChanged(),
    // Saved only: a name written down as it lands (c5) is no song yet (council).
    received.map { files -> files.filter { it.saved != null && it.stage == FileStage.SAVED } }.distinctUntilChanged { old, new -> old.map { it.song to it.saved } == new.map { it.song to it.saved } },
) { songs, linked, saved -> Triple(songs, linked, saved) }
    .mapLatest { (songs, linked, saved) -> withContext(compute) { build(songs, linked.first, linked.second, saved) } }

/** The ids of [cards] (friends' cards not played yet) that a counted play of the song at [path] played ([cardPaths]). */
fun playedCards(path: String, cards: List<Received>, incoming: Map<String, IncomingFile>, matcher: CardMatcher?): List<String> =
    cards.filter { path in cardPaths(it, incoming, matcher) }.map { it.id }

/**
 * The ids of [cards] that the counted plays of the play [log] played after each card came: those Huddle missed while it did
 * not listen. Only the plays from the oldest card on written after the write [read] (the last pass, [PlayLogStore.writes]),
 * each song once at its latest end, each card looked up once; with the log's last write, the next pass's [read]. Null with no
 * card, or when the log cannot be read.
 */
suspend fun playedCards(log: PlayLogStore, read: Long?, cards: List<Received>, incoming: Map<String, IncomingFile>, matcher: CardMatcher?): Pair<List<String>, Long>? {
    val from = cards.minOfOrNull { it.at } ?: return null
    // The last write before the plays: one written while they are read is read again at the next pass, never missed.
    val last = log.writes() ?: return null
    // A log started over, its writes below [read], is read as at a first pass.
    val plays = (if (read == null || read > last) log.since(from) else log.written(read, from)) ?: return null
    val ends = plays.filter { it.counted }.groupingBy { it.song.path }.fold(Long.MIN_VALUE) { end, play -> maxOf(end, play.startedAt + play.heardMs) }
    return cards.filter { card -> cardPaths(card, incoming, matcher).any { (ends[it] ?: Long.MIN_VALUE) >= card.at } }.map { it.id } to last
}

/**
 * Where a play of [card]'s song is: its song file as it is here (`kjbfile://<fileId>`, a Listen first copy), any copy of
 * that audio here ([incoming]: kept, Always keep, this phone's own copy, or another friend's card of it), or one of its
 * songs as this library has it ([matcher], a sure match only).
 */
private fun cardPaths(card: Received, incoming: Map<String, IncomingFile>, matcher: CardMatcher?): Set<String> = buildSet {
    card.card.file?.let { file ->
        add("${SONG_FILE_SCHEME}://${file.fileId}")
        incoming.values.filter { it.file.hash == file.hash }.forEach { row ->
            add("${SONG_FILE_SCHEME}://${row.fileId}")
            row.saved?.let(::add)
        }
    }
    card.card.songs.forEach { song -> (matcher?.match(song) as? Match.Found)?.let { add(it.song.path) } }
}

/**
 * Friends' songs in this phone's library ([songs]), made off the main thread once per library read and once per change
 * to what KJB keeps beside it: the file saved for each friend's song ([saved], its path) and the copies a No to "Is
 * this the song?" said each one is not ([notIt]); [cardMatcher] builds both. Several composables each hold one.
 */
class CardMatcher(songs: List<Song>, saved: Map<CardSong, String> = emptyMap(), private val notIt: Map<CardSong, Set<String>> = emptyMap()) {
    private val matcher = SongMatcher(songs)

    /**
     * The owner's own music (item 139): the songs in the kjb folder ([songInKjbFolder], where received songs are saved
     * too), asked first, so of several they win (item 105).
     */
    private val kjb = SongMatcher(songs.filter { songInKjbFolder(it.path) })

    /** Each friend's song saved here, with that file when the library has it (items 138, 142, fx8). */
    private val saved: Map<CardSong, Song> = songs.associateBy { it.path }.let { files -> saved.mapNotNull { (song, path) -> files[path]?.let { song to it } }.toMap() }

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
        videos.filter { same(song, it) }.let { fits -> fits.singleOrNull() ?: fits.singleOrNull { songInKjbFolder(it.path) } }?.let { return Match.Found(it) }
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
        .sortedWith(compareBy({ it.first == null }, { !songInKjbFolder(it.second.path) }, { abs(it.second.durationMs - song.durationMs) }))
        .map { it.second }
        .distinct()

    private companion object {
        /** How much longer or shorter a video may be than the song: its intro and outro, at most a minute and a half. */
        const val VIDEO_LENGTH_MS: Long = 90_000

        /** A remaster said at the end of a title with no brackets or dash: "Remaster", "2015 Remastered", "Remastered 2015". */
        val BARE_REMASTER = Regex("""\s+(?:\p{Nd}{4}\s+)?(?:digital(?:ly)?\s+)?remaster(?:ed)?(?:\s+(?:\p{Nd}{4}|version|edition))*$""", RegexOption.IGNORE_CASE)

        /** A remaster or an edition, in brackets or after a dash: "(2015 Remaster)", "- Deluxe Edition", "[Expanded Edition]". */
        val EDITION = Regex("""\s*[(\[][^()\[\]]*\b(?:remaster(?:ed)?|deluxe|edition)\b[^()\[\]]*[)\]]|\s+[-–—]\s+[^-–—]*\b(?:remaster(?:ed)?|deluxe|edition)\b[^-–—]*$""", RegexOption.IGNORE_CASE)

        /** A live recording, said in brackets or after a dash ("(Live)", "- Live at Harbour Hall"): only another live one is it. */
        val LIVE = Regex("""[(\[][^()\[\]]*\b(?:live|unplugged)\b[^()\[\]]*[)\]]|[\s\p{Z}][-–—][\s\p{Z}].*\b(?:live|unplugged)\b""", RegexOption.IGNORE_CASE)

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
                key(TrackNames.withoutVersionTags(name).cutMatches(BARE_REMASTER)).takeIf(String::isNotEmpty)
                    ?.let { TrackNames.cleanArtist(by)?.let(::key)?.takeIf(String::isNotEmpty) to it + if (LIVE.containsMatchIn(regexText(name))) LIVE_KEY else "" }
            }
        }

        /**
         * A title or an album as [same] compares it: without what videos add ([TrackNames.cleanTitle]), a remaster or an
         * edition ([EDITION], [BARE_REMASTER]) and feat.; a live one says so, so it is only another live one. Null when
         * nothing is left of it.
         */
        fun edition(title: String): String? =
            key(TrackNames.cleanTitle(title).cutMatches(EDITION).cutMatches(BARE_REMASTER)).takeIf(String::isNotEmpty)?.plus(if (LIVE.containsMatchIn(regexText(title))) LIVE_KEY else "")

        fun key(text: String): String = TrackNames.normalize(TrackNames.withoutFeat(text))

        /** Kept on a live title's key: no title's key holds a "|". */
        const val LIVE_KEY: String = "|live"
    }
}
