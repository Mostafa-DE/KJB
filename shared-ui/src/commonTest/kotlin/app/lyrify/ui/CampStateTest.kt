package app.lyrify.ui

import app.lyrify.huddle.CampControl
import app.lyrify.huddle.CampMember
import app.lyrify.huddle.CampMemberState
import app.lyrify.huddle.CampPhase
import app.lyrify.huddle.CampSong
import app.lyrify.huddle.CampView
import app.lyrify.huddle.CardSong
import app.lyrify.huddle.Friend
import app.lyrify.huddle.FriendPlay
import app.lyrify.huddle.HuddleState
import app.lyrify.huddle.Message
import app.lyrify.huddle.Messages
import app.lyrify.huddle.NowState
import app.lyrify.huddle.StepOut
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertTrue

/** The Camp's state helpers, the part that runs on the iPhone: :app's CampScreenTest cases for them, made-up names only. */
class CampStateTest {
    private val lantern = CardSong("Paper Lantern", "Kit Calloway", "Harbour Glass", 200_000)
    private val bell = CardSong("Brass Bell", "Kit Calloway", "Harbour Glass", 180_000)

    private fun friend(name: String, level: Int = Messages.LEVEL, rename: String? = null) =
        Friend("f-$name", name, "o-$name", "i-$name", "ok", "ik", "j-$name", addedAt = 1, rename = rename, self = "s-$name", level = level)

    private val me = HuddleState(name = "Wren", self = "s-wren", friends = listOf(friend("kit"), friend("auk", rename = "Auk B"), friend("rook", level = 1)))

    private fun state(members: List<CampMember> = emptyList(), playing: Boolean = true, control: CampControl = CampControl.HOST) =
        Message.CampState("s1", 0, "camp-1", 1, 1_000, 0, playing, lantern, "h-lantern", next = listOf(CampSong(bell, "h-bell")), control = control, members = members)

    private fun member(phase: CampPhase = CampPhase.LISTENING, away: StepOut? = null, state: Message.CampState = state()) =
        CampView(phase, "camp-1", "f-kit", "kit", state, away = away)

    private fun host(state: Message.CampState = state(), away: StepOut? = null) = CampView(CampPhase.HOSTING, "camp-1", null, "Wren", state, away = away)

    @Test
    fun theFacesAreTheHostFirstThenTheMembersYouAsYouFriendsByTheirNameAwayGreyed() {
        val members = listOf(CampMember("auk", CampMemberState.STEPPED_OUT, "s-auk"), CampMember("Wren", CampMemberState.LISTENING, "s-wren"), CampMember("moss", CampMemberState.LISTENING, "s-moss"))
        assertEquals(
            listOf(
                CampFace("kit", "f-kit", you = false, host = true, away = false),
                CampFace("Auk B", "f-auk", you = false, host = false, away = true),
                CampFace("Wren", "s-wren", you = true, host = false, away = false),
                CampFace("moss", "s-moss", you = false, host = false, away = false),
            ),
            campFaces(member(state = state(members = members)), me),
        )
        val paused = campFaces(member(CampPhase.STEPPED_OUT, StepOut.PAUSED, state(members = members)).copy(hostAway = true), me)
        assertTrue(paused.first().away)
        assertTrue(paused.single { it.you }.away)
        val hosting = campFaces(host(state(members = listOf(CampMember("kit", CampMemberState.LISTENING, "s-kit")))), me)
        assertEquals(listOf(CampFace("Wren", "s-wren", you = true, host = true, away = false), CampFace("kit", "f-kit", you = false, host = false, away = false, canControl = true)), hosting)
        assertTrue(campFaces(host(away = StepOut.PAUSED), me).single().away)
    }

