@file:OptIn(ExperimentalObjCRefinement::class)

package app.lyrify.ui

// Huddle's state and helpers the screens share (lyrify-bench handoff/ios/u-plan.md, U2d0).

import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.combinedClickable
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.State
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.produceState
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.clearAndSetSemantics
import androidx.compose.ui.semantics.selected
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.compose.LocalLifecycleOwner
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import androidx.lifecycle.repeatOnLifecycle
import app.lyrify.huddle.Card
import app.lyrify.huddle.CardKind
import app.lyrify.huddle.CardMatcher
import app.lyrify.huddle.CardSong
import app.lyrify.huddle.CampView
import app.lyrify.huddle.FileSeal
import app.lyrify.huddle.FileStage
import app.lyrify.huddle.Friend
import app.lyrify.huddle.FriendPlay
import app.lyrify.huddle.Huddle
import app.lyrify.huddle.HuddleState
import app.lyrify.huddle.IncomingFile
import app.lyrify.huddle.Match
import app.lyrify.huddle.Messages
import app.lyrify.huddle.NowCover
import app.lyrify.huddle.NowState
import app.lyrify.huddle.SONG_FILE_SCHEME
import app.lyrify.huddle.SongFilesPort
import app.lyrify.huddle.Want
import app.lyrify.huddle.campPlace
import app.lyrify.huddle.pausedAt
import app.lyrify.huddle.playsAt
import app.lyrify.library.FolderSource
import app.lyrify.library.Song
import app.lyrify.newCollator
import app.lyrify.sharedui.Res
import app.lyrify.sharedui.huddle_copy_asked
import app.lyrify.sharedui.huddle_copy_missing
import app.lyrify.sharedui.huddle_copy_not_here
import app.lyrify.sharedui.huddle_download
import app.lyrify.sharedui.huddle_file_ask_again
import app.lyrify.sharedui.huddle_file_asked
import app.lyrify.sharedui.huddle_file_cannot_play
import app.lyrify.sharedui.huddle_file_expired
import app.lyrify.sharedui.huddle_file_failed
import app.lyrify.sharedui.huddle_file_getting
import app.lyrify.sharedui.huddle_file_held
import app.lyrify.sharedui.huddle_file_never_plays
import app.lyrify.sharedui.huddle_file_no_room
import app.lyrify.sharedui.huddle_file_other_copy
import app.lyrify.sharedui.huddle_file_saved
import app.lyrify.sharedui.huddle_file_waiting
import app.lyrify.sharedui.huddle_file_wifi
import app.lyrify.sharedui.huddle_found
import app.lyrify.sharedui.huddle_get_asked
import app.lyrify.sharedui.huddle_get_copy
import app.lyrify.sharedui.huddle_get_failed
import app.lyrify.sharedui.huddle_get_getting
import app.lyrify.sharedui.huddle_get_it
import app.lyrify.sharedui.huddle_get_no_room
import app.lyrify.sharedui.huddle_get_not_now
import app.lyrify.sharedui.huddle_get_old
import app.lyrify.sharedui.huddle_get_percent
import app.lyrify.sharedui.huddle_listen_gone
import app.lyrify.sharedui.huddle_listen_left
import app.lyrify.sharedui.huddle_listen_stays
import app.lyrify.sharedui.huddle_no_answer
import app.lyrify.sharedui.huddle_play
import app.lyrify.sharedui.huddle_song_by
import app.lyrify.sharedui.lib_select
import app.lyrify.sharedui.lib_source_album
import app.lyrify.sharedui.lib_source_playlist
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import kotlin.experimental.ExperimentalObjCRefinement
import kotlin.native.HiddenFromObjC
import kotlin.time.Clock
import org.jetbrains.compose.resources.getString
import org.jetbrains.compose.resources.pluralStringResource
import org.jetbrains.compose.resources.stringResource

/** Friends as Send to a friend lists them: the one you sent to last first, then the others by the name you see. */
fun sendOrder(friends: List<Friend>): List<Friend> {
    val collator = Comparator(newCollator()::compare)
    return friends.sortedWith(compareByDescending<Friend> { it.lastSentAt ?: Long.MIN_VALUE }.thenBy(collator) { it.shownName })
}

