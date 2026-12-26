package app.lyrify.ui

import app.lyrify.huddle.CampControl
import app.lyrify.huddle.CampDedication
import app.lyrify.huddle.CampInvite
import app.lyrify.huddle.CampJoin
import app.lyrify.huddle.CampMeet
import app.lyrify.huddle.CampMember
import app.lyrify.huddle.CampMemberState
import app.lyrify.huddle.CampPhase
import app.lyrify.huddle.CampSong
import app.lyrify.huddle.CampView
import app.lyrify.huddle.CardSong
import app.lyrify.huddle.Friend
import app.lyrify.huddle.FriendPlay
import app.lyrify.huddle.HuddleState
import app.lyrify.huddle.MeetState
import app.lyrify.huddle.Message
import app.lyrify.huddle.Messages
import app.lyrify.huddle.PendingInvite
import app.lyrify.huddle.PendingJoin
import app.lyrify.huddle.StepOut
import app.lyrify.library.SongRef
import app.lyrify.player.CampPicked
import app.lyrify.player.QueueSource
import app.lyrify.player.SourceKind
import app.lyrify.player.campSeek
import app.lyrify.player.pickedSource
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertNull
import kotlin.test.assertTrue

/**
 * The Camp on screen's rules (lane A4, the approved mockup handoff/camp/preview-camp-v1.html), on both phones: when the
 * player shows the Camp, the sync pill, the faces and their words, where Next and Previous go, the Library card, the
 * hand-over, the friends a Camp can invite and the choices for a song tapped in a Camp. Made-up names only. The cases
 * that read KJB's files or Android's resources are :app's CampScreenTest.
 */
class CampScreenTest {
    private val lantern = CardSong("Paper Lantern", "Kit Calloway", "Harbour Glass", 200_000)
    private val bell = CardSong("Brass Bell", "Kit Calloway", "Harbour Glass", 180_000)

    private fun friend(name: String, level: Int = Messages.LEVEL, rename: String? = null) =
        Friend("f-$name", name, "o-$name", "i-$name", "ok", "ik", "j-$name", addedAt = 1, rename = rename, self = "s-$name", level = level)

    private val me = HuddleState(name = "Wren", self = "s-wren", friends = listOf(friend("kit"), friend("auk", rename = "Auk B"), friend("rook", level = 1)))

    private fun state(
        members: List<CampMember> = emptyList(),
        playing: Boolean = true,
        control: CampControl = CampControl.HOST,
        membersAdd: Boolean = false,
        autoSend: Boolean = true,
    ) = Message.CampState("s1", 0, "camp-1", 1, 1_000, 0, playing, lantern, "h-lantern", next = listOf(CampSong(bell, "h-bell")), control = control, membersAdd = membersAdd, autoSend = autoSend, members = members)

    private fun member(phase: CampPhase = CampPhase.LISTENING, away: StepOut? = null, state: Message.CampState = state()) =
        CampView(phase, "camp-1", "f-kit", "kit", state, away = away)

    private fun host(state: Message.CampState = state(), away: StepOut? = null, ownQueue: Boolean = true) =
        CampView(CampPhase.HOSTING, "camp-1", null, "Wren", state, away = away, ownQueue = ownQueue)

    private fun member(invite: CampInvite) = member().copy(invites = listOf(invite))

    @Test
    fun thePlayerShowsTheCampWhileThisPhoneHostsJoinsListensOrPausedJustForItselfAndNotOnItsOwnMusic() {
        assertTrue(campPlayer(host()))
        assertTrue(campPlayer(host(away = StepOut.PAUSED)))
        assertTrue(campPlayer(member(CampPhase.JOINING)))
        assertTrue(campPlayer(member()))
        assertTrue(campPlayer(member(CampPhase.STEPPED_OUT, StepOut.PAUSED)))
        assertFalse(campPlayer(member(CampPhase.STEPPED_OUT, StepOut.OWN)))
        // A host on a handed-over timeline playing its own music steps out of it, as a member does.
        assertFalse(campPlayer(host(away = StepOut.OWN, ownQueue = false)))
        for (phase in listOf(CampPhase.NONE, CampPhase.INVITED, CampPhase.LEFT, CampPhase.ENDED)) assertFalse(campPlayer(CampView(phase)))
    }

    @Test
    fun theRejoinBarShowsOnlyWhileThisPhonePlaysItsOwnMusicInACamp() {
        assertTrue(campRejoin(member(CampPhase.STEPPED_OUT, StepOut.OWN)))
        assertTrue(campRejoin(host(away = StepOut.OWN, ownQueue = false)))
        assertFalse(campRejoin(member(CampPhase.STEPPED_OUT, StepOut.PAUSED)))
        assertFalse(campRejoin(member()))
        assertFalse(campRejoin(CampView(CampPhase.LEFT, away = null)))
    }

