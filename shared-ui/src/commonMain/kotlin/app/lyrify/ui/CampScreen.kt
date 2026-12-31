@file:OptIn(ExperimentalObjCRefinement::class)

package app.lyrify.ui

import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.FlowRowScope
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.gestures.awaitEachGesture
import androidx.compose.foundation.gestures.awaitFirstDown
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.offset
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.Icon
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.material3.minimumInteractiveComponentSize
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.produceState
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.runtime.snapshotFlow
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.drawBehind
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.lerp
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.clearAndSetSemantics
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.heading
import androidx.compose.ui.semantics.LiveRegionMode
import androidx.compose.ui.semantics.liveRegion
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.layout.SubcomposeLayout
import androidx.compose.ui.unit.Constraints
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.semantics.testTag
import androidx.compose.ui.unit.dp
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.compose.LifecycleStartEffect
import androidx.lifecycle.compose.LocalLifecycleOwner
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import androidx.lifecycle.lifecycleScope
import app.lyrify.huddle.Camp
import app.lyrify.huddle.CampAction
import app.lyrify.huddle.CampLog
import app.lyrify.huddle.CampJoin
import app.lyrify.huddle.CampMoment
import app.lyrify.huddle.CampInvite
import app.lyrify.huddle.CampPhase
import app.lyrify.huddle.CampSaid
import app.lyrify.huddle.CampSong
import app.lyrify.huddle.CampView
import app.lyrify.huddle.CardSong
import app.lyrify.huddle.FileSeal
import app.lyrify.huddle.FileStage
import app.lyrify.huddle.Friend
import app.lyrify.huddle.HuddlePhotos
import app.lyrify.huddle.HuddleState
import app.lyrify.huddle.INVITE_SHOWN_MS
import app.lyrify.huddle.IncomingFile
import app.lyrify.huddle.Message
import app.lyrify.huddle.Match
import app.lyrify.huddle.Messages
import app.lyrify.huddle.StepOut
import app.lyrify.huddle.Timeline
import app.lyrify.huddle.campControls
import app.lyrify.huddle.campJoins
import app.lyrify.huddle.campPlace
import app.lyrify.huddle.campSocial
import app.lyrify.huddle.clip
import app.lyrify.huddle.rebased
import app.lyrify.library.SongRef
import app.lyrify.player.PlayNextTo
import app.lyrify.player.PlayerUi
import app.lyrify.player.QueueSource
import app.lyrify.player.SourceKind
import app.lyrify.player.campSeek
import app.lyrify.player.playNextTo
import app.lyrify.settings.DockTab
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.launch
import androidx.compose.animation.core.Animatable
import androidx.compose.animation.core.LinearEasing
import androidx.compose.animation.core.tween
import androidx.compose.animation.core.FastOutSlowInEasing
import androidx.compose.animation.core.infiniteRepeatable
import androidx.compose.animation.core.keyframes
import androidx.compose.foundation.Image
import androidx.compose.ui.graphics.TransformOrigin
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.runtime.key
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.runtime.mutableStateListOf
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.semantics.role
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.ui.unit.IntOffset
import app.lyrify.huddle.CampReaction
import kotlin.math.sin
import androidx.compose.animation.core.AnimationVector1D
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.border
import androidx.compose.foundation.shape.GenericShape
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.ui.graphics.drawscope.withTransform
import androidx.compose.ui.layout.Layout
import androidx.compose.ui.layout.LayoutCoordinates
import androidx.compose.ui.layout.layout
import androidx.compose.ui.layout.onGloballyPositioned
import androidx.compose.ui.platform.LocalLayoutDirection
import androidx.compose.ui.text.TextMeasurer
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.drawText
import androidx.compose.ui.text.rememberTextMeasurer
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.LayoutDirection
import androidx.compose.ui.zIndex
import app.lyrify.huddle.SONG_FILE_SCHEME
import app.lyrify.sharedui.Res
import app.lyrify.sharedui.camp_add_song
import app.lyrify.sharedui.camp_added_by
import app.lyrify.sharedui.camp_added_by_you
import app.lyrify.sharedui.camp_added_said
import app.lyrify.sharedui.camp_added_said_more
import app.lyrify.sharedui.camp_away
import app.lyrify.sharedui.camp_back
import app.lyrify.sharedui.camp_back_said
import app.lyrify.sharedui.camp_bring_asked
import app.lyrify.sharedui.camp_brought
import app.lyrify.sharedui.camp_card_text
import app.lyrify.sharedui.camp_celebrate
import app.lyrify.sharedui.camp_celebrate_with
import app.lyrify.sharedui.camp_celebrate_you
import app.lyrify.sharedui.camp_celebrates
import app.lyrify.sharedui.camp_cue_again
import app.lyrify.sharedui.camp_cue_damn
import app.lyrify.sharedui.camp_cue_fuck
import app.lyrify.sharedui.camp_cue_fyeah
import app.lyrify.sharedui.camp_cue_hello
import app.lyrify.sharedui.camp_cue_hellyeah
import app.lyrify.sharedui.camp_cue_holy
import app.lyrify.sharedui.camp_cue_noway
import app.lyrify.sharedui.camp_cue_riff
import app.lyrify.sharedui.camp_cue_shit
import app.lyrify.sharedui.camp_cue_skip
import app.lyrify.sharedui.camp_cue_solo
import app.lyrify.sharedui.camp_cue_up
import app.lyrify.sharedui.camp_cue_wait
import app.lyrify.sharedui.camp_cue_who
import app.lyrify.sharedui.camp_cue_whoa
import app.lyrify.sharedui.camp_dedicated
import app.lyrify.sharedui.camp_dedicates_you
import app.lyrify.sharedui.camp_dedication_note
import app.lyrify.sharedui.camp_drink_said
import app.lyrify.sharedui.camp_end
import app.lyrify.sharedui.camp_ended_by
import app.lyrify.sharedui.camp_ended_card
import app.lyrify.sharedui.camp_ended_empty
import app.lyrify.sharedui.camp_ended_recap
import app.lyrify.sharedui.camp_face
import app.lyrify.sharedui.camp_filling
import app.lyrify.sharedui.camp_found
import app.lyrify.sharedui.camp_getting
import app.lyrify.sharedui.camp_host
import app.lyrify.sharedui.camp_host_controls
import app.lyrify.sharedui.camp_host_newer
import app.lyrify.sharedui.camp_host_old
import app.lyrify.sharedui.camp_host_old_social
import app.lyrify.sharedui.camp_hosting
import app.lyrify.sharedui.camp_hosting_you
import app.lyrify.sharedui.camp_join
import app.lyrify.sharedui.camp_joined
import app.lyrify.sharedui.camp_keep
import app.lyrify.sharedui.camp_leave
import app.lyrify.sharedui.camp_left
import app.lyrify.sharedui.camp_left_bye
import app.lyrify.sharedui.camp_left_card
import app.lyrify.sharedui.camp_left_said
import app.lyrify.sharedui.camp_lost_said
import app.lyrify.sharedui.camp_members_see
import app.lyrify.sharedui.camp_mic_bye
import app.lyrify.sharedui.camp_mic_has
import app.lyrify.sharedui.camp_mic_passed
import app.lyrify.sharedui.camp_moved_called
import app.lyrify.sharedui.camp_moved_next
import app.lyrify.sharedui.camp_moved_pick
import app.lyrify.sharedui.camp_moved_previous
import app.lyrify.sharedui.camp_moved_seek
import app.lyrify.sharedui.camp_moved_top
import app.lyrify.sharedui.camp_new
import app.lyrify.sharedui.camp_no_reach
import app.lyrify.sharedui.camp_not_added_said
import app.lyrify.sharedui.camp_not_joined
import app.lyrify.sharedui.camp_not_let_in
import app.lyrify.sharedui.camp_not_now
import app.lyrify.sharedui.camp_not_open
import app.lyrify.sharedui.camp_not_sending
import app.lyrify.sharedui.camp_on_count
import app.lyrify.sharedui.camp_open
import app.lyrify.sharedui.camp_plays_on
import app.lyrify.sharedui.camp_queue
import app.lyrify.sharedui.camp_react
import app.lyrify.sharedui.camp_react_angry
import app.lyrify.sharedui.camp_react_black_heart
import app.lyrify.sharedui.camp_react_broken_heart
import app.lyrify.sharedui.camp_react_clap
import app.lyrify.sharedui.camp_react_close
import app.lyrify.sharedui.camp_react_cool
import app.lyrify.sharedui.camp_react_cry
import app.lyrify.sharedui.camp_react_dance
import app.lyrify.sharedui.camp_react_drum
import app.lyrify.sharedui.camp_react_fewer
import app.lyrify.sharedui.camp_react_fire
import app.lyrify.sharedui.camp_react_guitar
import app.lyrify.sharedui.camp_react_heart_eyes
import app.lyrify.sharedui.camp_react_heart_hands
import app.lyrify.sharedui.camp_react_holding_tears
import app.lyrify.sharedui.camp_react_laugh
import app.lyrify.sharedui.camp_react_love
import app.lyrify.sharedui.camp_react_mind_blown
import app.lyrify.sharedui.camp_react_more
import app.lyrify.sharedui.camp_react_pig
import app.lyrify.sharedui.camp_react_pig_face
import app.lyrify.sharedui.camp_react_purple_heart
import app.lyrify.sharedui.camp_react_rock
import app.lyrify.sharedui.camp_react_sleepy
import app.lyrify.sharedui.camp_react_smiling_hearts
import app.lyrify.sharedui.camp_react_tear
import app.lyrify.sharedui.camp_react_wow
import app.lyrify.sharedui.camp_recap_ready
import app.lyrify.sharedui.camp_rejoin
import app.lyrify.sharedui.camp_rejoin_line
import app.lyrify.sharedui.camp_rejoin_yours
import app.lyrify.sharedui.camp_request_ended
import app.lyrify.sharedui.camp_request_left
import app.lyrify.sharedui.camp_request_sent
import app.lyrify.sharedui.camp_request_taken
import app.lyrify.sharedui.camp_requests_full
import app.lyrify.sharedui.camp_requests_stopped
import app.lyrify.sharedui.camp_say_hi
import app.lyrify.sharedui.camp_see_recap
import app.lyrify.sharedui.camp_settings
import app.lyrify.sharedui.camp_skip
import app.lyrify.sharedui.camp_skip_asked
import app.lyrify.sharedui.camp_skip_lost
import app.lyrify.sharedui.camp_skip_wants
import app.lyrify.sharedui.camp_start
import app.lyrify.sharedui.camp_suggest_added
import app.lyrify.sharedui.camp_suggest_no
import app.lyrify.sharedui.camp_suggest_song
import app.lyrify.sharedui.camp_suggest_yes
import app.lyrify.sharedui.camp_suggests
import app.lyrify.sharedui.camp_sync_asking
import app.lyrify.sharedui.camp_sync_filling
import app.lyrify.sharedui.camp_sync_getting
import app.lyrify.sharedui.camp_sync_in
import app.lyrify.sharedui.camp_sync_joining
import app.lyrify.sharedui.camp_sync_live
import app.lyrify.sharedui.camp_sync_paused_all
import app.lyrify.sharedui.camp_sync_paused_here
import app.lyrify.sharedui.camp_sync_ran_out
import app.lyrify.sharedui.camp_sync_starting
import app.lyrify.sharedui.camp_sync_streaming
import app.lyrify.sharedui.camp_sync_temporary
import app.lyrify.sharedui.camp_sync_waiting
import app.lyrify.sharedui.camp_sync_weak
import app.lyrify.sharedui.camp_sync_with
import app.lyrify.sharedui.camp_tap_gone
import app.lyrify.sharedui.camp_tap_last
import app.lyrify.sharedui.camp_tap_late
import app.lyrify.sharedui.camp_tap_unread
import app.lyrify.sharedui.camp_thanked
import app.lyrify.sharedui.camp_thanks
import app.lyrify.sharedui.camp_with
import app.lyrify.sharedui.camp_you
import app.lyrify.sharedui.camp_yours
import app.lyrify.sharedui.huddle_joined
import app.lyrify.sharedui.huddle_no_answer
import app.lyrify.sharedui.insights_plus
import app.lyrify.sharedui.lib_add
import app.lyrify.sharedui.player_more
import app.lyrify.sharedui.player_queue
import app.lyrify.sharedui.player_undo
import app.lyrify.sharedui.recap_see_insights
import app.lyrify.sinceBootNanos
import kotlin.experimental.ExperimentalObjCRefinement
import kotlinx.coroutines.delay
import kotlin.math.roundToInt
import kotlin.native.HiddenFromObjC
import kotlin.random.Random
import kotlin.time.Clock
import org.jetbrains.compose.resources.StringResource
import org.jetbrains.compose.resources.getPluralString
import org.jetbrains.compose.resources.getString
import org.jetbrains.compose.resources.stringResource

// The Camp on screen (KJB 4.2, lane A4; the approved mockup handoff/camp/preview-camp-v1.html with header A "Campfire"
// and button B, items 101 to 113 and 127 to 129): the Campfire header and the Camp's row in the player, the player's
// campfire button, the Library card, the Rejoin and Getting bars, and what the Camp says once (CampHost). Labels are
// never cut: they wrap, and the faces row scrolls on its own. The machines are huddle/Camp.kt's (lane A3); the sheets are
// CampSheets.kt.

// What shows

/** The pill under the Camp's title: live for the host, with how many listen; else where this phone is with the Camp. */
@HiddenFromObjC
sealed interface CampSync {
    /** The host's: "Live · 3 in Camp", the host counted ([count]); "Live · with Auk" for one guest ([with]). */
    data class Live(val count: Int, val with: String? = null) : CampSync

    data object InSync : CampSync

    /**
     * A song change or seek waits for its start, on every phone at one time (ss1; the host's state names it), or this
     * member's own control for the host's answer: "Starting together".
     */
    data object Starting : CampSync

    data object Joining : CampSync

    /** Joining a Camp whose host lets friends in (cm1): "Asking <host> to let you in". */
    data object Asking : CampSync

    /** This phone's own Pause: the Camp plays on. */
    data object PausedHere : CampSync

    data object PausedForEveryone : CampSync

    /** No state for a while, or the Camp past its end longer than its wait (14.6): "Waiting for <host>". */
    data object Waiting : CampSync

    /** The host's Camp has nothing left to play (5.7, tl3): "No songs left". */
    data object RanOut : CampSync

    data object Weak : CampSync

    /** The song playing is not on this phone: "Getting <host>'s copy". */
    data object Getting : CampSync

    /** The song playing only streams, never saved, on a phone almost full (fx12): "Not saved, no room". */
    data object Streaming : CampSync

    /** The song playing is a temporary copy, as the host or this member chose (fx14): "Temporary copy". */
    data object Temporary : CampSync

    data object Filling : CampSync
}

/**
 * Who is in the host's Camp [view] (fx5, items 9 and 13): everyone, the host and members stepped out counted, and the one
 * guest's name ([campFaces]) when there is only one. The header's pill and Library's card both count with it, from the
 * same Camp state; on 4.2 r4 both counted only members listening, so a guest's own pause made the card say "0 listening".
 */
internal fun campCount(view: CampView, huddle: HuddleState): CampSync.Live {
    val guests = campFaces(view, huddle).filterNot { it.host }
    return CampSync.Live(guests.size + 1, guests.singleOrNull()?.name)
}

/**
 * The sync pill for [view]: [missing], the Camp's song playing now is not on this phone yet; [streams], it only streams
 * on a phone almost full ([SongFilesPort.streaming]), so nothing is downloaded to wait for; or it plays as a [temporary] copy
 * (fx14). While other music plays on for the Camp's song, [getting] it ([campGetting]), else the member's own music. A move
 * whose start is still ahead at [serverNow], or a member's own control shown before the host's answer: starting (ss1). A
 * host's Camp that [ranOut] of songs by the clock now (5.7, tl3). With nothing [loaded] on a member's phone nothing plays
 * there: it gets the Camp's song while that can come, and waits for the host otherwise, never in sync.
 */