/**
 * Whether a song sent to [friend] goes without its file though one was to go ([sendsFile]: Send the song file too on, for
 * one song not too big, of a format that goes): a friend on a KJB before 4.2 takes none (fx8, the trace's addendum), which Send to a friend says.
 */
fun withoutFile(friend: Friend, sendsFile: Boolean): Boolean = sendsFile && friend.level < Messages.FILE_LEVEL

/**
 * A friend on the Huddle page, by the name you see: the song they play or paused (as if begun when it would have, so
 * the bar under it finds their place), else their latest play; whether it plays now, or is paused; and that song's [cover]
 * while it plays or is paused, when their KJB sent one.
 */
data class FriendNow(val friend: Friend, val play: FriendPlay?, val playing: Boolean, val paused: Boolean = false, val cover: NowCover? = null)

/**
 * Every friend as [FriendNow], the one place every screen reads what friends play: the friends row, the page, their
 * song's sheet, the player, the Now bar and the bar's dot. Playing only while their newest now ([HuddleState.live]) says
 * so ([playsAt]); paused for 10 minutes after the pause ([pausedAt]); stopped, or past those, as their latest play. Those
 * playing first, the song begun last first, then everyone else, paused or not, by their latest play, the newest first
 * (user 2026-11-23), then those who never shared one, by name. A friend listening in this phone's [camp] (its host, or a
 * member the Camp's state lists as listening, as Who's in the Camp shows them) plays the Camp's song with it, even without
 * a now of it (cj1: a KJB 4.2 member's player plays a file the host sent, which its now never told), or is paused with it
 * while it is paused for everyone. The Camp's place goes by the server's clock ([serverNow]), the bar by the phone's.
 */
fun friendsNow(state: HuddleState, now: Long, camp: CampView = CampView(), serverNow: Long = now): List<FriendNow> {
    val collator = Comparator(newCollator()::compare)
    val latest = state.plays.groupBy { it.friend }.mapValues { (_, plays) -> plays.maxBy { it.at } }
    val place = camp.state?.let { campPlace(it, serverNow) }
    val listening = if (place == null) emptySet() else campFaces(camp, state).filterNot { it.you || it.away }.mapTo(HashSet()) { it.key }.intersect(campMemberIds(camp, state))
    return state.friends.map { friend ->
        val live = state.live[friend.id]
        val playing = live != null && playsAt(live, now)
        val paused = live != null && pausedAt(live, now)
        val camped = place?.takeIf { !playing && friend.id in listening }
        FriendNow(
            friend,
            camped?.let { FriendPlay(friend.id, now - it.positionMs, it.song) } ?: if (live != null && (playing || paused)) FriendPlay(friend.id, live.at - live.positionMs, live.song, live.favourite) else latest[friend.id],
            playing || camped != null && camp.state?.playing == true,
            if (camped == null) paused else camp.state?.playing == false,
            live?.cover?.takeIf { camped == null && (playing || paused) },
        )
    }.sortedWith(
        compareByDescending<FriendNow> { it.playing }.thenByDescending { it.play?.at ?: Long.MIN_VALUE }.thenBy(collator) { it.friend.shownName },
    )
}

/**
 * [friends] as the friends row and the Huddle page's Listening now put them, the one order both share (ho1, the owner's):
 * those playing first, whoever began playing first first ([HuddleState.playingSince], so a new song moves nobody), then
 * the others, whoever stopped last first ([Friend.lastPlayed]; nothing told nor seen, their latest play's start), then
 * those never seen playing; ties A to Z by the name you see, then by id. A face or card moves only when someone starts or
 * stops playing (hv2: none moves as nows come).
 */