    @Test
    fun theSyncPillSaysLiveAndHowManyListenForTheHostElseWhereThisPhoneIsWithTheCamp() {
        val two = state(members = listOf(CampMember("kit", CampMemberState.LISTENING, "s-kit"), CampMember("auk", CampMemberState.STEPPED_OUT, "s-auk"), CampMember("moss", CampMemberState.LISTENING)))
        // fx5 (items 9, 13): everyone in the Camp, the host and those stepped out counted; "with <name>" for one guest.
        assertEquals(CampSync.Live(4), campSync(host(two), me, missing = false))
        assertEquals(CampSync.Live(3), campSync(host(state(members = listOf(CampMember("auk", CampMemberState.LISTENING, "s-auk"), CampMember("kit", CampMemberState.STEPPED_OUT, "s-kit")))), me, missing = false))
        assertEquals(CampSync.Live(1), campSync(host(), me, missing = false))
        assertEquals(CampSync.PausedHere, campSync(host(away = StepOut.PAUSED), me, missing = false))
        assertEquals(CampSync.PausedForEveryone, campSync(host(state(playing = false)), me, missing = false))
        // ss1: a move whose start is still ahead, on the host's phone and a member's, and a member's own Next before the
        // host's answer, read "Starting together"; once the start is by, as before.
        val ahead = state().copy(startMs = 5_000)
        assertEquals(CampSync.Starting, campSync(host(ahead), me, missing = false, serverNow = 4_000))
        assertEquals(CampSync.Starting, campSync(member(state = ahead), me, missing = false, serverNow = 4_000))
        assertEquals(CampSync.Live(1), campSync(host(ahead), me, missing = false, serverNow = 5_000))
        assertEquals(CampSync.InSync, campSync(member(state = ahead), me, missing = false, serverNow = 5_000))
        assertEquals(CampSync.Starting, campSync(member().copy(real = state()), me, missing = false, serverNow = 4_000))
        assertEquals(CampSync.InSync, campSync(member(), me, missing = false))
        assertEquals(CampSync.Joining, campSync(member(CampPhase.JOINING), me, missing = true))
        assertEquals(CampSync.PausedHere, campSync(member(CampPhase.STEPPED_OUT, StepOut.PAUSED), me, missing = false))
        assertEquals(CampSync.PausedForEveryone, campSync(member(state = state(playing = false)), me, missing = false))
        assertEquals(CampSync.Waiting, campSync(member().copy(waiting = true), me, missing = false))
        assertEquals(CampSync.Filling, campSync(member().copy(filling = true), me, missing = true))
        assertEquals(CampSync.Getting, campSync(member(), me, missing = true))
        assertEquals(CampSync.Weak, campSync(member().copy(weak = true), me, missing = false))
    }

    @Test
    fun theFacesAreTheHostFirstThenTheMembersLongestPresentFirstYouAsYouFriendsByTheNameYouCallThemAwayGreyed() {
        val members = listOf(CampMember("auk", CampMemberState.STEPPED_OUT, "s-auk"), CampMember("Wren", CampMemberState.LISTENING, "s-wren"), CampMember("moss", CampMemberState.LISTENING, "s-moss"))
        // A member's phone: the host, then the members; you are one of them.
        assertEquals(
            listOf(
                CampFace("kit", "f-kit", you = false, host = true, away = false),
                CampFace("Auk B", "f-auk", you = false, host = false, away = true),
                CampFace("Wren", "s-wren", you = true, host = false, away = false),
                CampFace("moss", "s-moss", you = false, host = false, away = false),
            ),
            campFaces(member(state = state(members = members)), me),)
        // Paused here, you are away on your own phone before the host's next state says so; the host away shows too.
        val paused = campFaces(member(CampPhase.STEPPED_OUT, StepOut.PAUSED, state(members = members)).copy(hostAway = true), me)
        assertTrue(paused.first().away)
        assertTrue(paused.single { it.you }.away)
        // The host's phone: you first, as the host.
        val hosting = campFaces(host(state(members = listOf(CampMember("kit", CampMemberState.LISTENING, "s-kit")))), me)
        assertEquals(listOf(CampFace("Wren", "s-wren", you = true, host = true, away = false), CampFace("kit", "f-kit", you = false, host = false, away = false, canControl = true)), hosting)
        assertTrue(campFaces(host(away = StepOut.PAUSED), me).single().away)
    }

    @Test
    fun aFaceSaysWhetherThatMemberGrabsADrinkOrLostConnectionAsTheHostListsThem45() {
        val members = listOf(CampMember("auk", CampMemberState.LISTENING, "s-auk", drink = true), CampMember("moss", CampMemberState.STEPPED_OUT, "s-moss", lost = true), CampMember("Wren", CampMemberState.LISTENING, "s-wren", drink = true))
        val faces = campFaces(member(state = state(members = members)), me)
        assertEquals(listOf(false, true, false, true), faces.map { it.drink })
        assertEquals(listOf(false, false, true, false), faces.map { it.lost })
    }

    @Test
    fun theHostLetsAFriendControlOrTakesItBackOnlyWhileOnlyItControls() {
        val auk = CampMember("Auk", CampMemberState.LISTENING, "s-auk", controls = true)
        assertTrue(campFaces(host(state(members = listOf(auk))), me)[1].let { it.canControl && it.controls })
        // Everyone controls already: a grant changes nothing, so Wren has nothing to tap.
        assertFalse(campFaces(host(state(members = listOf(auk), control = CampControl.EVERYONE)), me)[1].canControl)
        assertFalse(campFaces(member(state = state(members = listOf(auk))), me)[1].canControl, "a member's phone")
        // Only a friend can be let (letControl looks them up): not Pip, nor your own row in the old host's list after a take-over.
        val others = listOf(CampMember("Pip", CampMemberState.LISTENING, "s-pip"), CampMember("Wren", CampMemberState.LISTENING, "s-wren"))
        assertEquals(listOf(false, false), campFaces(host(state(members = others)), me).drop(1).map { it.canControl })
    }