@HiddenFromObjC
fun campSync(view: CampView, huddle: HuddleState, missing: Boolean, streams: Boolean = false, temporary: Boolean = false, getting: Boolean = false, serverNow: Long? = null, ranOut: Boolean = false, loaded: Boolean = true): CampSync = when {
    view.phase == CampPhase.JOINING -> if (view.invites.any { it.campId == view.campId && it.join == CampJoin.ASK }) CampSync.Asking else CampSync.Joining
    view.away == StepOut.PAUSED -> CampSync.PausedHere
    view.state?.playing == false -> CampSync.PausedForEveryone
    view.real != null || serverNow != null && view.state?.startMs?.let { it > serverNow } == true -> CampSync.Starting
    view.phase == CampPhase.HOSTING -> if (ranOut) CampSync.RanOut else campCount(view, huddle)
    view.waiting -> CampSync.Waiting
    !loaded -> if (getting || missing && !view.filling && view.state?.autoSend == true) CampSync.Getting else CampSync.Waiting
    view.filling -> if (getting) CampSync.Getting else CampSync.Filling
    missing && !streams -> CampSync.Getting
    view.weak -> CampSync.Weak
    streams -> CampSync.Streaming
    temporary -> CampSync.Temporary
    else -> CampSync.InSync
}

/**
 * The Camp's song this phone gets while other music plays on for it (4.3, [CampView.filling]): its [song], from whom
 * ([from], the host, who sends a Camp's songs), and how much of it came ([progress], 0 to 1; null before its download began,
 * or for one that only streams).
 */
@HiddenFromObjC
data class CampGetting(val song: CardSong, val from: String, val progress: Float?)

/**
 * What [view]'s member gets while other music plays on for the Camp's [song] of [hash] (the timeline's now): coming when the
 * host sends songs or its download is under way ([incoming] by file id, [campFile]; [streaming]); null in step, and when
 * nothing comes (the host sends none, or its file failed, expired or found no room): the member's own music then ("Playing
 * your music"), or with nothing loaded why not ([CampBars]).
 */
@HiddenFromObjC
fun campGetting(view: CampView, song: CardSong?, hash: String?, incoming: Map<String, IncomingFile>, streaming: Map<String, String>): CampGetting? {
    if (!view.filling || view.phase !in setOf(CampPhase.LISTENING, CampPhase.STEPPED_OUT) || song == null || hash == null) return null
    if (!campComes(view, hash, incoming, streaming)) return null
    return CampGetting(song, view.hostName.orEmpty(), campFile(incoming, hash)?.let { it.got.toFloat() / FileSeal.records(it.file.size).coerceAtLeast(1) })
}

/**
 * Whether the Camp's song of [hash] comes to [view]'s member: its download is under way ([incoming], [streaming]), or its
 * host sends songs; not once that download ended without it.
 */
internal fun campComes(view: CampView, hash: String?, incoming: Map<String, IncomingFile>, streaming: Map<String, String>): Boolean =
    campFile(incoming, hash)?.let { it.stage !in NOT_COMING } ?: (hash in streaming.values || view.state?.autoSend == true)

/**
 * With nothing loaded, why [view]'s song of [hash] is not here, for the Camp's bar and its heart and More alike: its download
 * ended without it, this phone is the host, it is still to come ([campComes]), or the host sends none. Null while joining,
 * and with no song playing from a host who sends them, when nothing can be promised.
 */
internal fun campNoSong(view: CampView, hash: String?, incoming: Map<String, IncomingFile>, streaming: Map<String, String>): CampWait? {
    if (view.phase == CampPhase.JOINING) return null
    val ended = campFile(incoming, hash)?.takeIf { it.stage in NOT_COMING }
    return when {
        ended != null -> campWaitWords(SongRef("$SONG_FILE_SCHEME://${ended.fileId}"), incoming, streaming, view)
        view.phase == CampPhase.HOSTING -> CampWait.NOT_HERE
        hash != null && campComes(view, hash, incoming, streaming) -> CampWait.DOWNLOAD
        view.state?.autoSend == false -> CampWait.NOT_SENDING
        else -> null
    }
}

/**
 * The Camp's own file of its song of [hash] among [incoming], else a friend's card of the same song still coming: one that
 * ended, or that waits on the server for a tap, says nothing of the Camp's.
 */
private fun campFile(incoming: Map<String, IncomingFile>, hash: String?): IncomingFile? =
    incoming.values.filter { it.file.hash == hash && (it.friendId == null || it.stage in COMING) }.minByOrNull { it.friendId != null }

/** A download that brings its song by itself, or has. */
private val COMING = setOf(FileStage.WAITING, FileStage.RECEIVING, FileStage.SAVED)

/** A download that ended without its song. */
private val NOT_COMING = setOf(FileStage.FAILED, FileStage.EXPIRED, FileStage.NO_ROOM)

/** Where Next, Previous and a seek go: the host's own player, the Camp's timeline, or, a member's under Only I control, an ask. */
internal enum class CampTap { PLAYER, CAMP, ASK }

internal fun campTap(view: CampView, self: String?): CampTap = when {
    view.phase == CampPhase.HOSTING -> if (view.ownQueue && view.away == null) CampTap.PLAYER else CampTap.CAMP
    campControls(view.state, self) -> CampTap.CAMP
    else -> CampTap.ASK
}

/**
 * Library's card ([campCard]): a friend's invite (Rejoin, [again], after you left it; one this phone [joins] only with its
 * host on KJB 4.4, [campJoins]), your own Camp, or the Camp you are in.
 */
internal sealed interface CampCard {
    data class Invited(val invite: CampInvite, val again: Boolean, val joins: Boolean = true) : CampCard

    data class Hosting(val song: CardSong?, val live: CampSync.Live) : CampCard

    data class In(val hostName: String, val song: CardSong?) : CampCard
}

/**
 * The Camp a [friend]'s face joins (cj1, on their sheet): the open one (Free to join, Ask to join) this phone has an
 * invite to, under 6 hours old as on the card ([campCard]), that they host or that their Now says they are in ([campId]),
 * so a member's face joins through its host too; the newest of them, as the card. None for an Invite only Camp, nor while this phone is in a Camp or joining
 * one, as the card shows that one instead.
 */
@HiddenFromObjC
fun campJoinable(view: CampView, friend: Friend, campId: String?, now: Long): CampInvite? = when (view.phase) {
    CampPhase.HOSTING, CampPhase.JOINING, CampPhase.LISTENING, CampPhase.STEPPED_OUT -> null
    else -> view.invites.filter { it.join != CampJoin.INVITE && now - it.startedAt < INVITE_SHOWN_MS && (it.hostId == friend.id || it.campId == campId) }.maxByOrNull { it.startedAt }
}

/** The card for [view] at [now] (the server's clock, near enough the phone's): an invite only while under 6 hours old (spec 5). */
internal fun campCard(view: CampView, now: Long, huddle: HuddleState): CampCard? = when (view.phase) {
    CampPhase.HOSTING -> CampCard.Hosting(view.state?.song, campCount(view, huddle))
    CampPhase.JOINING, CampPhase.LISTENING, CampPhase.STEPPED_OUT -> CampCard.In(view.hostName.orEmpty(), view.state?.song)
    else -> view.invites.filter { now - it.startedAt < INVITE_SHOWN_MS }.maxByOrNull { it.startedAt }?.let { CampCard.Invited(it, again = view.phase == CampPhase.LEFT && it.campId == view.campId, joins = campJoins(it, huddle)) }
}

/**
 * The react button (4.3, rx1) shows in the Camp's player ([campPlayer]) of its host, and of a member whose host's KJB sends
 * reactions on ([Messages.LYRICS_LEVEL]): a host on 4.2 sends none on, so its members have none, and nothing says so.
 */
internal fun campReacts(view: CampView, huddle: HuddleState): Boolean =
    campPlayer(view) && (view.phase == CampPhase.HOSTING || huddle.friends.any { it.id == view.hostId && it.level >= Messages.LYRICS_LEVEL })

/**
 * Who dedicated [playing] and to whom, each by the name this phone ([huddle]) knows them by ([campReactor]); null for a
 * song with no dedication, or when either one is not in [view]'s Camp, so its chip ([CampDedicationChip]) is not drawn.
 */
internal fun campDedication(playing: Message.CampState, view: CampView, huddle: HuddleState): Pair<CampFace, CampFace>? {
    val dedication = playing.dedication ?: return null
    val from = campReactor(view, huddle, playing.by) ?: return null
    val to = campReactor(view, huddle, dedication.to) ?: return null
    return Pair(from, to)
}

/**
 * Who added [playing], the song playing in [view]'s Camp, as this phone ([huddle]) knows them (the owner on 4.5): you, or
 * the name the Camp queue gives them ([campQueueRow]), their face keyed as the Camp's faces are ([campFaces]); none when
 * not known (a KJB 4.2 host's state, or one who left and is not your friend).
 */
internal fun campAdder(playing: Message.CampState, view: CampView, huddle: HuddleState): CampFace? {
    val song = playing.song ?: return null
    val row = campQueueRow(CampSong(song, playing.hash.orEmpty(), playing.by), view, huddle, now = true, local = null)
    if (!row.you && row.by == null) return null
    val key = huddle.friends.firstOrNull { it.self == playing.by }?.id ?: playing.by.orEmpty()
    return CampFace(row.by ?: huddle.name.orEmpty(), key, row.you, host = false, away = false)
}

/**
 * A Camp moment as its bubble says it (4.5, design 5.2; [campNote]): its [words], from [face] (null for one the host lists
 * as no one, or for you while this phone does not know who it is; the bubble shows it unless its tail points at theirs),
 * for [ms]; TalkBack hears it when it should [announce] it. Its one button sends the cue [reply] (Say hi, ❤️ Thanks).
 * A [loud] swear line glows red, a [dedication] gold. A move's [name], its mover's, gives way in [campWords] before what
 * they did; a pick's song, its [title], may be cut.
 */
@HiddenFromObjC
data class CampNote(val words: String, val face: CampFace?, val ms: Long, val announce: Boolean = false, val reply: String? = null, val loud: Boolean = false, val dedication: Boolean = false, val name: String? = null, val title: String? = null)

/**
 * What [moment] says as a bubble ([CampNote]) on the phone of [self] (4.5, design 2.6, 5.2 and 10), each person found by
 * their self ([faceOf]); your own moments are You's, those made before this phone knew who it is too, which name no one.
 * Any other that names no one is from a member the host lists so: a phrase says its words with no face, the rest nothing.
 * A join offers Say hi in a Camp with its [social] side, where its cue goes; a dedication to you offers ❤️ Thanks and
 * shows [DEDICATION_YOURS_MS], another [DEDICATION_MS], the rest [NOTE_MS]. TalkBack hears joins, goodbyes, dedications,
 * the new host and who moved the song, never phrases, celebrations, drinks or lost connections. A phrase is in the
 * reader's words ([cueWords], [clean]). None for the closing line ([CampRainHost]), this phone's own new mic (the Camp says so,
 * [CampHost]), a code no phone knows, or someone this phone never knew. A goodbye's line is its words in [byes]
 * ([BYE_WORDS] as read).
 */
@HiddenFromObjC
suspend fun campNote(moment: CampMoment, self: String?, clean: Boolean, social: Boolean, faceOf: (String) -> CampFace?, byes: List<String>): CampNote? {
    val who = when (moment) {
        is CampMoment.Joined -> moment.self
        is CampMoment.Left -> moment.self
        is CampMoment.Break -> moment.self
        is CampMoment.Back -> moment.self
        is CampMoment.Lost -> moment.self
        is CampMoment.Found -> moment.self
        is CampMoment.Celebrated -> moment.self
        is CampMoment.Dedicated -> moment.by
        is CampMoment.Thanked -> moment.self
        is CampMoment.NewHost -> moment.self
        is CampMoment.Said -> moment.self
        // A skip the host let a member have is theirs, when this phone knows them; else the host's.
        is CampMoment.Moved -> moment.asked?.takeIf { it == self || faceOf(it) != null } ?: moment.self
        is CampMoment.Closed -> return null
    }
    // Both null: this phone's own, made before it knew who it is.
    val you = who == self
    val face = who?.let(faceOf)
    val name = if (you) getString(Res.string.camp_you) else face?.name ?: if (who == null && moment is CampMoment.Said) "" else return null
    return when (moment) {
        is CampMoment.Joined -> CampNote(getString(Res.string.camp_joined, name), face, NOTE_MS, announce = true, reply = "hello".takeIf { social })
        is CampMoment.Left -> CampNote(
            byes.getOrNull(Messages.CAMP_BYES.indexOf(moment.bye))?.let { getString(Res.string.camp_left_bye, name, it) } ?: getString(Res.string.camp_left_said, name),
            face,
            NOTE_MS,
            announce = true,
        )
        is CampMoment.Break -> CampNote(getString(Res.string.camp_drink_said, name), face, NOTE_MS)
        is CampMoment.Back -> CampNote(getString(Res.string.camp_back_said, name), face, NOTE_MS)
        is CampMoment.Lost -> CampNote(getString(Res.string.camp_lost_said, name), face, NOTE_MS)
        is CampMoment.Found -> CampNote(getString(Res.string.camp_found, name), face, NOTE_MS)
        is CampMoment.Celebrated -> CampNote(if (you) getString(Res.string.camp_celebrate_you) else getString(Res.string.camp_celebrates, name), face, NOTE_MS)
        is CampMoment.Dedicated -> {
            val toYou = moment.to == self
            val head = if (toYou) getString(Res.string.camp_dedicates_you, name) else getString(Res.string.camp_dedicated, faceOf(moment.to)?.name ?: return null, name)
            CampNote(moment.note?.let { getString(Res.string.camp_dedication_note, head, it) } ?: head, face, if (toYou) DEDICATION_YOURS_MS else DEDICATION_MS, announce = true, reply = "thanks".takeIf { toYou }, dedication = true)
        }
        is CampMoment.Thanked -> CampNote(getString(Res.string.camp_thanked, name), face, NOTE_MS)
        is CampMoment.NewHost -> if (you) {
            null
        } else {
            // The old host's goodbye goes with it: its Left comes the moment before, and this bubble takes its place.
            val mic = getString(Res.string.camp_mic_passed, name)
            CampNote(byes.getOrNull(Messages.CAMP_BYES.indexOf(moment.bye))?.let { getString(Res.string.camp_mic_bye, mic, it) } ?: mic, face, NOTE_MS, announce = true)
        }
        is CampMoment.Said -> cueWords(moment.code, clean)?.let { CampNote(getString(it), face, NOTE_MS, loud = !clean && moment.code in CLEAN_TWINS) }
        is CampMoment.Moved -> CampNote(
            if (who == moment.asked) {
                getString(Res.string.camp_moved_called, name)
            } else {
                when (moment.action) {
                    CampAction.NEXT -> getString(Res.string.camp_moved_next, name)
                    CampAction.PREVIOUS -> getString(Res.string.camp_moved_previous, name)
                    // A seek to the start (0:00 on the clock), a Previous that started the song again too (Camp's fold).
                    CampAction.SEEK -> if (moment.positionMs < 1_000) getString(Res.string.camp_moved_top, name) else getString(Res.string.camp_moved_seek, name, clock(moment.positionMs))
                    null -> getString(Res.string.camp_moved_pick, name, moment.song?.title ?: return null)
                    // A Play or a Pause, which no move names.
                    else -> return null
                }
            },
            face,
            NOTE_MS,
            announce = true,
            name = name,
            title = moment.song?.title,
        )
        is CampMoment.Closed -> null
    }
}

/**
 * [note]'s words as its bubble ([CampBubble]) lays them out in [style], [width] px wide: a move's mover's name cut to end in
 * "…" till the words up to a pick's song (which the bubble's ellipsis may still cut, with what follows it) fit its two
 * lines, so what they did always shows, at any text size and either direction.
 */