fun faceOrder(state: HuddleState, friends: List<FriendNow>): List<FriendNow> {
    val latestPlay = state.plays.groupBy { it.friend }.mapValues { (_, plays) -> plays.maxOf { it.at } }
    return friends.sortedWith(
        compareByDescending<FriendNow> { it.playing }
            .thenBy { if (it.playing) state.playingSince[it.friend.id] ?: Long.MAX_VALUE else 0L }
            .thenByDescending { if (it.playing) 0L else it.friend.lastPlayed ?: latestPlay[it.friend.id] ?: Long.MIN_VALUE }
            .thenBy(Comparator(newCollator()::compare)) { it.friend.shownName }
            .thenBy { it.friend.id },
    )
}

/**
 * Where the friend is in [play] at [now], for the bar under their song: from when it began; never in its last
 * [PLAY_ALONG_END_MS], and at the top for a song whose length is not known.
 */
fun playAlongMs(play: FriendPlay, now: Long): Long {
    val length = play.song.durationMs
    if (length <= 0) return 0
    return (now - play.at).coerceIn(0, (length - PLAY_ALONG_END_MS).coerceAtLeast(0))
}

/** The bar never shows a friend in a song's last 10 s. */
@HiddenFromObjC
const val PLAY_ALONG_END_MS: Long = 10_000

/** What a friend's song's sheet offers for it, as this library has it ([peekOffer]). */
sealed interface PeekOffer {
    /** Not matched yet (the library is being read): neither Play nor Ask. */
    data object Waiting : PeekOffer

    /** Yours: Play. */
    data class Play(val song: Song) : PeekOffer

    /** Only a loose match ([Match.Maybe]): "Is this the song?" first. */
    data class Ask(val song: Song) : PeekOffer

    /** Not here, or not the one: Get <name>'s copy ([CopyState]). */
    data object Missing : PeekOffer
}

/** What a friend's song's sheet offers for its [match] here (null: not matched yet), after [said] to "Is this the song?". */
fun peekOffer(match: Match?, said: Boolean?): PeekOffer = when (match) {
    null -> PeekOffer.Waiting
    is Match.Found -> PeekOffer.Play(match.song)
    is Match.Maybe -> when (said) {
        null -> PeekOffer.Ask(match.song)
        true -> PeekOffer.Play(match.song)
        false -> PeekOffer.Missing
    }
    Match.Missing -> PeekOffer.Missing
}

/** A song saved in a format this phone can't play (on the iPhone, any [FolderSource] does not list): its library never lists it. */
private val IncomingFile.savedInVain: Boolean get() = stage == FileStage.SAVED && saved?.let { FolderSource.notPlayable(it) } == true

/** One this phone can't play ([UiGraph.plays]): [savedInVain], or its file neither here nor on its way, so nothing gets it. */
internal fun IncomingFile.cannotPlay(plays: (String) -> Boolean): Boolean = savedInVain || stage !in setOf(FileStage.WAITING, FileStage.RECEIVING, FileStage.SAVED) && !plays(file.ext)

/** The stage a chip and a note count it by: one that [cannotPlay] is not to be had, as one that failed. */
fun IncomingFile.shown(plays: (String) -> Boolean): FileStage = if (cannotPlay(plays)) FileStage.FAILED else stage

/** Whether a chip reads it as any song you have: its audio was here already ([IncomingFile.had]), and not [savedInVain]. */
val IncomingFile.hadHere: Boolean get() = had && !savedInVain

/** Where "Get <name>'s copy" stands for a friend's song you do not have (item 140), as [copyState] reads it. */
sealed interface CopyState {
    /** Get <name>'s copy: their phone answers. */
    data object Offer : CopyState

    /** Asked, and their phone has not answered yet. */
    data object Asked : CopyState

    /** Not on their phone either, or their copy can't go. */
    data object NotHere : CopyState

    /** Their Not now, with Song requests from friends on Ask me on their phone (fx13). */
    data object Declined : CopyState

    /** Their copy: on its way, saved, or not to be had ([IncomingFile.stage]). */
    data class File(val file: IncomingFile) : CopyState

    /**
     * Whether Get <name>'s copy is offered: never asked, or their copy failed, found no room or expired, and
     * this phone can play it ([UiGraph.plays]). Not while an ask waits for their answer, which comes back now, Not now too
     * (fx13).
     */
    fun offered(plays: (String) -> Boolean): Boolean = this == Offer || (this is File && file.stage in setOf(FileStage.FAILED, FileStage.NO_ROOM, FileStage.EXPIRED) && !file.cannotPlay(plays))
}