    @Test
    fun theHostLetsOnlyAFriendControlAndNoneReadsCanControlWhileEveryoneControls() {
        val auk = CampMember("Auk", CampMemberState.LISTENING, "s-auk", controls = true)
        assertTrue(campFaces(host(state(members = listOf(auk))), me)[1].let { it.canControl && it.controls })
        assertFalse(campFaces(host(state(members = listOf(auk), control = CampControl.EVERYONE)), me)[1].canControl)
        assertFalse(campFaces(member(state = state(members = listOf(auk))), me)[1].canControl, "a member's phone")
        val others = listOf(CampMember("Pip", CampMemberState.LISTENING, "s-pip"), CampMember("Wren", CampMemberState.LISTENING, "s-wren"))
        assertEquals(listOf(false, false), campFaces(host(state(members = others)), me).drop(1).map { it.canControl })
        assertFalse(campFaces(member(state = state(members = listOf(auk), control = CampControl.EVERYONE)), me)[1].controls)
        assertTrue(campFaces(member(state = state(members = listOf(auk))), me)[1].controls)
    }

    @Test
    fun theCampsMembersAreTheHostAndTheOthersOnAMembersPhoneAndNobodyOutOfACamp() {
        val now = 50_000_000L
        val live = me.copy(
            friends = me.friends + friend("moss"),
            live = listOf("f-kit", "f-auk", "f-moss").associateWith { Message.Now("n-$it", now - 60_000, lantern, NowState.PLAYING, 30_000) },
        )
        val members = listOf(CampMember("Auk B", CampMemberState.LISTENING, "s-auk"), CampMember("Wren", CampMemberState.LISTENING, "s-wren"))
        assertEquals(setOf("f-kit", "f-auk"), campMemberIds(member(state = state(members = members)), live))
        assertEquals(setOf("f-auk"), campMemberIds(host(state(members = listOf(CampMember("Auk B", CampMemberState.STEPPED_OUT, "s-auk")))), live))
        assertTrue("f-kit" in campMemberIds(member(CampPhase.JOINING, state = state()).copy(state = null), live))
        for (phase in listOf(CampPhase.NONE, CampPhase.INVITED, CampPhase.LEFT, CampPhase.ENDED)) assertEquals(emptySet(), campMemberIds(member(phase), live))
    }

    @Test
    fun friendsListeningInYourCampPlayItsSongAndOutOfTheCampAsBefore() {
        val now = 61_000L
        val members = listOf(CampMember("kit", CampMemberState.LISTENING, "s-kit"), CampMember("auk", CampMemberState.STEPPED_OUT, "s-auk"))
        val earlier = FriendPlay("f-auk", 500, bell)
        val huddle = me.copy(plays = listOf(earlier))
        fun of(camp: CampView) = friendsNow(huddle, now, camp).associateBy { it.friend.id }
        val hosting = of(host(state(members = members)))
        assertTrue(hosting.getValue("f-kit").playing)
        assertEquals(FriendPlay("f-kit", 1_000, lantern), hosting.getValue("f-kit").play)
        assertFalse(hosting.getValue("f-auk").playing)
        assertEquals(earlier, hosting.getValue("f-auk").play)
        val asMember = of(member(state = state(members = listOf(CampMember("auk", CampMemberState.LISTENING, "s-auk")))))
        assertTrue(asMember.getValue("f-kit").playing)
        assertTrue(asMember.getValue("f-auk").playing)
        val paused = of(host(state(members = members, playing = false)))
        assertFalse(paused.getValue("f-kit").playing)
        assertTrue(paused.getValue("f-kit").paused)
        val behind = friendsNow(huddle, now - 10_000, host(state(members = members)), serverNow = now).associateBy { it.friend.id }
        assertEquals(FriendPlay("f-kit", now - 10_000 - 60_000, lantern), behind.getValue("f-kit").play)
        assertFalse(of(member().copy(hostAway = true)).getValue("f-kit").playing)
        assertFalse(of(member().copy(phase = CampPhase.LEFT)).getValue("f-kit").playing)
        assertEquals(friendsNow(huddle, now), friendsNow(huddle, now, CampView()))
    }
}