@HiddenFromObjC
fun campWords(note: CampNote, measurer: TextMeasurer, style: TextStyle, width: Int): String {
    val name = note.name ?: return note.words
    // Laid out as the bubble's own text, a pick's up to its song, with the dots that may stand there for it.
    return (name.length downTo 1).asSequence()
        .map { kept -> if (kept == name.length) note.words else note.words.replaceFirst(name, clip(name, kept).orEmpty() + "…") }
        .firstOrNull { words -> !measurer.measure(note.title?.let { words.substring(0, words.lastIndexOf(it)) + "…" } ?: words, style, TextOverflow.Ellipsis, maxLines = BUBBLE_LINES, constraints = Constraints(maxWidth = width)).hasVisualOverflow }
        ?: note.words.replaceFirst(name, "…")
}

/**
 * Whether this phone may add songs to [view]'s Camp now ([self] its own, ma1): it hosts, or listens (or paused just for
 * itself) in one whose host lets members add or lets it control ([campPicks]).
 */
@HiddenFromObjC
fun campAdds(view: CampView, self: String?): Boolean =
    (view.phase == CampPhase.HOSTING || view.phase == CampPhase.LISTENING || view.phase == CampPhase.STEPPED_OUT) && CampPick.ADD in campPicks(view, self)

/** Where Play next goes on this phone now ([playNextTo]), the queue playing read as it changes: every Play next reads it, and shows only when it is not null. */
@Composable
fun rememberPlayNextTo(): PlayNextTo? {
    val view = rememberCampView()
    val huddle = rememberHuddleState()
    val graph = LocalUiGraph.current
    val book by remember(graph) { graph.player.book }.collectAsStateWithLifecycle()
    return playNextTo(view, book.current, campAdds(view, huddle?.self))
}

/** What the Camp takes at once, said beside a selection's [count] once it holds more, while this phone [adds] (ma1); else null. */
@HiddenFromObjC
fun campSelectedCap(count: Int, adds: Boolean): Int? = Messages.CAMP_ADD_MAX.takeIf { adds && count > it }

/** What this phone's tap the Camp did nothing with says ([CampView.answer], tl3); null when it says nothing. */
@HiddenFromObjC
fun campAnswerWords(outcome: Timeline.Outcome): StringResource? = when (outcome) {
    Timeline.Outcome.STALE, Timeline.Outcome.NOT_NAMED, Timeline.Outcome.REPLACED, Timeline.Outcome.CHAIN -> Res.string.camp_tap_late
    Timeline.Outcome.GONE -> Res.string.camp_tap_gone
    Timeline.Outcome.LAST -> Res.string.camp_tap_last
    Timeline.Outcome.READ_FAILED -> Res.string.camp_tap_unread
    Timeline.Outcome.NOT_ALLOWED -> Res.string.camp_host_controls
    Timeline.Outcome.HELD, Timeline.Outcome.APPLIED, Timeline.Outcome.DUPLICATE, Timeline.Outcome.ALREADY_THERE, Timeline.Outcome.HAND_OVER -> null
}

/** A list's tap asks first ([CampPickSheet]) while the Camp plays on this phone, never one of the Camp's own queue. */
@HiddenFromObjC
fun campAsks(view: CampView, source: QueueSource): Boolean = campPlayer(view) && source.kind != SourceKind.CAMP

/**
 * The song a Camp's heart and Add to act on (fx5): this phone's own copy of what plays here ([playing]). A song file
 * still arriving plays from `kjbfile://<fileId>` and has none till its download is saved ([incoming], by file id); then
 * the saved copy, even while the player still reads the arriving file. Null till then: the two wait, greyed. A Listen
 * first copy has none till Keep.
 */
@HiddenFromObjC
fun campOwnSong(playing: SongRef, incoming: Map<String, IncomingFile>): SongRef? = if (playing.path.startsWith("$SONG_FILE_SCHEME://")) {
    incoming[playing.path.substringAfter("://")]?.takeIf { it.stage == FileStage.SAVED && !it.temporary && !it.listen }?.saved?.let(::SongRef)
} else {
    playing
}

// In the composition

/**
 * Where the player's Next, Previous and seeks go in a Camp ([campTap]): null while they are the player's own; else to the
 * Camp's timeline (a seek on [ui]'s bar or buttons from the Camp's place, [campSeek]), or, for a member while only the
 * host controls, Next opens [onAsk] ([MemberNextSheet]) and the others say who controls. None of it needs a
 * song on this phone but a seek, which with none (no [ui]) moves nobody.
 */
@Composable
fun rememberCampSteer(view: CampView, ui: PlayerUi?, onAsk: () -> Unit): ((CampAction, Long?) -> Unit)? {
    val camp = rememberCamp()
    val toasts = LocalToasts.current
    val scope = rememberCoroutineScope()
    if (!campPlayer(view)) return null
    return when (campTap(view, rememberHuddleState()?.self)) {
        CampTap.PLAYER -> null
        CampTap.CAMP -> { action, at ->
            val state = view.state
            if (action != CampAction.SEEK || at == null || state == null) {
                scope.launch { camp.control(action, at) }
            } else if (ui != null) {
                campSeek(state, camp.serverNow() ?: Clock.System.now().toEpochMilliseconds(), ui.positionAt(sinceBootNanos() / 1_000_000), at)?.let { scope.launch { camp.control(action, it) } }
            }
        }
        CampTap.ASK -> { action, _ ->
            if (action == CampAction.NEXT) onAsk() else scope.launch { toasts.show(Toast(getString(Res.string.camp_host_controls, view.hostName.orEmpty()), glyph(Glyph.LOCAL_FIRE_DEPARTMENT))) }
        }
    }
}

// The player

/**
 * The Campfire header (header A, item 127; one bar since fx5, the owner's 4.2 r4 test: the band with a row of faces pushed
 * the cover down to a small tile), in place of the player's top bar: the chevron, "Your Camp" or "Camp with <host>"
 * under a campfire with the sync pill under it, the others' faces, and Camp settings ([onSettings]).
 */
@Composable
fun CampHeader(view: CampView, onClose: () -> Unit, onSettings: () -> Unit, onMembers: () -> Unit) {
    val graph = LocalUiGraph.current
    val camp = rememberCamp()
    val streaming by remember(graph) { graph.songFiles.streaming }.collectAsStateWithLifecycle()
    val incoming by remember(graph) { graph.songFiles.incoming }.collectAsStateWithLifecycle()
    val loaded = rememberHuddleState()
    val huddle = loaded ?: HuddleState()
    // Read at every draw, not only with no clock, so the pill follows the clock between sends.
    val now = rememberNow().value
    val line by camp.lines.collectAsStateWithLifecycle()
    val host = view.hostName.orEmpty()
    val hosting = view.phase == CampPhase.HOSTING
    val place = view.state?.let { state -> campPlace(state, camp.serverNow() ?: now) }
    val playing = place?.hash
    val missing = campMissing(view, playing, camp.files)
    val getting = campGetting(view, place?.song, playing, incoming, streaming) != null
    val scope = rememberCoroutineScope()
    val settings by rememberSettingsStore().settings.collectAsStateWithLifecycle(initialValue = null)
    val ui by remember(graph) { graph.player }.ui.collectAsStateWithLifecycle()
    // The newest moment's bubble (4.5, design 5.2), each person as this Camp knew them: one who left is out of its list by
    // the time their goodbye shows.
    var note by remember { mutableStateOf<IndexedValue<CampNote>?>(null) }
    // Never back to 1: a bubble gone and a new one in the same frame would get the old one's finished timer.
    var notes by remember { mutableIntStateOf(0) }
    val known = remember(view.campId) { HashMap<String, CampFace>() }
    // Set once Huddle's state and the settings were read, a stand-in for an unreadable one too: until then a moment waits,
    // or it would be judged by a phone with no friends and no code of its own, and with Clean words off.
    var read by remember { mutableStateOf(false) }
    LaunchedEffect(view.state?.members, view.hostId, loaded, settings != null) {
        (listOfNotNull(huddle.friends.firstOrNull { it.id == view.hostId }?.self, huddle.self) + view.state?.members.orEmpty().mapNotNull { it.self }).forEach { self ->
            campReactor(view, huddle, self)?.let { known[self] = it }
        }
        if (loaded != null && settings != null) read = true
    }
    val byes = BYE_WORDS.map { stringResource(it) }
    val noteOf by rememberUpdatedState<suspend (CampMoment) -> CampNote?> { moment -> campNote(moment, huddle.self, settings?.camp?.cleanWords == true, campSocial(view, huddle), { self -> campReactor(view, huddle, self) ?: known[self] }, byes) }
    val lifecycle = LocalLifecycleOwner.current.lifecycle
    LaunchedEffect(camp) {
        camp.moments.collect { moment ->
            snapshotFlow { read }.first { it }
            // A dedication, or a bubble with a button (Thanks, Say hi), keeps its time: a move while it shows says nothing, then or
            // after. Nor does one that comes while KJB is stopped: its bubble would wait and tell it as new once KJB opens again.
            noteOf(moment)?.takeUnless {
                moment is CampMoment.Moved && (!lifecycle.currentState.isAtLeast(Lifecycle.State.STARTED) || note?.value?.let { shown -> shown.dedication || shown.reply != null } == true)
            }?.let { note = IndexedValue(++notes, it) }
        }
    }
    // Only a move's note names its mover.
    LifecycleStartEffect(Unit) { onStopOrDispose { if (note?.value?.name != null) note = null } }
    CampBand(
        title = if (hosting) stringResource(Res.string.camp_yours) else stringResource(Res.string.camp_with, host),
        sync = campSync(view, huddle, missing, streams = playing in streaming.values, temporary = incoming.values.any { it.file.hash == playing && it.temporary }, getting = getting, serverNow = camp.serverNow(), ranOut = camp.ranOutAt(line, camp.serverNow() ?: now), loaded = ui != null),
        who = stringResource(campControlWords(view, huddle.self)),
        hostName = host,
        faces = campFaces(view, huddle),
        onClose = onClose,
        onSettings = onSettings,
        onMembers = onMembers,
        note = note,
        onReply = { code ->
            note = null
            scope.launch {
                // Thanks floats a heart too (design 2.3).
                if (code == "thanks") camp.react("\u2764\uFE0F")
                camp.cue(code)
            }
        },
        onGone = { n -> if (note?.index == n) note = null },
    )
}

/**
 * The Campfire header's band ([CampHeader]), one bar in the player's top bar's slot, as tall ([PLAYER_BAR]; fx10: 8 dp
 * shorter, it moved the cover and everything under it up from where they sit out of a Camp): the chevron, the campfire and
 * [title] over the sync pill and [who] can change songs (only when it fits whole), everyone else's face overlapping,
 * 28 dp each, four at most then "+N", fewer before the words are cut, and settings. A tap on the faces opens Who's in the
 * Camp ([onMembers], cm1), 48 dp to touch however few. TalkBack reads the title, the pill and who whole, and every name
 * in the faces, a button that opens the list. Under it, taking no room, over the bars and the cover (4.5, design 5.2): the
 * [note]'s bubble ([CampBubble], each [IndexedValue.index] a new one), its tail on its sender's face, at the faces' end
 * for yours or one not shown ([onReply], [onGone] with its index).
 */
@Composable
fun CampBand(title: String, sync: CampSync, who: String, hostName: String, faces: List<CampFace>, onClose: () -> Unit, onSettings: () -> Unit, onMembers: () -> Unit, note: IndexedValue<CampNote>? = null, onReply: (String) -> Unit = {}, onGone: (Int) -> Unit = {}) {
    val coral = LocalBrandColors.current.highlight
    val others = faces.filterNot { it.you }
    // The faces shown and where, as last laid out, and the bubble's lane: read as a bubble comes, never observed.
    val stack = remember { Kept<Pair<LayoutCoordinates, List<String>>?>(null) }
    val lane = remember { Kept<LayoutCoordinates?>(null) }
    DarkGround {
        Column(Modifier.zIndex(1f)) {
            Row(
                verticalAlignment = Alignment.CenterVertically,
                modifier = Modifier
                    .padding(horizontal = 8.dp)
                    .fillMaxWidth()
                    .clip(RoundedCornerShape(bottomStart = 20.dp, bottomEnd = 20.dp))
                    .background(HuddleCardGround)
                    .drawBehind {
                        // The mockup's three soft glows: coral, gold and violet.
                        listOf(Triple(coral, Offset(size.width * 0.1f, 0f), 0.55f), Triple(HuddleGold, Offset(size.width * 0.9f, size.height * 0.2f), 0.45f), Triple(OwnFaceColor, Offset(size.width * 0.5f, size.height), 0.6f)).forEach { (color, at, reach) ->
                            drawCircle(Brush.radialGradient(listOf(color.copy(alpha = 0.32f), Color.Transparent), at, size.width * reach), size.width * reach, at)
                        }
                    }
                    .heightIn(min = PLAYER_BAR)
                    .padding(horizontal = 4.dp),
            ) {
                PlayerCloseButton(onClose)
                // Measured first (fx5): the faces give way, down to one and "+N", before the title or the pill is cut; only then
                // may the title end in "..." (never the pill). Who can change songs shows only when the whole phrase fits beside
                // the pill: one cut mid-word reads worse than none. TalkBack reads it either way; Camp settings start with it.
                SubcomposeLayout(Modifier.weight(1f).padding(horizontal = 4.dp, vertical = 2.dp)) { constraints ->
                    val heading = subcompose("title") {
                        Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(5.dp), modifier = Modifier.semantics(mergeDescendants = true) { heading() }) {
                            Icon(painterOf(glyph(Glyph.LOCAL_FIRE_DEPARTMENT)), contentDescription = null, tint = HuddleGold, modifier = Modifier.size(16.dp))
                            Text(title, style = CampTitle, color = BrandLilac, maxLines = 1, overflow = TextOverflow.Ellipsis)
                        }
                    }.single()
                    val pill = subcompose("pill") { Box(Modifier.semantics(mergeDescendants = true) { contentDescription = who }) { SyncPill(sync, hostName) } }.single()
                    val gap = 4.dp.roundToPx()
                    val need = maxOf(heading.maxIntrinsicWidth(constraints.maxHeight), pill.maxIntrinsicWidth(constraints.maxHeight))
                    // The stack of [shown] faces, each over the one before, and "+N" for the rest.
                    fun stackWidth(shown: Int) = if (others.isEmpty()) 0 else gap + STACK_FACE.roundToPx() + (shown - 1 + if (others.size > shown) 1 else 0) * (STACK_FACE - STACK_OVERLAP).roundToPx()
                    val shown = (minOf(STACK_FACES, others.size) downTo 1).firstOrNull { need + stackWidth(it) <= constraints.maxWidth } ?: 1
                    val faces = subcompose("faces") {
                        val away = stringResource(Res.string.camp_away)
                        val hosts = stringResource(Res.string.camp_host)
                        val described = others.map { face ->
                            when {
                                face.away -> stringResource(Res.string.camp_face, face.name, away)
                                face.host -> stringResource(Res.string.camp_face, face.name, hosts)
                                else -> face.name
                            }
                        }.joinToString()
                        if (others.isNotEmpty()) {
                            Row(
                                verticalAlignment = Alignment.CenterVertically,
                                horizontalArrangement = Arrangement.spacedBy(-STACK_OVERLAP),
                                modifier = Modifier
                                    .testTag(CAMP_FACES_TAG)
                                    .onGloballyPositioned { stack.value = it to others.take(shown).map { face -> face.key } }
                                    .clip(CircleShape)
                                    .clickable(role = Role.Button, onClickLabel = stringResource(Res.string.camp_members_see), onClick = onMembers)
                                    .clearAndSetSemantics {
                                    contentDescription = described
                                },
                            ) {
                                others.take(shown).forEach { face ->
                                    FriendFace(face.name, friendColor(face.key), STACK_FACE, ring = if (face.away) FaceRing.AWAY else FaceRing.LIVE, gap = HuddleCardGround, id = if (face.you) HuddlePhotos.OWN else face.key)
                                }
                                if (others.size > shown) {
                                    Box(contentAlignment = Alignment.Center, modifier = Modifier.size(STACK_FACE).background(lerp(HuddleCardGround, BrandLilac, 0.24f), CircleShape)) {
                                        Text(stringResource(Res.string.insights_plus, (others.size - shown).toString()), style = MaterialTheme.typography.labelSmall.copy(fontWeight = FontWeight.Bold), color = BrandLilac, maxLines = 1)
                                    }
                                }
                            }
                        }
                    }.map { it.measure(Constraints()) }
                    val room = (constraints.maxWidth - (faces.sumOf { it.width }.takeIf { it > 0 }?.plus(gap) ?: 0)).coerceAtLeast(0)
                    val words = subcompose("who") {
                        Text(who, style = MaterialTheme.typography.bodySmall, color = BrandLilac.copy(alpha = 0.8f), maxLines = 1, softWrap = false, modifier = Modifier.clearAndSetSemantics { testTag = CAMP_WHO_TAG })
                    }.single().measure(Constraints())
                    val text = Constraints(maxWidth = room)
                    val top = heading.measure(text)
                    val line = pill.measure(text)
                    val wordsGap = 6.dp.roundToPx()
                    val phrase = words.takeIf { line.width + wordsGap + it.width <= room }
                    val height = maxOf(top.height + line.height, faces.maxOfOrNull { it.height } ?: 0).coerceAtLeast(constraints.minHeight)
                    layout(constraints.maxWidth, height) {
                        val y = (height - top.height - line.height) / 2
                        top.placeRelative(0, y)
                        line.placeRelative(0, y + top.height)
                        phrase?.placeRelative(line.width + wordsGap, y + top.height + (line.height - phrase.height) / 2)
                        faces.forEach { it.placeRelative(constraints.maxWidth - it.width, (height - it.height) / 2) }
                    }
                }
                TvSign()
                ChromeIconButton(glyph(Glyph.SETTINGS), stringResource(Res.string.camp_settings), onSettings)
            }
            Box(
                Modifier
                    .padding(horizontal = 8.dp)
                    .fillMaxWidth()
                    .layout { measurable, constraints ->
                        val bubble = measurable.measure(constraints.copy(minHeight = 0, maxHeight = Constraints.Infinity))
                        layout(bubble.width, 0) { bubble.place(0, 0) }
                    }
                    .onGloballyPositioned { lane.value = it },
            ) {
                note?.let { (n, shown) ->
                    key(n) {
                        val rtl = LocalLayoutDirection.current == LayoutDirection.Rtl
                        val laid = stack.value?.takeIf { (row) -> row.isAttached }
                        // The sender's place among the faces shown; yours, or one not shown, is the faces' end, and in the bubble.
                        val at = laid?.second?.indexOf(shown.face?.takeUnless { it.you }?.key) ?: -1
                        val tail = laid?.let { (row) ->
                            val x = with(LocalDensity.current) { if (at >= 0) (STACK_FACE - STACK_OVERLAP).toPx() * at + STACK_FACE.toPx() / 2 else row.size.width - STACK_FACE.toPx() / 2 }
                            lane.value?.takeIf { it.isAttached }?.localPositionOf(row, Offset(if (rtl) row.size.width - x else x, 0f))?.x
                        }
                        CampBubble(if (at >= 0) shown.copy(face = null) else shown, tail, onReply) { onGone(n) }
                    }
                }
            }
        }
    }
}