/**
 * Where "Get <name>'s copy" stands for [friend]'s [song]: the newer of their copy of it ([incoming], from a card or
 * asked for) and the last ask ([wants]), else Get <name>'s copy. Null for a friend on a KJB before 4.2 ([Friend.level]),
 * whose phone cannot answer: they need KJB 4.2 (fx13).
 */
fun copyState(friend: Friend, song: CardSong, wants: List<Want>, incoming: Collection<IncomingFile>): CopyState? {
    if (friend.level < Messages.FILE_LEVEL) return null
    val want = wants.lastOrNull { it.friendId == friend.id && it.song == song }
    val file = incoming.filter { it.friendId == friend.id && it.song == song }.maxByOrNull { it.at }
    return when {
        want != null && (file == null || want.at > file.at) -> when {
            want.notHere -> CopyState.NotHere
            want.notNow -> CopyState.Declined
            else -> CopyState.Asked
        }
        file != null -> CopyState.File(file)
        else -> CopyState.Offer
    }
}

/**
 * How much of a card you have: all of it, some of an album's or playlist's songs, maybe (a loose match), or none; or, for a
 * song not here, its own file on its way, saved, left on the server to download or asked about (u6) ([COMING]), or one that
 * cannot come ([LOST]).
 */
enum class Have { ALL, SOME, MAYBE, NONE, COMING, LOST }

/**
 * How much of a card you have: a song by its [match], else by its own [file]'s stage (spec 3.3, fx8) while there is one;
 * an album or a playlist by its songs found, [some] (found to all).
 */
fun haveOf(match: Match?, some: Pair<Int, Int>?, file: FileStage? = null): Have = when {
    some != null -> when (some.first) {
        0 -> Have.NONE
        some.second -> Have.ALL
        else -> Have.SOME
    }
    match is Match.Found -> Have.ALL
    match is Match.Maybe -> Have.MAYBE
    file in setOf(FileStage.WAITING, FileStage.RECEIVING, FileStage.SAVED, FileStage.HELD, FileStage.OTHER_COPY) -> Have.COMING
    file != null -> Have.LOST
    else -> Have.NONE
}

/** How often the times and "Playing now" are worked out again; what friends play comes as it changes. */
private const val TICK_MS: Long = Huddle.FAST_MS

/** The rows read so far (null until the first page is read), and whether a read failed: [rows] stay as they were. */
class Pages<T>(val rows: List<T>?, val failed: Boolean = false)

/**
 * Whether the friend [id] is gone, so what is open of theirs closes or says so: no friend any more, nor a past one where
 * those do too ([past]). Never while huddle.json can't be read ([HuddleState.standIn]): it waits, not drawn, till they are
 * read, on Android when the screen starts again.
 */
internal fun HuddleState.gone(id: String, past: Boolean = true): Boolean =
    !standIn && friends.none { it.id == id } && !(past && this.past.any { it.id == id })

// In the composition

/** The app's [Huddle] ([UiGraph.huddle]). */
@Composable
fun rememberHuddle(): Huddle {
    val graph = LocalUiGraph.current
    return remember(graph) { graph.huddle }
}

/** What Huddle keeps, as it changes; null until it is read. */
@Composable
fun rememberHuddleState(): HuddleState? = rememberHuddle().state.collectAsStateWithLifecycle(initialValue = null).value

/** "Paper Lantern by Kit Calloway", or the title alone without an artist. */
@Composable
fun songBy(song: CardSong): String = song.artist?.let { stringResource(Res.string.huddle_song_by, song.title, it) } ?: song.title

/** What a card is, in a line: the song and its artist, or "Album · <name>", "Playlist · <name>". */
@Composable
fun cardLine(card: Card): String = when (card.kind) {
    CardKind.SONG -> card.songs.first().let { song -> listOfNotNull(song.title, song.artist).joinToString(" · ") }
    CardKind.ALBUM -> stringResource(Res.string.lib_source_album, card.name ?: card.songs.first().album.orEmpty())
    CardKind.PLAYLIST -> stringResource(Res.string.lib_source_playlist, card.name.orEmpty())
}