    @Test
    fun noMemberReadsCanControlWhileEveryoneControlsOnTheHostSPhoneOrAMemberS() {
        val auk = CampMember("Auk", CampMemberState.LISTENING, "s-auk", controls = true)
        assertFalse(campFaces(host(state(members = listOf(auk), control = CampControl.EVERYONE)), me)[1].controls)
        assertFalse(campFaces(member(state = state(members = listOf(auk), control = CampControl.EVERYONE)), me)[1].controls)
        assertTrue(campFaces(member(state = state(members = listOf(auk))), me)[1].controls)
    }

    @Test
    fun whoAddedTheSongPlayingIsYouOrTheNameTheCampQueueGivesThemKeyedAsTheCampSFacesNoneWhenNotKnownTheOwnerOn45() {
        val members = listOf(CampMember("Auk", CampMemberState.LISTENING, "s-auk"), CampMember("moss", CampMemberState.LISTENING, "s-moss"), CampMember("Wren", CampMemberState.LISTENING, "s-wren"))
        val listening = member(state = state(members = members))
        fun adder(view: CampView, by: String?) = campAdder(view.state!!.copy(by = by), view, me)?.let { Triple(it.name, it.key, it.you) }
        assertEquals(Triple("Wren", "s-wren", true), adder(listening, "s-wren"))
        assertEquals(Triple("Auk B", "f-auk", false), adder(listening, "s-auk"), "a friend you renamed")
        assertEquals(Triple("moss", "s-moss", false), adder(listening, "s-moss"), "a member who is not your friend, by the name they gave, or its stand-in")
        assertEquals(Triple("kit", "f-kit", false), adder(listening, "s-kit"), "the host, your friend, coloured as the host's face")
        assertEquals(Triple("rook", "f-rook", false), adder(listening, "s-rook"), "a friend who left")
        assertNull(adder(listening, "s-gone"), "one who left and is not your friend")
        assertNull(adder(listening, null), "a 4.2 host's state")
        assertNull(campAdder(listening.state!!.copy(by = "s-auk", song = null), listening, me), "no song")
        assertEquals(Triple("Auk B", "f-auk", false), adder(host(state(members = members)), "s-auk"), "on the host's phone")
    }

    @Test
    fun aFaceSaysWhetherThatMemberIsGettingTheSongAsTheHostListsThemAndTheHostIsAwayOnlyByItsOwnPresenceNeverByAWaitCm1Tl3() {
        val members = listOf(CampMember("auk", CampMemberState.LISTENING, "s-auk", getting = true), CampMember("moss", CampMemberState.STEPPED_OUT, "s-moss"))
        // "Waiting for <host>" (quiet for 45 s, or the Camp past its end, 14.6) is the pill's to say, not the host's face (lead, tl3).
        val faces = campFaces(member(state = state(members = members)).copy(waiting = true), me)
        assertFalse(faces.first().away)
        assertEquals(listOf(false, true, false), faces.map { it.getting })
        assertTrue(campFaces(member(state = state(members = members)).copy(hostAway = true), me).first().away)
    }

    @Test
    fun nextPreviousAndASeekGoToTheHostSOwnPlayerToTheCampOrAskTheHostToSkip() {
        assertEquals(CampTap.PLAYER, campTap(host(), null))
        // A host away, or on a handed-over timeline, changes the Camp's timeline.
        assertEquals(CampTap.CAMP, campTap(host(away = StepOut.PAUSED), null))
        assertEquals(CampTap.CAMP, campTap(host(ownQueue = false), null))
        assertEquals(CampTap.CAMP, campTap(member(state = state(control = CampControl.EVERYONE)), null))
        assertEquals(CampTap.ASK, campTap(member(), null))
        assertEquals(CampTap.ASK, campTap(member(CampPhase.STEPPED_OUT, StepOut.PAUSED), null))
    }

    @Test
    fun aSeekInACampMovesTheCampFromWhereItIsWhateverThisPhoneSOwnPlayerShowsAndStaysInItsSong() {
        // The Camp is 90 s into Paper Lantern (200 s long).
        val live = state()
        // Paused just for this phone at 30 s: back 10 s is 80 s on the Camp, not 20 s.
        assertEquals(80_000L, campSeek(live, 91_000, fromMs = 30_000, toMs = 20_000))
        // Following the Camp: the bar's own place is the Camp's.
        assertEquals(150_000L, campSeek(live, 91_000, fromMs = 90_000, toMs = 150_000))
        // Forward 30 s near the end stops at its end; back past the start at 0.
        assertEquals(200_000L, campSeek(live, 191_000, fromMs = 190_000, toMs = 220_000))
        assertEquals(0L, campSeek(live, 6_000, fromMs = 30_000, toMs = 20_000))
        // Paused for everyone, the Camp stands where it paused.
        assertEquals(10_000L, campSeek(state(playing = false), 91_000, fromMs = 0, toMs = 10_000))
        assertNull(campSeek(live.copy(song = null, hash = null), 91_000, fromMs = 0, toMs = 10_000))
    }