/**
 * The sync pill (the mockup's .sync): green and breathing while in sync or live, amber while getting or joining, grey when
 * paused or waiting. One line, so the header stays one bar (fx5); TalkBack reads it whole.
 */
@Composable
internal fun SyncPill(sync: CampSync, hostName: String) {
    val words = when (sync) {
        is CampSync.Live -> sync.with?.let { stringResource(Res.string.camp_sync_with, it) } ?: stringResource(Res.string.camp_sync_live, plainNumber(sync.count.toLong()))
        CampSync.InSync -> stringResource(Res.string.camp_sync_in)
        CampSync.Starting -> stringResource(Res.string.camp_sync_starting)
        CampSync.Joining -> stringResource(Res.string.camp_sync_joining)
        CampSync.Asking -> stringResource(Res.string.camp_sync_asking, hostName)
        CampSync.PausedHere -> stringResource(Res.string.camp_sync_paused_here)
        CampSync.PausedForEveryone -> stringResource(Res.string.camp_sync_paused_all)
        CampSync.Waiting -> stringResource(Res.string.camp_sync_waiting, hostName)
        CampSync.RanOut -> stringResource(Res.string.camp_sync_ran_out)
        CampSync.Weak -> stringResource(Res.string.camp_sync_weak)
        CampSync.Getting -> stringResource(Res.string.camp_sync_getting, hostName)
        CampSync.Filling -> stringResource(Res.string.camp_sync_filling)
        CampSync.Streaming -> stringResource(Res.string.camp_sync_streaming)
        CampSync.Temporary -> stringResource(Res.string.camp_sync_temporary)
    }
    val ink = when (sync) {
        is CampSync.Live, CampSync.InSync -> SyncGreen
        CampSync.Starting, CampSync.Joining, CampSync.Asking, CampSync.Getting, CampSync.Filling, CampSync.Weak, CampSync.Streaming, CampSync.Temporary -> SyncAmber
        CampSync.PausedHere, CampSync.PausedForEveryone, CampSync.Waiting, CampSync.RanOut -> BrandLilac.copy(alpha = 0.8f)
    }
    Row(
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(5.dp),
        modifier = Modifier.heightIn(min = 22.dp).background(ink.copy(alpha = 0.18f), CircleShape).padding(start = 7.dp, end = 8.dp, top = 2.dp, bottom = 2.dp),
    ) {
        Box(Modifier.size(6.dp).background(ink, CircleShape))
        Text(words, style = MaterialTheme.typography.labelSmall.copy(fontWeight = FontWeight.SemiBold), color = ink, maxLines = 1, overflow = TextOverflow.Ellipsis)
    }
}

/**
 * The Camp's row, in place of the player's second row (fx5, the owner's 4.2 r4 test), laid out as that row is: icons
 * only, each 48 dp, on one line (fx10, the owner's 4.2 r7: words under four of them and none under the heart left the
 * heart sitting higher). End for the host, in red, which opens the End sheet ([onEnd]), or a member's Leave, which in a
 * Camp with its social side opens the Leave sheet ([onEnd], 4.5) and else leaves at once; the
 * Camp queue; the heart, as the player's own; Add a song (a member's Suggest a song while they may not add and the host
 * takes suggestions, [campSuggests], 4.5; else their Library); and More
 * ([onMore]), the player's "⋯" with Add to, Share and Send to a friend. End sits at the start, away from Next and the
 * skip a thumb rests near; Camp settings are the header's gear. The heart and More act on this phone's own copy of what
 * plays ([campOwnSong]); while a song file still arrives they are greyed and a tap says until when, or that the song is
 * not saved on this phone; on a temporary copy the host lets this phone keep, a tap asks to save it first, then loves it
 * or opens More on the saved song (fx14). With nothing loaded (no [ui]) both are greyed and say what the Camp's bar
 * does ([campNoSong]). TalkBack reads each one's name.
 */
@Composable
fun CampRow(view: CampView, ui: PlayerUi?, onQueue: () -> Unit, onLibrary: () -> Unit, onMore: (SongRef) -> Unit, onEnd: () -> Unit, modifier: Modifier = Modifier) {
    val graph = LocalUiGraph.current
    val camp = rememberCamp()
    val toasts = LocalToasts.current
    val scope = rememberCoroutineScope()
    val lifecycle = LocalLifecycleOwner.current.lifecycleScope
    val incoming by remember(graph) { graph.songFiles.incoming }.collectAsStateWithLifecycle()
    val streaming by remember(graph) { graph.songFiles.streaming }.collectAsStateWithLifecycle()
    val song = ui?.item?.song ?: SongRef("")
    val own = campOwnSong(song, incoming).takeIf { ui != null }
    val reason = if (ui != null) {
        campWaitWords(song, incoming, streaming, view)
    } else {
        val now by rememberNow()
        campNoSong(view, view.state?.let { state -> campPlace(state, camp.serverNow() ?: now) }?.hash, incoming, streaming)
    }
    val wait = reason?.let { campWaitText(it, view.hostName.orEmpty()) }
    val hosting = view.phase == CampPhase.HOSTING
    val (favourite, heart) = rememberHeart(own ?: song)
    val taps = LocalDoubleTaps.current
    // Save on a temporary copy (fx14): what the tap asked for, done on the saved song once it is here; asked of this song only.
    var saving by remember(song) { mutableStateOf<((SongRef) -> Unit)?>(null) }
    val waiting = { scope.launch { if (wait != null) toasts.show(Toast(wait, if (reason == CampWait.DOWNLOAD) glyph(Glyph.DOWNLOAD) else glyph(Glyph.INFO))) } }
    val huddle = rememberHuddleState() ?: HuddleState()
    val adds = hosting || CampPick.ADD in campPicks(view, huddle.self)
    val suggests = campSuggests(view, huddle.self, campSocial(view, huddle))
    Row(horizontalArrangement = Arrangement.SpaceBetween, verticalAlignment = Alignment.CenterVertically, modifier = modifier.fillMaxWidth().padding(top = 4.dp, bottom = 8.dp)) {
        if (hosting) {
            RoundButton(glyph(Glyph.STOP_CIRCLE), stringResource(Res.string.camp_end), tint = MaterialTheme.colorScheme.error, onClick = onEnd)
        } else {
            // On the activity's scope: leaving takes this row away before the host is told (Camp.leave).
            RoundButton(glyph(Glyph.LOGOUT), stringResource(Res.string.camp_leave)) {
                if (campSocial(view, huddle)) onEnd() else lifecycle.launch {
                    if (camp.leave()) toasts.show(Toast(getString(if (ui != null) Res.string.camp_left else Res.string.camp_left_card), glyph(Glyph.LOGOUT)))
                }
            }
        }
        RoundButton(glyph(Glyph.QUEUE_MUSIC), stringResource(Res.string.player_queue), onClick = onQueue)
        RoundButton(
            if (favourite) glyph(Glyph.FAVORITE_FILL) else glyph(Glyph.FAVORITE),
            wait.takeIf { own == null } ?: stringResource(heartLabel(favourite)),
            tint = (if (favourite) LocalBrandColors.current.highlight else MaterialTheme.colorScheme.onSurface).copy(alpha = if (own != null || ui == null) 1f else 0.38f),
            enabled = ui != null,
        ) {
            when {
                own != null -> heart()
                reason == CampWait.SAVE_ASK || reason == CampWait.KEEP_ASK -> saving = { saved -> taps?.favourite(FavouriteTarget.Song(saved)) }
                else -> waiting()
            }
        }
        RoundButton(
            if (adds || suggests) glyph(Glyph.PLAYLIST_ADD) else DockTab.LIBRARY.icon,
            when {
                adds -> stringResource(Res.string.camp_add_song)
                suggests -> stringResource(Res.string.camp_suggest_song)
                else -> stringResource(DockTab.LIBRARY.label)
            },
            onClick = onLibrary,
        )
        RoundButton(glyph(Glyph.MORE_HORIZ), wait.takeIf { own == null } ?: stringResource(Res.string.player_more), tint = MaterialTheme.colorScheme.onSurface.copy(alpha = if (own != null || ui == null) 1f else 0.38f), enabled = ui != null) {
            when {
                own != null -> onMore(own)
                reason == CampWait.SAVE_ASK || reason == CampWait.KEEP_ASK -> saving = onMore
                else -> waiting()
            }
        }
    }
    saving?.let { then -> CampSaveAsk(song, onDismiss = { saving = null }, then = then) }
}

/**
 * A Camp's reactions over the cover (4.3, rx1; the owner's "emojis flowing from the song details from who"): each rises
 * from the cover's foot with a little sideways drift and fades out in [REACTION_MS], the face of who sent it on it; at
 * most [Messages.CAMP_REACTIONS_MAX] at once, so a burst never floods the cover. With animations removed each shows a
 * moment where it starts, without moving; past the most, the newest takes the oldest's place. Reactions that come while
 * no Camp screen is open are never shown. Decorative to TalkBack. The button that opens the picker ends the title row
 * ([CampReactButton]; 4.5, design 5.1). "Turn it up 🔊" thumps the cover twice ([thump], its scale; 4.5, design 3.3, the
 * owner's mockup), never with animations removed, nor with the lyrics showing (no [thump]).
 */
@Composable
fun CampReactions(view: CampView, modifier: Modifier, thump: Animatable<Float, AnimationVector1D>?) {
    val camp = rememberCamp()
    val huddle = rememberHuddleState() ?: HuddleState()
    val reduced = LocalReducedMotion.current
    val floating = remember { mutableStateListOf<CampReaction>() }
    LaunchedEffect(camp) {
        camp.reactions.collect {
            if (floating.size >= Messages.CAMP_REACTIONS_MAX) floating.removeAt(0)
            floating += it
        }
    }
    val cover by rememberUpdatedState(thump.takeUnless { reduced })
    LaunchedEffect(camp) {
        camp.moments.collect { moment ->
            val thumped = cover
            if (thumped != null && moment is CampMoment.Said && moment.code == "up") {
                launch {
                    repeat(2) {
                        thumped.animateTo(THUMP_SCALE, tween(THUMP_MS * 3 / 10, easing = Motion.Pop))
                        thumped.animateTo(1f, tween(THUMP_MS * 7 / 10, easing = Motion.Standard))
                    }
                }
            }
        }
    }
    BoxWithConstraints(modifier) {
        val rise = (maxHeight - 8.dp) * 0.7f
        val lanes = maxWidth * 0.3f
        floating.forEach { reaction ->
            key(reaction.id) {
                val face = campReactor(view, huddle, reaction.self)
                val time = remember { Animatable(0f) }
                LaunchedEffect(Unit) {
                    time.animateTo(1f, tween(if (reduced) REACTION_STILL_MS else REACTION_MS, easing = LinearEasing))
                    floating.remove(reaction)
                }
                // Its own lane across the middle and its own sway, from its random id.
                val seed = reaction.id.hashCode()
                val lane = seed.mod(101) / 50f - 1f
                val sway = (seed / 101).mod(628) / 100f
                Row(
                    verticalAlignment = Alignment.CenterVertically,
                    modifier = Modifier
                        .align(Alignment.BottomCenter)
                        .padding(bottom = 8.dp)
                        .graphicsLayer {
                            val t = time.value
                            translationX = lane * lanes.toPx() + if (reduced) 0f else sin(t * 7.5f + sway) * REACTION_SWAY.toPx()
                            translationY = if (reduced) 0f else -(1f - (1f - t) * (1f - t)) * rise.toPx()
                            alpha = minOf(1f, t * 8f, (1f - t) * 2.5f)
                            val pop = if (reduced) 1f else minOf(1f, 0.6f + t * 4f)
                            scaleX = pop
                            scaleY = pop
                        }
                        .clearAndSetSemantics { testTag = CAMP_REACTION_TAG }
                        .background(HuddleCardGround.copy(alpha = 0.85f), CircleShape)
                        .padding(start = 8.dp, end = if (face == null) 8.dp else 4.dp, top = 4.dp, bottom = 4.dp),
                ) {
                    ReactionEmoji(reaction.emoji)
                    face?.let { FriendFace(it.name, if (it.you) OwnFaceColor else friendColor(it.key), 22.dp, Modifier.padding(start = 4.dp), gap = Color.Transparent, id = if (it.you) HuddlePhotos.OWN else it.key) }
                }
            }
        }
    }
}