/** "2 hours ago", from [now]. */
fun ago(at: Long, now: Long): String = relativeTime(at, now, MINUTE_MS)

/**
 * When a card came: its time today ("9:12"), else its day ("Yesterday", "Monday") from [now]. Today is the phone's own
 * clock at the call ([isToday]), not [now], as DateUtils.isToday was.
 */
fun whenSent(at: Long, now: Long): String = if (isToday(at)) clockTime(at) else relativeTime(at, now, DAY_MS)

/**
 * The wall clock, worked out again every [everyMs]; read only where it shows, so only that redraws. It stops while its
 * layer is hidden (a kept dock root that is not showing) or the app is stopped, and catches up as it comes back.
 */
@Composable
fun rememberNow(everyMs: Long = TICK_MS): State<Long> {
    val shown = LocalLayerHeaded.current
    val lifecycle = LocalLifecycleOwner.current.lifecycle
    return produceState(Clock.System.now().toEpochMilliseconds(), everyMs, shown, lifecycle) {
        lifecycle.repeatOnLifecycle(Lifecycle.State.STARTED) {
            while (shown) {
                value = Clock.System.now().toEpochMilliseconds()
                delay(everyMs)
            }
        }
    }
}

/**
 * This library's matcher for friends' songs ([CardMatcher.match]): the app's one ([UiGraph.cardMatcher], fx5), made off
 * the main thread once per library read and once per change to the songs saved for friends' songs or the answers to "Is
 * this the song?"; null only until the first is made. Every card, row and sheet that matches keys on it, so it looks
 * again as soon as any changes.
 */
@Composable
fun rememberCardMatcher(): CardMatcher? {
    val graph = LocalUiGraph.current
    return remember(graph) { graph.cardMatcher }.collectAsStateWithLifecycle().value
}

/** Whether the days of the Listen first copy [file] show: not once it is to be kept, nor while a queue holds it ([SongFilesPort.queued]). */
@Composable
internal fun goes(file: IncomingFile): Boolean {
    val queued by LocalUiGraph.current.songFiles.queued.collectAsStateWithLifecycle()
    return !file.yes && "$SONG_FILE_SCHEME://${file.fileId}" !in queued.orEmpty()
}

/**
 * What a friend's song you do not have says of their copy ([copy], item 140; their [name]): how to get it, asked, not on
 * their phone, or where their file is (waiting for Wi-Fi with [wifiOnly] on). A Listen first copy says the days it has left,
 * then that it went; one that stays for now ([goes]) says no days.
 */
@Composable
fun copyWords(copy: CopyState, name: String, wifiOnly: Boolean): String = when (copy) {
    CopyState.Offer -> stringResource(Res.string.huddle_copy_missing, name)
    CopyState.Asked -> stringResource(Res.string.huddle_copy_asked, name)
    CopyState.NotHere -> stringResource(Res.string.huddle_copy_not_here, name)
    CopyState.Declined -> stringResource(Res.string.huddle_get_not_now, name)
    // One this phone can't play says so first.
    is CopyState.File -> if (copy.file.cannotPlay(LocalUiGraph.current::plays)) stringResource(if (copy.file.savedInVain) Res.string.huddle_file_cannot_play else Res.string.huddle_file_never_plays) else when (copy.file.stage) {
        FileStage.WAITING -> stringResource(if (wifiOnly) Res.string.huddle_file_wifi else Res.string.huddle_file_waiting)
        FileStage.RECEIVING -> stringResource(Res.string.huddle_file_getting, plainNumber(copy.file.got * 100L / FileSeal.records(copy.file.file.size).coerceAtLeast(1)))
        FileStage.SAVED -> if (copy.file.listen) {
            if (goes(copy.file)) LocalUiGraph.current.songFiles.daysLeft(copy.file).let { days -> pluralStringResource(Res.plurals.huddle_listen_left, days, plainNumber(days.toLong())) } else stringResource(Res.string.huddle_listen_stays)
        } else {
            // The same audio here already (u6): nothing was saved, and it is in your library as any song you have.
            stringResource(if (copy.file.had) Res.string.huddle_found else Res.string.huddle_file_saved)
        }
        FileStage.OTHER_COPY -> stringResource(Res.string.huddle_file_other_copy)
        // Gone after 7 days only once it came: one the server let go before it came is expired as any.
        FileStage.EXPIRED -> stringResource(if (copy.file.listen && copy.file.got >= FileSeal.records(copy.file.file.size)) Res.string.huddle_listen_gone else Res.string.huddle_file_expired)
        FileStage.FAILED -> stringResource(Res.string.huddle_file_failed)
        FileStage.NO_ROOM -> stringResource(Res.string.huddle_file_no_room)
        // Left on the server till its end (fx13): the days left, or expired once past it, before KJB starts again says so.
        FileStage.HELD -> ((copy.file.file.expiresAt - Clock.System.now().toEpochMilliseconds() + DAY_MS - 1) / DAY_MS).toInt().let { days ->
            if (days < 1) stringResource(Res.string.huddle_file_expired) else pluralStringResource(Res.plurals.huddle_file_held, days, plainNumber(days.toLong()))
        }
    }
}