    @Test
    fun librarySCardShowsAnInviteUnder6HoursOldRejoinAfterYouLeftTheHostSOwnCampAndTheCampYouAreIn() {
        val now = 50_000_000L
        val invite = CampInvite("camp-1", "f-kit", "kit", lantern, now - 60_000)
        val old = CampInvite("camp-0", "f-auk", "Auk B", bell, now - 6 * 3_600_000L)
        assertEquals(CampCard.Invited(invite, again = false), campCard(CampView(CampPhase.INVITED, invites = listOf(old, invite)), now, me))
        assertNull(campCard(CampView(CampPhase.INVITED, invites = listOf(old)), now, me), "6 hours on, the invite is old")
        assertEquals(CampCard.Invited(invite, again = true), campCard(CampView(CampPhase.LEFT, "camp-1", invites = listOf(invite)), now, me))
        // A Camp that ended or a Not now took its invite away: no card.
        assertNull(campCard(CampView(CampPhase.ENDED, "camp-1"), now, me))
        // fx5 (items 12, 13): the owner's r4 card said "0 listening" with auk in the Camp. The host and one guest who
        // stepped out are 2 in the Camp, on the card and in the header alike (one function).
        val stepped = state(members = listOf(CampMember("auk", CampMemberState.STEPPED_OUT, "s-auk")))
        assertEquals(CampCard.Hosting(lantern, CampSync.Live(2, "Auk B")), campCard(host(stepped), now, me))
        assertEquals(CampSync.Live(2, "Auk B"), campSync(host(stepped), me, missing = false))
        val listening = state(members = listOf(CampMember("kit", CampMemberState.LISTENING), CampMember("auk", CampMemberState.STEPPED_OUT)))
        assertEquals(CampCard.Hosting(lantern, CampSync.Live(3)), campCard(host(listening), now, me))
        assertEquals(CampCard.In("kit", lantern), campCard(member(invite = invite), now, me))
        assertEquals(CampCard.In("kit", lantern), campCard(member(CampPhase.STEPPED_OUT, StepOut.OWN), now, me))
        // ss1: its host on KJB 4.3, the invite shows, "Needs KJB 4.4", and joins nothing.
        val older = me.copy(friends = me.friends.map { if (it.name == "kit") it.copy(level = Messages.LYRICS_LEVEL) else it })
        assertEquals(CampCard.Invited(invite, again = false, joins = false), campCard(CampView(CampPhase.INVITED, invites = listOf(invite)), now, older))
    }

    @Test
    fun friendsListeningInYourCampPlayItsSongA42MemberWithNoNowTooAndOutOfTheCampAsBeforeCj1() {
        // The Camp's lantern began at 1,000 on the server's clock; a minute on.
        val now = 61_000L
        val members = listOf(CampMember("kit", CampMemberState.LISTENING, "s-kit"), CampMember("auk", CampMemberState.STEPPED_OUT, "s-auk"))
        val earlier = FriendPlay("f-auk", 500, bell)
        val huddle = me.copy(plays = listOf(earlier))
        fun of(camp: CampView) = friendsNow(huddle, now, camp).associateBy { it.friend.id }
        // The host's phone: Kit listens, Auk stepped out (their own music: their own now says what).
        val hosting = of(host(state(members = members)))
        assertTrue(hosting.getValue("f-kit").playing)
        assertEquals(FriendPlay("f-kit", 1_000, lantern), hosting.getValue("f-kit").play)
        assertFalse(hosting.getValue("f-auk").playing)
        assertEquals(earlier, hosting.getValue("f-auk").play)
        // A member's phone: the host plays it too, and Kit, whose host is here.
        val asMember = of(member(state = state(members = listOf(CampMember("auk", CampMemberState.LISTENING, "s-auk")))))
        assertTrue(asMember.getValue("f-kit").playing)
        assertTrue(asMember.getValue("f-auk").playing)
        // Paused for everyone: they are paused with it, not playing (Grok review).
        val paused = of(host(state(members = members, playing = false)))
        assertFalse(paused.getValue("f-kit").playing)
        assertTrue(paused.getValue("f-kit").paused)
        // The Camp's place by the server's clock, the bar's by the phone's (Grok review): a phone 10 s behind the server.
        val behind = friendsNow(huddle, now - 10_000, host(state(members = members)), serverNow = now).associateBy { it.friend.id }
        assertEquals(FriendPlay("f-kit", now - 10_000 - 60_000, lantern), behind.getValue("f-kit").play)
        // The host away or gone quiet: not playing for it.
        assertFalse(of(member().copy(hostAway = true)).getValue("f-kit").playing)
        // Left, or no Camp: as before.
        assertFalse(of(member().copy(phase = CampPhase.LEFT)).getValue("f-kit").playing)
        assertEquals(friendsNow(huddle, now), friendsNow(huddle, now, CampView()))
        assertEquals(earlier, of(CampView()).getValue("f-auk").play)
    }