/**
 * A Camp moment's bubble (4.5, design 5.2, the owner's mockup C), the width of the band's lane under it: [note]'s words,
 * its sender's face in it ([CampNote.face]) and its one button ([onReply] with its cue); its tail at [tail], the sender's
 * face's x in the lane (else the lane's end), the bubble's end [BUBBLE_REACH] past it where it fits; [down], the tail
 * under it, pointing down, at [tail] from the start ([CampAddedFace]). It pops from its tail, shows for its time, then
 * goes ([onGone]); with animations removed it only fades. TalkBack hears it from a live region when it should
 * ([CampNote.announce]), else passes over it, as over a reaction.
 */
@Composable
fun CampBubble(note: CampNote, tail: Float?, onReply: (String) -> Unit, modifier: Modifier = Modifier, down: Boolean = false, onGone: () -> Unit) {
    val reduced = LocalReducedMotion.current
    val coral = LocalBrandColors.current.highlight
    val flip = down && LocalLayoutDirection.current == LayoutDirection.Rtl
    val come = remember { Animatable(0f) }
    val go = remember { Animatable(0f) }
    LaunchedEffect(Unit) {
        come.animateTo(1f, tween(BUBBLE_IN_MS, easing = Motion.Pop))
        delay(note.ms - BUBBLE_IN_MS)
        go.animateTo(1f, tween(BUBBLE_OUT_MS, easing = Motion.Standard))
        onGone()
    }
    val ground = if (note.loud) lerp(HuddleCardGround, coral, 0.45f) else HuddleCardGround
    val measurer = rememberTextMeasurer()
    val style = MaterialTheme.typography.labelLarge
    // The words' room, from their first layout.
    var width by remember { mutableIntStateOf(0) }
    Layout(
        content = {
            Box(
                Modifier
                    .testTag(CAMP_BUBBLE_TAG)
                    .background(
                        Brush.horizontalGradient(
                            when {
                                note.loud -> listOf(ground, HuddleCardGround)
                                note.dedication -> listOf(HuddleCardGround, lerp(HuddleCardGround, HuddleGold, 0.28f))
                                else -> listOf(ground, ground)
                            },
                        ),
                        RoundedCornerShape(16.dp),
                    )
                    .border(1.dp, if (note.dedication) HuddleGold.copy(alpha = 0.35f) else BrandLilac.copy(alpha = 0.1f), RoundedCornerShape(16.dp))
                    .heightIn(min = 30.dp)
                    .padding(start = if (note.face != null) 4.dp else 12.dp, end = if (note.reply != null) 4.dp else 12.dp, top = 3.dp, bottom = 3.dp),
            ) {
                if (note.announce) {
                    Box(
                        Modifier.matchParentSize().semantics {
                            liveRegion = LiveRegionMode.Polite
                            contentDescription = note.words
                        },
                    )
                }
                Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(7.dp), modifier = Modifier.align(Alignment.CenterStart)) {
                    note.face?.let { FriendFace(it.name, if (it.you) OwnFaceColor else friendColor(it.key), 22.dp, gap = Color.Transparent, id = if (it.you) HuddlePhotos.OWN else it.key) }
                    Text(
                        remember(note, width) { if (width > 0) campWords(note, measurer, style, width) else note.words },
                        style = style,
                        color = BrandLilac,
                        maxLines = BUBBLE_LINES,
                        overflow = TextOverflow.Ellipsis,
                        onTextLayout = { width = it.layoutInput.constraints.maxWidth },
                        modifier = Modifier.weight(1f, fill = false).clearAndSetSemantics {},
                    )
                    note.reply?.let { code ->
                        Text(
                            stringResource(if (code == "hello") Res.string.camp_say_hi else Res.string.camp_thanks),
                            style = MaterialTheme.typography.labelLarge.copy(fontWeight = FontWeight.Bold),
                            color = BrandInk,
                            maxLines = 1,
                            modifier = Modifier.clip(CircleShape).clickable(role = Role.Button) { onReply(code) }.minimumInteractiveComponentSize().background(BrandLilac, CircleShape).padding(horizontal = 10.dp, vertical = 3.dp),
                        )
                    }
                }
            }
            Box(
                Modifier
                    .testTag(CAMP_BUBBLE_TAIL_TAG)
                    .size(12.dp, 7.dp)
                    .graphicsLayer { rotationZ = if (down) 180f else 0f }
                    .background(ground, GenericShape { size, _ ->
                        moveTo(size.width / 2, 0f)
                        lineTo(size.width, size.height)
                        lineTo(0f, size.height)
                        close()
                    }),
            )
        },
        modifier = modifier.fillMaxWidth().graphicsLayer {
            transformOrigin = TransformOrigin((tail?.let { if (flip) size.width - it else it } ?: (size.width - BUBBLE_REACH.toPx())) / size.width, if (down) 1f else 0f)
            alpha = minOf(1f, come.value) * (1f - go.value)
            if (reduced) return@graphicsLayer
            val pop = (0.4f + 0.6f * come.value) * (1f - 0.06f * go.value)
            scaleX = pop
            scaleY = pop
            translationY = -8.dp.toPx() * go.value
        },
    ) { (body, point), constraints ->
        val edge = 2.dp.roundToPx()
        val bubble = body.measure(Constraints(maxWidth = (constraints.maxWidth - 2 * edge).coerceAtLeast(0)))
        val tip = point.measure(Constraints())
        val at = tail?.let { if (flip) constraints.maxWidth - it else it }?.roundToInt() ?: (constraints.maxWidth - BUBBLE_REACH.roundToPx())
        val left = (at + BUBBLE_REACH.roundToPx() - bubble.width).coerceIn(edge, (constraints.maxWidth - edge - bubble.width).coerceAtLeast(edge))
        layout(constraints.maxWidth, tip.height + bubble.height) {
            bubble.place(left, if (down) 0 else tip.height - 1)
            tip.place(at - tip.width / 2, if (down) bubble.height - 1 else 0)
        }
    }
}

/**
 * The Camp's rain over the whole player (4.5, design 5.3): a celebration's 🍻 or 🤘 ([CELEBRATE_EMOJI]), or the host's
 * closing line (design 3.7, [CLOSING_WORDS]) big with its emoji ([CLOSING_EMOJI]) raining ([CampRain]), the newest in
 * place of the one before. The closing line comes as the Camp ends here, so it shows then, the player's Camp gone under it.
 */
@Composable
fun CampRainHost() {
    val camp = rememberCamp()
    var rain by remember { mutableStateOf<IndexedValue<CampMoment>?>(null) }
    // Never back to 1, as the bubble's (CampHeader).
    var rains by remember { mutableIntStateOf(0) }
    LaunchedEffect(camp) {
        camp.moments.collect { moment ->
            if (moment is CampMoment.Celebrated && moment.code in CELEBRATE_EMOJI || moment is CampMoment.Closed && moment.code in Messages.CAMP_CLOSERS) rain = IndexedValue(++rains, moment)
        }
    }
    rain?.let { (n, moment) ->
        key(n) {
            when (moment) {
                is CampMoment.Closed -> CampRain(CLOSING_EMOJI.getValue(moment.code), stringResource(CLOSING_WORDS[Messages.CAMP_CLOSERS.indexOf(moment.code)])) { if (rain?.index == n) rain = null }
                is CampMoment.Celebrated -> CampRain(CELEBRATE_EMOJI.getValue(moment.code), null) { if (rain?.index == n) rain = null }
                else -> Unit
            }
        }
    }
}

/**
 * Emoji rain over the whole player (4.5, design 5.3, the owner's mockup): [RAIN_DROPS] [emoji] ([RAIN_CLOSING] under a
 * closing line), each its own size, place, speed and spin, fall from above the top, bounce twice on a floor of their own
 * near the foot, and fade from [RAIN_MS] for [RAIN_FADE_MS]; then it is gone ([onGone]). All on one Canvas moved by its
 * transforms alone, so nothing recomposes while it falls. With animations removed [RAIN_STILL] drops hold still. The
 * closing [line] (design 3.7) shows big in the middle, fading with them, and TalkBack hears it. Touches pass through.
 */
@Composable
fun CampRain(emoji: String, line: String?, onGone: () -> Unit) {
    val reduced = LocalReducedMotion.current
    val time = remember { Animatable(0f) }
    LaunchedEffect(Unit) {
        time.animateTo((RAIN_MS + RAIN_FADE_MS).toFloat(), tween(RAIN_MS + RAIN_FADE_MS, easing = LinearEasing))
        onGone()
    }
    val measurer = rememberTextMeasurer()
    val density = LocalDensity.current
    val drop = remember(emoji, density) { measurer.measure(emoji, TextStyle(fontSize = with(density) { RAIN_DROP.toSp() })) }
    // Each drop's size, place across, height, sideways and downward speed, tilt, spin and floor, from 0 to 1.
    val drops = remember { List(if (reduced) RAIN_STILL else if (line != null) RAIN_CLOSING else RAIN_DROPS) { FloatArray(8) { Random.nextFloat() } } }
    Box(Modifier.fillMaxSize().graphicsLayer { alpha = (1f - (time.value - RAIN_MS) / RAIN_FADE_MS).coerceIn(0f, 1f) }) {
        Canvas(Modifier.fillMaxSize()) {
            val unit = 1.dp.toPx()
            drops.forEach { d ->
                val grow = (26f + 14f * d[0]) / RAIN_DROP.value
                val box = RAIN_DROP.toPx() * grow
                var x = (8f + d[1] * (size.width / unit - 56f)) * unit
                var y = if (reduced) (80f + d[2] * (size.height / unit - 280f)) * unit else -(50f + 270f * d[2]) * unit
                var turn = -25f + 50f * d[5]
                if (!reduced) {
                    // The mockup's steps: gravity, and two bounces off the floor, each losing most of its speed.
                    var vx = (-40f + 80f * d[3]) * unit
                    var vy = 140f * d[4] * unit
                    var spin = -140f + 280f * d[6]
                    val floor = size.height - (46f + 64f * d[7]) * unit - box
                    var bounces = 0
                    repeat((time.value * RAIN_STEPS / 1_000).toInt()) {
                        vy += RAIN_FALL * unit / RAIN_STEPS
                        x += vx / RAIN_STEPS
                        y += vy / RAIN_STEPS
                        turn += spin / RAIN_STEPS
                        if (y > floor && vy > 0 && bounces < 2) {
                            y = floor
                            vy *= -0.36f
                            vx *= 0.6f
                            spin *= 0.4f
                            bounces++
                        }
                    }
                }
                withTransform({
                    translate(x, y)
                    rotate(turn, Offset(box / 2, box / 2))
                    scale(grow, grow, Offset.Zero)
                }) { drawText(drop) }
            }
        }
        line?.let {
            Text(
                it,
                style = CampLine,
                color = BrandLilac,
                textAlign = TextAlign.Center,
                modifier = Modifier
                    .align(Alignment.Center)
                    .padding(horizontal = 24.dp)
                    .background(HuddleCardGround.copy(alpha = 0.92f), RoundedCornerShape(24.dp))
                    .padding(horizontal = 20.dp, vertical = 14.dp)
                    .semantics { liveRegion = LiveRegionMode.Polite },
            )
        }
    }
}

/**
 * The song's details under the cover: [details] (the title and its links, the chips), then the [seek] bar (with the
 * part's A and B handles over it, their stems reaching into it) and its times, one under the other; each a slot of its
 * own, so what one reads recomposes it alone. In a Camp the reaction picker opens over them ([CampPickerLayer]).
 */
@Composable
fun CampDetails(details: @Composable () -> Unit, seek: @Composable () -> Unit) {
    Column(Modifier.fillMaxWidth()) {
        details()
        seek()
    }
}

/**
 * "✉ For Auk, from Wren" under the artist while a dedicated song plays in [view]'s Camp (4.5, design 3.2, the owner's
 * mockup), or "Wren dedicates this to you", each by the name this phone ([huddle]) knows them by ([campReactor]). The song
 * playing now as the Camp walks on ([rememberCampPlaying]). Nothing for a song with no dedication, nor
 * for someone this phone does not know.
 */
@Composable
fun CampDedicationChip(view: CampView, huddle: HuddleState) {
    val playing = rememberCampPlaying(view.timeline) ?: return
    val (from, to) = campDedication(playing, view, huddle) ?: return
    val name = if (from.you) stringResource(Res.string.camp_you) else from.name
    val brand = LocalBrandColors.current
    Box(contentAlignment = Alignment.Center, modifier = Modifier.fillMaxWidth().padding(top = 8.dp)) {
        Row(
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(6.dp),
            modifier = Modifier.heightIn(min = 28.dp).background(brand.highlightContainer, RoundedCornerShape(14.dp)).padding(start = 8.dp, end = 12.dp),
        ) {
            Icon(painterOf(glyph(Glyph.MAIL)), null, tint = brand.onHighlightContainer, modifier = Modifier.size(16.dp))
            Text(
                if (to.you) stringResource(Res.string.camp_dedicates_you, name) else stringResource(Res.string.camp_dedicated, to.name, name),
                style = MaterialTheme.typography.labelLarge.copy(fontWeight = FontWeight.SemiBold),
                color = brand.onHighlightContainer,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis,
            )
        }
    }
}

/**
 * The face of who added the song playing in [view]'s Camp ([campAdder]), at the start of the title's row (design 1B, the
 * owner on 4.5); TalkBack reads it as "added by Wren". As each song starts, "added by Wren", or "added by you", floats
 * just above the face, between the cover and the title (over the cover's foot only where the cover fills its box), for
 * [ADDED_MS] in the Camp's bubble, its tail down at the face, taking no room; again at a tap on the face. A dedicated
 * song shows no bubble and takes no tap where its chip names who added it ([campDedication]). The bubble is decorative
 * to TalkBack, which reads the face.
 */
@Composable
fun CampAddedFace(view: CampView, huddle: HuddleState, modifier: Modifier) {
    val playing = rememberCampPlaying(view.timeline) ?: return
    val face = campAdder(playing, view, huddle) ?: return
    val words = if (face.you) stringResource(Res.string.camp_added_by_you) else stringResource(Res.string.camp_added_by, face.name)
    val named = campDedication(playing, view, huddle) != null
    var again by remember { mutableIntStateOf(0) }
    Box(modifier) {
        FriendFace(
            face.name,
            if (face.you) OwnFaceColor else friendColor(face.key),
            24.dp,
            Modifier
                .minimumInteractiveComponentSize()
                .clip(CircleShape)
                .then(if (!named) Modifier.clickable(role = Role.Button) { again++ } else Modifier)
                .clearAndSetSemantics { contentDescription = words },
            id = if (face.you) HuddlePhotos.OWN else face.key,
        )
        // Each song as it starts, by its hash, its Timeline entry and who added it; a lane of no size, the bubble standing on it.
        if (!named) {
            key(playing.hash, playing.c, playing.by, again) {
                var shown by remember { mutableStateOf(true) }
                if (shown) {
                    CampBubble(
                        CampNote(words, face, ADDED_MS),
                        with(LocalDensity.current) { (TOUCH / 2).toPx() },
                        onReply = {},
                        down = true,
                        modifier = Modifier.layout { measurable, constraints ->
                            val bubble = measurable.measure(constraints.copy(minHeight = 0, maxHeight = Constraints.Infinity))
                            layout(0, 0) { bubble.place(if (layoutDirection == LayoutDirection.Rtl) -bubble.width else 0, -bubble.height) }
                        },
                    ) { shown = false }
                }
            }
        }
    }
}

/**
 * [state] moved on to the song really playing ([rebased]), read again as each song ends (4.5): the dedication chip and
 * Skip? follow the song itself as the Camp walks on, not the last state's head. A song of unknown length plays on
 * ([campPlace]) until a new state, so it is read once.
 */
@Composable
fun rememberCampPlaying(state: Message.CampState?): Message.CampState? {
    val camp = rememberCamp()
    return produceState(remember(state) { state?.rebased(camp.serverNow() ?: Clock.System.now().toEpochMilliseconds()) }, state) {
        while (true) {
            val now = state?.rebased(camp.serverNow() ?: Clock.System.now().toEpochMilliseconds())
            value = now
            val song = now?.song?.takeIf { now.playing && it.durationMs > 0 } ?: break
            delay((song.durationMs - now.positionMs).coerceAtLeast(0) + 1)
        }
    }.value
}