/**
 * A friend's song's one main button (fx13), on their sheet, the card they sent and their card on the Huddle page: Play
 * for a song you have ([offer]); for one you lack, where their copy stands ([copy], [copyState]): Get <name>'s copy, each
 * step of getting it (Asked, Getting the song, saved), their Not now, why it cannot come with Try again, Download for a
 * file left on the server, or that this phone can't play it, with no tap ([cannotPlay]); a friend on a KJB before 4.2
 * ([copy] null) needs it to send songs. Not matched yet: a blank of its size, so nothing moves once it is (fx5, item 16).
 * A loose match asks "Is this the song?" in its own place. Nothing for one you lack without [UiFeatures.songFiles].
 * [compact]: the Huddle page's card.
 */
@Composable
fun FriendSongButton(friend: Friend, song: CardSong, offer: PeekOffer, copy: CopyState?, modifier: Modifier = Modifier, compact: Boolean = false, onPlay: (Song) -> Unit) {
    val graph = LocalUiGraph.current
    val toasts = LocalToasts.current
    val scope = rememberCoroutineScope()
    val files = remember(graph) { graph.songFiles }
    // Its file waits for Wi-Fi only off Wi-Fi (council).
    val wifiOnly = rememberSettings().huddle.wifiOnly && !remember(graph) { graph.unmetered }.collectAsState().value
    val name = friend.shownName
    when (offer) {
        PeekOffer.Waiting -> {
            if (graph.features.player) Box(modifier.fillMaxWidth().height(if (compact) 40.dp else 52.dp))
            return
        }
        is PeekOffer.Ask -> return
        is PeekOffer.Play -> if (!graph.features.player) return
        PeekOffer.Missing -> if (!graph.features.songFiles) return
    }
    // Their phone sends its copy (item 140): at first, and again after one that failed or found no room.
    // Asked for, it is done even if the sheet closes meanwhile, as Remove is; a second tap while it asks is not a second ask (u6).
    var getting by remember { mutableStateOf(false) }
    val get: () -> Unit = {
        if (!getting) {
            getting = true
            scope.launch {
                withContext(NonCancellable) { if (!files.getCopy(friend.id, song)) toasts.say(Res.string.huddle_no_answer) }
                getting = false
            }
        }
    }
    // What it says, and what a tap does: nothing while it waits on them, or on the file.
    val (words, act) = when {
        offer is PeekOffer.Play -> stringResource(Res.string.huddle_play) to { onPlay(offer.song) }
        copy == null -> stringResource(Res.string.huddle_get_old, name) to null
        copy == CopyState.Offer -> stringResource(Res.string.huddle_get_copy, name) to get
        copy == CopyState.Asked -> stringResource(Res.string.huddle_get_asked, name) to null
        copy == CopyState.Declined -> stringResource(Res.string.huddle_get_not_now, name) to null
        copy == CopyState.NotHere -> stringResource(Res.string.huddle_copy_not_here, name) to null
        // Not asked for: the same file would come.
        copy is CopyState.File && copy.file.cannotPlay(graph::plays) -> copyWords(copy, name, wifiOnly) to null
        else -> {
            val file = (copy as CopyState.File).file
            when (file.stage) {
                FileStage.WAITING -> stringResource(if (wifiOnly) Res.string.huddle_file_wifi else Res.string.huddle_get_getting) to null
                FileStage.RECEIVING -> stringResource(Res.string.huddle_get_percent, plainNumber(file.got * 100L / FileSeal.records(file.file.size).coerceAtLeast(1))) to null
                // A Listen first copy plays from here. Its audio here once (u6), or saved and its file deleted since: their copy, asked for anew (council). A file still
                // on the disk the library has not listed yet is being added.
                FileStage.SAVED -> when {
                    file.listen -> stringResource(Res.string.huddle_play) to { files.listen(file)?.let(onPlay) }
                    file.had || produceState(false, file.saved) { value = file.saved?.let { !files.onDisk(it) } == true }.value -> stringResource(Res.string.huddle_get_copy, name) to get
                    else -> stringResource(Res.string.huddle_file_saved) to null
                }
                FileStage.HELD -> stringResource(Res.string.huddle_download) to { scope.launch { withContext(NonCancellable) { files.download(file.fileId) } } }
                // Another version here (u6): theirs too, as Download fetches one left on the server.
                FileStage.OTHER_COPY -> stringResource(Res.string.huddle_get_it) to { scope.launch { withContext(NonCancellable) { files.download(file.fileId) } } }
                FileStage.FAILED -> stringResource(Res.string.huddle_get_failed) to get
                FileStage.NO_ROOM -> stringResource(Res.string.huddle_get_no_room) to get
                // Expired before it came (item 110): Ask <name> to send it again, which wakes their phone.
                FileStage.EXPIRED -> stringResource(Res.string.huddle_file_ask_again, name) to {
                    scope.launch { withContext(NonCancellable) { if (files.askAgain(file.fileId)) toasts.show(getString(Res.string.huddle_file_asked, name)) else toasts.say(Res.string.huddle_no_answer) } }
                }
            }
        }
    }
    LyrifyButton(
        words,
        onClick = { act?.invoke() },
        modifier = modifier.fillMaxWidth(),
        icon = if (offer is PeekOffer.Play || (copy as? CopyState.File)?.file?.let { it.listen && it.stage == FileStage.SAVED } == true) glyph(Glyph.PLAY_ARROW_FILL) else glyph(Glyph.DOWNLOAD).takeIf { act != null },
        enabled = act != null,
        compact = compact,
    )
}

