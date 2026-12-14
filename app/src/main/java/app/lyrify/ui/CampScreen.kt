package app.lyrify.ui

import android.content.res.Resources
import android.icu.text.ListFormatter
import android.os.SystemClock
import androidx.annotation.StringRes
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
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.produceState
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.drawBehind
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.lerp
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalResources
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.res.pluralStringResource
import androidx.compose.ui.res.stringResource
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
import androidx.lifecycle.compose.LocalLifecycleOwner
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import androidx.lifecycle.lifecycleScope
import app.lyrify.R
import app.lyrify.huddle.Camp
import app.lyrify.huddle.CampAction
import app.lyrify.huddle.CampLog
import app.lyrify.huddle.CampControl
import app.lyrify.huddle.CampJoin
import app.lyrify.huddle.CampMoment
import app.lyrify.huddle.CampFiles
import app.lyrify.huddle.CampInvite
import app.lyrify.huddle.CampMemberState
import app.lyrify.huddle.CampPhase
import app.lyrify.huddle.CampSaid
import app.lyrify.huddle.CampSong
import app.lyrify.huddle.CampView
import app.lyrify.huddle.CardSong
import app.lyrify.huddle.FileSeal
import app.lyrify.huddle.FileStage
import app.lyrify.huddle.Friend
import app.lyrify.huddle.HuddleGraph
import app.lyrify.huddle.HuddlePhotos
import app.lyrify.huddle.HuddleState
import app.lyrify.huddle.IncomingFile
import app.lyrify.huddle.Message
import app.lyrify.huddle.Match
import app.lyrify.huddle.MeetState
import app.lyrify.huddle.Messages
import app.lyrify.huddle.SongFiles
import app.lyrify.huddle.StepOut
import app.lyrify.huddle.Timeline
import app.lyrify.huddle.campAddsMany
import app.lyrify.huddle.campControls
import app.lyrify.huddle.campJoins
import app.lyrify.huddle.campMeet
import app.lyrify.huddle.campPlace
import app.lyrify.huddle.campSocial
import app.lyrify.huddle.rebased
import app.lyrify.library.SongRef
import app.lyrify.player.CampPicked
import app.lyrify.player.PlayNextTo
import app.lyrify.player.PlayerGraph
import app.lyrify.player.PlayerUi
import app.lyrify.player.QueueSource
import app.lyrify.player.SourceKind
import app.lyrify.player.pickedSource
import app.lyrify.player.playNextTo
import app.lyrify.settings.DockTab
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
import androidx.compose.ui.unit.sp
import androidx.activity.compose.BackHandler
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.ui.unit.IntOffset
import app.lyrify.huddle.CampReaction
import coil3.annotation.ExperimentalCoilApi
import coil3.compose.AsyncImage
import coil3.compose.AsyncImageModelEqualityDelegate
import coil3.compose.LocalAsyncImageModelEqualityDelegate
import coil3.compose.useExistingImageAsPlaceholder
import coil3.gif.onAnimationEnd
import coil3.gif.repeatCount
import coil3.gif.AnimatedImageDecoder
import coil3.request.CachePolicy
import coil3.request.ImageRequest
import coil3.request.crossfade
import android.content.Context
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
import kotlinx.coroutines.delay
import kotlin.math.roundToInt
import kotlin.random.Random

// The Camp on screen (KJB 4.2, lane A4; the approved mockup handoff/camp/preview-camp-v1.html with header A "Campfire"
// and button B, items 101 to 113 and 127 to 129): the Campfire header and the Camp's row in the player, the player's
// campfire button, the Library card, the Rejoin and Getting bars, and what the Camp says once (CampHost). Labels are
// never cut: they wrap, and the faces row scrolls on its own. The machines are huddle/Camp.kt's (lane A3); the sheets are
// CampSheets.kt.

// What shows

/**
 * The player shows the Camp (its Campfire header and row): this phone hosts (not stepped out to its own music on a
 * handed-over timeline), joins, listens, or paused just for itself. Its own music in a Camp is the usual player, with
 * the Rejoin bar ([campRejoin]).
 */
fun campPlayer(view: CampView): Boolean = when (view.phase) {
    CampPhase.HOSTING -> view.away != StepOut.OWN
    CampPhase.JOINING, CampPhase.LISTENING -> true
    CampPhase.STEPPED_OUT -> view.away == StepOut.PAUSED
    else -> false
}

/** The Rejoin bar: this phone plays its own music in a Camp (Listen on my own, Play just for me), a member's or a handed-over host's. */
fun campRejoin(view: CampView): Boolean = view.away == StepOut.OWN && (view.phase == CampPhase.STEPPED_OUT || view.phase == CampPhase.HOSTING)

/** The pill under the Camp's title: live for the host, with how many listen; else where this phone is with the Camp. */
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
fun campCount(view: CampView, huddle: HuddleState): CampSync.Live {
    val guests = campFaces(view, huddle).filterNot { it.host }
    return CampSync.Live(guests.size + 1, guests.singleOrNull()?.name)
}

/**
 * Who can change songs in [view]'s Camp, for the header and Camp settings (fx5, item 11): everyone; else the host and the
 * members it lets control ([campControls], cf2), [self] among them (the host, or a member let control) or not.
 */
@StringRes
fun campControlWords(view: CampView, self: String?): Int {
    val others = view.state?.members.orEmpty().any { it.controls && it.self != self }
    return when {
        view.state?.control == CampControl.EVERYONE -> R.string.camp_control_all
        view.phase == CampPhase.HOSTING -> if (others) R.string.camp_control_you_others else R.string.camp_control_you
        campControls(view.state, self) -> R.string.camp_control_you_others
        others -> R.string.camp_control_host_others
        else -> R.string.camp_control_host
    }
}

/**
 * The sync pill for [view]: [missing], the Camp's song playing now is not on this phone yet; [streams], it only streams
 * on a phone almost full ([SongFiles.streaming]), so nothing is downloaded to wait for; or it plays as a [temporary] copy
 * (fx14). While other music plays on for the Camp's song, [getting] it ([campGetting]), else the member's own music. A move
 * whose start is still ahead at [serverNow], or a member's own control shown before the host's answer: starting (ss1). A
 * host's Camp that [ranOut] of songs by the clock now (5.7, tl3).
 */
