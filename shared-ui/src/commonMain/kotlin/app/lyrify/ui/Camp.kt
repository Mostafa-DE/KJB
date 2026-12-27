package app.lyrify.ui

// The Camp's state and helpers the screens share (lyrify-bench handoff/ios/u-plan.md, U2d0).

import androidx.compose.runtime.Composable
import androidx.compose.runtime.remember
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import app.lyrify.huddle.Camp
import app.lyrify.huddle.CampControl
import app.lyrify.huddle.CampFiles
import app.lyrify.huddle.CampMemberState
import app.lyrify.huddle.CampPhase
import app.lyrify.huddle.CampView
import app.lyrify.huddle.FileStage
import app.lyrify.huddle.Friend
import app.lyrify.huddle.HuddleState
import app.lyrify.huddle.IncomingFile
import app.lyrify.huddle.MeetState
import app.lyrify.huddle.Messages
import app.lyrify.huddle.StepOut
import app.lyrify.huddle.campAddsMany
import app.lyrify.huddle.campControls
import app.lyrify.huddle.campMeet
import app.lyrify.library.SongRef
import app.lyrify.player.CampPicked
import app.lyrify.player.pickedSource
import app.lyrify.sharedui.Res
import app.lyrify.sharedui.camp_add_max
import app.lyrify.sharedui.camp_add_one
import app.lyrify.sharedui.camp_added
import app.lyrify.sharedui.camp_added_songs
import app.lyrify.sharedui.camp_bye_cheers
import app.lyrify.sharedui.camp_bye_night
import app.lyrify.sharedui.camp_bye_peace
import app.lyrify.sharedui.camp_bye_rock
import app.lyrify.sharedui.camp_closing_encore
import app.lyrify.sharedui.camp_closing_goodnight
import app.lyrify.sharedui.camp_closing_show
import app.lyrify.sharedui.camp_control_all
import app.lyrify.sharedui.camp_control_host
import app.lyrify.sharedui.camp_control_host_others
import app.lyrify.sharedui.camp_control_you
import app.lyrify.sharedui.camp_control_you_others
import app.lyrify.sharedui.camp_not_added
import app.lyrify.sharedui.camp_not_added_songs
import app.lyrify.sharedui.camp_not_saved_room
import app.lyrify.sharedui.camp_not_sending
import app.lyrify.sharedui.camp_save_ask
import app.lyrify.sharedui.camp_temp_host
import app.lyrify.sharedui.camp_wait_download
import app.lyrify.sharedui.huddle_file_expired
import app.lyrify.sharedui.huddle_file_failed
import app.lyrify.sharedui.huddle_keep_ask
import app.lyrify.sharedui.player_not_on_phone
import org.jetbrains.compose.resources.StringResource
import org.jetbrains.compose.resources.getPluralString
import org.jetbrains.compose.resources.getString
import org.jetbrains.compose.resources.pluralStringResource
import org.jetbrains.compose.resources.stringResource

/**
 * A face in the Camp's row: [name] as this phone calls them ("You" for [you]), [key] for their colour (a friend's id, else
 * who they are), the [host], [away] (their own Pause or music, quiet for a while: greyed; a host only by its own, tl3), and
 * a member [getting] the song as the host lists them; and while only the host controls, one the host lets [controls] and
 * a friend the host [canControl] (on the host's phone; cm1). A member grabbing a [drink], or one the host [lost] (4.5).
 * What their row offers for a friend request, [meet] ([campMeet], F2). On the host's phone, a friend whose KJB is before
 * 4.5 ([oldSocial]): it reads none of the hearts and phrases ([Messages.SOCIAL_LEVEL]).
 */
data class CampFace(val name: String, val key: String, val you: Boolean, val host: Boolean, val away: Boolean, val getting: Boolean = false, val controls: Boolean = false, val canControl: Boolean = false, val drink: Boolean = false, val lost: Boolean = false, val meet: MeetState? = null, val oldSocial: Boolean = false)

/**
 * Who is in [view]'s Camp, the host first, then the members as its state lists them (listening first, Q14): your
 * friends by the name you call them, others by the name they gave, or its stand-in; you away at once on your own phone, and a host by its own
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
        val friend = huddle.friends.firstOrNull { it.self != null && it.self == member.self }
        CampFace(friend?.shownName ?: member.name, friend?.id ?: member.self ?: member.name, you, host = false, away = if (you) view.away != null else member.state == CampMemberState.STEPPED_OUT, getting = !you && member.getting, controls = onlyHost && member.controls, canControl = hosting && onlyHost && friend != null, drink = member.drink, lost = member.lost, meet = campMeet(view, huddle, member), oldSocial = hosting && friend != null && friend.level < Messages.SOCIAL_LEVEL)
    }
}

/**
 * Who is in [view]'s Camp with this phone, by their key in [campFaces] (a friend's id for a friend): the player's "Auk is
 * playing this too" and the faces on its cover leave them out, as they are in the Camp already (fx5). None out of one.
 */