/**
 * The react button at the end of the title row (4.5, design 5.1, the owner's mockup): opens or closes the picker ([open],
 * [onOpen], [CampPickerLayer]). Nothing for a Camp that does not react ([campReacts]). TalkBack reads it by name.
 */
@Composable
fun CampReactButton(view: CampView, open: Boolean, onOpen: (Boolean) -> Unit) {
    if (!campReacts(view, rememberHuddleState() ?: HuddleState())) return
    ChromeIconButton(if (open) glyph(Glyph.CLOSE) else glyph(Glyph.ADD_REACTION), stringResource(if (open) Res.string.camp_react_close else Res.string.camp_react), { onOpen(!open) })
}

/**
 * Over the player's details and its two rows, drawn after them (4.5, design 5.1): while [open], a catcher as big as the
 * player's middle, so a tap anywhere but the picker closes it and reaches nothing under it (Play), Back too; and the
 * picker ([CampReactionPicker]) hanging 8 dp under [top], the title row's foot, never past [foot], the Camp row's (both
 * in pixels in this layer), nor off the layer, its rows scrolling inside it when they do not fit; its hearts and phrases
 * only in a Camp with its [social] side ([campSocial]). A Camp that stops taking reactions with it
 * open (a member's host leaves their friends, or goes back to a KJB that sends none on) closes it: it never shows open
 * again by itself. Not before the Huddle is read, so a screen rebuilt with it open keeps it open.
 */
@Composable
fun CampPickerLayer(view: CampView, social: Boolean, open: Boolean, onOpen: (Boolean) -> Unit, top: Int, foot: Int) {
    val loaded = rememberHuddleState()
    val stops = loaded != null && !campReacts(view, loaded)
    LaunchedEffect(stops) { if (stops) onOpen(false) }
    BackHandler(open) { onOpen(false) }
    // It opens with the other twelve hidden.
    var more by remember(open) { mutableStateOf(false) }
    BoxWithConstraints(Modifier.fillMaxSize()) {
        if (open) {
            Box(
                Modifier.fillMaxSize().pointerInput(onOpen) {
                    awaitEachGesture {
                        awaitFirstDown(requireUnconsumed = false).consume()
                        onOpen(false)
                    }
                },
            )
        }
        CampReactionPicker(
            view,
            social,
            open,
            more,
            { more = it },
            { onOpen(false) },
            Modifier
                .offset { IntOffset(0, top) }
                .padding(start = 20.dp, top = 8.dp, end = 20.dp)
                .heightIn(max = with(LocalDensity.current) { minOf(foot.toDp(), maxHeight) - top.toDp() - 8.dp }.coerceAtLeast(0.dp)),
        )
    }
}

/**
 * The reaction picker the react button opens ([CampReactButton]; 4.4, rx2, the owner's layout B): this phone's six most sent
 * ([campReactionRows], as they were when it opened) and, with [more], the other twelve in two rows of six under them, in
 * its columns ([onMore] for More or Fewer), then in a Camp with its [social] side (4.5, design 5.1) the heart row
 * ([Messages.CAMP_HEARTS], always in its own row); each a tap to send. Under them, in a [social] Camp, the phrases in one
 * row that scrolls across: the six lines, the swear lines or with Clean words on their clean twins ([cueWords]), Skip? for
 * a member (one a song as the Camp plays it, greyed once asked until another plays; one that does not reach the host says
 * so and stays), then Celebrate with 🍻 and 🤘; a tap sends its cue and closes it
 * ([onClose]). A member whose host is before 4.5 reads in their place that the host needs a KJB update for them.
 * The player hangs it from the title row ([CampPickerLayer]);
 * rows that do not fit scroll inside it. A touch anywhere on it is its own, between its round emoji too, never what is
 * under it. Each emoji holds still on its Noto art's first frame and plays it once a tap ([ReactionEmoji]); TalkBack
 * reads each button by name. Composed for the whole Camp and shown while [open], so the settings and the Huddle are as a
 * rule read before it opens: it opens on this phone's own order. Open before the settings are read, it has the default
 * order and the clean lines until they are. Nothing for a Camp that does not react ([campReacts]).
 */
@Composable
fun CampReactionPicker(view: CampView, social: Boolean, open: Boolean, more: Boolean, onMore: (Boolean) -> Unit, onClose: () -> Unit, modifier: Modifier) {
    val camp = rememberCamp()
    val huddle = rememberHuddleState() ?: HuddleState()
    val scope = rememberCoroutineScope()
    val toasts = LocalToasts.current
    // Its rows as this phone's counts were when it opened, once they are read: a picker open again after the screen is
    // rebuilt never keeps the defaults shown while they are read.
    val store = rememberSettingsStore()
    val settings by store.settings.collectAsStateWithLifecycle(initialValue = null)
    val rows = remember(open, settings != null) { campReactionRows(settings?.camp?.reactionsSent.orEmpty()) }
    // One Skip? a song (design 2.5), a picker closed and opened again too: the song playing as the Camp walked on, which
    // is how the Camp counts asks.
    val playing = rememberCampPlaying(view.state)
    // Grey from the tap, but only an ask that went stays grey on a rebuilt screen: one rebuilt mid-ask never sent it.
    var asked by rememberSaveable(playing?.hash, playing?.c, playing?.cn) { mutableStateOf(false) }
    var asking by remember(playing?.hash, playing?.c, playing?.cn) { mutableStateOf(false) }
    if (!open || !campReacts(view, huddle)) return
    // Clean until the settings are read.
    val clean = settings?.camp?.cleanWords != false
    // Rows of seven cells, 44 by 48 dp (the owner's mockup), in the same columns: the first row's six and More, the other
    // twelve six to a row under them, More's place left empty. Narrower only where the cover is too narrow for seven, so
    // each row always fits: 36 dp on the narrowest, still wider than the 32 dp emoji.
    Column(
        modifier
            .testTag(CAMP_PICKER_TAG)
            // Solid: over the artist and the seek bar, what is under it would show through.
            .background(HuddleCardGround, RoundedCornerShape(28.dp))
            .clip(RoundedCornerShape(28.dp))
            .pointerInput(Unit) { awaitEachGesture { awaitFirstDown(requireUnconsumed = false) } }
            .verticalScroll(rememberScrollState())
            .padding(vertical = 2.dp),
    ) {
        (if (more) rows + listOfNotNull(Messages.CAMP_HEARTS.takeIf { social }) else rows.take(1)).forEachIndexed { n, row ->
            Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.SpaceEvenly) {
                row.forEach { emoji ->
                    val label = stringResource(REACTION_WORDS.getOrNull(Messages.CAMP_REACTIONS.indexOf(emoji)) ?: HEART_WORDS[Messages.CAMP_HEARTS.indexOf(emoji)])
                    // Its taps so far: each plays its emoji once. The emoji's own, not its place's: rows read again after a
                    // picker restored open would hand them to another.
                    var taps by remember(emoji) { mutableIntStateOf(0) }
                    Box(
                        contentAlignment = Alignment.Center,
                        modifier = Modifier
                            .weight(1f, fill = false)
                            .size(44.dp, 48.dp)
                            .clip(CircleShape)
                            .clickable(role = Role.Button) {
                                taps++
                                scope.launch {
                                    // Each one sent counts on this phone alone, for the first row the next time it opens.
                                    if (camp.react(emoji)) store.update { it.copy(camp = it.camp.copy(reactionsSent = it.camp.reactionsSent + (emoji to (it.camp.reactionsSent[emoji] ?: 0) + 1))) }
                                }
                            }
                            .clearAndSetSemantics {
                                contentDescription = label
                                role = Role.Button
                            },
                    ) { ReactionEmoji(emoji, taps) }
                }
                if (n == 0) {
                    val label = stringResource(if (more) Res.string.camp_react_fewer else Res.string.camp_react_more)
                    Box(
                        contentAlignment = Alignment.Center,
                        modifier = Modifier
                            .weight(1f, fill = false)
                            .size(44.dp, 48.dp)
                            .clip(CircleShape)
                            .clickable(role = Role.Button) { onMore(!more) }
                            .clearAndSetSemantics {
                                contentDescription = label
                                role = Role.Button
                            },
                    ) { Icon(painterOf(if (more) glyph(Glyph.EXPAND_LESS) else glyph(Glyph.EXPAND_MORE)), contentDescription = null, tint = BrandLilac, modifier = Modifier.size(22.dp)) }
                } else {
                    Spacer(Modifier.weight(1f, fill = false).size(44.dp, 48.dp))
                }
            }
        }
        if (social) {
            HorizontalDivider(color = BrandLilac.copy(alpha = 0.1f))
            Row(
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(6.dp),
                modifier = Modifier.fillMaxWidth().horizontalScroll(rememberScrollState()).padding(horizontal = 14.dp),
            ) {
                // Messages.CAMP_CUES opens with the six lines.
                (Messages.CAMP_CUES.take(6) + (if (clean) CLEAN_TWINS.values.distinct() else CLEAN_TWINS.keys) + listOfNotNull("skip".takeIf { view.phase != CampPhase.HOSTING })).forEach { code ->
                    val words = cueWords(code, clean) ?: return@forEach
                    val skip = code == "skip"
                    Text(
                        stringResource(words),
                        style = MaterialTheme.typography.labelLarge,
                        color = BrandLilac.copy(alpha = if (skip && (asked || asking)) 0.38f else 1f),
                        maxLines = 1,
                        modifier = Modifier
                            .clip(CircleShape)
                            .clickable(enabled = !(skip && (asked || asking)), role = Role.Button) {
                                // Set at the tap: a second in the same frame asks nothing.
                                if (skip && (asked || asking)) return@clickable
                                if (skip) asking = true
                                onClose()
                                scope.launch {
                                    if (!skip) {
                                        camp.cue(code)
                                    } else if (camp.askSkip()) {
                                        asked = true
                                    } else {
                                        asking = false
                                        toasts.show(Toast(getString(Res.string.camp_skip_lost, view.hostName.orEmpty()), glyph(Glyph.SKIP_NEXT_FILL)))
                                    }
                                }
                            }
                            .heightIn(min = 48.dp)
                            .padding(vertical = 7.dp)
                            .background(BrandLilac.copy(alpha = 0.1f), CircleShape)
                            .padding(horizontal = 11.dp, vertical = 8.dp),
                    )
                }
                Text(stringResource(Res.string.camp_celebrate), style = MaterialTheme.typography.labelLarge, color = BrandLilac.copy(alpha = 0.7f), maxLines = 1, modifier = Modifier.padding(start = 8.dp, end = 2.dp))
                CELEBRATE_EMOJI.forEach { (code, emoji) ->
                    val label = stringResource(Res.string.camp_celebrate_with, emoji)
                    Box(
                        contentAlignment = Alignment.Center,
                        modifier = Modifier
                            .size(44.dp, 48.dp)
                            .clip(CircleShape)
                            .clickable(role = Role.Button) {
                                onClose()
                                scope.launch { camp.cue(code) }
                            }
                            .clearAndSetSemantics {
                                contentDescription = label
                                role = Role.Button
                            },
                    ) { ReactionEmoji(emoji, 0, 26.dp) }
                }
            }
        } else if (view.phase != CampPhase.HOSTING) {
            HorizontalDivider(color = BrandLilac.copy(alpha = 0.1f))
            Text(
                stringResource(Res.string.camp_host_old_social, view.hostName.orEmpty()),
                style = MaterialTheme.typography.bodyMedium,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
                modifier = Modifier.padding(horizontal = 14.dp, vertical = 12.dp),
            )
        }
    }
}

/**
 * A reaction's [emoji] as Google's Noto Animated Emoji plays it (4.4, rx2; [REACTION_ART]): in a bubble, looping while it
 * shows; in the picker (4.4, rp2, the owner: hold still, animate only when tapped), still on its first frame, playing
 * once each time [taps], its cell's taps so far, goes up (from its start again if it still plays), then still again. The
 * pig face, which Noto does not animate, is its still Noto image bouncing (the owner's mockup). With animations removed,
 * should its animation not load, or for a reaction no phone offers any more ([Messages.CAMP_REACTIONS_RETIRED]), the plain
 * emoji, still; so is a heart ([Messages.CAMP_HEARTS], 4.5), which has no art here. All keep their [size] (32 dp, or 24 dp in an Insights chip) at every font, like an icon, so none is
 * cut by its cell. Decorative: its button or bubble says it.
 */
@Composable
fun ReactionEmoji(emoji: String, taps: Int? = null, size: Dp = 32.dp) {
    val art = REACTION_ART.getOrNull(Messages.CAMP_REACTIONS.indexOf(emoji))
    var failed by remember(emoji) { mutableStateOf(false) }
    val still = if (emoji == "🐷" && art != null) reactionStill(art) else null
    when {
        art == null || failed || LocalReducedMotion.current || emoji == "🐷" && still == null -> {
            // An emoji draws its own colours: the ink is the Camp card's, as on its ground.
            with(LocalDensity.current) { Text(emoji, fontSize = (size - 6.dp).toSp(), lineHeight = size.toSp(), color = BrandLilac) }
        }
        // The pig face, Noto's still image.
        still != null -> {
            // Two hops with a tilt about its chin, then a moment still: every 1.6 s in a bubble, once a tap in the picker.
            // In dp up, and in degrees.
            val lift = remember { Animatable(0f) }
            val tilt = remember { Animatable(0f) }
            LaunchedEffect(taps) {
                if (taps == 0) return@LaunchedEffect
                launch {
                    lift.animateTo(
                        0f,
                        keyframes {
                            durationMillis = PIG_FACE_MS
                            0f at 0 using FastOutSlowInEasing
                            -3f at 320 using FastOutSlowInEasing
                            0f at 640 using FastOutSlowInEasing
                            -2f at 960 using FastOutSlowInEasing
                            0f at 1_280 using FastOutSlowInEasing
                        }.let { if (taps == null) infiniteRepeatable(it) else it },
                    )
                }
                launch {
                    tilt.animateTo(
                        0f,
                        keyframes {
                            durationMillis = PIG_FACE_MS
                            0f at 0 using FastOutSlowInEasing
                            -6f at 320 using FastOutSlowInEasing
                            5f at 640 using FastOutSlowInEasing
                            -3f at 960 using FastOutSlowInEasing
                            2f at 1_280 using FastOutSlowInEasing
                        }.let { if (taps == null) infiniteRepeatable(it) else it },
                    )
                }
            }
            Image(
                still,
                contentDescription = null,
                modifier = Modifier.size(size).graphicsLayer {
                    transformOrigin = TransformOrigin(0.5f, 0.9f)
                    translationY = lift.value.dp.toPx()
                    rotationZ = tilt.value
                },
            )
        }
        else -> ReactionPlay(art, taps, size) { failed = true }
    }
}

/** Start a Camp's own button in the player's top bar (button B, item 127): a small campfire next to "⋯". */
@Composable
fun CampfireButton(onClick: () -> Unit) {
    ChromeIconButton(glyph(Glyph.LOCAL_FIRE_DEPARTMENT), stringResource(Res.string.camp_start), onClick, tint = LocalBrandColors.current.highlight)
}

// Bars

/**
 * The Camp's bars, above the Now bar and at the top of the player: Rejoin while this phone plays its own music in a Camp
 * ("Camp with <host> is playing", spec 2.5); while other music plays on for the Camp's song (4.3), "Getting <song> from
 * <host>" over how much of it came ([campGetting]), or "Playing your music" when nothing comes; with nothing loaded either,
 * why it does not come. Then the host's one banner
 * at a time (4.5, design 5.3): the asks to skip the Camp shows ([CampView.skipAsks]) first, as its song plays now, Keep
 * or Skip; else the first suggestion, Not now or Add, one answer each. None on a phone without the Camp ([UiFeatures.camp]).
 */