@Composable
fun Modifier.cardPicking(onHold: (() -> Unit)?, onPick: (() -> Unit)?, picked: Boolean, onOpen: () -> Unit): Modifier {
    val hold = stringResource(Res.string.lib_select)
    val tap = combinedClickable(role = if (onPick == null) Role.Button else null, onLongClickLabel = if (onHold != null) hold else null, onLongClick = onHold, onClick = onPick ?: onOpen)
    return if (onPick == null) tap else tap.semantics { selected = picked }
}

/** Unseen by TalkBack: the card says whether it is picked. */
@Composable
fun PickMark(pick: Int?) {
    val brand = LocalBrandColors.current
    Box(Modifier.size(48.dp).clearAndSetSemantics {}, contentAlignment = Alignment.Center) {
        if (pick == null) {
            Box(Modifier.size(28.dp).border(2.dp, MaterialTheme.colorScheme.outline, CircleShape))
        } else {
            Box(Modifier.heightIn(min = 28.dp).widthIn(min = 28.dp).background(brand.highlight, CircleShape).padding(horizontal = 6.dp), contentAlignment = Alignment.Center) {
                Text(formatCount(pick), style = MaterialTheme.typography.labelLarge.copy(fontWeight = FontWeight.Bold).tabular(), color = brand.onHighlight, maxLines = 1)
            }
        }
    }
}