    @Test
    fun aFriendSFaceJoinsTheirOpenCampOrTheOpenCampTheirNowSaysTheyAreInNeverAnInviteOnlyOneOrOneYouAreInCj1() {
        val now = 50_000_000L
        val free = CampInvite("camp-1", "f-kit", "kit", lantern, now - 60_000, CampJoin.FREE)
        val ask = free.copy(join = CampJoin.ASK)
        val kit = friend("kit")
        val auk = friend("auk", rename = "Auk B")
        // The host's face, Free to join or Ask to join.
        assertEquals(free, campJoinable(CampView(CampPhase.INVITED, invites = listOf(free)), kit, null, now))
        assertEquals(ask, campJoinable(CampView(CampPhase.INVITED, invites = listOf(ask)), kit, null, now))
        // A member's face: their Now names the Camp; joining goes to its host.
        assertEquals(ask, campJoinable(CampView(CampPhase.INVITED, invites = listOf(ask)), auk, "camp-1", now))
        assertNull(campJoinable(CampView(CampPhase.INVITED, invites = listOf(ask)), auk, "camp-2", now), "no invite to the Camp they are in")
        assertNull(campJoinable(CampView(CampPhase.INVITED, invites = listOf(ask)), auk, null, now), "not the host, and nothing named")
        assertNull(campJoinable(CampView(CampPhase.INVITED, invites = listOf(free.copy(join = CampJoin.INVITE))), kit, "camp-1", now), "Invite only")
        assertNull(campJoinable(CampView(CampPhase.INVITED, invites = listOf(free.copy(startedAt = now - 6 * 3_600_000L))), kit, null, now), "6 hours on, the invite is old")
        // In that Camp, joining it or hosting another: nothing extra. After you left it, its face joins again.
        assertNull(campJoinable(member(invite = free), kit, null, now))
        assertNull(campJoinable(member(CampPhase.JOINING).copy(invites = listOf(free)), kit, null, now))
        assertNull(campJoinable(host().copy(invites = listOf(free)), kit, null, now))
        assertEquals(free, campJoinable(CampView(CampPhase.LEFT, "camp-1", invites = listOf(free)), kit, null, now))
        // Two of Kit's open Camps (one handed to them, one their own now): the newest, as the card (Grok review).
        val newer = free.copy(campId = "camp-2", startedAt = now - 1_000)
        assertEquals(newer, campJoinable(CampView(CampPhase.INVITED, invites = listOf(free, newer)), kit, null, now))
    }

    @Test
    fun theReactionButtonShowsForTheHostAndForAMemberWhoseHostHasKJB43AndAReactionShowsWhoSentIt() {
        assertTrue(campReacts(host(), me))
        assertFalse(campReacts(member(), me.copy(friends = me.friends.map { if (it.name == "kit") it.copy(level = Messages.FILE_LEVEL) else it })), "a 4.2 host sends none on")
        val newer = me.copy(friends = listOf(friend("kit"), friend("juniper", rename = "Juniper B"), friend("rook", level = 1)))
        assertTrue(campReacts(member(), newer))
        assertFalse(campReacts(member(CampPhase.STEPPED_OUT, StepOut.OWN), newer), "not in the Camp's player")
        val view = member(state = state(members = listOf(CampMember("juniper", CampMemberState.LISTENING, "s-juniper"), CampMember("Wren", CampMemberState.LISTENING, "s-wren"))))
        val faces = campFaces(view, newer)
        assertEquals(faces[0], campReactor(view, newer, "s-kit"), "the host, by who they are")
        assertEquals(faces[1], campReactor(view, newer, "s-juniper"))
        assertTrue(campReactor(view, newer, "s-wren")!!.you)
        assertNull(campReactor(view, newer, "s-moss"), "someone not in the Camp")
        assertNull(campReactor(view, newer, null))
        // The host's phone: its own as you, a member's by theirs.
        val hosting = host(state(members = listOf(CampMember("kit", CampMemberState.LISTENING, "s-kit"))))
        assertEquals(campFaces(hosting, me)[0], campReactor(hosting, me, "s-wren"))
        assertEquals(campFaces(hosting, me)[1], campReactor(hosting, me, "s-kit"))
    }

    @Test
    fun aReactionFromAMemberWhoIsNotYourFriendShowsTheirFaceByTheNameTheCampGivesThem() {
        val stranger = me.copy(friends = me.friends.filterNot { it.name == "auk" })
        val view = member(state = state(members = listOf(CampMember("Auk", CampMemberState.LISTENING, "s-auk"), CampMember("Wren", CampMemberState.LISTENING, "s-wren"))))
        val auk = campReactor(view, stranger, "s-auk")!!
        assertEquals(campFaces(view, stranger)[1], auk)
        assertEquals("Auk", auk.name)
        assertEquals("s-auk", auk.key, "keyed by who they are, with no photo of theirs")
        assertFalse(auk.you)
    }

    @Test
    fun onTheHostsPhoneAMemberOnAKjbBefore45NeedsAnUpdateForHeartsAndPhrasesAndOnAMembersPhoneNoOneDoes() {
        val old = me.copy(friends = me.friends.map { if (it.name == "auk") it.copy(level = Messages.SOCIAL_LEVEL - 1) else if (it.name == "kit") it.copy(level = Messages.SOCIAL_LEVEL) else it })
        // Pip is no friend of the host's, so what their KJB reads is not known: nothing is said of it.
        val members = state(members = listOf(CampMember("kit", CampMemberState.LISTENING, "s-kit"), CampMember("auk", CampMemberState.LISTENING, "s-auk"), CampMember("Pip", CampMemberState.LISTENING, "s-pip")))
        assertEquals(listOf(false, false, true, false), campFaces(host(members), old).map { it.oldSocial }, "Kit on 4.5 has them, Auk one before does not")
        assertTrue(campFaces(member(state = members), old).none { it.oldSocial })
    }

    @Test
    fun thePickerSFirstRowIsThisPhoneSSixMostSentTiesAndANewPhoneInTheListSOrderTheOthersAfterInTheListSOrder() {
        // A new phone: 4.3's six, then the new twelve, six to a row.
        assertEquals(Messages.CAMP_REACTIONS.chunked(6), campReactionRows(emptyMap()))
        // The most sent first; the fire and the pig face tie at 3, so the fire, first in the list, goes first; the unsent
        // fill the row in the list's order. A count of an emoji KJB does not have changes nothing.
        val rows = campReactionRows(mapOf("🥁" to 5, "🐷" to 3, "🔥" to 3, "🎸" to 1, "🦄" to 50))
        assertEquals(listOf("🥁", "🔥", "🐷", "🎸", "❤️", "😂"), rows[0])
        assertEquals(listOf(listOf("😮", "👏", "🤘", "🐖", "😡", "💃"), listOf("😭", "😢", "🤯", "🫶", "😴", "😎")), rows.drop(1))
    }