fun campMemberIds(view: CampView, huddle: HuddleState): Set<String> = when (view.phase) {
    CampPhase.HOSTING, CampPhase.JOINING, CampPhase.LISTENING, CampPhase.STEPPED_OUT -> campFaces(view, huddle).filterNot { it.you }.mapTo(HashSet()) { it.key }
    else -> emptySet()
}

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

/**
 * Who can change songs in [view]'s Camp, for the header and Camp settings (fx5, item 11): everyone; else the host and the
 * members it lets control ([campControls], cf2), [self] among them (the host, or a member let control) or not.
 */
fun campControlWords(view: CampView, self: String?): StringResource {
    val others = view.state?.members.orEmpty().any { it.controls && it.self != self }
    return when {
        view.state?.control == CampControl.EVERYONE -> Res.string.camp_control_all
        view.phase == CampPhase.HOSTING -> if (others) Res.string.camp_control_you_others else Res.string.camp_control_you
        campControls(view.state, self) -> Res.string.camp_control_you_others
        others -> Res.string.camp_control_host_others
        else -> Res.string.camp_control_host
    }
}

/** The Camp's song of [playing] (its hash) is not on this member's phone yet: no copy of its own, and none arrived ([CampFiles.playable]). */
fun campMissing(view: CampView, playing: String?, files: CampFiles): Boolean =
    view.phase != CampPhase.HOSTING && playing != null && playing !in view.copies && files.playable(playing) == null

/** Leave's "Hand the Camp to:": the members who are your friends, as the state lists them, listening first (the first is picked). */
fun campHeirs(view: CampView, huddle: HuddleState): List<Friend> =
    view.state?.members.orEmpty().mapNotNull { member -> huddle.friends.firstOrNull { it.self != null && it.self == member.self } }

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