fun campSync(view: CampView, huddle: HuddleState, missing: Boolean, streams: Boolean = false, temporary: Boolean = false, getting: Boolean = false, serverNow: Long? = null, ranOut: Boolean = false): CampSync = when {
    view.phase == CampPhase.JOINING -> if (view.invites.any { it.campId == view.campId && it.join == CampJoin.ASK }) CampSync.Asking else CampSync.Joining
    view.away == StepOut.PAUSED -> CampSync.PausedHere
    view.state?.playing == false -> CampSync.PausedForEveryone
    view.real != null || serverNow != null && view.state?.startMs?.let { it > serverNow } == true -> CampSync.Starting
    view.phase == CampPhase.HOSTING -> if (ranOut) CampSync.RanOut else campCount(view, huddle)
    view.waiting -> CampSync.Waiting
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
data class CampGetting(val song: CardSong, val from: String, val progress: Float?)

/**
 * What [view]'s member gets while other music plays on for the Camp's [song] of [hash] (the timeline's now): coming when the
 * host sends songs or its download is under way ([incoming] by file id, [streaming]); null in step, and when nothing comes
 * (the host sends none, or its file failed, expired or found no room): the member's own music then ("Playing your music").
 */
fun campGetting(view: CampView, song: CardSong?, hash: String?, incoming: Map<String, IncomingFile>, streaming: Map<String, String>): CampGetting? {
    if (!view.filling || view.phase !in setOf(CampPhase.LISTENING, CampPhase.STEPPED_OUT) || song == null || hash == null) return null
    val entry = incoming.values.firstOrNull { it.file.hash == hash }
    if (entry != null && entry.stage in setOf(FileStage.FAILED, FileStage.EXPIRED, FileStage.NO_ROOM)) return null
    if (entry == null && hash !in streaming.values && view.state?.autoSend != true) return null
    return CampGetting(song, view.hostName.orEmpty(), entry?.let { it.got.toFloat() / FileSeal.records(it.file.size).coerceAtLeast(1) })
}

/**
 * A face in the Camp's row: [name] as this phone calls them ("You" for [you]), [key] for their colour (a friend's id, else
 * who they are), the [host], [away] (their own Pause or music, quiet for a while: greyed; a host only by its own, tl3), and
 * a member [getting] the song as the host lists them; and while only the host controls, one the host lets [controls] and
 * a friend the host [canControl] (on the host's phone; cm1). A member grabbing a [drink], or one the host [lost] (4.5).
 * What their row offers for a friend request, [meet] ([campMeet], F2). On the host's phone, a member whose KJB is before
 * 4.5 ([oldSocial]): it reads none of the hearts and phrases ([Messages.SOCIAL_LEVEL]).
 */
data class CampFace(val name: String, val key: String, val you: Boolean, val host: Boolean, val away: Boolean, val getting: Boolean = false, val controls: Boolean = false, val canControl: Boolean = false, val drink: Boolean = false, val lost: Boolean = false, val meet: MeetState? = null, val oldSocial: Boolean = false)

/**
 * Who is in [view]'s Camp, the host first, then the members as its state lists them (listening first, Q14): your
 * friends by the name you call them, others by the host's; you away at once on your own phone, and a host by its own
 * Pause or music only, never by a wait for it ("Waiting for <host>" is the pill's, tl3).
 */
fun campFaces(view: CampView, huddle: HuddleState): List<CampFace> {
    val hosting = view.phase == CampPhase.HOSTING
    // Everyone controls already: a grant means nothing, and stays for Only me (changeRules keeps it).
    val onlyHost = view.state?.control != CampControl.EVERYONE
    val host = if (hosting) {
        CampFace(huddle.name.orEmpty(), huddle.self.orEmpty(), you = true, host = true, away = view.away != null)
    } else {
        CampFace(view.hostName.orEmpty(), view.hostId.orEmpty(), you = false, host = true, away = view.hostAway)
    }
    return listOf(host) + view.state?.members.orEmpty().map { member ->
        val you = member.self != null && member.self == huddle.self
        val friend = huddle.friends.singleOrNull { it.self != null && it.self == member.self }
        CampFace(friend?.shownName ?: member.name, friend?.id ?: member.self ?: member.name, you, host = false, away = if (you) view.away != null else member.state == CampMemberState.STEPPED_OUT, getting = !you && member.getting, controls = onlyHost && member.controls, canControl = hosting && onlyHost && friend != null, drink = member.drink, lost = member.lost, meet = campMeet(view, huddle, member), oldSocial = hosting && friend != null && friend.level < Messages.SOCIAL_LEVEL)
    }
}

/** The Camp's song of [playing] (its hash) is not on this member's phone yet: no copy of its own, and none arrived ([CampFiles.playable]). */
fun campMissing(view: CampView, playing: String?, files: CampFiles): Boolean =
    view.phase != CampPhase.HOSTING && playing != null && playing !in view.copies && files.playable(playing) == null

/** Where Next, Previous and a seek go: the host's own player, the Camp's timeline, or, a member's under Only I control, an ask. */
enum class CampTap { PLAYER, CAMP, ASK }

fun campTap(view: CampView, self: String?): CampTap = when {
    view.phase == CampPhase.HOSTING -> if (view.ownQueue && view.away == null) CampTap.PLAYER else CampTap.CAMP
    campControls(view.state, self) -> CampTap.CAMP
    else -> CampTap.ASK
}

/**
 * Library's card ([campCard]): a friend's invite (Rejoin, [again], after you left it; one this phone [joins] only with its
 * host on KJB 4.4, [campJoins]), your own Camp, or the Camp you are in.
 */
sealed interface CampCard {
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
fun campJoinable(view: CampView, friend: Friend, campId: String?, now: Long): CampInvite? = when (view.phase) {
    CampPhase.HOSTING, CampPhase.JOINING, CampPhase.LISTENING, CampPhase.STEPPED_OUT -> null
    else -> view.invites.filter { it.join != CampJoin.INVITE && now - it.startedAt < INVITE_SHOWN_MS && (it.hostId == friend.id || it.campId == campId) }.maxByOrNull { it.startedAt }
}

/** The card for [view] at [now] (the server's clock, near enough the phone's): an invite only while under 6 hours old (spec 5). */
fun campCard(view: CampView, now: Long, huddle: HuddleState): CampCard? = when (view.phase) {
    CampPhase.HOSTING -> CampCard.Hosting(view.state?.song, campCount(view, huddle))
    CampPhase.JOINING, CampPhase.LISTENING, CampPhase.STEPPED_OUT -> CampCard.In(view.hostName.orEmpty(), view.state?.song)
    else -> view.invites.filter { now - it.startedAt < INVITE_SHOWN_MS }.maxByOrNull { it.startedAt }?.let { CampCard.Invited(it, again = view.phase == CampPhase.LEFT && it.campId == view.campId, joins = campJoins(it, huddle)) }
}

/** Leave's "Hand the Camp to:": the members who are your friends, as the state lists them, listening first (the first is picked). */
fun campHeirs(view: CampView, huddle: HuddleState): List<Friend> =
    view.state?.members.orEmpty().mapNotNull { member -> huddle.friends.singleOrNull { it.self != null && it.self == member.self } }

/**
 * Who a one-song Add can be dedicated to (4.5, design 2.3), by their self: everyone in [view]'s Camp but you, the host
 * first, each as this phone knows them ([campReactor]). No one while a dedicated song of yours is still to come in its
 * state, as Camp.add refuses a second then.
 */
fun campDedicatees(view: CampView, huddle: HuddleState): Map<String, CampFace> {
    if (view.state?.next.orEmpty().any { it.by == huddle.self && it.dedication != null }) return emptyMap()
    return (listOfNotNull(huddle.friends.firstOrNull { it.id == view.hostId }?.self) + view.state?.members.orEmpty().mapNotNull { it.self })
        .filter { it != huddle.self }
        .mapNotNull { self -> campReactor(view, huddle, self)?.let { self to it } }
        .toMap()
}

/**
 * The react button (4.3, rx1) shows in the Camp's player ([campPlayer]) of its host, and of a member whose host's KJB sends
 * reactions on ([Messages.LYRICS_LEVEL]): a host on 4.2 sends none on, so its members have none, and nothing says so.
 */
fun campReacts(view: CampView, huddle: HuddleState): Boolean =
    campPlayer(view) && (view.phase == CampPhase.HOSTING || huddle.friends.any { it.id == view.hostId && it.level >= Messages.LYRICS_LEVEL })

/** Who sent a reaction ([CampReaction.self]): their face among [campFaces], the host first; null for someone not in the Camp. */
fun campReactor(view: CampView, huddle: HuddleState, self: String?): CampFace? {
    if (self == null) return null
    val faces = campFaces(view, huddle)
    val host = if (view.phase == CampPhase.HOSTING) huddle.self else huddle.friends.firstOrNull { it.id == view.hostId }?.self
    if (self == host) return faces.first()
    return faces.getOrNull(1 + (view.state?.members.orEmpty().indexOfFirst { it.self == self }.takeIf { it >= 0 } ?: return null))
}

/**
 * Who dedicated [playing] and to whom, each by the name this phone ([huddle]) knows them by ([campReactor]); null for a
 * song with no dedication, or when either one is not in [view]'s Camp, so its chip ([CampDedicationChip]) is not drawn.
 */
fun campDedication(playing: Message.CampState, view: CampView, huddle: HuddleState): Pair<CampFace, CampFace>? {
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
fun campAdder(playing: Message.CampState, view: CampView, huddle: HuddleState): CampFace? {
    val song = playing.song ?: return null
    val row = campQueueRow(CampSong(song, playing.hash.orEmpty(), playing.by), view, huddle, now = true, local = null)
    if (!row.you && row.by == null) return null
    val key = huddle.friends.singleOrNull { it.self != null && it.self == playing.by }?.id ?: playing.by.orEmpty()
    return CampFace(row.by ?: huddle.name.orEmpty(), key, row.you, host = false, away = false)
}

/**
 * A Camp moment as its bubble says it (4.5, design 5.2; [campNote]): its [words], from [face] (null for someone this phone
 * no longer knows; the bubble shows it unless its tail points at theirs), for [ms]; TalkBack hears it when it should
 * [announce] it. Its one button sends the cue [reply] (Say hi, ❤️ Thanks). A [loud] swear line glows red, a [dedication]
 * gold. A move's [name], its mover's, gives way in [campWords] before what they did; a pick's song, its [title], may be cut.
 */
data class CampNote(val words: String, val face: CampFace?, val ms: Long, val announce: Boolean = false, val reply: String? = null, val loud: Boolean = false, val dedication: Boolean = false, val name: String? = null, val title: String? = null)

/**
 * What [moment] says as a bubble ([CampNote]) on the phone of [self] (4.5, design 2.6, 5.2 and 10), each person found by
 * their self ([faceOf]); your own moments, and one that names no one, are You's. A join offers Say hi in a Camp with its
 * [social] side, where its cue goes; a dedication to you offers ❤️ Thanks and shows [DEDICATION_YOURS_MS], another
 * [DEDICATION_MS], the rest [NOTE_MS]. TalkBack hears joins, goodbyes, dedications, the new host and who moved the song, never phrases,
 * celebrations, drinks or lost connections. A phrase is in the reader's words ([cueWords], [clean]). None for the closing
 * line ([CampRainHost]), this phone's own new mic (the Camp says so, [CampHost]), a code no phone knows, or someone this
 * phone never knew.
 */
internal fun campNote(moment: CampMoment, self: String?, clean: Boolean, social: Boolean, faceOf: (String) -> CampFace?, resources: Resources): CampNote? {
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
    val you = who == null || who == self
    val face = (who ?: self)?.let(faceOf)
    val name = if (you) resources.getString(R.string.camp_you) else face?.name ?: return null
    return when (moment) {
        is CampMoment.Joined -> CampNote(resources.getString(R.string.camp_joined, name), face, NOTE_MS, announce = true, reply = "hello".takeIf { social })
        is CampMoment.Left -> CampNote(
            BYE_WORDS.getOrNull(Messages.CAMP_BYES.indexOf(moment.bye))?.let { resources.getString(R.string.camp_left_bye, name, resources.getString(it)) } ?: resources.getString(R.string.camp_left_said, name),
            face,
            NOTE_MS,
            announce = true,
        )
        is CampMoment.Break -> CampNote(resources.getString(R.string.camp_drink_said, name), face, NOTE_MS)
        is CampMoment.Back -> CampNote(resources.getString(R.string.camp_back_said, name), face, NOTE_MS)
        is CampMoment.Lost -> CampNote(resources.getString(R.string.camp_lost_said, name), face, NOTE_MS)
        is CampMoment.Found -> CampNote(resources.getString(R.string.camp_found, name), face, NOTE_MS)
        is CampMoment.Celebrated -> CampNote(if (you) resources.getString(R.string.camp_celebrate_you) else resources.getString(R.string.camp_celebrates, name), face, NOTE_MS)
        is CampMoment.Dedicated -> {
            val toYou = moment.to == self
            val head = if (toYou) resources.getString(R.string.camp_dedicates_you, name) else resources.getString(R.string.camp_dedicated, faceOf(moment.to)?.name ?: return null, name)
            CampNote(moment.note?.let { resources.getString(R.string.camp_dedication_note, head, it) } ?: head, face, if (toYou) DEDICATION_YOURS_MS else DEDICATION_MS, announce = true, reply = "thanks".takeIf { toYou }, dedication = true)
        }
        is CampMoment.Thanked -> CampNote(resources.getString(R.string.camp_thanked, name), face, NOTE_MS)
        is CampMoment.NewHost -> if (you) {
            null
        } else {
            // The old host's goodbye goes with it: its Left comes the moment before, and this bubble takes its place.
            val mic = resources.getString(R.string.camp_mic_passed, name)
            CampNote(BYE_WORDS.getOrNull(Messages.CAMP_BYES.indexOf(moment.bye))?.let { resources.getString(R.string.camp_mic_bye, mic, resources.getString(it)) } ?: mic, face, NOTE_MS, announce = true)
        }
        is CampMoment.Said -> cueWords(moment.code, clean)?.let { CampNote(resources.getString(it), face, NOTE_MS, loud = !clean && moment.code in CLEAN_TWINS) }
        is CampMoment.Moved -> CampNote(
            if (who == moment.asked) {
                resources.getString(R.string.camp_moved_called, name)
            } else {
                when (moment.action) {
                    CampAction.NEXT -> resources.getString(R.string.camp_moved_next, name)
                    CampAction.PREVIOUS -> resources.getString(R.string.camp_moved_previous, name)
                    // A seek to the start, a Previous that started the song again too (Camp's fold).
                    CampAction.SEEK -> if (moment.positionMs == 0L) resources.getString(R.string.camp_moved_top, name) else resources.getString(R.string.camp_moved_seek, name, clock(moment.positionMs))
                    null -> resources.getString(R.string.camp_moved_pick, name, moment.song?.title ?: return null)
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
internal fun campWords(note: CampNote, measurer: TextMeasurer, style: TextStyle, width: Int): String {
    val name = note.name ?: return note.words
    return (name.length downTo 1).asSequence()
        .map { kept -> if (kept == name.length) note.words else note.words.replaceFirst(name, name.take(kept).trimEnd() + "…") }
        .firstOrNull { words -> measurer.measure(words, style, constraints = Constraints(maxWidth = width)).getLineForOffset((note.title?.let { words.lastIndexOf(it) } ?: words.length) - 1) <= 1 }
        ?: note.words.replaceFirst(name, "…")
}

/** Start a Camp's friends: those whose KJB can join ([Messages.CAMP_LEVEL], 4.4), then the others, listed apart. */
fun campFriends(huddle: HuddleState): Pair<List<Friend>, List<Friend>> = huddle.friends.partition { it.level >= Messages.CAMP_LEVEL }

/**
 * Invite a friend's friends (cj1): those whose KJB can join ([campFriends]) and who are not in [view]'s Camp
 * ([campMemberIds]), then apart the ones its invite already went to ([CampView.invitedFriends]). A member's (F1): those
 * it can name to its host, then apart the ones its host heard it ask for ([CampView.brought]).
 */
fun campInvitable(view: CampView, huddle: HuddleState): Pair<List<Friend>, List<Friend>> =
    campFriends(huddle).first.filterNot { it.id in campMemberIds(view, huddle) }.let { friends ->
        if (view.phase == CampPhase.HOSTING) friends.partition { it.id !in view.invitedFriends } else friends.filter { it.self != null }.partition { it.self !in view.brought }
    }

/**
 * The friends ticked at first: [friend] alone, from their "⋯" (fx16), while they can join; else all who can, up to
 * [Messages.CAMP_MEMBERS_MAX] (spec 2.2).
 */
fun campInvited(able: List<Friend>, friend: String?): Set<String> =
    able.filter { it.id == friend }.ifEmpty { able.take(Messages.CAMP_MEMBERS_MAX) }.mapTo(LinkedHashSet()) { it.id }

/**
 * What Add to the Camp takes of a tap waiting for the Camp's sheet ([pick]): every song a selection's Play picked
 * ([pickedSource], ma1) or one played just here would ([CampPicked.own]), else the one song tapped in its list.
 */
fun campPickSongs(pick: CampPicked): List<SongRef> = if (pick.own != null || pick.source.key == pickedSource("").key) pick.songs else listOfNotNull(pick.songs.getOrNull(pick.start))

/**
 * Why Add to the Camp cannot take [count] songs at once, though this phone may add (ma1): more than
 * [Messages.CAMP_ADD_MAX] (a plural's id), or several while [view]'s host is a friend on 4.2 ([huddle], [campAddsMany]).
 * Null when it can, and toward a host gone from the friends list, whose KJB is not known: Camp.add refuses several then.
 */
fun campAddLimit(count: Int, view: CampView, huddle: HuddleState?): Int? = when {
    count > Messages.CAMP_ADD_MAX -> R.plurals.camp_add_max
    count > 1 && huddle != null && !campAddsMany(view, huddle) && huddle.friends.any { it.id == view.hostId } -> R.string.camp_add_one
    else -> null
}

/**
 * Whether this phone may add songs to [view]'s Camp now ([self] its own, ma1): it hosts, or listens (or paused just for
 * itself) in one whose host lets members add or lets it control ([campPicks]).
 */
fun campAdds(view: CampView, self: String?): Boolean =
    (view.phase == CampPhase.HOSTING || view.phase == CampPhase.LISTENING || view.phase == CampPhase.STEPPED_OUT) && CampPick.ADD in campPicks(view, self)

/** Where Play next goes on this phone now ([playNextTo]), the queue playing read as it changes: every Play next reads it, and shows only when it is not null. */
@Composable
internal fun rememberPlayNextTo(): PlayNextTo? {
    val view = rememberCampView()
    val huddle = rememberHuddleState()
    val context = LocalContext.current
    val book by remember(context) { PlayerGraph.connection(context).book }.collectAsStateWithLifecycle()
    return playNextTo(view, book.current, campAdds(view, huddle?.self))
}

/** What the Camp takes at once, said beside a selection's [count] once it holds more, while this phone [adds] (ma1); else null. */
fun campSelectedCap(count: Int, adds: Boolean): Int? = Messages.CAMP_ADD_MAX.takeIf { adds && count > it }

/** [limit] ([campAddLimit]) in words, with the most songs or [host]'s name. */
@Composable
internal fun campAddLimitWords(limit: Int, host: String): String =
    if (limit == R.plurals.camp_add_max) pluralStringResource(limit, Messages.CAMP_ADD_MAX, Messages.CAMP_ADD_MAX) else stringResource(limit, host)

/**
 * What the toast says once Add to the Camp of [count] songs went ([added], [Camp.add]) or not (ma1): [title], the one
 * song's, or how many were added; or that they could not be.
 */
internal fun campAddedWords(added: Boolean, count: Int, title: String, resources: Resources): String = when {
    !added -> resources.getString(if (count == 1) R.string.camp_not_added else R.string.camp_not_added_songs)
    count == 1 -> resources.getString(R.string.camp_added, title)
    else -> resources.getQuantityString(R.plurals.camp_added_songs, count, count)
}

/** What this phone's tap the Camp did nothing with says ([CampView.answer], tl3); null when it says nothing. */
@StringRes
fun campAnswerWords(outcome: Timeline.Outcome): Int? = when (outcome) {
    Timeline.Outcome.STALE, Timeline.Outcome.NOT_NAMED, Timeline.Outcome.REPLACED, Timeline.Outcome.CHAIN -> R.string.camp_tap_late
    Timeline.Outcome.GONE -> R.string.camp_tap_gone
    Timeline.Outcome.LAST -> R.string.camp_tap_last
    Timeline.Outcome.READ_FAILED -> R.string.camp_tap_unread
    Timeline.Outcome.NOT_ALLOWED -> R.string.camp_host_controls
    Timeline.Outcome.HELD, Timeline.Outcome.APPLIED, Timeline.Outcome.DUPLICATE, Timeline.Outcome.ALREADY_THERE, Timeline.Outcome.HAND_OVER -> null
}

/** What a song tapped in a Camp can do, besides Cancel; [SUGGEST] for a member who may not add ([campSuggests], 4.5). */
enum class CampPick { ADD, NOW, JUST_ME, SUGGEST }

/**
 * The host on its own queue adds the song or plays it now (the Camp follows); a host on its Timeline adds it, plays it
 * now in the Camp or steps out with it (tl3); a member adds it when the host lets members add or lets them control ([campControls]), and can always play it just for
 * themselves.
 */
fun campPicks(view: CampView, self: String?): List<CampPick> = when {
    view.phase == CampPhase.HOSTING && view.ownQueue -> listOf(CampPick.ADD, CampPick.NOW)
    view.phase == CampPhase.HOSTING -> listOf(CampPick.ADD, CampPick.NOW, CampPick.JUST_ME)
    view.state?.let { it.membersAdd || campControls(it, self) } == true -> listOf(CampPick.ADD, CampPick.JUST_ME)
    else -> listOf(CampPick.JUST_ME)
}

/**
 * Where a seek on this phone's player goes on the Camp's timeline ([state] at [serverNow]): as far from the Camp's place
 * now as [toMs] is from [fromMs], this phone's own place (paused just for itself it stands still, filling in it plays
 * another song), and within the Camp's song. Null while the Camp has no song.
 */
fun campSeek(state: Message.CampState, serverNow: Long, fromMs: Long, toMs: Long): Long? =
    campPlace(state, serverNow)?.let { place -> (place.positionMs + toMs - fromMs).coerceIn(0, place.song.durationMs.takeIf { it > 0 } ?: Long.MAX_VALUE) }

/**
 * Whether this member suggests songs to [view]'s Camp in place of adding them (4.5, design 2.4): its host lets it add
 * nothing ([campPicks]) and has the Camp's [social] side ([campSocial]).
 */
fun campSuggests(view: CampView, self: String?, social: Boolean): Boolean =
    social && (view.phase == CampPhase.LISTENING || view.phase == CampPhase.STEPPED_OUT) && CampPick.ADD !in campPicks(view, self)

/** A list's tap asks first ([CampPickSheet]) while the Camp plays on this phone, never one of the Camp's own queue. */
fun campAsks(view: CampView, source: QueueSource): Boolean = campPlayer(view) && source.kind != SourceKind.CAMP

/**
 * Who is in [view]'s Camp with this phone, by their key in [campFaces] (a friend's id for a friend): the player's "Auk is
 * playing this too" and the faces on its cover leave them out, as they are in the Camp already (fx5). None out of one.
 */
fun campMemberIds(view: CampView, huddle: HuddleState): Set<String> = when (view.phase) {
    CampPhase.HOSTING, CampPhase.JOINING, CampPhase.LISTENING, CampPhase.STEPPED_OUT -> campFaces(view, huddle).filterNot { it.you }.mapTo(HashSet()) { it.key }
    else -> emptySet()
}

/**
 * The song a Camp's heart and Add to act on (fx5): this phone's own copy of what plays here ([playing]). A song file
 * still arriving plays from `kjbfile://<fileId>` and has none till its download is saved ([incoming], by file id); then
 * the saved copy, even while the player still reads the arriving file. Null till then: the two wait, greyed. A Listen
 * first copy has none till Keep.
 */
fun campOwnSong(playing: SongRef, incoming: Map<String, IncomingFile>): SongRef? = if (playing.path.startsWith("${SongFiles.SCHEME}://")) {
    incoming[playing.path.substringAfter("://")]?.takeIf { it.stage == FileStage.SAVED && !it.temporary && !it.listen }?.saved?.let(::SongRef)
} else {
    playing
}

/**
 * Why [playing] has no own copy yet ([campOwnSong] null), for the Camp's heart and More and the cover's double tap: its
 * download still to come, or why this phone will not keep it: it could not be received, it expired, or no room (a full
 * disk, or [streaming] only on a phone almost full). Each whole in the one-line toast at 360 dp and font 1.5 (fx12). A
 * temporary copy ([IncomingFile.temporary], fx14), coming or here, offers "Save this song to keep it?" while [view]'s host
 * lets members keep songs, else says the host keeps them temporary. A friend's Listen first copy asks "Keep this song?".
 */
@StringRes
fun campWaitWords(playing: SongRef, incoming: Map<String, IncomingFile>, streaming: Map<String, String>, view: CampView): Int {
    val entry = incoming[playing.path.substringAfter("://")]
    return when {
        entry?.stage == FileStage.FAILED -> R.string.huddle_file_failed
        entry?.stage == FileStage.EXPIRED -> R.string.huddle_file_expired
        entry?.stage == FileStage.NO_ROOM -> R.string.camp_not_saved_room
        entry?.temporary == true -> if (view.state?.membersKeep == false) R.string.camp_temp_host else R.string.camp_save_ask
        entry?.listen == true -> R.string.huddle_keep_ask
        entry == null && playing.path.substringAfter("://") in streaming -> R.string.camp_not_saved_room
        else -> R.string.camp_wait_download
    }
}

/**
 * "Keep this Camp's songs on your phone?" (fx14, in place of fx5's one-time note): to a member once per join, as the
 * first state tells it the host sends songs and lets members keep them; never to the host, whose songs play from its
 * phone.
 */
fun campKeepAsk(view: CampView): Boolean = view.keep == null && view.state?.let { it.autoSend && it.membersKeep } == true &&
    (view.phase == CampPhase.JOINING || view.phase == CampPhase.LISTENING || view.phase == CampPhase.STEPPED_OUT)

// In the composition

/** The app's Camp (HuddleGraph.camp). */
@Composable
internal fun rememberCamp(): Camp {
    val context = LocalContext.current
    return remember(context) { HuddleGraph.camp(context) }
}

/** The Camp as this phone sees it, as it changes. */
@Composable
internal fun rememberCampView(): CampView = rememberCamp().view.collectAsStateWithLifecycle().value

/**
 * Where the player's Next, Previous and seeks go in a Camp ([campTap]): null while they are the player's own; else to the
 * Camp's timeline (a seek on [ui]'s bar or buttons from the Camp's place, [campSeek]), or, for a member while only the
 * host controls, Next opens [onAsk] (Ask to skip, Listen on my own) and the others say who controls.
 */
@Composable
internal fun rememberCampSteer(view: CampView, ui: PlayerUi, onAsk: () -> Unit): ((CampAction, Long?) -> Unit)? {
    val camp = rememberCamp()
    val toasts = LocalToasts.current
    val resources = LocalResources.current
    val scope = rememberCoroutineScope()
    if (!campPlayer(view)) return null
    return when (campTap(view, rememberHuddleState()?.self)) {
        CampTap.PLAYER -> null
        CampTap.CAMP -> { action, at ->
            val state = view.state
            if (action != CampAction.SEEK || at == null || state == null) {
                scope.launch { camp.control(action, at) }
            } else {
                campSeek(state, camp.serverNow() ?: System.currentTimeMillis(), ui.positionAt(SystemClock.elapsedRealtime()), at)?.let { scope.launch { camp.control(action, it) } }
            }
        }
        CampTap.ASK -> { action, _ ->
            if (action == CampAction.NEXT) onAsk() else scope.launch { toasts.show(Toast(resources.getString(R.string.camp_host_controls, view.hostName.orEmpty()), R.drawable.ic_local_fire_department)) }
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
internal fun CampHeader(view: CampView, onClose: () -> Unit, onSettings: () -> Unit, onMembers: () -> Unit) {
    val context = LocalContext.current
    val camp = rememberCamp()
    val streaming by remember(context) { HuddleGraph.files(context).streaming }.collectAsStateWithLifecycle()
    val incoming by remember(context) { HuddleGraph.files(context).incoming }.collectAsStateWithLifecycle()
    val huddle = rememberHuddleState() ?: HuddleState()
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
    val resources = LocalResources.current
    val settings by rememberSettingsStore().settings.collectAsStateWithLifecycle(initialValue = null)
    // The newest moment's bubble (4.5, design 5.2), each person as this Camp knew them: one who left is out of its list by
    // the time their goodbye shows.
    var note by remember { mutableStateOf<IndexedValue<CampNote>?>(null) }
    // Never back to 1: a bubble gone and a new one in the same frame would get the old one's finished timer.
    var notes by remember { mutableIntStateOf(0) }
    val known = remember(view.campId) { HashMap<String, CampFace>() }
    LaunchedEffect(view.state?.members, view.hostId, huddle) {
        (listOfNotNull(huddle.friends.firstOrNull { it.id == view.hostId }?.self, huddle.self) + view.state?.members.orEmpty().mapNotNull { it.self }).forEach { self ->
            campReactor(view, huddle, self)?.let { known[self] = it }
        }
    }
    val noteOf by rememberUpdatedState { moment: CampMoment -> campNote(moment, huddle.self, settings?.camp?.cleanWords == true, campSocial(view, huddle), { self -> campReactor(view, huddle, self) ?: known[self] }, resources) }
    LaunchedEffect(camp) {
        // A dedication's bubble keeps its time and its Thanks: a move while it shows says nothing, then or after.
        camp.moments.collect { moment -> noteOf(moment)?.takeUnless { moment is CampMoment.Moved && note?.value?.dedication == true }?.let { note = IndexedValue(++notes, it) } }
    }
    CampBand(
        title = if (hosting) stringResource(R.string.camp_yours) else stringResource(R.string.camp_with, host),
        sync = campSync(view, huddle, missing, streams = playing in streaming.values, temporary = incoming.values.any { it.file.hash == playing && it.temporary }, getting = getting, serverNow = camp.serverNow(), ranOut = camp.ranOutAt(line, camp.serverNow() ?: now)),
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
internal fun CampBand(title: String, sync: CampSync, who: String, hostName: String, faces: List<CampFace>, onClose: () -> Unit, onSettings: () -> Unit, onMembers: () -> Unit, note: IndexedValue<CampNote>? = null, onReply: (String) -> Unit = {}, onGone: (Int) -> Unit = {}) {
    val coral = LocalBrandColors.current.highlight
    val resources = LocalResources.current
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
                            Icon(painterResource(R.drawable.ic_local_fire_department), contentDescription = null, tint = HuddleGold, modifier = Modifier.size(16.dp))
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
                        if (others.isNotEmpty()) {
                            Row(
                                verticalAlignment = Alignment.CenterVertically,
                                horizontalArrangement = Arrangement.spacedBy(-STACK_OVERLAP),
                                modifier = Modifier
                                    .testTag(CAMP_FACES_TAG)
                                    .onGloballyPositioned { stack.value = it to others.take(shown).map { face -> face.key } }
                                    .clip(CircleShape)
                                    .clickable(role = Role.Button, onClickLabel = stringResource(R.string.camp_members_see), onClick = onMembers)
                                    .clearAndSetSemantics {
                                    contentDescription = others.joinToString { face ->
                                        when {
                                            face.away -> resources.getString(R.string.camp_face, face.name, resources.getString(R.string.camp_away))
                                            face.host -> resources.getString(R.string.camp_face, face.name, resources.getString(R.string.camp_host))
                                            else -> face.name
                                        }
                                    }
                                },
                            ) {
                                others.take(shown).forEach { face ->
                                    FriendFace(face.name, friendColor(face.key), STACK_FACE, ring = if (face.away) FaceRing.AWAY else FaceRing.LIVE, gap = HuddleCardGround, id = if (face.you) HuddlePhotos.OWN else face.key)
                                }
                                if (others.size > shown) {
                                    Box(contentAlignment = Alignment.Center, modifier = Modifier.size(STACK_FACE).background(lerp(HuddleCardGround, BrandLilac, 0.24f), CircleShape)) {
                                        Text(stringResource(R.string.insights_plus, (others.size - shown).toString()), style = MaterialTheme.typography.labelSmall.copy(fontWeight = FontWeight.Bold), color = BrandLilac, maxLines = 1)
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
                ChromeIconButton(R.drawable.ic_settings, stringResource(R.string.camp_settings), onSettings)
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
        is CampSync.Live -> sync.with?.let { stringResource(R.string.camp_sync_with, it) } ?: stringResource(R.string.camp_sync_live, sync.count)
        CampSync.InSync -> stringResource(R.string.camp_sync_in)
        CampSync.Starting -> stringResource(R.string.camp_sync_starting)
        CampSync.Joining -> stringResource(R.string.camp_sync_joining)
        CampSync.Asking -> stringResource(R.string.camp_sync_asking, hostName)
        CampSync.PausedHere -> stringResource(R.string.camp_sync_paused_here)
        CampSync.PausedForEveryone -> stringResource(R.string.camp_sync_paused_all)
        CampSync.Waiting -> stringResource(R.string.camp_sync_waiting, hostName)
        CampSync.RanOut -> stringResource(R.string.camp_sync_ran_out)
        CampSync.Weak -> stringResource(R.string.camp_sync_weak)
        CampSync.Getting -> stringResource(R.string.camp_sync_getting, hostName)
        CampSync.Filling -> stringResource(R.string.camp_sync_filling)
        CampSync.Streaming -> stringResource(R.string.camp_sync_streaming)
        CampSync.Temporary -> stringResource(R.string.camp_sync_temporary)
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
 * or opens More on the saved song (fx14). TalkBack reads each one's name.
 */
@Composable
internal fun CampRow(view: CampView, ui: PlayerUi, onQueue: () -> Unit, onLibrary: () -> Unit, onMore: (SongRef) -> Unit, onEnd: () -> Unit, modifier: Modifier = Modifier) {
    val context = LocalContext.current
    val camp = rememberCamp()
    val toasts = LocalToasts.current
    val resources = LocalResources.current
    val scope = rememberCoroutineScope()
    val lifecycle = LocalLifecycleOwner.current.lifecycleScope
    val incoming by remember(context) { HuddleGraph.files(context).incoming }.collectAsStateWithLifecycle()
    val streaming by remember(context) { HuddleGraph.files(context).streaming }.collectAsStateWithLifecycle()
    val own = campOwnSong(ui.item.song, incoming)
    val reason = campWaitWords(ui.item.song, incoming, streaming, view)
    val wait = stringResource(reason)
    val (favourite, heart) = rememberHeart(own ?: ui.item.song)
    val taps = LocalDoubleTaps.current
    // Save on a temporary copy (fx14): what the tap asked for, done on the saved song once it is here; asked of this song only.
    var saving by remember(ui.item.song) { mutableStateOf<((SongRef) -> Unit)?>(null) }
    val waiting = { scope.launch { toasts.show(Toast(wait, if (reason == R.string.camp_wait_download) R.drawable.ic_download else R.drawable.ic_info)) } }
    val hosting = view.phase == CampPhase.HOSTING
    val huddle = rememberHuddleState() ?: HuddleState()
    val adds = hosting || CampPick.ADD in campPicks(view, huddle.self)
    val suggests = campSuggests(view, huddle.self, campSocial(view, huddle))
    Row(horizontalArrangement = Arrangement.SpaceBetween, verticalAlignment = Alignment.CenterVertically, modifier = modifier.fillMaxWidth().padding(top = 4.dp, bottom = 8.dp)) {
        if (hosting) {
            RoundButton(R.drawable.ic_stop_circle, stringResource(R.string.camp_end), tint = MaterialTheme.colorScheme.error, onClick = onEnd)
        } else {
            // On the activity's scope: leaving takes this row away before the host is told (Camp.leave).
            RoundButton(R.drawable.ic_logout, stringResource(R.string.camp_leave)) {
                if (campSocial(view, huddle)) onEnd() else lifecycle.launch {
                    camp.leave()
                    toasts.show(Toast(resources.getString(R.string.camp_left), R.drawable.ic_logout))
                }
            }
        }
        RoundButton(R.drawable.ic_queue_music, stringResource(R.string.player_queue), onClick = onQueue)
        RoundButton(
            if (favourite) R.drawable.ic_favorite_fill else R.drawable.ic_favorite,
            if (own != null) stringResource(heartLabel(favourite)) else wait,
            tint = (if (favourite) LocalBrandColors.current.highlight else MaterialTheme.colorScheme.onSurface).copy(alpha = if (own != null) 1f else 0.38f),
        ) {
            when {
                own != null -> heart()
                reason == R.string.camp_save_ask || reason == R.string.huddle_keep_ask -> saving = { saved -> taps?.favourite(FavouriteTarget.Song(saved)) }
                else -> waiting()
            }
        }
        RoundButton(
            if (adds || suggests) R.drawable.ic_playlist_add else DockTab.LIBRARY.icon,
            stringResource(
                when {
                    adds -> R.string.camp_add_song
                    suggests -> R.string.camp_suggest_song
                    else -> DockTab.LIBRARY.label
                },
            ),
            onClick = onLibrary,
        )
        RoundButton(R.drawable.ic_more_horiz, if (own != null) stringResource(R.string.player_more) else wait, tint = MaterialTheme.colorScheme.onSurface.copy(alpha = if (own != null) 1f else 0.38f)) {
            when {
                own != null -> onMore(own)
                reason == R.string.camp_save_ask || reason == R.string.huddle_keep_ask -> saving = onMore
                else -> waiting()
            }
        }
    }
    saving?.let { then -> CampSaveAsk(ui.item.song, onDismiss = { saving = null }, then = then) }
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
internal fun CampReactions(view: CampView, modifier: Modifier, thump: Animatable<Float, AnimationVector1D>?) {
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
                val lane = Math.floorMod(seed, 101) / 50f - 1f
                val sway = Math.floorMod(seed / 101, 628) / 100f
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
internal fun CampBubble(note: CampNote, tail: Float?, onReply: (String) -> Unit, modifier: Modifier = Modifier, down: Boolean = false, onGone: () -> Unit) {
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
                        maxLines = 2,
                        overflow = TextOverflow.Ellipsis,
                        onTextLayout = { width = it.layoutInput.constraints.maxWidth },
                        modifier = Modifier.weight(1f, fill = false).clearAndSetSemantics {},
                    )
                    note.reply?.let { code ->
                        Text(
                            stringResource(if (code == "hello") R.string.camp_say_hi else R.string.camp_thanks),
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
internal fun CampRainHost() {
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
internal fun CampRain(emoji: String, line: String?, onGone: () -> Unit) {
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
internal fun CampDetails(details: @Composable () -> Unit, seek: @Composable () -> Unit) {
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
internal fun CampDedicationChip(view: CampView, huddle: HuddleState) {
    val playing = rememberCampPlaying(view.timeline) ?: return
    val (from, to) = campDedication(playing, view, huddle) ?: return
    val name = if (from.you) stringResource(R.string.camp_you) else from.name
    val brand = LocalBrandColors.current
    Box(contentAlignment = Alignment.Center, modifier = Modifier.fillMaxWidth().padding(top = 8.dp)) {
        Row(
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(6.dp),
            modifier = Modifier.heightIn(min = 28.dp).background(brand.highlightContainer, RoundedCornerShape(14.dp)).padding(start = 8.dp, end = 12.dp),
        ) {
            Icon(painterResource(R.drawable.ic_mail), null, tint = brand.onHighlightContainer, modifier = Modifier.size(16.dp))
            Text(
                if (to.you) stringResource(R.string.camp_dedicates_you, name) else stringResource(R.string.camp_dedicated, to.name, name),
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
internal fun CampAddedFace(view: CampView, huddle: HuddleState, modifier: Modifier) {
    val playing = rememberCampPlaying(view.timeline) ?: return
    val face = campAdder(playing, view, huddle) ?: return
    val words = if (face.you) stringResource(R.string.camp_added_by_you) else stringResource(R.string.camp_added_by, face.name)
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
internal fun rememberCampPlaying(state: Message.CampState?): Message.CampState? {
    val camp = rememberCamp()
    return produceState(remember(state) { state?.rebased(camp.serverNow() ?: System.currentTimeMillis()) }, state) {
        while (true) {
            val now = state?.rebased(camp.serverNow() ?: System.currentTimeMillis())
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
internal fun CampReactButton(view: CampView, open: Boolean, onOpen: (Boolean) -> Unit) {
    if (!campReacts(view, rememberHuddleState() ?: HuddleState())) return
    ChromeIconButton(if (open) R.drawable.ic_close else R.drawable.ic_add_reaction, stringResource(if (open) R.string.camp_react_close else R.string.camp_react), { onOpen(!open) })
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
internal fun CampPickerLayer(view: CampView, social: Boolean, open: Boolean, onOpen: (Boolean) -> Unit, top: Int, foot: Int) {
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
 * ([onClose]). A member whose host is before 4.5 reads in their place that the host needs a KJB update for them. The player hangs
 * it from the title row ([CampPickerLayer]); rows that do not fit scroll inside it. A touch anywhere on it is its own, between its round emoji too, never what is
 * under it. Each emoji holds still on its Noto art's first frame and plays it once a tap ([ReactionEmoji]); TalkBack
 * reads each button by name. Composed for the whole Camp and shown while [open], so the settings and the Huddle are read
 * before it opens: it opens on this phone's own order. Nothing for a Camp that does not react ([campReacts]).
 */
@Composable
internal fun CampReactionPicker(view: CampView, social: Boolean, open: Boolean, more: Boolean, onMore: (Boolean) -> Unit, onClose: () -> Unit, modifier: Modifier) {
    val camp = rememberCamp()
    val huddle = rememberHuddleState() ?: HuddleState()
    val scope = rememberCoroutineScope()
    val toasts = LocalToasts.current
    val resources = LocalResources.current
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
    val clean = settings?.camp?.cleanWords == true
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
                    val label = stringResource(if (more) R.string.camp_react_fewer else R.string.camp_react_more)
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
                    ) { Icon(painterResource(if (more) R.drawable.ic_expand_less else R.drawable.ic_expand_more), contentDescription = null, tint = BrandLilac, modifier = Modifier.size(22.dp)) }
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
                                        toasts.show(Toast(resources.getString(R.string.camp_skip_lost, view.hostName.orEmpty()), R.drawable.ic_skip_next_fill))
                                    }
                                }
                            }
                            .heightIn(min = 48.dp)
                            .padding(vertical = 7.dp)
                            .background(BrandLilac.copy(alpha = 0.1f), CircleShape)
                            .padding(horizontal = 11.dp, vertical = 8.dp),
                    )
                }
                Text(stringResource(R.string.camp_celebrate), style = MaterialTheme.typography.labelLarge, color = BrandLilac.copy(alpha = 0.7f), maxLines = 1, modifier = Modifier.padding(start = 8.dp, end = 2.dp))
                CELEBRATE_EMOJI.forEach { (code, emoji) ->
                    val label = stringResource(R.string.camp_celebrate_with, emoji)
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
                stringResource(R.string.camp_host_old_social, view.hostName.orEmpty()),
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
@OptIn(ExperimentalCoilApi::class)
@Composable
internal fun ReactionEmoji(emoji: String, taps: Int? = null, size: Dp = 32.dp) {
    val art = REACTION_ART.getOrNull(Messages.CAMP_REACTIONS.indexOf(emoji))
    var failed by remember(emoji) { mutableStateOf(false) }
    when {
        art == null || failed || LocalReducedMotion.current -> {
            // An emoji draws its own colours: the ink is the Camp card's, as on its ground.
            with(LocalDensity.current) { Text(emoji, fontSize = (size - 6.dp).toSp(), lineHeight = size.toSp(), color = BrandLilac) }
        }
        art == R.drawable.reaction_pig_face -> {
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
                painterResource(art),
                contentDescription = null,
                modifier = Modifier.size(size).graphicsLayer {
                    transformOrigin = TransformOrigin(0.5f, 0.9f)
                    translationY = lift.value.dp.toPx()
                    rotationZ = tilt.value
                },
            )
        }
        else -> {
            val context = LocalContext.current
            // The last of [taps] whose play came to its end, the one before stopped as a newer took its place included.
            var played by remember(emoji) { mutableIntStateOf(0) }
            val playing = taps == null || taps > played
            // Coil's default asks again only when the art or its size changes, never for a play or the still frame.
            CompositionLocalProvider(LocalAsyncImageModelEqualityDelegate provides AsyncImageModelEqualityDelegate.AllProperties) {
                AsyncImage(
                    remember(art, context, taps, playing) {
                        when {
                            taps == null -> reactionArtRequest(context, art)
                            // Until each is drawn the one before stays: the still frame into the play, which starts on it, and back.
                            // A cut, not the loader's fade, which would blend the still frame into the play's first ones.
                            playing -> reactionArtRequest(context, art).newBuilder().repeatCount(0).onAnimationEnd { played = maxOf(played, taps) }.useExistingImageAsPlaceholder(true).crossfade(false).build()
                            // Not animated, the app's loader draws a WebP's first frame.
                            else -> ImageRequest.Builder(context).data(art).useExistingImageAsPlaceholder(true).build()
                        }
                    },
                    contentDescription = null,
                    modifier = Modifier.size(size),
                    onError = { failed = true },
                )
            }
        }
    }
}

/** Start a Camp's own button in the player's top bar (button B, item 127): a small campfire next to "⋯". */
@Composable
internal fun CampfireButton(onClick: () -> Unit) {
    ChromeIconButton(R.drawable.ic_local_fire_department, stringResource(R.string.camp_start), onClick, tint = LocalBrandColors.current.highlight)
}

// Bars

/**
 * The Camp's bars, above the Now bar and at the top of the player: Rejoin while this phone plays its own music in a Camp
 * ("Camp with <host> is playing", spec 2.5); while other music plays on for the Camp's song (4.3), "Getting <song> from
 * <host>" over how much of it came ([campGetting]), or "Playing your music" when nothing comes. Then the host's one banner
 * at a time (4.5, design 5.3): the asks to skip the Camp shows ([CampView.skipAsks]) first, as its song plays now, Keep
 * or Skip; else the first suggestion, Not now or Add, one answer each.
 */
@Composable
internal fun CampBars() {
    val context = LocalContext.current
    val camp = rememberCamp()
    val view = rememberCampView()
    val incoming by remember(context) { HuddleGraph.files(context).incoming }.collectAsStateWithLifecycle()
    val streaming by remember(context) { HuddleGraph.files(context).streaming }.collectAsStateWithLifecycle()
    val now by rememberNow()
    val toasts = LocalToasts.current
    val resources = LocalResources.current
    val scope = rememberCoroutineScope()
    if (campRejoin(view)) {
        CampBar(
            if (view.phase == CampPhase.HOSTING) stringResource(R.string.camp_rejoin_yours) else stringResource(R.string.camp_rejoin_line, view.hostName.orEmpty()),
            stringResource(R.string.camp_rejoin),
        ) {
            scope.launch {
                camp.rejoin()
                toasts.show(Toast(resources.getString(R.string.camp_back), R.drawable.ic_local_fire_department))
            }
        }
    }
    if (view.filling && campPlayer(view)) {
        val place = view.state?.let { state -> campPlace(state, camp.serverNow() ?: now) }
        val getting = campGetting(view, place?.song, place?.hash, incoming, streaming)
        if (getting == null) {
            CampBar(stringResource(R.string.camp_filling), action = null, onClick = null)
        } else {
            CampBar(
                stringResource(R.string.camp_getting, getting.song.title, getting.from),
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
            stringResource(R.string.camp_skip_wants, asks.size, 1 + view.state?.members.orEmpty().size),
            stringResource(R.string.camp_skip),
            below = {
                Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(6.dp), modifier = Modifier.padding(top = 2.dp)) {
                    // The line after them names them.
                    Row(horizontalArrangement = Arrangement.spacedBy(-STACK_OVERLAP), modifier = Modifier.clearAndSetSemantics {}) {
                        asks.forEach { ask -> FriendFace(ask.name, friendColor(ask.friendId), 22.dp, gap = HuddleCardGround, id = ask.friendId) }
                    }
                    Text(stringResource(R.string.camp_skip_asked, ListFormatter.getInstance().format(asks.map { it.name })), style = MaterialTheme.typography.bodySmall, color = CampEmberInk.copy(alpha = 0.8f))
                }
            },
            second = stringResource(R.string.camp_keep),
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
                    if (add) toasts.show(Toast(resources.getString(R.string.camp_suggest_added, song.title), R.drawable.ic_playlist_add))
                }
            }
        }
        CampBar(
            stringResource(R.string.camp_suggests, suggestion.name, song.title),
            stringResource(R.string.lib_add),
            below = song.artist?.let { artist -> { Text(artist, style = MaterialTheme.typography.bodySmall, color = CampEmberInk.copy(alpha = 0.8f)) } },
            second = stringResource(R.string.camp_not_now),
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
internal fun CampBar(text: String, action: String?, below: (@Composable () -> Unit)? = null, second: String? = null, onSecond: (() -> Unit)? = null, onClick: (() -> Unit)?) {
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
            Icon(painterResource(R.drawable.ic_local_fire_department), contentDescription = null, tint = HuddleGold, modifier = Modifier.size(18.dp))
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
 * or a slim row for the Camp you are in. With [start] (the Huddle page) and no Camp, "Start a Camp" for friends.
 */
@Composable
internal fun CampCardHost(modifier: Modifier, start: Boolean = false) {
    val camp = rememberCamp()
    val view = rememberCampView()
    val nav = LocalNavigator.current
    val toasts = LocalToasts.current
    val resources = LocalResources.current
    val scope = rememberCoroutineScope()
    val now by rememberNow()
    val context = LocalContext.current
    // The Camp this phone was in last, ended or left, while its recap is here (4.5, design 3.8).
    val recap by produceState<String?>(null, view.phase, view.campId) {
        value = view.campId?.takeIf { (view.phase == CampPhase.ENDED || view.phase == CampPhase.LEFT) && campRecapHere(HuddleGraph.campLog(context), it) }
    }
    var sheet by rememberSaveable(stateSaver = CampSheetSaver) { mutableStateOf<CampSheet?>(null) }
    CampSheetsHost(sheet) { sheet = it }
    val player = { nav.show(FullScreen.Player) }
    val join = { campId: String ->
        scope.launch {
            if (camp.join(campId)) player() else toasts.show(Toast(resources.getString(R.string.camp_not_joined), R.drawable.ic_error, Tone.ERROR))
        }
    }
    when (val card = campCard(view, now, rememberHuddleState() ?: HuddleState())) {
        // A host on a KJB before 4.4 (ss1): "Needs KJB 4.4", and a tap says who needs it.
        is CampCard.Invited -> CampCardRow(
            if (card.again) stringResource(R.string.camp_rejoin_line, card.invite.hostName) else stringResource(R.string.camp_queue, card.invite.hostName),
            card.invite.song,
            stringResource(if (!card.joins) R.string.camp_host_old else if (card.again) R.string.camp_rejoin else R.string.camp_join),
            modifier,
            onDismiss = { camp.notNow(card.invite.campId) }.takeUnless { card.again },
        ) { if (card.joins) join(card.invite.campId) else scope.launch { toasts.show(Toast(resources.getString(R.string.camp_host_newer, card.invite.hostName), R.drawable.ic_error, Tone.ERROR)) } }
        is CampCard.Hosting -> CampCardRow(
            stringResource(R.string.camp_on_count, card.live.count),
            card.song,
            stringResource(R.string.camp_open),
            modifier,
            onClick = player,
        )
        is CampCard.In -> CampCardRow(stringResource(R.string.camp_with, card.hostName), card.song, stringResource(R.string.camp_open), modifier, onClick = player)
        null -> if (start) {
            Column(modifier, verticalArrangement = Arrangement.spacedBy(16.dp)) {
                recap?.let { campId -> CampEndedCard(view.phase == CampPhase.LEFT, view.micTo.takeIf { view.phase == CampPhase.LEFT }, Modifier, onInsights = { nav.open(Page.CampRecaps) }) { nav.show(FullScreen.CampRecap(campId)) } }
                CampBandCard(stringResource(R.string.camp_new), stringResource(R.string.camp_start), stringResource(R.string.camp_card_text), Modifier) {
                    LyrifyButton(stringResource(R.string.camp_start), onClick = { sheet = CampSheet.Start() }, modifier = Modifier.weight(1f), icon = R.drawable.ic_local_fire_department, compact = true)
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
internal fun CampCardRow(label: String, song: CardSong?, action: String, modifier: Modifier, onDismiss: (() -> Unit)? = null, onClick: () -> Unit) {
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
                    Icon(painterResource(R.drawable.ic_local_fire_department), contentDescription = null, tint = HuddleGold, modifier = Modifier.size(12.dp))
                }
            }
            Column(Modifier.weight(1f)) {
                Text(label, style = MaterialTheme.typography.labelMedium.copy(fontWeight = FontWeight.Bold), color = CampEmberInk, maxLines = 1, overflow = TextOverflow.Ellipsis)
                song?.let { Text(listOfNotNull(it.title, it.artist).joinToString(" · "), style = MaterialTheme.typography.bodyMedium, color = BrandLilac, maxLines = 1, overflow = TextOverflow.Ellipsis) }
            }
            LyrifyButton(action, onClick = onClick, kind = ButtonKind.SECONDARY, compact = true)
            onDismiss?.let { ChromeIconButton(R.drawable.ic_close, stringResource(R.string.camp_not_now), it, glass = false) }
        }
    }
}

/**
 * The Camp's card on its warm ground (the mockup's .campc): a campfire [kicker], its [title] and [line], and its buttons,
 * the next under the first where they do not fit side by side.
 */
@Composable
internal fun CampBandCard(kicker: String, title: String, line: String, modifier: Modifier, actions: @Composable FlowRowScope.() -> Unit) {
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
                Icon(painterResource(R.drawable.ic_local_fire_department), contentDescription = null, tint = HuddleGold, modifier = Modifier.size(16.dp))
                Text(kicker.uppercase(), style = MaterialTheme.typography.labelMedium.copy(fontWeight = FontWeight.Bold), color = CampEmberInk)
            }
            Text(title, style = CampCardTitle, color = BrandLilac, modifier = Modifier.semantics { heading() })
            Text(line, style = MaterialTheme.typography.bodyMedium, color = BrandLilac.copy(alpha = 0.88f))
            FlowRow(horizontalArrangement = Arrangement.spacedBy(8.dp), verticalArrangement = Arrangement.spacedBy(8.dp), modifier = Modifier.padding(top = 10.dp), content = actions)
        }
    }
}

/**
 * The Huddle page's card once the Camp ended or you [left] it, while its recap is here (4.5, design 3.8): the song plays
 * on, or who has the mic you passed as you left ([micTo]); the recap is ready and the rest is deleted; See the recap
 * ([onRecap]) and, beside it, Insights' Camp recaps ([onInsights]).
 */
@Composable
internal fun CampEndedCard(left: Boolean, micTo: String?, modifier: Modifier, onInsights: () -> Unit, onRecap: () -> Unit) {
    CampBandCard(stringResource(if (left) R.string.camp_left_card else R.string.camp_ended_card), micTo?.let { stringResource(R.string.camp_mic_has, it) } ?: stringResource(R.string.camp_plays_on), stringResource(R.string.camp_recap_ready), modifier) {
        LyrifyButton(stringResource(R.string.camp_see_recap), onClick = onRecap, compact = true)
        LyrifyButton(stringResource(R.string.recap_see_insights), onClick = onInsights, kind = ButtonKind.SECONDARY, compact = true)
    }
}

// Once, anywhere

/**
 * The Camp in the app, once (the shell, AppShell.kt): what it says once as messages ("Kit is hosting now", "Auk added
 * Paper Lantern"), the Camp ending, the host's answer to a member asking to skip or to its suggestion (4.5), the sheet
 * for a song tapped in a Camp ([CampPickSheet]), and Delete mine or Keep both for another version of a Camp song once the
 * host's copy is here.
 */
@Composable
internal fun CampHost() {
    val camp = rememberCamp()
    val view = rememberCampView()
    val toasts = LocalToasts.current
    val resources = LocalResources.current
    val nav = LocalNavigator.current
    val context = LocalContext.current
    LaunchedEffect(camp) {
        camp.said.collect { said ->
            val words = when (said) {
                is CampSaid.HostingNow -> said.name?.let { resources.getString(R.string.camp_hosting, it) } ?: resources.getString(R.string.camp_hosting_you)
                is CampSaid.CouldNotReach -> resources.getString(R.string.camp_no_reach, said.name)
                is CampSaid.Added ->
                    if (said.more == 0) resources.getString(R.string.camp_added_said, said.name, said.song.title) else resources.getQuantityString(R.plurals.camp_added_said_more, said.more, said.name, said.song.title, said.more)
                is CampSaid.NotSending -> resources.getString(R.string.camp_not_sending, said.name)
                is CampSaid.NotAdded -> resources.getString(R.string.camp_not_added_said, said.song.title)
                CampSaid.EndedEmpty -> resources.getString(R.string.camp_ended_empty)
                // The host's skip banner and answer sheet show them.
                is CampSaid.AsksToSkip -> null
                is CampSaid.AsksToJoin -> null
                is CampSaid.Brought -> resources.getString(R.string.camp_brought, said.by, said.name)
                is CampSaid.Asked -> resources.getString(R.string.camp_bring_asked, said.host)
                is CampSaid.NotLetIn -> resources.getString(R.string.camp_not_let_in, said.name)
                CampSaid.NoAnswer -> resources.getString(R.string.huddle_no_answer)
                is CampSaid.Friends -> resources.getString(R.string.huddle_joined, said.name)
                is CampSaid.RequestSent -> resources.getString(R.string.camp_request_sent, said.name)
                CampSaid.RequestTaken -> resources.getString(R.string.camp_request_taken)
                is CampSaid.RequestLeft -> resources.getString(R.string.camp_request_left, said.name)
                CampSaid.RequestEnded -> resources.getString(R.string.camp_request_ended)
                CampSaid.RequestsFull -> resources.getString(R.string.camp_requests_full, Camp.REQUESTS_MAX)
                is CampSaid.RequestsStopped -> {
                    launch { if (toasts.show(Toast(resources.getString(R.string.camp_requests_stopped, said.name), R.drawable.ic_local_fire_department, action = resources.getString(R.string.player_undo)))) camp.stopRequests(said.self, false) }
                    null
                }
            }
            words?.let { launch { toasts.show(Toast(it, R.drawable.ic_local_fire_department)) } }
        }
    }
    // A member's Camp ended by its host, or gone quiet for good: the song plays on, just for them. As a Camp ends for this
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
        if (fresh && (before !in listOf(CampPhase.HOSTING, CampPhase.LISTENING, CampPhase.STEPPED_OUT) || view.phase != CampPhase.ENDED && view.phase != CampPhase.LEFT)) return@LaunchedEffect
        val member = view.phase == CampPhase.ENDED && view.hostId != null
        val ended = Toast(resources.getString(R.string.camp_ended_by, view.hostName.orEmpty()), R.drawable.ic_local_fire_department)
        val player = FullScreen.Player in nav.state.views
        val campId = pending ?: view.campId
        pending = campId
        if (fresh && member && player) launch { toasts.show(ended) }
        // The closing line's time from the end: a late look has already had it.
        val rain = launch { delay((RAIN_MS + RAIN_FADE_MS).toLong()) }
        val recap = campId?.takeIf { campRecapHere(HuddleGraph.campLog(context), it) }
        if (fresh && recap != null && player) rain.join()
        pending = null
        when {
            recap != null && player && FullScreen.Player in nav.state.views -> nav.show(FullScreen.CampRecap(recap))
            !member -> Unit
            recap != null -> if (toasts.show(Toast(resources.getString(R.string.camp_ended_recap), R.drawable.ic_local_fire_department, action = resources.getString(R.string.camp_see_recap)))) nav.show(FullScreen.CampRecap(recap))
            !player -> toasts.show(ended)
        }
    }
    // This phone's tap the Camp did nothing with, said once (18.26 item 3), not one standing as the app comes up, nor one
    // the view held while the app was away and that is old by the time it shows.
    var told by remember { mutableStateOf(view.answer) }
    LaunchedEffect(view.answer) {
        val words = view.answer?.takeIf { it != told && camp.serverNow()?.let { now -> now - it.t <= ANSWER_SAID_MS } != false }?.let { answer -> campAnswerWords(answer.outcome) }
        told = view.answer
        words?.let { toasts.show(Toast(resources.getString(it, view.hostName.orEmpty()), R.drawable.ic_info)) }
    }
    // The host's answer to this member's suggestion (4.5, design 2.4), said once: not one standing as the app comes up,
    // nor again as the host's states repeat it.
    var heard by remember { mutableStateOf(view.suggestAnswer) }
    LaunchedEffect(view.suggestAnswer) {
        val answer = view.suggestAnswer?.takeIf { it != heard } ?: return@LaunchedEffect
        heard = answer
        toasts.show(Toast(resources.getString(if (answer.added) R.string.camp_suggest_yes else R.string.camp_suggest_no, view.hostName.orEmpty()), if (answer.added) R.drawable.ic_playlist_add else R.drawable.ic_info))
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
const val CAMP_WHO_TAG: String = "camp who"

/** The faces row's tag, for the device tests (CampScreenDeviceTest). */
const val CAMP_FACES_TAG: String = "camp faces"

/** A reaction's tag as it floats, for the tests (CampPlayerLayoutTest); TalkBack passes over it. */
const val CAMP_REACTION_TAG: String = "camp reaction"

/** The reaction picker's tag, for the tests (CampPlayerLayoutTest). */
const val CAMP_PICKER_TAG: String = "camp reaction picker"

/** A Camp bubble and its tail, for the tests (CampPlayerLayoutTest). */
const val CAMP_BUBBLE_TAG: String = "camp bubble"
const val CAMP_BUBBLE_TAIL_TAG: String = "camp bubble tail"

/**
 * A Camp bubble shows [NOTE_MS], a dedication [DEDICATION_MS], or [DEDICATION_YOURS_MS] when it is to you (design 5.2); it
 * pops in for [BUBBLE_IN_MS] and goes in [BUBBLE_OUT_MS] (the owner's mockup), its end [BUBBLE_REACH] past its tail.
 */
private const val NOTE_MS = 3_400L
private const val DEDICATION_MS = 6_500L
private const val DEDICATION_YOURS_MS = 9_000L
private const val BUBBLE_IN_MS = 380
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
internal fun campReactionRows(sent: Map<String, Int>): List<List<String>> {
    val first = Messages.CAMP_REACTIONS.sortedByDescending { sent[it] ?: 0 }.take(6)
    return listOf(first) + (Messages.CAMP_REACTIONS - first.toSet()).chunked(6)
}

/**
 * A Camp reaction's animated [art] (4.4, rx2): the one request the app's image loader plays an animated image for. Never
 * from memory: an animation is never kept there, and a still copy of the same art kept by another request would show.
 */
internal fun reactionArtRequest(context: Context, art: Int): ImageRequest =
    ImageRequest.Builder(context).data(art).decoderFactory(AnimatedImageDecoder.Factory()).memoryCachePolicy(CachePolicy.DISABLED).build()

/** What TalkBack says for each of [Messages.CAMP_REACTIONS]. */
internal val REACTION_WORDS: List<Int> = listOf(
    R.string.camp_react_love, R.string.camp_react_fire, R.string.camp_react_laugh, R.string.camp_react_wow, R.string.camp_react_clap, R.string.camp_react_rock,
    R.string.camp_react_pig_face, R.string.camp_react_pig, R.string.camp_react_angry, R.string.camp_react_guitar, R.string.camp_react_dance, R.string.camp_react_cry, R.string.camp_react_tear, R.string.camp_react_drum,
    R.string.camp_react_mind_blown, R.string.camp_react_heart_hands, R.string.camp_react_sleepy, R.string.camp_react_cool,
)

/** What TalkBack says for each of [Messages.CAMP_HEARTS]. */
internal val HEART_WORDS: List<Int> = listOf(
    R.string.camp_react_heart_eyes, R.string.camp_react_smiling_hearts, R.string.camp_react_purple_heart, R.string.camp_react_black_heart, R.string.camp_react_broken_heart, R.string.camp_react_holding_tears,
)

/** What each of [Messages.CAMP_BYES] says. */
internal val BYE_WORDS: List<Int> = listOf(R.string.camp_bye_rock, R.string.camp_bye_cheers, R.string.camp_bye_peace, R.string.camp_bye_night)

/** Celebrate's two cues and their emoji, on the picker and in the rain (4.5, design 3.7). */
internal val CELEBRATE_EMOJI: Map<String, String> = mapOf("cheers" to "\uD83C\uDF7B", "rockout" to "\uD83E\uDD18")

/** What each of [Messages.CAMP_CLOSERS] says. */
internal val CLOSING_WORDS: List<Int> = listOf(R.string.camp_closing_goodnight, R.string.camp_closing_show, R.string.camp_closing_encore)

/** The emoji each of [Messages.CAMP_CLOSERS] rains, its line's own (design 3.7). */
internal val CLOSING_EMOJI: Map<String, String> = mapOf("goodnight" to "\uD83E\uDD18", "show" to "\uD83C\uDFB8", "encore" to "\uD83D\uDD25")

/**
 * The words a phrase cue's [code] says (4.5, design 2.2; the owner's mockup), the one place phrases get theirs: a swear
 * line its clean twin's ([CLEAN_TWINS]) to a reader with Clean words on ([clean]). None for a code that is no phrase.
 */
@StringRes
internal fun cueWords(code: String, clean: Boolean): Int? = CUE_WORDS[CLEAN_TWINS[code]?.takeIf { clean } ?: code]

/** Each phrase cue's words ([cueWords]): the lines, the swear lines, the clean lines, Skip? and Say hi's hello. */
private val CUE_WORDS: Map<String, Int> = mapOf(
    "riff" to R.string.camp_cue_riff, "solo" to R.string.camp_cue_solo, "up" to R.string.camp_cue_up, "wait" to R.string.camp_cue_wait, "again" to R.string.camp_cue_again, "who" to R.string.camp_cue_who,
    "shit" to R.string.camp_cue_shit, "fuck" to R.string.camp_cue_fuck, "fyeah" to R.string.camp_cue_fyeah, "holy" to R.string.camp_cue_holy, "damn" to R.string.camp_cue_damn,
    "whoa" to R.string.camp_cue_whoa, "hellyeah" to R.string.camp_cue_hellyeah, "noway" to R.string.camp_cue_noway,
    "skip" to R.string.camp_cue_skip, "hello" to R.string.camp_cue_hello,
)

/** Each swear line's clean twin (the owner's mockup's CLEANMAP): what a reader with Clean words on reads, and their picker offers. */
private val CLEAN_TWINS: Map<String, String> = mapOf("shit" to "whoa", "fuck" to "hellyeah", "fyeah" to "hellyeah", "holy" to "noway", "damn" to "whoa")

/**
 * Each of [Messages.CAMP_REACTIONS] as Google's Noto Animated Emoji (CC BY 4.0, credited in NOTICE): its animated WebP
 * from googlefonts.github.io/noto-emoji-animation, cut to 128 px (sharp at 32 dp on the densest screens) and 15 frames a
 * second, so all together stay under 2.2 MB. Noto animates no pig face: it is Noto Emoji's still image (Apache 2.0, a
 * 128 px PNG), which [ReactionEmoji] bounces.
 */
internal val REACTION_ART: List<Int> = listOf(
    R.raw.reaction_love, R.raw.reaction_fire, R.raw.reaction_laugh, R.raw.reaction_wow, R.raw.reaction_clap, R.raw.reaction_rock,
    R.drawable.reaction_pig_face, R.raw.reaction_pig, R.raw.reaction_angry, R.raw.reaction_guitar, R.raw.reaction_dance, R.raw.reaction_cry, R.raw.reaction_tear, R.raw.reaction_drum,
    R.raw.reaction_mindblown, R.raw.reaction_hearthands, R.raw.reaction_sleepy, R.raw.reaction_cool,
)

/** How old a tap's answer may be and still be said: past a held tap's song read ([Camp.HASH_STUCK_MS]) and a few sends. */
private const val ANSWER_SAID_MS: Long = 30_000

/** How long an invite shows on Library's card (spec 5). */
private const val INVITE_SHOWN_MS: Long = 6 * 3_600_000L

/** The header's faces: 28 dp, each over the one before by 8 dp, four at most before "+N". */
private val STACK_FACE = 28.dp
private val STACK_OVERLAP = 8.dp
private const val STACK_FACES = 4

private val CampTitle = display(16, 20, weight = 700)
private val CampCardTitle = display(22, 27, -0.01, weight = 720)
private val CampLine = display(26, 32, -0.01, weight = 700)