    @Test
    fun leaveHandsTheCampToTheMembersWhoAreYourFriendsTheLongestPresentFirst() {
        val members = listOf(CampMember("moss", CampMemberState.LISTENING, "s-moss"), CampMember("auk", CampMemberState.LISTENING, "s-auk"), CampMember("kit", CampMemberState.STEPPED_OUT, "s-kit"))
        assertEquals(listOf(friend("auk", rename = "Auk B"), friend("kit")), campHeirs(host(state(members = members)), me))
        assertEquals(emptyList<Friend>(), campHeirs(host(), me))
    }

    @Test
    fun startACampInvitesFriendsWhoseKJBCanJoinAllOfThemTickedUpTo9TheOthersListedApart() {
        assertEquals(listOf(friend("kit"), friend("auk", rename = "Auk B")) to listOf(friend("rook", level = 1)), campFriends(me))
        // ss1: a KJB 4.3 cannot join either.
        assertEquals(emptyList<Friend>() to listOf(friend("moss", level = Messages.LYRICS_LEVEL)), campFriends(HuddleState(friends = listOf(friend("moss", level = Messages.LYRICS_LEVEL)))))
        val many = HuddleState(friends = (1..12).map { friend("f$it") })
        assertEquals(9, campInvited(campFriends(many).first, null).size)
        assertEquals((1..9).map { "f-f$it" }.toSet(), campInvited(campFriends(many).first, null))
    }

    @Test
    fun startACampFromAFriendSMenuTicksThatFriendAloneAndOneWhoCannotJoinTicksTheUsualFriendsFx16() {
        val (able, _) = campFriends(me)
        assertEquals(setOf("f-auk"), campInvited(able, "f-auk"))
        // Rook's KJB cannot join, and a friend gone meanwhile is not listed: the sheet ticks all who can.
        assertEquals(setOf("f-kit", "f-auk"), campInvited(able, "f-rook"))
        assertEquals(setOf("f-kit", "f-auk"), campInvited(able, "f-gone"))
    }

    @Test
    fun inviteAFriendListsTheFriendsWhoseKJBCanJoinWhoAreNotInTheCampTheOnesWithAnInviteApartCj1() {
        val juniper = friend("juniper")
        val huddle = me.copy(friends = me.friends + juniper)
        val members = listOf(CampMember("kit", CampMemberState.LISTENING, "s-kit"))
        // Kit is in it, Rook's KJB cannot join, Auk has an invite.
        assertEquals(listOf(juniper) to listOf(friend("auk", rename = "Auk B")), campInvitable(host(state(members = members)).copy(invitedFriends = setOf("f-kit", "f-auk")), huddle))
        assertEquals(listOf(friend("kit"), friend("auk", rename = "Auk B"), juniper) to emptyList<Friend>(), campInvitable(host(), huddle))
    }

    @Test
    fun aMemberSInviteAFriendListsTheFriendsItCanNameToItsHostNotTheHostOrThoseInTheCampTheOnesItsHostHeardItAskForApartF1CouncilR1() {
        val juniper = friend("juniper")
        val huddle = me.copy(friends = me.friends + juniper + friend("moss") + friend("linnet").copy(self = null))
        // Kit hosts, Moss is in it, Rook's KJB cannot join, Linnet has no self to name, Auk was asked for.
        val view = member(state = state(members = listOf(CampMember("moss", CampMemberState.LISTENING, "s-moss")))).copy(brought = setOf("s-auk"))
        assertEquals(listOf(juniper) to listOf(friend("auk", rename = "Auk B")), campInvitable(view, huddle))
    }

    @Test
    fun aSelectionSPlayInACampAddsEverySongItPickedUpTo10SeveralOnlyTowardAHostOn43AndAListSTapItsOneSongMa1() {
        val picked = List(3) { SongRef("/storage/emulated/0/Music/Picked $it.mp3") }
        assertEquals(picked, campPickSongs(CampPicked(picked, 0, pickedSource("3 songs"))))
        assertEquals(listOf(picked[1]), campPickSongs(CampPicked(picked, 1, QueueSource(SourceKind.SONGS, "songs", ""))))
        assertEquals(listOf(picked[2]), campPickSongs(CampPicked(picked, 2, QueueSource(SourceKind.PICKED, "downloads", "Gale"))))
        val older = me.copy(friends = listOf(friend("kit", level = Messages.FILE_LEVEL)))
        assertNull(campAddLimit(1, member(), older))
        assertNull(campAddLimit(10, member(), me))
        assertEquals(CampAddLimit.TOO_MANY, campAddLimit(11, member(), me))
        assertEquals(CampAddLimit.TOO_MANY, campAddLimit(11, member(), older))
        assertEquals(CampAddLimit.ONE_AT_A_TIME, campAddLimit(2, member(), older))
        // The selection's count says what the Camp takes once there are more (the lead's addition): only while it may add.
        assertNull(campSelectedCap(10, adds = true))
        assertEquals(Messages.CAMP_ADD_MAX, campSelectedCap(11, adds = true))
        assertNull(campSelectedCap(11, adds = false))
        // Who may add at all: the host, a member the host lets add; none out of a Camp.
        assertTrue(campAdds(host(), null))
        assertFalse(campAdds(member(), null))
        assertTrue(campAdds(member(state = state(membersAdd = true)), null))
        assertFalse(campAdds(CampView(), null))
    }

