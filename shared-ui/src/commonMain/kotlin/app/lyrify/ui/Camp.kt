package app.lyrify.ui

// The Camp's state and helpers the screens share (lyrify-bench handoff/ios/u-plan.md, U2d0).

import app.lyrify.huddle.CampControl
import app.lyrify.huddle.CampMemberState
import app.lyrify.huddle.CampPhase
import app.lyrify.huddle.CampView
import app.lyrify.huddle.HuddleState
import app.lyrify.huddle.MeetState
import app.lyrify.huddle.campMeet

/**
 * A face in the Camp's row: [name] as this phone calls them ("You" for [you]), [key] for their colour (a friend's id, else
 * who they are), the [host], [away] (their own Pause or music, quiet for a while: greyed; a host only by its own, tl3), and
 * a member [getting] the song as the host lists them; and while only the host controls, one the host lets [controls] and
 * a friend the host [canControl] (on the host's phone; cm1). A member grabbing a [drink], or one the host [lost] (4.5).
 * What their row offers for a friend request, [meet] ([campMeet], F2).
 */
data class CampFace(val name: String, val key: String, val you: Boolean, val host: Boolean, val away: Boolean, val getting: Boolean = false, val controls: Boolean = false, val canControl: Boolean = false, val drink: Boolean = false, val lost: Boolean = false, val meet: MeetState? = null)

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
        val friend = huddle.friends.firstOrNull { it.self != null && it.self == member.self }
        CampFace(friend?.shownName ?: member.name, friend?.id ?: member.self ?: member.name, you, host = false, away = if (you) view.away != null else member.state == CampMemberState.STEPPED_OUT, getting = !you && member.getting, controls = onlyHost && member.controls, canControl = hosting && onlyHost && friend != null, drink = member.drink, lost = member.lost, meet = campMeet(view, huddle, member))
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