@Composable
fun CampBars() {
    val graph = LocalUiGraph.current
    if (!graph.features.camp) return
    val camp = rememberCamp()
    val view = rememberCampView()
    val incoming by remember(graph) { graph.songFiles.incoming }.collectAsStateWithLifecycle()
    val streaming by remember(graph) { graph.songFiles.streaming }.collectAsStateWithLifecycle()
    val now by rememberNow()
    val toasts = LocalToasts.current
    val scope = rememberCoroutineScope()
    if (campRejoin(view)) {
        CampBar(
            if (view.phase == CampPhase.HOSTING) stringResource(Res.string.camp_rejoin_yours) else stringResource(Res.string.camp_rejoin_line, view.hostName.orEmpty()),
            stringResource(Res.string.camp_rejoin),
        ) {
            scope.launch {
                camp.rejoin()
                toasts.show(Toast(getString(Res.string.camp_back), glyph(Glyph.LOCAL_FIRE_DEPARTMENT)))
            }
        }
    }
    if (view.filling && campPlayer(view)) {
        val place = view.state?.let { state -> campPlace(state, camp.serverNow() ?: now) }
        val getting = campGetting(view, place?.song, place?.hash, incoming, streaming)
        if (getting == null) {
            val ui by remember(graph) { graph.player }.ui.collectAsStateWithLifecycle()
            val wait = campNoSong(view, place?.hash, incoming, streaming)
            when {
                ui != null -> stringResource(Res.string.camp_filling)
                wait == CampWait.NOT_HERE -> place?.let { "${it.song.title} · ${campWaitText(wait)}" }
                else -> wait?.let { campWaitText(it, view.hostName.orEmpty()) }
            }?.let { CampBar(it, action = null, onClick = null) }
        } else {
            CampBar(
                stringResource(Res.string.camp_getting, getting.song.title, getting.from),
                action = null,
                below = { SungBar(getting.progress, Modifier.padding(top = 6.dp).fillMaxWidth(), height = 4.dp) },
                onClick = null,
            )
        }
    }
    val asks = view.skipAsks.takeIf { view.phase == CampPhase.HOSTING }.orEmpty()
    val suggestion = view.suggestions.firstOrNull()?.takeIf { view.phase == CampPhase.HOSTING }
    if (asks.isNotEmpty()) {
        CampBar(
            stringResource(Res.string.camp_skip_wants, plainNumber(asks.size.toLong()), plainNumber(1L + view.state?.members.orEmpty().size)),
            stringResource(Res.string.camp_skip),
            below = {
                Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(6.dp), modifier = Modifier.padding(top = 2.dp)) {
                    // The line after them names them.
                    Row(horizontalArrangement = Arrangement.spacedBy(-STACK_OVERLAP), modifier = Modifier.clearAndSetSemantics {}) {
                        asks.forEach { ask -> FriendFace(ask.name, friendColor(ask.friendId), 22.dp, gap = HuddleCardGround, id = ask.friendId) }
                    }
                    Text(stringResource(Res.string.camp_skip_asked, nameList(asks.map { it.name })), style = MaterialTheme.typography.bodySmall, color = CampEmberInk.copy(alpha = 0.8f))
                }
            },
            second = stringResource(Res.string.camp_keep),
            onSecond = { scope.launch { camp.answerSkip(false) } },
        ) { scope.launch { camp.answerSkip(true) } }
    } else if (suggestion != null) {
        val song = suggestion.song.song
        // Set at the tap: the Camp answers the first listed, so a second tap before the banner shows the next would answer
        // that one too.
        var answered by remember(suggestion.id) { mutableStateOf(false) }
        val answer = { add: Boolean ->
            if (!answered) {
                answered = true
                scope.launch {
                    camp.answerSuggestion(add)
                    if (add) toasts.show(Toast(getString(Res.string.camp_suggest_added, song.title), glyph(Glyph.PLAYLIST_ADD)))
                }
            }
        }
        CampBar(
            stringResource(Res.string.camp_suggests, suggestion.name, song.title),
            stringResource(Res.string.lib_add),
            below = song.artist?.let { artist -> { Text(artist, style = MaterialTheme.typography.bodySmall, color = CampEmberInk.copy(alpha = 0.8f)) } },
            second = stringResource(Res.string.camp_not_now),
            onSecond = { answer(false) },
        ) { answer(true) }
    }
}

/**
 * A slim warm bar with the campfire and its [text] (wrapping, never cut), and an [action] pill when a tap does [onClick];
 * [below] it, a line of its own (how much of a song came). With a [second] action ([onSecond]; 4.5, the host's banners)
 * each pill is a button of its own, the [action] filled. Its words without a tap are said once as they come (TalkBack).
 */
@Composable
fun CampBar(text: String, action: String?, below: (@Composable () -> Unit)? = null, second: String? = null, onSecond: (() -> Unit)? = null, onClick: (() -> Unit)?) {
    DarkGround {
        Row(
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(8.dp),
            modifier = Modifier
                .padding(horizontal = 8.dp, vertical = 4.dp)
                .fillMaxWidth()
                .clip(RoundedCornerShape(18.dp))
                .background(Brush.horizontalGradient(listOf(CampEmber, HuddleCardGround)))
                .then(if (onClick != null && second == null) Modifier.clickable(role = Role.Button, onClickLabel = action, onClick = onClick) else Modifier)
                .heightIn(min = 48.dp)
                .padding(horizontal = 14.dp, vertical = 6.dp),
        ) {
            Icon(painterOf(glyph(Glyph.LOCAL_FIRE_DEPARTMENT)), contentDescription = null, tint = HuddleGold, modifier = Modifier.size(18.dp))
            Column(Modifier.weight(1f)) {
                Text(text, style = MaterialTheme.typography.bodyMedium, color = CampEmberInk, modifier = if (onClick == null) Modifier.semantics { liveRegion = LiveRegionMode.Polite } else Modifier)
                below?.invoke()
            }
            second?.let {
                Text(
                    it,
                    style = MaterialTheme.typography.labelLarge.copy(fontWeight = FontWeight.Bold),
                    color = BrandLilac,
                    modifier = Modifier.clip(CircleShape).clickable(role = Role.Button) { onSecond?.invoke() }.minimumInteractiveComponentSize().background(BrandLilac.copy(alpha = 0.16f), CircleShape).padding(horizontal = 10.dp, vertical = 3.dp),
                )
            }
            action?.let {
                Text(
                    it,
                    style = MaterialTheme.typography.labelLarge.copy(fontWeight = FontWeight.Bold),
                    color = if (second != null) BrandInk else BrandLilac,
                    modifier = (if (second != null && onClick != null) Modifier.clip(CircleShape).clickable(role = Role.Button, onClick = onClick).minimumInteractiveComponentSize() else Modifier)
                        .background(if (second != null) BrandLilac else BrandLilac.copy(alpha = 0.16f), CircleShape)
                        .padding(horizontal = 10.dp, vertical = 3.dp),
                )
            }
        }
    }
}

// Library and the Huddle page

/**
 * The Camp's card (spec 5), at the top of Library's friends and of the Huddle page: a friend's invite ("<host> started a
 * Camp", the song, Join and Not now; Rejoin Camp after you left it), your Camp (its song, how many listen, Open the Camp),
 * or a slim row for the Camp you are in. With [start] (the Huddle page) and no Camp, "Start a Camp" for friends. None of
 * it, an invite's Join too, on a phone without the Camp ([UiFeatures.camp]).
 */
@Composable
fun CampCardHost(modifier: Modifier, start: Boolean = false) {
    val graph = LocalUiGraph.current
    if (!graph.features.camp) return
    val camp = rememberCamp()
    val view = rememberCampView()
    val nav = LocalNavigator.current
    val toasts = LocalToasts.current
    val scope = rememberCoroutineScope()
    val now by rememberNow()
    // The Camp this phone was in last, ended or left, while its recap is here (4.5, design 3.8).
    val recap by produceState<String?>(null, view.phase, view.campId) {
        value = view.campId?.takeIf { (view.phase == CampPhase.ENDED || view.phase == CampPhase.LEFT) && campRecapHere(graph.campLog, it) }
    }
    var sheet by rememberSaveable(stateSaver = CampSheetSaver) { mutableStateOf<CampSheet?>(null) }
    CampSheetsHost(sheet) { sheet = it }
    val player = { nav.show(FullScreen.Player) }
    val join = { campId: String ->
        scope.launch {
            if (camp.join(campId)) player() else toasts.show(Toast(getString(Res.string.camp_not_joined), glyph(Glyph.ERROR), Tone.ERROR))
        }
    }
    when (val card = campCard(view, now, rememberHuddleState() ?: HuddleState())) {
        // A host on a KJB before 4.4 (ss1): "Needs KJB 4.4", and a tap says who needs it.
        is CampCard.Invited -> CampCardRow(
            if (card.again) stringResource(Res.string.camp_rejoin_line, card.invite.hostName) else stringResource(Res.string.camp_queue, card.invite.hostName),
            card.invite.song,
            stringResource(if (!card.joins) Res.string.camp_host_old else if (card.again) Res.string.camp_rejoin else Res.string.camp_join),
            modifier,
            onDismiss = { camp.notNow(card.invite.campId) }.takeUnless { card.again },
        ) { if (card.joins) join(card.invite.campId) else scope.launch { toasts.show(Toast(getString(Res.string.camp_host_newer, card.invite.hostName), glyph(Glyph.ERROR), Tone.ERROR)) } }
        is CampCard.Hosting -> CampCardRow(
            stringResource(Res.string.camp_on_count, plainNumber(card.live.count.toLong())),
            card.song,
            stringResource(Res.string.camp_open),
            modifier,
            onClick = player,
        )
        is CampCard.In -> CampCardRow(stringResource(Res.string.camp_with, card.hostName), card.song, stringResource(Res.string.camp_open), modifier, onClick = player)
        null -> if (start) {
            Column(modifier, verticalArrangement = Arrangement.spacedBy(16.dp)) {
                val ui by remember(graph) { graph.player }.ui.collectAsStateWithLifecycle()
                recap?.let { campId -> CampEndedCard(view.phase == CampPhase.LEFT, view.micTo.takeIf { view.phase == CampPhase.LEFT }, Modifier, loaded = ui != null, onInsights = { nav.open(Page.CampRecaps) }.takeIf { graph.features.insights }) { nav.show(FullScreen.CampRecap(campId)) } }
                CampBandCard(stringResource(Res.string.camp_new), stringResource(Res.string.camp_start), stringResource(Res.string.camp_card_text), Modifier) {
                    LyrifyButton(stringResource(Res.string.camp_start), onClick = { sheet = CampSheet.Start() }, modifier = Modifier.weight(1f), icon = glyph(Glyph.LOCAL_FIRE_DEPARTMENT), compact = true)
                }
            }
        }
    }
}

/**
 * The Camp's card on Library and the Huddle page as one row, 64 dp (fx5, the owner's 4.2 r4 Library: the card took a
 * third of the screen): the song's cover with the campfire on its corner, [label] ("Your Camp is on · 2 listening",
 * "Kit's Camp") over "Song · Artist", each on one line, and [action] (Open, Join) as a small button. The whole row does
 * it too ([onClick]); [onDismiss] adds Not now (a friend's invite).
 */
@Composable
fun CampCardRow(label: String, song: CardSong?, action: String, modifier: Modifier, onDismiss: (() -> Unit)? = null, onClick: () -> Unit) {
    val matcher = rememberCardMatcher()
    val local = remember(matcher, song) { song?.let { (matcher?.match(it) as? Match.Found)?.song } }
    DarkGround {
        Row(
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(12.dp),
            modifier = modifier
                .fillMaxWidth()
                .clip(RoundedCornerShape(20.dp))
                .background(HuddleCardGround)
                .clickable(role = Role.Button, onClickLabel = action, onClick = onClick)
                .heightIn(min = 64.dp)
                .padding(start = 12.dp, end = 8.dp, top = 8.dp, bottom = 8.dp),
        ) {
            Box {
                FriendArt(local, LocalBrandColors.current.highlight, 40.dp, RoundedCornerShape(10.dp))
                Box(contentAlignment = Alignment.Center, modifier = Modifier.align(Alignment.BottomEnd).offset(5.dp, 5.dp).size(18.dp).background(HuddleCardGround, CircleShape)) {
                    Icon(painterOf(glyph(Glyph.LOCAL_FIRE_DEPARTMENT)), contentDescription = null, tint = HuddleGold, modifier = Modifier.size(12.dp))
                }
            }
            Column(Modifier.weight(1f)) {
                Text(label, style = MaterialTheme.typography.labelMedium.copy(fontWeight = FontWeight.Bold), color = CampEmberInk, maxLines = 1, overflow = TextOverflow.Ellipsis)
                song?.let { Text(listOfNotNull(it.title, it.artist).joinToString(" · "), style = MaterialTheme.typography.bodyMedium, color = BrandLilac, maxLines = 1, overflow = TextOverflow.Ellipsis) }
            }
            LyrifyButton(action, onClick = onClick, kind = ButtonKind.SECONDARY, compact = true)
            onDismiss?.let { ChromeIconButton(glyph(Glyph.CLOSE), stringResource(Res.string.camp_not_now), it, glass = false) }
        }
    }
}

/**
 * The Camp's card on its warm ground (the mockup's .campc): a campfire [kicker], its [title] and [line], and its buttons,
 * the next under the first where they do not fit side by side.
 */
@Composable
fun CampBandCard(kicker: String, title: String?, line: String, modifier: Modifier, actions: @Composable FlowRowScope.() -> Unit) {
    val coral = LocalBrandColors.current.highlight
    DarkGround {
        Column(
            verticalArrangement = Arrangement.spacedBy(4.dp),
            modifier = modifier
                .fillMaxWidth()
                .clip(RoundedCornerShape(28.dp))
                .background(HuddleCardGround)
                .drawBehind {
                    drawCircle(Brush.radialGradient(listOf(coral.copy(alpha = 0.3f), Color.Transparent), Offset(size.width, 0f), size.width * 0.6f), size.width * 0.6f, Offset(size.width, 0f))
                    drawCircle(Brush.radialGradient(listOf(HuddleGold.copy(alpha = 0.22f), Color.Transparent), Offset(0f, size.height), size.width * 0.5f), size.width * 0.5f, Offset(0f, size.height))
                }
                .padding(16.dp),
        ) {
            Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                Icon(painterOf(glyph(Glyph.LOCAL_FIRE_DEPARTMENT)), contentDescription = null, tint = HuddleGold, modifier = Modifier.size(16.dp))
                Text(kicker.uppercase(), style = MaterialTheme.typography.labelMedium.copy(fontWeight = FontWeight.Bold), color = CampEmberInk)
            }
            title?.let { Text(it, style = CampCardTitle, color = BrandLilac, modifier = Modifier.semantics { heading() }) }
            Text(line, style = MaterialTheme.typography.bodyMedium, color = BrandLilac.copy(alpha = 0.88f))
            FlowRow(horizontalArrangement = Arrangement.spacedBy(8.dp), verticalArrangement = Arrangement.spacedBy(8.dp), modifier = Modifier.padding(top = 10.dp), content = actions)
        }
    }
}

/**
 * The Huddle page's card once the Camp ended or you [left] it, while its recap is here (4.5, design 3.8): the song plays
 * on (not said with none [loaded]), or who has the mic you passed as you left ([micTo]); the recap is ready and the rest
 * is deleted; See the recap ([onRecap]) and, beside it, Insights' Camp recaps ([onInsights], none on a phone without
 * Insights).
 */
@Composable
fun CampEndedCard(left: Boolean, micTo: String?, modifier: Modifier, loaded: Boolean = true, onInsights: (() -> Unit)?, onRecap: () -> Unit) {
    CampBandCard(stringResource(if (left) Res.string.camp_left_card else Res.string.camp_ended_card), micTo?.let { stringResource(Res.string.camp_mic_has, it) } ?: if (loaded) stringResource(Res.string.camp_plays_on) else null, stringResource(Res.string.camp_recap_ready), modifier) {
        LyrifyButton(stringResource(Res.string.camp_see_recap), onClick = onRecap, compact = true)
        onInsights?.let { LyrifyButton(stringResource(Res.string.recap_see_insights), onClick = it, kind = ButtonKind.SECONDARY, compact = true) }
    }
}