    @Test
    fun onlyAListSTapWhileTheCampPlaysOnThisPhoneAsksFirstNeverTheCampSOwnQueue() {
        val songs = QueueSource(SourceKind.SONGS, "songs", "")
        assertTrue(campAsks(member(), songs))
        assertTrue(campAsks(host(), songs))
        assertFalse(campAsks(member(), QueueSource(SourceKind.CAMP, "camp-1", "kit")))
        assertFalse(campAsks(member(CampPhase.STEPPED_OUT, StepOut.OWN), songs))
        assertFalse(campAsks(CampView(CampPhase.INVITED), songs))
    }

    @Test
    fun aMemberIsAskedOncePerJoinWhetherToKeepTheCampSSongsOnlyWhenTheHostSendsSongsAndLetsThemKeepThem() {
        // fx14: in place of fx5's one-time note; Keep or Don't keep, the last answer first (CampAnswerSheets).
        assertTrue(campKeepAsk(member()))
        assertTrue(campKeepAsk(member(CampPhase.JOINING)), "as the first state comes in, before the clock")
        assertTrue(campKeepAsk(member(CampPhase.STEPPED_OUT, StepOut.PAUSED)))
        assertFalse(campKeepAsk(member().copy(keep = false)), "answered")
        assertFalse(campKeepAsk(member(CampPhase.JOINING).copy(state = null)), "no state yet: whether the host lets them keep is not known")
        assertFalse(campKeepAsk(member(state = state().copy(membersKeep = false))), "the host keeps songs temporary: nothing to ask")
        assertFalse(campKeepAsk(member(state = state().copy(autoSend = false))), "the host sends no songs")
        assertFalse(campKeepAsk(host()), "the host plays its own songs")
        for (phase in listOf(CampPhase.NONE, CampPhase.INVITED, CampPhase.LEFT, CampPhase.ENDED)) assertFalse(campKeepAsk(member(phase)))
    }

    /** Sense audit M-3: a host gone from the friends list has no KJB version to read, so none is blamed (campAddsMany). */
    @Test
    fun addToTheCampSaysAukSKJBTakesOneSongAtATimeOnlyWhileAukIsAFriendOn42NeverOnceAukIsNoFriend() {
        val auk = member().copy(hostId = "f-auk", hostName = "Auk")
        val older = me.copy(friends = listOf(friend("auk", level = Messages.FILE_LEVEL)))
        assertEquals(CampAddLimit.ONE_AT_A_TIME, campAddLimit(2, auk, older))
        assertNull(campAddLimit(2, auk, me.copy(friends = listOf(friend("auk")))))
        assertNull(campAddLimit(2, auk, me.copy(friends = emptyList())), "Auk left Wren's friends")
        assertNull(campAddLimit(2, auk, null), "the Huddle not read yet")
        assertNull(campAddLimit(1, auk, older))
        assertEquals(CampAddLimit.TOO_MANY, campAddLimit(11, auk, me.copy(friends = emptyList())))
        assertNull(campAddLimit(2, host(), older), "Wren hosts")
    }

    @Test
    fun joiningAnAskToJoinCampSaysItAsksItsHostAnyOtherJoinSaysJoiningCm1() {
        val invite = CampInvite("camp-1", "f-kit", "Kit", lantern, 1, join = CampJoin.ASK)
        val view = CampView(CampPhase.JOINING, "camp-1", "f-kit", "Kit", invites = listOf(invite))
        assertEquals(CampSync.Asking, campSync(view, HuddleState(), missing = false))
        assertEquals(CampSync.Joining, campSync(view.copy(invites = listOf(invite.copy(join = CampJoin.FREE))), HuddleState(), missing = false))
    }

    @Test
    fun aMemberTheHostLetsControlSkipsAndAddsSongsForEveryoneTheOthersAskCm1() {
        val members = listOf(CampMember("kit", CampMemberState.LISTENING, "s-kit", controls = true), CampMember("moss", CampMemberState.LISTENING, "s-moss"))
        val view = CampView(CampPhase.LISTENING, "camp-1", "f-wren", "Wren", state(members = members))
        assertEquals(CampTap.CAMP, campTap(view, "s-kit"))
        assertEquals(CampTap.ASK, campTap(view, "s-moss"))
        assertEquals(listOf(CampPick.ADD, CampPick.JUST_ME), campPicks(view, "s-kit"))
        assertEquals(listOf(CampPick.JUST_ME), campPicks(view, "s-moss"))
    }

    @Test
    fun aMemberTheHostLetsAddNothingSuggestsASongOnceTheHostHasTheCampSSocialSideNeverTheHostOrOneWhoMayAdd45Design24() {
        assertTrue(campSuggests(member(), "s-wren", social = true))
        assertTrue(campSuggests(member(CampPhase.STEPPED_OUT, StepOut.OWN), "s-wren", social = true))
        assertFalse(campSuggests(member(), "s-wren", social = false), "a host before 4.5")
        assertFalse(campSuggests(member(state = state(membersAdd = true)), "s-wren", social = true))
        assertFalse(campSuggests(member(state = state(control = CampControl.EVERYONE)), "s-wren", social = true))
        assertFalse(campSuggests(member(state = state(members = listOf(CampMember("Wren", CampMemberState.LISTENING, "s-wren", controls = true)))), "s-wren", social = true), "let control")
        assertFalse(campSuggests(host(), "s-wren", social = true))
        assertFalse(campSuggests(member(CampPhase.JOINING), "s-wren", social = true))
    }