/** Who sent a reaction ([app.lyrify.huddle.CampReaction.self]): their face among [campFaces], the host first; null for someone not in the Camp. */
fun campReactor(view: CampView, huddle: HuddleState, self: String?): CampFace? {
    if (self == null) return null
    val faces = campFaces(view, huddle)
    val host = if (view.phase == CampPhase.HOSTING) huddle.self else huddle.friends.firstOrNull { it.id == view.hostId }?.self
    if (self == host) return faces.first()
    return faces.getOrNull(1 + (view.state?.members.orEmpty().indexOfFirst { it.self == self }.takeIf { it >= 0 } ?: return null))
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

/** Why Add to the Camp cannot take songs at once ([campAddLimit]): too many, or more than one. */
enum class CampAddLimit { TOO_MANY, ONE_AT_A_TIME }

/**
 * Why Add to the Camp cannot take [count] songs at once, though this phone may add (ma1): more than
 * [Messages.CAMP_ADD_MAX], or several while [view]'s host is a friend on 4.2 ([huddle], [campAddsMany]).
 * Null when it can, and toward a host gone from the friends list, whose KJB is not known: Camp.add refuses several then.
 */
fun campAddLimit(count: Int, view: CampView, huddle: HuddleState?): CampAddLimit? = when {
    count > Messages.CAMP_ADD_MAX -> CampAddLimit.TOO_MANY
    count > 1 && huddle != null && !campAddsMany(view, huddle) && huddle.friends.any { it.id == view.hostId } -> CampAddLimit.ONE_AT_A_TIME
    else -> null
}

/** [limit] ([campAddLimit]) in words, with the most songs or [host]'s name. */
@Composable
fun campAddLimitWords(limit: CampAddLimit, host: String): String = when (limit) {
    CampAddLimit.TOO_MANY -> pluralStringResource(Res.plurals.camp_add_max, Messages.CAMP_ADD_MAX, plainNumber(Messages.CAMP_ADD_MAX.toLong()))
    CampAddLimit.ONE_AT_A_TIME -> stringResource(Res.string.camp_add_one, host)
}

/**
 * What the toast says once Add to the Camp of [count] songs went ([added], [Camp.add]) or not (ma1): [title], the one
 * song's, or how many were added; or that they could not be.
 */
suspend fun campAddedWords(added: Boolean, count: Int, title: String): String = when {
    !added -> getString(if (count == 1) Res.string.camp_not_added else Res.string.camp_not_added_songs)
    count == 1 -> getString(Res.string.camp_added, title)
    else -> getPluralString(Res.plurals.camp_added_songs, count, plainNumber(count.toLong()))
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
 * Whether this member suggests songs to [view]'s Camp in place of adding them (4.5, design 2.4): its host lets it add
 * nothing ([campPicks]) and has the Camp's [social] side ([app.lyrify.huddle.campSocial]).
 */
fun campSuggests(view: CampView, self: String?, social: Boolean): Boolean =
    social && (view.phase == CampPhase.LISTENING || view.phase == CampPhase.STEPPED_OUT) && CampPick.ADD !in campPicks(view, self)

/**
 * Why a Camp song has no own copy yet ([campWaitWords]): failed, expired, no room, kept temporary by the host, Save offered,
 * Keep offered (a friend's Listen first copy), or still downloading; with nothing loaded ([campNoSong]) also not on this phone, its host, or not sent by the host.
 */
enum class CampWait { FAILED, EXPIRED, NO_ROOM, TEMP_HOST, SAVE_ASK, KEEP_ASK, DOWNLOAD, NOT_HERE, NOT_SENDING }

/**
 * Why [playing] has no own copy yet (:app's campOwnSong null), for the Camp's heart and More and the cover's double tap: its
 * download still to come, or why this phone will not keep it: it could not be received, it expired, or no room (a full
 * disk, or [streaming] only on a phone almost full). Each whole in the one-line toast at 360 dp and font 1.5 (fx12). A
 * temporary copy ([IncomingFile.temporary], fx14), coming or here, offers "Save this song to keep it?" while [view]'s host
 * lets members keep songs, else says the host keeps them temporary. A friend's Listen first copy asks "Keep this song?" once it is here.
 */
fun campWaitWords(playing: SongRef, incoming: Map<String, IncomingFile>, streaming: Map<String, String>, view: CampView): CampWait {
    val entry = incoming[playing.path.substringAfter("://")]
    return when {
        entry?.stage == FileStage.FAILED -> CampWait.FAILED
        entry?.stage == FileStage.EXPIRED -> CampWait.EXPIRED
        entry?.stage == FileStage.NO_ROOM -> CampWait.NO_ROOM
        entry?.temporary == true -> if (view.state?.membersKeep == false) CampWait.TEMP_HOST else CampWait.SAVE_ASK
        entry?.listen == true && entry.stage == FileStage.SAVED -> CampWait.KEEP_ASK
        entry == null && playing.path.substringAfter("://") in streaming -> CampWait.NO_ROOM
        else -> CampWait.DOWNLOAD
    }
}

/** [wait] ([campWaitWords], [campNoSong]) in words, with the [host]'s name where it is the host's doing. */
@Composable
fun campWaitText(wait: CampWait, host: String = ""): String = stringResource(
    when (wait) {
        CampWait.FAILED -> Res.string.huddle_file_failed
        CampWait.EXPIRED -> Res.string.huddle_file_expired
        CampWait.NO_ROOM -> Res.string.camp_not_saved_room
        CampWait.TEMP_HOST -> Res.string.camp_temp_host
        CampWait.SAVE_ASK -> Res.string.camp_save_ask
        CampWait.KEEP_ASK -> Res.string.huddle_keep_ask
        CampWait.DOWNLOAD -> Res.string.camp_wait_download
        CampWait.NOT_HERE -> Res.string.player_not_on_phone
        CampWait.NOT_SENDING -> Res.string.camp_not_sending
    },
    host,
)

/**
 * "Keep this Camp's songs on your phone?" (fx14, in place of fx5's one-time note): to a member once per join, as the
 * first state tells it the host sends songs and lets members keep them; never to the host, whose songs play from its
 * phone.
 */
fun campKeepAsk(view: CampView): Boolean = view.keep == null && view.state?.let { it.autoSend && it.membersKeep } == true &&
    (view.phase == CampPhase.JOINING || view.phase == CampPhase.LISTENING || view.phase == CampPhase.STEPPED_OUT)

/** The app's [Camp] ([UiGraph.camp]). */
@Composable
fun rememberCamp(): Camp {
    val graph = LocalUiGraph.current
    return remember(graph) { graph.camp }
}

/** The Camp as this phone sees it, as it changes. */
@Composable
fun rememberCampView(): CampView = rememberCamp().view.collectAsStateWithLifecycle().value

/** What each of [Messages.CAMP_BYES] says. */
val BYE_WORDS: List<StringResource> = listOf(Res.string.camp_bye_rock, Res.string.camp_bye_cheers, Res.string.camp_bye_peace, Res.string.camp_bye_night)

/** What each of [Messages.CAMP_CLOSERS] says. */
val CLOSING_WORDS: List<StringResource> = listOf(Res.string.camp_closing_goodnight, Res.string.camp_closing_show, Res.string.camp_closing_encore)