// Once, anywhere

/**
 * The Camp in the app, once (the shell, AndroidShell.kt): what it says once as messages ("Kit is hosting now", "Auk added
 * Paper Lantern"), the Camp ending, the host's answer to a member asking to skip or to its suggestion (4.5), the sheet
 * for a song tapped in a Camp ([CampPickSheet]), and Delete mine or Keep both for another version of a Camp song once the
 * host's copy is here. None of it on a phone without the Camp ([UiFeatures.camp]).
 */
@Composable
fun CampHost() {
    val graph = LocalUiGraph.current
    if (!graph.features.camp) return
    val camp = rememberCamp()
    val view = rememberCampView()
    val toasts = LocalToasts.current
    val nav = LocalNavigator.current
    LaunchedEffect(camp) {
        camp.said.collect { said ->
            val words = when (said) {
                is CampSaid.HostingNow -> said.name?.let { getString(Res.string.camp_hosting, it) } ?: getString(Res.string.camp_hosting_you)
                is CampSaid.CouldNotReach -> getString(Res.string.camp_no_reach, said.name)
                is CampSaid.Added ->
                    if (said.more == 0) getString(Res.string.camp_added_said, said.name, said.song.title) else getPluralString(Res.plurals.camp_added_said_more, said.more, said.name, said.song.title, plainNumber(said.more.toLong()))
                is CampSaid.NotSending -> getString(Res.string.camp_not_sending, said.name)
                is CampSaid.NotAdded -> getString(Res.string.camp_not_added_said, said.song.title)
                CampSaid.EndedEmpty -> getString(Res.string.camp_ended_empty)
                // The host's skip banner and answer sheet show them.
                is CampSaid.AsksToSkip -> null
                is CampSaid.AsksToJoin -> null
                is CampSaid.Brought -> getString(Res.string.camp_brought, said.by, said.name)
                is CampSaid.Asked -> getString(Res.string.camp_bring_asked, said.host)
                is CampSaid.NotLetIn -> getString(Res.string.camp_not_let_in, said.name)
                is CampSaid.NotOpen -> getString(Res.string.camp_not_open, said.name)
                CampSaid.NoAnswer -> getString(Res.string.huddle_no_answer)
                is CampSaid.Friends -> getString(Res.string.huddle_joined, said.name)
                is CampSaid.RequestSent -> getString(Res.string.camp_request_sent, said.name)
                CampSaid.RequestTaken -> getString(Res.string.camp_request_taken)
                is CampSaid.RequestLeft -> getString(Res.string.camp_request_left, said.name)
                CampSaid.RequestEnded -> getString(Res.string.camp_request_ended)
                CampSaid.RequestsFull -> getString(Res.string.camp_requests_full, plainNumber(Camp.REQUESTS_MAX.toLong()))
                is CampSaid.RequestsStopped -> {
                    launch { if (toasts.show(Toast(getString(Res.string.camp_requests_stopped, said.name), glyph(Glyph.LOCAL_FIRE_DEPARTMENT), action = getString(Res.string.player_undo)))) camp.stopRequests(said.self, false) }
                    null
                }
            }
            words?.let { launch { toasts.show(Toast(it, glyph(Glyph.LOCAL_FIRE_DEPARTMENT))) } }
        }
    }
    // A member's Camp ended by its host, or gone quiet for good: a song loaded plays on, just for them. As a Camp ends for this
    // phone, its recap while it is here (4.5, design 3.8): over the player once the closing line has had its time, else
    // See the recap on a member's toast (a host's End and a Leave say so on their own).
    var was by remember { mutableStateOf(view.phase) }
    // The Camp just ended here, from its end until its recap opens or is offered: a screen rebuilt meanwhile, a new
    // process too (its Camp at NONE), opens that recap at once in the player, or offers it on a member's toast; another
    // Camp on its way (an invite too), or the player shut without it, drops it.
    var pending by rememberSaveable { mutableStateOf<String?>(null) }
    var inPlayer by remember { mutableStateOf(FullScreen.Player in nav.state.views) }
    LaunchedEffect(FullScreen.Player in nav.state.views) {
        if (inPlayer && FullScreen.Player !in nav.state.views) pending = null
        inPlayer = FullScreen.Player in nav.state.views
    }
    LaunchedEffect(view.phase) {
        val before = was
        was = view.phase
        if (view.phase !in listOf(CampPhase.NONE, CampPhase.ENDED, CampPhase.LEFT)) pending = null
        // A rebuilt screen finishes the end's work at once: the rain has had its time.
        val fresh = pending == null
        val over = when (view.phase) {
            // The ended state while this phone still joins is said here too, as its player may close with it; an END by [CampSaid.NotOpen].
            CampPhase.ENDED -> before in Camp.LIVE
            CampPhase.LEFT -> before in Camp.LIVE && before != CampPhase.JOINING
            else -> false
        }
        if (fresh && !over) return@LaunchedEffect
        val member = view.phase == CampPhase.ENDED && view.hostId != null
        val player = FullScreen.Player in nav.state.views
        val campId = pending ?: view.campId
        pending = campId
        val ended = Toast(if (graph.player.ui.value != null) getString(Res.string.camp_ended_by, view.hostName.orEmpty()) else getString(Res.string.camp_ended_recap), glyph(Glyph.LOCAL_FIRE_DEPARTMENT))
        if (fresh && member && player) launch { toasts.show(ended) }
        // The closing line's time from the end: a late look has already had it.
        val rain = launch { delay((RAIN_MS + RAIN_FADE_MS).toLong()) }
        val recap = campId?.takeIf { campRecapHere(graph.campLog, it) }
        if (fresh && recap != null && player) rain.join()
        pending = null
        when {
            recap != null && player && FullScreen.Player in nav.state.views -> nav.show(FullScreen.CampRecap(recap))
            !member -> Unit
            recap != null -> if (toasts.show(Toast(getString(Res.string.camp_ended_recap), glyph(Glyph.LOCAL_FIRE_DEPARTMENT), action = getString(Res.string.camp_see_recap)))) nav.show(FullScreen.CampRecap(recap))
            !player -> toasts.show(ended)
        }
    }
    // This phone's tap the Camp did nothing with, said once (18.26 item 3), not one standing as the app comes up, nor one
    // the view held while the app was away and that is old by the time it shows.
    var told by remember { mutableStateOf(view.answer) }
    LaunchedEffect(view.answer) {
        val words = view.answer?.takeIf { it != told && camp.serverNow()?.let { now -> now - it.t <= ANSWER_SAID_MS } != false }?.let { answer -> campAnswerWords(answer.outcome) }
        told = view.answer
        words?.let { toasts.show(Toast(getString(it, view.hostName.orEmpty()), glyph(Glyph.INFO))) }
    }
    // The host's answer to this member's suggestion (4.5, design 2.4), said once: not one standing as the app comes up,
    // nor again as the host's states repeat it.
    var heard by remember { mutableStateOf(view.suggestAnswer) }
    LaunchedEffect(view.suggestAnswer) {
        val answer = view.suggestAnswer?.takeIf { it != heard } ?: return@LaunchedEffect
        heard = answer
        toasts.show(Toast(getString(if (answer.added) Res.string.camp_suggest_yes else Res.string.camp_suggest_no, view.hostName.orEmpty()), if (answer.added) glyph(Glyph.PLAYLIST_ADD) else glyph(Glyph.INFO)))
    }
    CampAnswerSheets(view)
}

/**
 * Whether [campId]'s recap is here ([CampLog.recapOf]), looked for once more after the closing line's time when it is not:
 * a Camp's first look may not be written yet as it ends (4.5, design 3.8).
 */
private suspend fun campRecapHere(log: CampLog, campId: String): Boolean =
    log.recapOf(campId) != null || run {
        delay((RAIN_MS + RAIN_FADE_MS).toLong())
        log.recapOf(campId) != null
    }

/** The header's who-can-change-songs words, for the tests (fx5). */
@HiddenFromObjC
const val CAMP_WHO_TAG: String = "camp who"

/** The faces row's tag, for the device tests (CampScreenDeviceTest). */
@HiddenFromObjC
const val CAMP_FACES_TAG: String = "camp faces"

/** A reaction's tag as it floats, for the tests (CampPlayerLayoutTest); TalkBack passes over it. */
@HiddenFromObjC
const val CAMP_REACTION_TAG: String = "camp reaction"

/** The reaction picker's tag, for the tests (CampPlayerLayoutTest). */
@HiddenFromObjC
const val CAMP_PICKER_TAG: String = "camp reaction picker"

/** A Camp bubble and its tail, for the tests (CampPlayerLayoutTest). */
@HiddenFromObjC
const val CAMP_BUBBLE_TAG: String = "camp bubble"
@HiddenFromObjC
const val CAMP_BUBBLE_TAIL_TAG: String = "camp bubble tail"

/**
 * A Camp bubble shows [NOTE_MS], a dedication [DEDICATION_MS], or [DEDICATION_YOURS_MS] when it is to you (design 5.2); it
 * pops in for [BUBBLE_IN_MS] and goes in [BUBBLE_OUT_MS] (the owner's mockup), its end [BUBBLE_REACH] past its tail.
 */
private const val NOTE_MS = 3_400L
private const val DEDICATION_MS = 6_500L
private const val DEDICATION_YOURS_MS = 9_000L
private const val BUBBLE_IN_MS = 380
private const val BUBBLE_LINES = 2
private const val BUBBLE_OUT_MS = 300
private const val ADDED_MS = 4_000L
private val BUBBLE_REACH = 26.dp

/**
 * The rain (design 5.3, the owner's mockup): [RAIN_MS], then a [RAIN_FADE_MS] fade; [RAIN_DROPS] drops, [RAIN_CLOSING]
 * under a closing line, [RAIN_STILL] with animations removed, each up to [RAIN_DROP]; falling [RAIN_FALL] dp a second
 * faster each second, worked out in [RAIN_STEPS] steps a second.
 */
private const val RAIN_MS = 2_100
private const val RAIN_FADE_MS = 600
private const val RAIN_DROPS = 18
private const val RAIN_CLOSING = 22
private const val RAIN_STILL = 6
private val RAIN_DROP = 40.dp
private const val RAIN_FALL = 1_900f
private const val RAIN_STEPS = 60

/** "Turn it up 🔊" thumps the cover twice to [THUMP_SCALE], [THUMP_MS] each (the owner's mockup). */
private const val THUMP_SCALE = 1.025f
private const val THUMP_MS = 460

/** A reaction rises and fades in [REACTION_MS], swaying [REACTION_SWAY] each way; with animations removed it shows [REACTION_STILL_MS]. */
private const val REACTION_MS = 2_300
private const val REACTION_STILL_MS = 1_200
private val REACTION_SWAY = 14.dp

/** The pig face's bounce, as long as the owner's mockup's. */
private const val PIG_FACE_MS = 1_600

/**
 * The picker's three rows (4.4, rx2, the owner's layout B): this phone's six most [sent] of [Messages.CAMP_REACTIONS], ties
 * and the never sent in the list's order (so a new phone shows 4.3's six); then the other twelve in the list's order, six
 * to a row. A heart sent never counts here: the hearts keep their own row (4.5, the owner's mockup).
 */
@HiddenFromObjC
fun campReactionRows(sent: Map<String, Int>): List<List<String>> {
    val first = Messages.CAMP_REACTIONS.sortedByDescending { sent[it] ?: 0 }.take(6)
    return listOf(first) + (Messages.CAMP_REACTIONS - first.toSet()).chunked(6)
}

/** What TalkBack says for each of [Messages.CAMP_REACTIONS]. */
@HiddenFromObjC
val REACTION_WORDS: List<StringResource> = listOf(
    Res.string.camp_react_love, Res.string.camp_react_fire, Res.string.camp_react_laugh, Res.string.camp_react_wow, Res.string.camp_react_clap, Res.string.camp_react_rock,
    Res.string.camp_react_pig_face, Res.string.camp_react_pig, Res.string.camp_react_angry, Res.string.camp_react_guitar, Res.string.camp_react_dance, Res.string.camp_react_cry, Res.string.camp_react_tear, Res.string.camp_react_drum,
    Res.string.camp_react_mind_blown, Res.string.camp_react_heart_hands, Res.string.camp_react_sleepy, Res.string.camp_react_cool,
)

/** What TalkBack says for each of [Messages.CAMP_HEARTS]. */
@HiddenFromObjC
val HEART_WORDS: List<StringResource> = listOf(
    Res.string.camp_react_heart_eyes, Res.string.camp_react_smiling_hearts, Res.string.camp_react_purple_heart, Res.string.camp_react_black_heart, Res.string.camp_react_broken_heart, Res.string.camp_react_holding_tears,
)

/** Celebrate's two cues and their emoji, on the picker and in the rain (4.5, design 3.7). */
internal val CELEBRATE_EMOJI: Map<String, String> = mapOf("cheers" to "\uD83C\uDF7B", "rockout" to "\uD83E\uDD18")

/** The emoji each of [Messages.CAMP_CLOSERS] rains, its line's own (design 3.7). */
@HiddenFromObjC
val CLOSING_EMOJI: Map<String, String> = mapOf("goodnight" to "\uD83E\uDD18", "show" to "\uD83C\uDFB8", "encore" to "\uD83D\uDD25")

/**
 * The words a phrase cue's [code] says (4.5, design 2.2; the owner's mockup), the one place phrases get theirs: a swear
 * line its clean twin's ([CLEAN_TWINS]) to a reader with Clean words on ([clean]). None for a code that is no phrase.
 */
@HiddenFromObjC
fun cueWords(code: String, clean: Boolean): StringResource? = CUE_WORDS[CLEAN_TWINS[code]?.takeIf { clean } ?: code]

/** Each phrase cue's words ([cueWords]): the lines, the swear lines, the clean lines, Skip? and Say hi's hello. */
private val CUE_WORDS: Map<String, StringResource> = mapOf(
    "riff" to Res.string.camp_cue_riff, "solo" to Res.string.camp_cue_solo, "up" to Res.string.camp_cue_up, "wait" to Res.string.camp_cue_wait, "again" to Res.string.camp_cue_again, "who" to Res.string.camp_cue_who,
    "shit" to Res.string.camp_cue_shit, "fuck" to Res.string.camp_cue_fuck, "fyeah" to Res.string.camp_cue_fyeah, "holy" to Res.string.camp_cue_holy, "damn" to Res.string.camp_cue_damn,
    "whoa" to Res.string.camp_cue_whoa, "hellyeah" to Res.string.camp_cue_hellyeah, "noway" to Res.string.camp_cue_noway,
    "skip" to Res.string.camp_cue_skip, "hello" to Res.string.camp_cue_hello,
)

/** Each swear line's clean twin (the owner's mockup's CLEANMAP): what a reader with Clean words on reads, and their picker offers. */
private val CLEAN_TWINS: Map<String, String> = mapOf("shit" to "whoa", "fuck" to "hellyeah", "fyeah" to "hellyeah", "holy" to "noway", "damn" to "whoa")

/** How old a tap's answer may be and still be said: past a held tap's song read ([Camp.HASH_STUCK_MS]) and a few sends. */
private const val ANSWER_SAID_MS: Long = 30_000

/** The header's faces: 28 dp, each over the one before by 8 dp, four at most before "+N". */
private val STACK_FACE = 28.dp
private val STACK_OVERLAP = 8.dp
private const val STACK_FACES = 4

private val CampTitle = display(16, 20, weight = 700)
private val CampCardTitle = display(22, 27, -0.01, weight = 720)
private val CampLine = display(26, 32, -0.01, weight = 700)