    @Test
    fun aOneSongAddIsDedicatedToAnyoneInTheCampButYouTheHostFirstByTheNameYouCallThem45Design23() {
        val members = listOf(CampMember("Auk", CampMemberState.LISTENING, "s-auk"), CampMember("Wren", CampMemberState.LISTENING, "s-wren"), CampMember("moss", CampMemberState.STEPPED_OUT, "s-moss"), CampMember("Pip", CampMemberState.LISTENING))
        val onMember = campDedicatees(member(state = state(members = members)), me)
        assertEquals(listOf("s-kit", "s-auk", "s-moss"), onMember.keys.toList())
        assertEquals(listOf("kit", "Auk B", "moss"), onMember.values.map { it.name })
        assertTrue(onMember.getValue("s-kit").host)
        assertEquals(listOf("s-auk", "s-moss"), campDedicatees(host(state(members = members)), me).keys.toList(), "the host is you")
        assertEquals(emptyMap<String, CampFace>(), campDedicatees(host(state()), me))
    }

    @Test
    fun noOneToDedicateAnAddToWhileADedicatedSongOfYoursIsStillToComeOnAMemberSPhoneAndTheHostS45Design23() {
        val members = listOf(CampMember("Auk", CampMemberState.LISTENING, "s-auk"))
        fun waiting(by: String, to: String?) = state(members = members).let { state -> state.copy(next = state.next + CampSong(lantern, "h-lantern-2", by, dedication = to?.let { CampDedication(it) })) }
        assertEquals(emptyMap<String, CampFace>(), campDedicatees(member(state = waiting("s-wren", "s-auk")), me))
        assertEquals(emptyMap<String, CampFace>(), campDedicatees(host(waiting("s-wren", "s-auk")), me))
        // Someone else's dedication, or a song of yours with none, leaves you yours.
        assertEquals(listOf("s-kit", "s-auk"), campDedicatees(member(state = waiting("s-kit", "s-auk")), me).keys.toList())
        assertEquals(listOf("s-kit", "s-auk"), campDedicatees(member(state = waiting("s-wren", null)), me).keys.toList())
    }

    @Test
    fun aMemberSRowOffersAddFriendRequestedOrAcceptAsDesign15RanksThemAndNothingForAFriendTheHostYouOrOneWhoTakesNoRequestsF2() {
        val auk = CampMember("Auk", CampMemberState.LISTENING, "s-auk", meets = true)
        val wren = HuddleState(name = "Wren", self = "s-wren", friends = listOf(friend("kit")))
        val members = listOf(auk, CampMember("Wren", CampMemberState.LISTENING, "s-wren", meets = true), CampMember("kit", CampMemberState.LISTENING, "s-kit", meets = true))
        fun meets(view: CampView = member(state = state(members = members)), huddle: HuddleState = wren) = campFaces(view, huddle).map { it.meet }
        fun slot(forSelf: String) = PendingInvite("pk", "sk", "t-$forSelf", "o-$forSelf", 0, forSelf = forSelf, campId = "camp-1")
        fun join(code: String?) = PendingJoin("j-auk", "data", "o-auk", "i-auk", "ok", "ik", "Auk", self = "s-auk", code = code)
        val asked = member(state = state(members = members)).copy(meets = listOf(CampMeet("s-auk", "Auk", "code-1")))
        // The host's face, Auk, your own row, and the host listed among the members after a hand-over.
        assertEquals(listOf(null, MeetState.ADD, null, null), meets())
        assertEquals(listOf(null, MeetState.REQUESTED, null, null), meets(huddle = wren.copy(invites = listOf(slot("s-auk")))), "an own request open")
        assertEquals(MeetState.ACCEPT, meets(asked)[1], "their request shown")
        assertEquals(MeetState.ACCEPT, meets(asked.copy(meets = listOf(CampMeet("s-auk", "Auk", "code-1", declined = true))))[1], "put away by Decline or a swipe, it still opens")
        assertEquals(MeetState.REQUESTED, meets(asked.copy(meets = listOf(CampMeet("s-auk", "Auk", "code-1", held = true))), wren.copy(invites = listOf(slot("s-auk"))))[1], "held behind an own request")
        assertEquals(MeetState.ACCEPT, meets(asked, wren.copy(invites = listOf(slot("s-auk")), joins = listOf(join("code-1"))))[1], "an accept in flight whose code is still here")
        assertEquals(MeetState.REQUESTED, meets(huddle = wren.copy(joins = listOf(join("code-1"))))[1], "an accept in flight whose code is gone")
        assertNull(meets(asked, wren.copy(friends = wren.friends + friend("auk")))[1], "a friend")
        assertNull(meets(member(state = state(members = listOf(auk.copy(meets = false)))))[1], "one who takes no requests")
        assertNull(meets(huddle = wren.copy(friends = listOf(friend("kit", level = Messages.MEET_LEVEL - 1))))[1], "a host before 4.7")
        assertNull(meets(huddle = wren.copy(invites = listOf(slot("s-1"), slot("s-2"), slot("s-3"))))[1], "three requests open")
        assertEquals(listOf(null, null, null, null), meets(host(state(members = members))), "on the host's phone")
    }
}
