package app.lyrify.ui

import app.lyrify.R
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
import app.lyrify.huddle.FileSeal
import app.lyrify.huddle.FileStage
import app.lyrify.huddle.Friend
import app.lyrify.huddle.FriendPlay
import app.lyrify.huddle.HuddleState
import app.lyrify.huddle.IncomingFile
import app.lyrify.huddle.MeetState
import app.lyrify.huddle.Message
import app.lyrify.huddle.Messages
import app.lyrify.huddle.NowState
import app.lyrify.huddle.PendingInvite
import app.lyrify.huddle.PendingJoin
import app.lyrify.huddle.SongFile
import app.lyrify.huddle.SongFiles
import app.lyrify.huddle.StepOut
import app.lyrify.huddle.Timeline
import app.lyrify.library.SongRef
import app.lyrify.player.CampPicked
import app.lyrify.player.QueueItem
import app.lyrify.player.QueueSource
import app.lyrify.player.SourceKind
import app.lyrify.player.pickedSource
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.File

/**
 * The Camp on screen (lane A4, the approved mockup handoff/camp/preview-camp-v1.html, header A and button B): when the
 * player shows the Camp, the Rejoin bar, the sync pill, the faces and their words, where Next and Previous go, the
 * Library card, the hand-over, the friends a Camp can invite and the choices for a song tapped in a Camp. Made-up names only.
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

    @Test
    fun `the player shows the Camp while this phone hosts, joins, listens or paused just for itself, and not on its own music`() {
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
    fun `the Rejoin bar shows only while this phone plays its own music in a Camp`() {
        assertTrue(campRejoin(member(CampPhase.STEPPED_OUT, StepOut.OWN)))
        assertTrue(campRejoin(host(away = StepOut.OWN, ownQueue = false)))
        assertFalse(campRejoin(member(CampPhase.STEPPED_OUT, StepOut.PAUSED)))
        assertFalse(campRejoin(member()))
        assertFalse(campRejoin(CampView(CampPhase.LEFT, away = null)))
    }

    @Test
    fun `the sync pill says live and how many listen for the host, else where this phone is with the Camp`() {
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
    fun `while music plays on for the Camp's song, the bar says which song comes from whom and how much of it is here`() {
        // Owner, 2026-11-30: no silence, no waiting, and clear words that KJB is getting the Camp's song.
        val filling = member().copy(filling = true)
        val file = SongFile("h-lantern", "mp3", "file-1", "huddle.example", 62L * FileSeal.RECORD_BYTES, parts = 4, expiresAt = 9_999, key = "key", token = "token")
        fun entry(stage: FileStage, got: Int = 0) = mapOf("file-1" to IncomingFile("file-1", null, lantern, file, stage, got = got))
        assertEquals("asked of the host, nothing under way yet", CampGetting(lantern, "kit", null), campGetting(filling, lantern, "h-lantern", emptyMap(), emptyMap()))
        assertEquals(CampGetting(lantern, "kit", 0.5f), campGetting(filling, lantern, "h-lantern", entry(FileStage.RECEIVING, got = 31), emptyMap()))
        assertEquals("only streaming: no share to tell", CampGetting(lantern, "kit", null), campGetting(filling, lantern, "h-lantern", emptyMap(), mapOf("file-2" to "h-lantern")))
        // Nothing comes: the host sends no songs, or the file failed or expired.
        assertNull(campGetting(member(state = state(autoSend = false)).copy(filling = true), lantern, "h-lantern", emptyMap(), emptyMap()))
        assertNull(campGetting(filling, lantern, "h-lantern", entry(FileStage.FAILED), emptyMap()))
        assertNull(campGetting(filling, lantern, "h-lantern", entry(FileStage.EXPIRED), emptyMap()))
        assertNull("in step, nothing to say", campGetting(member(), lantern, "h-lantern", entry(FileStage.RECEIVING, got = 31), emptyMap()))
        // The pill: Getting while it comes, else the member's own music.
        assertEquals(CampSync.Getting, campSync(filling, me, missing = false, getting = true))
        assertEquals(CampSync.Filling, campSync(filling, me, missing = true))
        val strings = File("src/main/res/values/strings_huddle.xml").readText()
        assertTrue(">Getting %1\$s from %2\$s<" in strings)
        assertFalse("no more Filling in", "Filling in" in strings)
    }

    @Test
    fun `the faces are the host first then the members longest present first, you as You, friends by the name you call them, away greyed`() {
        val members = listOf(CampMember("auk", CampMemberState.STEPPED_OUT, "s-auk"), CampMember("Wren", CampMemberState.LISTENING, "s-wren"), CampMember("moss", CampMemberState.LISTENING, "s-moss"))
        // A member's phone: the host, then the members; you are one of them.
        assertEquals(
            listOf(
                CampFace("kit", "f-kit", you = false, host = true, away = false),
                CampFace("Auk B", "f-auk", you = false, host = false, away = true),
                CampFace("Wren", "s-wren", you = true, host = false, away = false),
                CampFace("moss", "s-moss", you = false, host = false, away = false),
            ),
            campFaces(member(state = state(members = members)), me),
        )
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
    fun `a face says whether that member grabs a drink or lost connection, as the host lists them (4_5)`() {
        val members = listOf(CampMember("auk", CampMemberState.LISTENING, "s-auk", drink = true), CampMember("moss", CampMemberState.STEPPED_OUT, "s-moss", lost = true), CampMember("Wren", CampMemberState.LISTENING, "s-wren", drink = true))
        val faces = campFaces(member(state = state(members = members)), me)
        assertEquals(listOf(false, true, false, true), faces.map { it.drink })
        assertEquals(listOf(false, false, true, false), faces.map { it.lost })
    }

    @Test
    fun `the host lets a friend control or takes it back only while only it controls`() {
        val auk = CampMember("Auk", CampMemberState.LISTENING, "s-auk", controls = true)
        assertTrue(campFaces(host(state(members = listOf(auk))), me)[1].let { it.canControl && it.controls })
        // Everyone controls already: a grant changes nothing, so Wren has nothing to tap.
        assertFalse(campFaces(host(state(members = listOf(auk), control = CampControl.EVERYONE)), me)[1].canControl)
        assertFalse("a member's phone", campFaces(member(state = state(members = listOf(auk))), me)[1].canControl)
        // Only a friend can be let (letControl looks them up): not Pip, nor your own row in the old host's list after a take-over.
        val others = listOf(CampMember("Pip", CampMemberState.LISTENING, "s-pip"), CampMember("Wren", CampMemberState.LISTENING, "s-wren"))
        assertEquals(listOf(false, false), campFaces(host(state(members = others)), me).drop(1).map { it.canControl })
    }

    @Test
    fun `no member reads Can control while everyone controls, on the host's phone or a member's`() {
        val auk = CampMember("Auk", CampMemberState.LISTENING, "s-auk", controls = true)
        assertFalse(campFaces(host(state(members = listOf(auk), control = CampControl.EVERYONE)), me)[1].controls)
        assertFalse(campFaces(member(state = state(members = listOf(auk), control = CampControl.EVERYONE)), me)[1].controls)
        assertTrue(campFaces(member(state = state(members = listOf(auk))), me)[1].controls)
    }

    @Test
    fun `a Camp queue's row says who added its song, you, a friend by the name you call them, else the host's name, a heart only beside someone else's add known (4_3)`() {
        val members = listOf(CampMember("Quill", CampMemberState.LISTENING, "s-quill"), CampMember("moss", CampMemberState.STEPPED_OUT, "s-moss"))
        val view = member(state = state(members = members))
        val you = me.copy(friends = me.friends + friend("quill", rename = "Quillon"))
        fun row(by: String?, favourite: Boolean = true) = campQueueRow(CampSong(bell, "h-bell", by, favourite), view, you, now = false, local = null)
        // Your own add's heart is the row's own big one, live: no second one from when you added it.
        assertEquals(CampQueueRow(bell, null, now = false, local = null, you = true), row("s-wren"))
        assertEquals("the host, your friend", CampQueueRow(bell, "kit", now = false, local = null, favourite = true), row("s-kit"))
        assertEquals("a friend you renamed", "Quillon", row("s-quill").by)
        assertEquals("a member who is not your friend, by the host's name", "moss", row("s-moss").by)
        assertTrue(row("s-moss").favourite)
        assertEquals("one who left and is not your friend", CampQueueRow(bell, null, now = false, local = null), row("s-gone"))
        assertEquals("a 4.2 host's state", CampQueueRow(bell, null, now = false, local = null), row(null))
        assertFalse(row("s-kit", favourite = false).favourite)
        // The host's own queue's rows: the song in it, playing now.
        val item = QueueItem(7, SongRef("/storage/emulated/0/Music/Brass Bell.mp3"))
        assertEquals(CampQueueRow(bell, null, now = true, local = null, item = item, you = true), campQueueRow(CampSong(bell, "", "s-wren"), host(), me, now = true, local = null, item))
    }

    @Test
    fun `who added the song playing is you or the name the Camp queue gives them, keyed as the Camp's faces, none when not known (the owner on 4_5)`() {
        val members = listOf(CampMember("Auk", CampMemberState.LISTENING, "s-auk"), CampMember("moss", CampMemberState.LISTENING, "s-moss"), CampMember("Wren", CampMemberState.LISTENING, "s-wren"))
        val listening = member(state = state(members = members))
        fun adder(view: CampView, by: String?) = campAdder(view.state!!.copy(by = by), view, me)?.let { Triple(it.name, it.key, it.you) }
        assertEquals(Triple("Wren", "s-wren", true), adder(listening, "s-wren"))
        assertEquals("a friend you renamed", Triple("Auk B", "f-auk", false), adder(listening, "s-auk"))
        assertEquals("a member who is not your friend, by the host's name", Triple("moss", "s-moss", false), adder(listening, "s-moss"))
        assertEquals("the host, your friend, coloured as the host's face", Triple("kit", "f-kit", false), adder(listening, "s-kit"))
        assertEquals("a friend who left", Triple("rook", "f-rook", false), adder(listening, "s-rook"))
        assertNull("one who left and is not your friend", adder(listening, "s-gone"))
        assertNull("a 4.2 host's state", adder(listening, null))
        assertNull("no song", campAdder(listening.state!!.copy(by = "s-auk", song = null), listening, me))
        assertEquals("on the host's phone", Triple("Auk B", "f-auk", false), adder(host(state(members = members)), "s-auk"))
    }

    @Test
    fun `a face says whether that member is getting the song as the host lists them, and the host is away only by its own presence, never by a wait (cm1, tl3)`() {
        val members = listOf(CampMember("auk", CampMemberState.LISTENING, "s-auk", getting = true), CampMember("moss", CampMemberState.STEPPED_OUT, "s-moss"))
        // "Waiting for <host>" (quiet for 45 s, or the Camp past its end, 14.6) is the pill's to say, not the host's face (lead, tl3).
        val faces = campFaces(member(state = state(members = members)).copy(waiting = true), me)
        assertFalse(faces.first().away)
        assertEquals(listOf(false, true, false), faces.map { it.getting })
        assertTrue(campFaces(member(state = state(members = members)).copy(hostAway = true), me).first().away)
    }

    @Test
    fun `Next, Previous and a seek go to the host's own player, to the Camp, or ask the host to skip`() {
        assertEquals(CampTap.PLAYER, campTap(host(), null))
        // A host away, or on a handed-over timeline, changes the Camp's timeline.
        assertEquals(CampTap.CAMP, campTap(host(away = StepOut.PAUSED), null))
        assertEquals(CampTap.CAMP, campTap(host(ownQueue = false), null))
        assertEquals(CampTap.CAMP, campTap(member(state = state(control = CampControl.EVERYONE)), null))
        assertEquals(CampTap.ASK, campTap(member(), null))
        assertEquals(CampTap.ASK, campTap(member(CampPhase.STEPPED_OUT, StepOut.PAUSED), null))
    }

    @Test
    fun `a seek in a Camp moves the Camp from where it is, whatever this phone's own player shows, and stays in its song`() {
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
    fun `Library's card shows an invite under 6 hours old, Rejoin after you left, the host's own Camp, and the Camp you are in`() {
        val now = 50_000_000L
        val invite = CampInvite("camp-1", "f-kit", "kit", lantern, now - 60_000)
        val old = CampInvite("camp-0", "f-auk", "Auk B", bell, now - 6 * 3_600_000L)
        assertEquals(CampCard.Invited(invite, again = false), campCard(CampView(CampPhase.INVITED, invites = listOf(old, invite)), now, me))
        assertNull("6 hours on, the invite is old", campCard(CampView(CampPhase.INVITED, invites = listOf(old)), now, me))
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

    private fun member(invite: CampInvite) = member().copy(invites = listOf(invite))

    @Test
    fun `friends listening in your Camp play its song, a 4_2 member with no now too, and out of the Camp as before (cj1)`() {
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
    fun `a friend's face joins their open Camp, or the open Camp their Now says they are in, never an Invite only one or one you are in (cj1)`() {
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
        assertNull("no invite to the Camp they are in", campJoinable(CampView(CampPhase.INVITED, invites = listOf(ask)), auk, "camp-2", now))
        assertNull("not the host, and nothing named", campJoinable(CampView(CampPhase.INVITED, invites = listOf(ask)), auk, null, now))
        assertNull("Invite only", campJoinable(CampView(CampPhase.INVITED, invites = listOf(free.copy(join = CampJoin.INVITE))), kit, "camp-1", now))
        assertNull("6 hours on, the invite is old", campJoinable(CampView(CampPhase.INVITED, invites = listOf(free.copy(startedAt = now - 6 * 3_600_000L))), kit, null, now))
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
    fun `the reaction button shows for the host and for a member whose host has KJB 4_3, and a reaction shows who sent it`() {
        assertTrue(campReacts(host(), me))
        assertFalse("a 4.2 host sends none on", campReacts(member(), me.copy(friends = me.friends.map { if (it.name == "kit") it.copy(level = Messages.FILE_LEVEL) else it })))
        val newer = me.copy(friends = listOf(friend("kit"), friend("juniper", rename = "Juniper B"), friend("rook", level = 1)))
        assertTrue(campReacts(member(), newer))
        assertFalse("not in the Camp's player", campReacts(member(CampPhase.STEPPED_OUT, StepOut.OWN), newer))
        val view = member(state = state(members = listOf(CampMember("juniper", CampMemberState.LISTENING, "s-juniper"), CampMember("Wren", CampMemberState.LISTENING, "s-wren"))))
        val faces = campFaces(view, newer)
        assertEquals("the host, by who they are", faces[0], campReactor(view, newer, "s-kit"))
        assertEquals(faces[1], campReactor(view, newer, "s-juniper"))
        assertTrue(campReactor(view, newer, "s-wren")!!.you)
        assertNull("someone not in the Camp", campReactor(view, newer, "s-moss"))
        assertNull(campReactor(view, newer, null))
        // The host's phone: its own as you, a member's by theirs.
        val hosting = host(state(members = listOf(CampMember("kit", CampMemberState.LISTENING, "s-kit"))))
        assertEquals(campFaces(hosting, me)[0], campReactor(hosting, me, "s-wren"))
        assertEquals(campFaces(hosting, me)[1], campReactor(hosting, me, "s-kit"))
    }

    @Test
    fun `a listed self that two of this phone's friends hold shows the listed name, no friend's face`() {
        val twins = me.copy(friends = me.friends.map { if (it.name == "kit") it.copy(self = "s-auk") else it })
        val auk = campFaces(host(state(members = listOf(CampMember("Auk", CampMemberState.LISTENING, "s-auk")))), twins)[1]
        assertEquals(listOf("Auk", "s-auk", false), listOf(auk.name, auk.key, auk.canControl))
    }

    @Test
    fun `a listed self that two of this phone's friends hold adds songs under the listed name with no friend's face, and Leave hands to neither`() {
        val twins = me.copy(friends = me.friends.map { if (it.name == "kit") it.copy(self = "s-auk") else it })
        val view = host(state(members = listOf(CampMember("Auk", CampMemberState.LISTENING, "s-auk"))))
        val adder = campAdder(view.state!!.copy(by = "s-auk"), view, twins)!!
        assertEquals(listOf("Auk", "s-auk"), listOf(adder.name, adder.key))
        assertEquals("Auk", campQueueRow(CampSong(bell, "h-bell", "s-auk"), view, twins, now = false, local = null).by)
        assertEquals(emptyList<Friend>(), campHeirs(view, twins))
    }

    @Test
    fun `a reaction from a member who is not your friend shows their face, by the name the Camp gives them`() {
        val stranger = me.copy(friends = me.friends.filterNot { it.name == "auk" })
        val view = member(state = state(members = listOf(CampMember("Auk", CampMemberState.LISTENING, "s-auk"), CampMember("Wren", CampMemberState.LISTENING, "s-wren"))))
        val auk = campReactor(view, stranger, "s-auk")!!
        assertEquals(campFaces(view, stranger)[1], auk)
        assertEquals("Auk", auk.name)
        assertEquals("keyed by who they are, with no photo of theirs", "s-auk", auk.key)
        assertFalse(auk.you)
    }

    @Test
    fun `on the host's phone a member on a KJB before 4_5 needs an update for hearts and phrases, and on a member's phone no one does`() {
        val old = me.copy(friends = me.friends.map { if (it.name == "auk") it.copy(level = Messages.SOCIAL_LEVEL - 1) else if (it.name == "kit") it.copy(level = Messages.SOCIAL_LEVEL) else it })
        val members = state(members = listOf(CampMember("kit", CampMemberState.LISTENING, "s-kit"), CampMember("auk", CampMemberState.LISTENING, "s-auk")))
        assertEquals("Kit on 4.5 has them, Auk one before does not", listOf(false, false, true), campFaces(host(members), old).map { it.oldSocial })
        assertTrue(campFaces(member(state = members), old).none { it.oldSocial })
    }

    @Test
    fun `reactions float up from the song's details over the cover in a Camp only, their words in strings_huddle`() {
        val player = File("src/main/java/app/lyrify/ui/PlayerScreen.kt").readText()
        assertTrue(player.contains("if (inCamp) CampReactions("))
        val strings = File("src/main/res/values/strings_huddle.xml").readText()
        for (words in listOf(">React<", ">Close reactions<", ">Love<", ">Fire<", ">Laugh<", ">Wow<", ">Clap<", ">Rock on<", ">Pig face<", ">Pig<", ">Angry<", ">Guitar<", ">Dance<", ">Cry<", ">Tear<", ">Drum<", ">Mind blown<", ">Heart hands<", ">Sleepy<", ">Cool<", ">More reactions<", ">Fewer reactions<")) {
            assertTrue(words, words in strings)
        }
    }

    @Test
    fun `the part's A and B handles go with the seek bar their stems reach into`() {
        // Grok's review of rp1, round 3: the handles were a line of the details over the bar, so with three rows open and
        // them clear of the picker their stems stood in the bar's empty place.
        val player = File("src/main/java/app/lyrify/ui/PlayerScreen.kt").readText()
        // Not in a Camp, whose songs never move to or loop a part (sense audit M-7).
        assertTrue(Regex("""seek = \{\s*if \(!inCamp\) PartHandles\(ui, extras\)\s*ProgressBar\(""").containsMatchIn(player))
        // Nor its band on the bar, nor the speed and part chips (sense fix round 1, F3 and F4).
        assertTrue(player.contains("marks = { BarMarks(ui, inCamp); ChapterTicks(ui) }"))
        assertTrue(player.contains("PlayerChips(ui, extras, inCamp)"))
        val chips = File("src/main/java/app/lyrify/ui/PlayerChips.kt").readText().substringAfter("internal fun BarMarks(")
        assertTrue(chips.contains("state.part?.takeIf { partShown(it, path) && !camp && duration > 0 }"))
        assertEquals(1, Regex("""PartHandles\(ui, extras\)""").findAll(player).count())
    }

    @Test
    fun `each of the eighteen reactions has its words and its own Noto art, 128 px, animated but the pig face, all under 2_2 MB`() {
        assertEquals(18, Messages.CAMP_REACTIONS.size)
        assertEquals(Messages.CAMP_REACTIONS.size, REACTION_WORDS.size)
        assertEquals(Messages.CAMP_REACTIONS.size, REACTION_WORDS.distinct().size)
        assertEquals(Messages.CAMP_REACTIONS.size, REACTION_ART.distinct().size)
        // The pig face, which Noto does not animate: its still Noto image, a PNG of 128 px, bounced by the app.
        val pigFace = File("src/main/res/drawable-nodpi/reaction_pig_face.png")
        val png = pigFace.readBytes()
        assertEquals(listOf(0x89, 0x50, 0x4E, 0x47), png.take(4).map { it.toInt() and 0xFF })
        assertEquals(128, java.nio.ByteBuffer.wrap(png, 16, 4).int)
        assertEquals(128, java.nio.ByteBuffer.wrap(png, 20, 4).int)
        // res/raw holds the seventeen others and nothing else; each a WebP with an animation (VP8X with its animation flag,
        // ANIM and its frames), on a canvas of 128 px: sharp at 32 dp on the densest screens.
        val art = File("src/main/res/raw").listFiles().orEmpty().sortedBy { it.name }
        assertEquals(Messages.CAMP_REACTIONS.size - 1, art.size)
        art.forEach { file ->
            val bytes = file.readBytes()
            assertTrue(file.name, file.name.matches(Regex("reaction_[a-z]+\\.webp")))
            assertEquals(file.name, "RIFF", bytes.decodeToString(0, 4))
            assertEquals(file.name, bytes.size - 8, java.nio.ByteBuffer.wrap(bytes, 4, 4).order(java.nio.ByteOrder.LITTLE_ENDIAN).int)
            assertEquals(file.name, "WEBPVP8X", bytes.decodeToString(8, 16))
            assertTrue(file.name, bytes[20].toInt() and 0x02 != 0)
            assertEquals(file.name, 128, 1 + (bytes[24].toInt() and 0xFF) + (bytes[25].toInt() and 0xFF shl 8) + (bytes[26].toInt() and 0xFF shl 16))
            assertEquals(file.name, 128, 1 + (bytes[27].toInt() and 0xFF) + (bytes[28].toInt() and 0xFF shl 8) + (bytes[29].toInt() and 0xFF shl 16))
            assertEquals(file.name, "ANIM", bytes.decodeToString(30, 34))
            assertTrue(file.name, "ANMF" in String(bytes, Charsets.ISO_8859_1))
        }
        assertTrue("${art.sumOf { it.length() } + pigFace.length()} bytes", art.sumOf { it.length() } + pigFace.length() < 2_200_000)
    }

    @Test
    fun `the picker's first row is this phone's six most sent, ties and a new phone in the list's order, the others after in the list's order`() {
        // A new phone: 4.3's six, then the new twelve, six to a row.
        assertEquals(Messages.CAMP_REACTIONS.chunked(6), campReactionRows(emptyMap()))
        // The most sent first; the fire and the pig face tie at 3, so the fire, first in the list, goes first; the unsent
        // fill the row in the list's order. A count of an emoji KJB does not have changes nothing.
        val rows = campReactionRows(mapOf("🥁" to 5, "🐷" to 3, "🔥" to 3, "🎸" to 1, "🦄" to 50))
        assertEquals(listOf("🥁", "🔥", "🐷", "🎸", "❤️", "😂"), rows[0])
        assertEquals(listOf(listOf("😮", "👏", "🤘", "🐖", "😡", "💃"), listOf("😭", "😢", "🤯", "🫶", "😴", "😎")), rows.drop(1))
    }

    @Test
    fun `each of the six hearts has its TalkBack words and no Noto art, so it shows as the phone's emoji, and never takes the first row (4_5)`() {
        assertEquals(6, Messages.CAMP_HEARTS.size)
        assertEquals(Messages.CAMP_HEARTS.size, HEART_WORDS.distinct().size)
        assertTrue(HEART_WORDS.none { it in REACTION_WORDS })
        assertTrue(Messages.CAMP_HEARTS.none { it in Messages.CAMP_REACTIONS })
        val strings = File("src/main/res/values/strings_huddle.xml").readText()
        for (words in listOf(">Heart eyes<", ">Smiling with hearts<", ">Purple heart<", ">Black heart<", ">Broken heart<", ">Holding back tears<")) {
            assertTrue(words, words in strings)
        }
        // The hearts stay in their own row (the owner's mockup): sent most, the first row is still of the eighteen.
        assertEquals(Messages.CAMP_REACTIONS.chunked(6), campReactionRows(Messages.CAMP_HEARTS.associateWith { 9 }))
    }

    @Test
    fun `a phrase reads its own words, and a swear line its clean twin for a reader with Clean words on (4_5, design 2_2)`() {
        val lines = listOf("riff" to R.string.camp_cue_riff, "solo" to R.string.camp_cue_solo, "up" to R.string.camp_cue_up, "wait" to R.string.camp_cue_wait, "again" to R.string.camp_cue_again, "who" to R.string.camp_cue_who)
        val loud = listOf("shit" to R.string.camp_cue_shit, "fuck" to R.string.camp_cue_fuck, "fyeah" to R.string.camp_cue_fyeah, "holy" to R.string.camp_cue_holy, "damn" to R.string.camp_cue_damn)
        val clean = listOf("whoa" to R.string.camp_cue_whoa, "hellyeah" to R.string.camp_cue_hellyeah, "noway" to R.string.camp_cue_noway)
        val all = lines + loud + clean + ("skip" to R.string.camp_cue_skip)
        assertTrue(all.all { (code, _) -> code in Messages.CAMP_CUES })
        all.forEach { (code, words) -> assertEquals(code, words, cueWords(code, clean = false)) }
        (lines + clean + ("skip" to R.string.camp_cue_skip)).forEach { (code, words) -> assertEquals(code, words, cueWords(code, clean = true)) }
        // The owner's mockup's CLEANMAP.
        assertEquals(
            listOf(R.string.camp_cue_whoa, R.string.camp_cue_hellyeah, R.string.camp_cue_hellyeah, R.string.camp_cue_noway, R.string.camp_cue_whoa),
            loud.map { (code, _) -> cueWords(code, clean = true) },
        )
        assertNull(cueWords("zap", clean = false))
        assertNull(cueWords("zap", clean = true))
        val strings = File("src/main/res/values/strings_huddle.xml").readText()
        for (words in listOf(
            ">This riff! 🎸<", ">Solo time 🔥<", ">Turn it up 🔊<", ">Wait for it…<", ">Play it again<", ">Who\\'s this?<",
            ">Shiiiit 🤯<", ">Fuuuuck 🔥<", ">Fuck yeah 🤘<", ">Holy shit 😱<", ">Damn! 🔥<", ">Whoa 🤯<", ">Hell yeah 🤘<", ">No way 😱<", ">Skip?<",
            ">Celebrate<", ">Just you<", ">Clean words<", ">Swaps the swear lines for Whoa 🤯, Hell yeah 🤘 and No way 😱<",
        )) {
            assertTrue(words, words in strings)
        }
    }

    @Test
    fun `Leave hands the Camp to the members who are your friends, the longest present first`() {
        val members = listOf(CampMember("moss", CampMemberState.LISTENING, "s-moss"), CampMember("auk", CampMemberState.LISTENING, "s-auk"), CampMember("kit", CampMemberState.STEPPED_OUT, "s-kit"))
        assertEquals(listOf(friend("auk", rename = "Auk B"), friend("kit")), campHeirs(host(state(members = members)), me))
        assertEquals(emptyList<Friend>(), campHeirs(host(), me))
    }

    @Test
    fun `Start a Camp invites friends whose KJB can join, all of them ticked up to 9, the others listed apart`() {
        assertEquals(listOf(friend("kit"), friend("auk", rename = "Auk B")) to listOf(friend("rook", level = 1)), campFriends(me))
        // ss1: a KJB 4.3 cannot join either.
        assertEquals(emptyList<Friend>() to listOf(friend("moss", level = Messages.LYRICS_LEVEL)), campFriends(HuddleState(friends = listOf(friend("moss", level = Messages.LYRICS_LEVEL)))))
        val many = HuddleState(friends = (1..12).map { friend("f$it") })
        assertEquals(9, campInvited(campFriends(many).first, null).size)
        assertEquals((1..9).map { "f-f$it" }.toSet(), campInvited(campFriends(many).first, null))
    }

    @Test
    fun `Start a Camp from a friend's menu ticks that friend alone, and one who cannot join ticks the usual friends`() {
        val (able, _) = campFriends(me)
        assertEquals(setOf("f-auk"), campInvited(able, "f-auk"))
        // Rook's KJB cannot join, and a friend gone meanwhile is not listed: the sheet ticks all who can.
        assertEquals(setOf("f-kit", "f-auk"), campInvited(able, "f-rook"))
        assertEquals(setOf("f-kit", "f-auk"), campInvited(able, "f-gone"))
    }

    @Test
    fun `Invite a friend lists the friends whose KJB can join who are not in the Camp, the ones with an invite apart (cj1)`() {
        val juniper = friend("juniper")
        val huddle = me.copy(friends = me.friends + juniper)
        val members = listOf(CampMember("kit", CampMemberState.LISTENING, "s-kit"))
        // Kit is in it, Rook's KJB cannot join, Auk has an invite.
        assertEquals(listOf(juniper) to listOf(friend("auk", rename = "Auk B")), campInvitable(host(state(members = members)).copy(invitedFriends = setOf("f-kit", "f-auk")), huddle))
        assertEquals(listOf(friend("kit"), friend("auk", rename = "Auk B"), juniper) to emptyList<Friend>(), campInvitable(host(), huddle))
    }

    @Test
    fun `a member's Invite a friend lists the friends it can name to its host, not the host or those in the Camp, the ones its host heard it ask for apart`() {
        val juniper = friend("juniper")
        val huddle = me.copy(friends = me.friends + juniper + friend("moss") + friend("linnet").copy(self = null))
        // Kit hosts, Moss is in it, Rook's KJB cannot join, Linnet has no self to name, Auk was asked for.
        val view = member(state = state(members = listOf(CampMember("moss", CampMemberState.LISTENING, "s-moss")))).copy(brought = setOf("s-auk"))
        assertEquals(listOf(juniper) to listOf(friend("auk", rename = "Auk B")), campInvitable(view, huddle))
    }

    @Test
    fun `for a song tapped in a Camp the host adds it, plays it now in the Camp or just for itself, a member adds it when let and else plays it just for themselves`() {
        assertEquals(listOf(CampPick.ADD, CampPick.NOW), campPicks(host(), null))
        assertEquals(listOf(CampPick.ADD, CampPick.NOW, CampPick.JUST_ME), campPicks(host(ownQueue = false), null))
        // A Timeline host's Play it now goes to the Camp (tl3), its false said as an add that could not be.
        val sheets = File("src/main/java/app/lyrify/ui/CampSheets.kt").readText().replace(Regex("\\s+"), " ")
        assertTrue(
            sheets.contains(
                "if (camp.playNow(refs)) { nav.show(FullScreen.Player) gone?.ahead?.invoke(taken) gone?.note?.let { toasts.show(Toast(it, R.drawable.ic_info)) } } " +
                    "else { toasts.show(Toast(campAddedWords(false, refs.size, title, resources), R.drawable.ic_local_fire_department)) }",
            ),
        )
        assertEquals(listOf(CampPick.JUST_ME), campPicks(member(), null))
        assertEquals(listOf(CampPick.ADD, CampPick.JUST_ME), campPicks(member(state = state(membersAdd = true)), null))
        assertEquals(listOf(CampPick.ADD, CampPick.JUST_ME), campPicks(member(state = state(control = CampControl.EVERYONE)), null))
    }

    @Test
    fun `a selection's Play in a Camp adds every song it picked, up to 10, several only toward a host on 4_3, and a list's tap its one song (ma1)`() {
        val picked = List(3) { SongRef("/storage/emulated/0/Music/Picked $it.mp3") }
        assertEquals(picked, campPickSongs(CampPicked(picked, 0, pickedSource("3 songs"))))
        assertEquals(listOf(picked[1]), campPickSongs(CampPicked(picked, 1, QueueSource(SourceKind.SONGS, "songs", ""))))
        assertEquals(listOf(picked[2]), campPickSongs(CampPicked(picked, 2, QueueSource(SourceKind.PICKED, "downloads", "Gale"))))
        val older = me.copy(friends = listOf(friend("kit", level = Messages.FILE_LEVEL)))
        assertNull(campAddLimit(1, member(), older))
        assertNull(campAddLimit(10, member(), me))
        assertEquals(R.plurals.camp_add_max, campAddLimit(11, member(), me))
        assertEquals(R.plurals.camp_add_max, campAddLimit(11, member(), older))
        assertEquals(R.string.camp_add_one, campAddLimit(2, member(), older))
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
    fun `only a list's tap while the Camp plays on this phone asks first, never the Camp's own queue`() {
        val songs = QueueSource(SourceKind.SONGS, "songs", "")
        assertTrue(campAsks(member(), songs))
        assertTrue(campAsks(host(), songs))
        assertFalse(campAsks(member(), QueueSource(SourceKind.CAMP, "camp-1", "kit")))
        assertFalse(campAsks(member(CampPhase.STEPPED_OUT, StepOut.OWN), songs))
        assertFalse(campAsks(CampView(CampPhase.INVITED), songs))
    }

    @Test
    fun `inside a Camp the player says nobody in it is playing this too, and still names a friend outside it`() {
        // The owner's 4.2 r4 screenshot: "auk is playing this too" and auk's face on the cover, with auk in the Camp.
        val now = 50_000_000L
        val live = me.copy(
            friends = me.friends + friend("moss"),
            live = listOf("f-kit", "f-auk", "f-moss").associateWith { Message.Now("n-$it", now - 60_000, lantern, NowState.PLAYING, 30_000) },
        )
        val members = listOf(CampMember("Auk B", CampMemberState.LISTENING, "s-auk"), CampMember("Wren", CampMemberState.LISTENING, "s-wren"))
        // A member's phone: the host and the other members; Moss is not in the Camp.
        val asMember = campMemberIds(member(state = state(members = members)), live)
        assertTrue(asMember.containsAll(listOf("f-kit", "f-auk")))
        assertEquals(listOf("f-moss"), friendsOn(live, now, lantern.title, lantern.artist, asMember).map { it.friend.friend.id })
        // The host's phone: its members.
        val asHost = campMemberIds(host(state(members = listOf(CampMember("Auk B", CampMemberState.STEPPED_OUT, "s-auk")))), live)
        assertEquals(listOf("f-kit", "f-moss"), friendsOn(live, now, lantern.title, lantern.artist, asHost).map { it.friend.friend.id }.sorted())
        // Joining, the host is in it already; out of a Camp, nobody is left out.
        assertTrue("f-kit" in campMemberIds(member(CampPhase.JOINING, state = state()).copy(state = null), live))
        for (phase in listOf(CampPhase.NONE, CampPhase.INVITED, CampPhase.LEFT, CampPhase.ENDED)) assertEquals(emptySet<String>(), campMemberIds(member(phase), live))
        assertEquals(3, friendsOn(live, now, lantern.title, lantern.artist).size)
    }

    @Test
    fun `the Camp's heart and Add to act on this phone's own copy, and wait while a song file still arrives`() {
        val own = SongRef("/storage/emulated/0/Music/Made up/Paper Lantern.mp3")
        assertEquals(own, campOwnSong(own, emptyMap()))
        val arriving = SongRef("${SongFiles.SCHEME}://file-1")
        val file = SongFile("h-lantern", "mp3", "file-1", "huddle.example", 4_000_000, parts = 1, expiresAt = 9_999, key = "key", token = "token")
        val saved = "/storage/emulated/0/Music/kjb/Kit Calloway - Paper Lantern.mp3"
        assertNull(campOwnSong(arriving, emptyMap()))
        assertNull(campOwnSong(arriving, mapOf("file-1" to IncomingFile("file-1", null, lantern, file, FileStage.RECEIVING))))
        // Saved while the player still reads the arriving file: the saved copy.
        assertEquals(SongRef(saved), campOwnSong(arriving, mapOf("file-1" to IncomingFile("file-1", null, lantern, file, FileStage.SAVED, saved = saved))))
    }

    @Test
    fun `a song that only streams on a phone almost full never says it downloads, and its heart, More and double tap say it is not saved`() {
        // fx12: a full disk's Camp song streams and is never kept (SongFiles.streaming); the pill said "Getting <host>'s
        // copy" and the heart "Available once the song finishes downloading".
        assertEquals(CampSync.Streaming, campSync(member(), me, missing = true, streams = true))
        assertEquals(CampSync.Streaming, campSync(member(), me, missing = false, streams = true))
        assertEquals("a weak connection still shows", CampSync.Weak, campSync(member().copy(weak = true), me, missing = false, streams = true))
        assertEquals("a pause still shows", CampSync.PausedHere, campSync(member(CampPhase.STEPPED_OUT, StepOut.PAUSED), me, missing = false, streams = true))
        val words = File("src/main/res/values/strings_huddle.xml").readText().substringAfter("name=\"camp_sync_streaming\">").substringBefore("</string>")
        // Short enough to stay whole beside one face at 360 dp and font 1.5, as "Getting Kit's copy" does (renders).
        assertEquals("Not saved, no room", words)
        val streamed = SongRef("${SongFiles.SCHEME}://file-1")
        assertEquals(R.string.camp_not_saved_room, campWaitWords(streamed, emptyMap(), mapOf("file-1" to "h-lantern"), member()))
        assertEquals("a song file still arriving waits", R.string.camp_wait_download, campWaitWords(streamed, emptyMap(), mapOf("file-2" to "h-bell"), member()))
        // The heart and More (CampRow) and the cover's double tap all say it with the same words.
        for ((file, start) in listOf("CampScreen.kt" to "internal fun CampRow(", "PlayerScreen.kt" to "internal fun CoverFace(")) {
            val body = File("src/main/java/app/lyrify/ui/$file").readText().substringAfter(start).substringBefore("\n}\n")
            assertTrue(file, body.contains("val reason = campWaitWords(ui.item.song, incoming, streaming, "))
        }
    }

    @Test
    fun `a Camp song this phone will not keep says why in plain words, each case its own`() {
        // fx12 (the lead): one long sentence for every case was cut in the one-line toast; each case says its own reason.
        val arriving = SongRef("${SongFiles.SCHEME}://file-1")
        val file = SongFile("h-lantern", "mp3", "file-1", "huddle.example", 4_000_000, parts = 1, expiresAt = 9_999, key = "key", token = "token")
        fun stage(stage: FileStage) = campWaitWords(arriving, mapOf("file-1" to IncomingFile("file-1", null, lantern, file, stage)), emptyMap(), member())
        assertEquals(R.string.camp_not_saved_room, stage(FileStage.NO_ROOM))
        // Huddle's own words for a song file that could not be received or expired.
        assertEquals(R.string.huddle_file_failed, stage(FileStage.FAILED))
        assertEquals(R.string.huddle_file_expired, stage(FileStage.EXPIRED))
        assertEquals(R.string.camp_wait_download, stage(FileStage.RECEIVING))
        val strings = File("src/main/res/values/strings_huddle.xml").readText()
        fun words(name: String) = strings.substringAfter("name=\"$name\">").substringBefore("</string>")
        assertEquals("No room on your phone", words("camp_not_saved_room"))
        assertEquals("Couldn\\'t receive this song", words("huddle_file_failed"))
        assertEquals("This song expired", words("huddle_file_expired"))
        assertEquals("Available once downloaded", words("camp_wait_download"))
        // The download icon only while it downloads; the reasons it is not saved get the info icon, the heart's and the cover's alike.
        val row = File("src/main/java/app/lyrify/ui/CampScreen.kt").readText().substringAfter("internal fun CampRow(").substringBefore("\n}\n")
        assertTrue(row.contains("Toast(wait, if (reason == R.string.camp_wait_download) R.drawable.ic_download else R.drawable.ic_info)"))
        val cover = File("src/main/java/app/lyrify/ui/PlayerScreen.kt").readText().substringAfter("internal fun CoverFace(").substringBefore("\n}\n")
        assertTrue(cover.contains("FavouriteTarget.Unavailable(wait, if (reason == R.string.camp_wait_download) R.drawable.ic_download else R.drawable.ic_info, "))
    }

    @Test
    fun `a member is asked once per join whether to keep the Camp's songs, only when the host sends songs and lets them keep them`() {
        // fx14: in place of fx5's one-time note; Keep or Don't keep, the last answer first (CampAnswerSheets).
        assertTrue(campKeepAsk(member()))
        assertTrue("as the first state comes in, before the clock", campKeepAsk(member(CampPhase.JOINING)))
        assertTrue(campKeepAsk(member(CampPhase.STEPPED_OUT, StepOut.PAUSED)))
        assertFalse("answered", campKeepAsk(member().copy(keep = false)))
        assertFalse("no state yet: whether the host lets them keep is not known", campKeepAsk(member(CampPhase.JOINING).copy(state = null)))
        assertFalse("the host keeps songs temporary: nothing to ask", campKeepAsk(member(state = state().copy(membersKeep = false))))
        assertFalse("the host sends no songs", campKeepAsk(member(state = state().copy(autoSend = false))))
        assertFalse("the host plays its own songs", campKeepAsk(host()))
        for (phase in listOf(CampPhase.NONE, CampPhase.INVITED, CampPhase.LEFT, CampPhase.ENDED)) assertFalse(campKeepAsk(member(phase)))
    }

    /** Sense audit M-3: a host gone from the friends list has no KJB version to read, so none is blamed (campAddsMany). */
    @Test
    fun `Add to the Camp says Auk's KJB takes one song at a time only while Auk is a friend on 4_2, never once Auk is no friend`() {
        val auk = member().copy(hostId = "f-auk", hostName = "Auk")
        val older = me.copy(friends = listOf(friend("auk", level = Messages.FILE_LEVEL)))
        assertEquals(R.string.camp_add_one, campAddLimit(2, auk, older))
        assertNull(campAddLimit(2, auk, me.copy(friends = listOf(friend("auk")))))
        assertNull("Auk left Wren's friends", campAddLimit(2, auk, me.copy(friends = emptyList())))
        assertNull("the Huddle not read yet", campAddLimit(2, auk, null))
        assertNull(campAddLimit(1, auk, older))
        assertEquals(R.plurals.camp_add_max, campAddLimit(11, auk, me.copy(friends = emptyList())))
        assertNull("Wren hosts", campAddLimit(2, host(), older))
    }

    /** Sense audit M-11: only a friend on 4.4 sees or joins an open Camp (ss1), as camp_invite_none says. */
    @Test
    fun `Who can join's lines name KJB 4_4, the KJB a friend needs to see and join Wren's Camp`() {
        val strings = File("src/main/res/values/strings_huddle.xml").readText()
        fun words(name: String) = strings.substringAfter("name=\"$name\">").substringBefore("</string>")
        assertEquals("Friends with KJB 4.4 or newer see your Camp in KJB and ask to join. You let them in.", words("camp_join_ask_text"))
        assertEquals("Friends with KJB 4.4 or newer see your Camp in KJB and join right away, up to 10 people.", words("camp_join_free_text"))
    }

    @Test
    fun `the host's Friends can keep the songs is kept for the next Camp, as its other start choices are`() {
        // fx14: stored at the start and at each change in Camp settings.
        val sheets = File("src/main/java/app/lyrify/ui/CampSheets.kt").readText()
        assertEquals(2, Regex("autoSend = rules.autoSend, membersKeep = rules.membersKeep, join = rules.join, membersInvite = rules.membersInvite\\)").findAll(sheets).count())
    }

    @Test
    fun `a temporary copy says so on the pill, offers Save on the heart when the host lets members keep songs, and says why not when not`() {
        // fx14: a Camp song this phone gets only as a temporary copy downloads whole into the app's own folder
        // (IncomingFile.temporary); it is never this phone's own song.
        val playing = SongRef("${SongFiles.SCHEME}://file-1")
        val file = SongFile("h-lantern", "mp3", "file-1", "huddle.example", 4_000_000, parts = 1, expiresAt = 9_999, key = "key", token = "token")
        fun entry(stage: FileStage, temporary: Boolean = true) = mapOf("file-1" to IncomingFile("file-1", null, lantern, file, stage, saved = "/data/camp/file-1.mp3".takeIf { stage == FileStage.SAVED }, temporary = temporary))
        val temporary = member()
        assertEquals(CampSync.Temporary, campSync(temporary, me, missing = false, temporary = true))
        assertEquals("its first records still to come", CampSync.Getting, campSync(temporary, me, missing = true, temporary = true))
        assertEquals("a weak connection still shows", CampSync.Weak, campSync(temporary.copy(weak = true), me, missing = false, temporary = true))
        assertEquals("filling in still shows", CampSync.Filling, campSync(temporary.copy(filling = true), me, missing = true, temporary = true))
        assertEquals("a full disk's stream is unchanged", CampSync.Streaming, campSync(member(), me, missing = false, streams = true))
        val strings = File("src/main/res/values/strings_huddle.xml").readText()
        assertEquals("Temporary copy", strings.substringAfter("name=\"camp_sync_temporary\">").substringBefore("</string>"))
        for (stage in listOf(FileStage.WAITING, FileStage.RECEIVING, FileStage.SAVED)) {
            assertEquals(R.string.camp_save_ask, campWaitWords(playing, entry(stage), emptyMap(), temporary))
            assertEquals(R.string.camp_temp_host, campWaitWords(playing, entry(stage), emptyMap(), temporary.copy(state = state().copy(membersKeep = false))))
        }
        assertNull("a temporary copy landed is not this phone's song", campOwnSong(playing, entry(FileStage.SAVED)))
        assertEquals(R.string.huddle_file_failed, campWaitWords(playing, entry(FileStage.FAILED), emptyMap(), temporary))
        // Saved meanwhile (Save): it waits for the download as any Camp song (fx5).
        assertEquals(R.string.camp_wait_download, campWaitWords(playing, entry(FileStage.RECEIVING, temporary = false), emptyMap(), temporary))
        assertEquals("a full disk is still no room", R.string.camp_not_saved_room, campWaitWords(playing, emptyMap(), mapOf("file-1" to "h-lantern"), member()))
        // The heart, More and the cover's double tap offer Save for it (CampSaveAsk).
        val row = File("src/main/java/app/lyrify/ui/CampScreen.kt").readText().substringAfter("internal fun CampRow(").substringBefore("\n}\n")
        assertEquals(2, Regex("reason == R.string.camp_save_ask").findAll(row).count())
        // Your own Listen first copy playing in a Camp: the heart and More open Keep this song? too.
        assertEquals(2, Regex("reason == R.string.camp_save_ask \\|\\| reason == R.string.huddle_keep_ask").findAll(row).count())
        val cover = File("src/main/java/app/lyrify/ui/PlayerScreen.kt").readText().substringAfter("internal fun CoverFace(").substringBefore("\n}\n")
        assertTrue(cover.contains("ask = { saving = true }.takeIf { reason == R.string.camp_save_ask || reason == R.string.huddle_keep_ask }"))
        // A friend's Listen first copy is no song here till Keep, and asks Keep this song? in Save's place.
        val listen = mapOf("file-1" to IncomingFile("file-1", "f-kit", lantern, file, FileStage.SAVED, saved = "/data/listen/file-1.mp3", listen = true))
        assertNull(campOwnSong(playing, listen))
        assertEquals(R.string.huddle_keep_ask, campWaitWords(playing, listen, emptyMap(), member()))
    }

    @Test
    fun `the Camp's More shows only what is safe while the Camp plays, Add to, Share, Send and Song info`() {
        // fx5 (item 8): Share and Send to a friend leave the title line; in a Camp they are in More, as in the player's "⋯".
        assertEquals(
            listOf(SheetRow.ADD_TO, SheetRow.SHARE, SheetRow.SEND, SheetRow.SONG_INFO),
            playerMenuRows(song = true, album = true, artist = true, tone = true, cut = true, bookmarks = true, camp = true),
        )
        assertTrue(SheetRow.SPEED in playerMenuRows(song = true, album = true, artist = true, tone = true, cut = true))
    }

    @Test
    fun `the player's title line has no Share or Send, and every friend's face in a Camp leaves Camp members out`() {
        val player = File("src/main/java/app/lyrify/ui/PlayerScreen.kt").readText()
        val title = player.substringAfter("internal fun TitleAndLinks(").substringBefore("\n}\n")
        assertFalse(title.contains("R.drawable.ic_share"))
        assertFalse(title.contains("R.drawable.ic_send"))
        // fx5 (items 1 and 14): the pill, the cover's faces and the Now bar's face.
        val everywhere = File("src/main/java/app/lyrify/ui/HuddleEverywhere.kt").readText()
        assertEquals(3, Regex("friendsOn\\(state, now, title, artist, campMemberIds\\(rememberCampView\\(\\), state\\)\\)").findAll(everywhere).count())
    }

    @Test
    fun `a member's Leave on the Camp's row outlives the row, so the host hears it`() {
        // Grok review of fx5: camp.leave() makes this phone LEFT before it posts LEAVE, which takes the row away; a launch on
        // the row's own scope was cancelled with it and the host never heard. The activity's scope, as Camp settings' Leave.
        val row = File("src/main/java/app/lyrify/ui/CampScreen.kt").readText().substringAfter("internal fun CampRow(").substringBefore("\n}\n")
        assertTrue(row.contains("lifecycle.launch {\n                    camp.leave()"))
        // More's sheet acts on this phone's own copy, as the library knows it (Share and Send need it).
        assertTrue(File("src/main/java/app/lyrify/ui/PlayerScreen.kt").readText().contains("ui.copy(item = ui.item.copy(song = own), song = ui.library?.resolver?.find(own) ?: ui.song)"))
    }

    @Test
    fun `a collection's Play next while hosting runs in the activity's scope, so leaving the page never cuts the add (u3-6)`() {
        val playNext = File("src/main/java/app/lyrify/ui/CollectionScreens.kt").readText().substringAfter("private fun rememberPlayNext(").substringBefore("\n}\n")
        assertTrue(playNext.contains("val lasting = LocalLifecycleOwner.current.lifecycleScope"))
        assertFalse(playNext.contains("rememberCoroutineScope()"))
    }

    @Test
    fun `the host's copy's page adds and saves the Camp queue's songs as it shows them, not the copy's (u3-24)`() {
        // The songs themselves: campSongs (the Camp queue page's test below), a member's copy's page too (PR #5).
        val page = File("src/main/java/app/lyrify/ui/QueueScreens.kt").readText().substringAfter("private fun OneQueuePage(").substringBefore("\n}\n")
        assertTrue(page.contains("val shown = queue?.let { if (campCopy(view, it, playing = id == book.currentId)) it.copy(items = rememberCampSongs()"))
        assertTrue(page.contains("onAddAll = { sheets.show(OpenSheet.AddTo(shown.items.map { it.song }"))
        assertTrue(page.contains("QueueDialogs(dialog, if (dialog == QueueDialog.SAVE_AS_PLAYLIST) saving ?: shown else queue,"))
    }

    @Test
    fun `the cover's double tap acts on this phone's own copy, and while a Camp song still arrives says why instead`() {
        // fx5 (the lead, after r3): it favourited the temporary kjbfile:// address. The same choice as the Camp's heart.
        val cover = File("src/main/java/app/lyrify/ui/PlayerScreen.kt").readText().substringAfter("internal fun CoverFace(").substringBefore("\n}\n")
        assertTrue(cover.contains("campOwnSong(ui.item.song, incoming)?.let(FavouriteTarget::Song) ?: FavouriteTarget.Unavailable("))
        // The app's double taps say the reason, with no favourite kept.
        assertTrue(File("src/main/java/app/lyrify/ui/SongActions.kt").readText().contains("is FavouriteTarget.Unavailable -> Outcome(Said.Unavailable(target.reason, target.icon))"))
    }

    @Test
    fun `the Camp's words are in strings_huddle, its own block, with the names the mockup uses`() {
        val strings = File("src/main/res/values/strings_huddle.xml").readText()
        for (words in listOf(
            ">Start a Camp<", ">Your Camp<", ">Camp with %1\$s<", ">Rejoin<", ">Ask to skip<", ">Listen on my own<", ">Add to the Camp<", ">Play just for me<",
            ">Playing your music. You\\'ll rejoin Camp at the next song you have.<", ">Or pass the mic and leave<", ">End for everyone<",
            ">Send only songs you\\'re allowed to share.<", ">My speaker is late<", ">Delete mine<", ">Keep both<", ">added by %1\$s<", ">added by you<",
        )) {
            assertTrue(words, words in strings)
        }
        assertTrue("A4's block follows A3's", strings.indexOf("name=\"camp_queue\"") < strings.indexOf("Camp (lane A4"))
        // No group pause: the Camp always plays on (18.14, 18.27 item 3).
        assertFalse(">Pause for everyone<" in strings)
        // No em-dashes in the Camp's words.
        assertFalse(strings.substringAfter("Camp (lane A4").contains('\u2014'))
    }

    @Test
    fun `the player swaps its top bar for the Campfire header and its second row for the Camp's, and shows the campfire button outside a Camp`() {
        val player = File("src/main/java/app/lyrify/ui/PlayerScreen.kt").readText()
        assertTrue(player.contains("if (inCamp) CampHeader("))
        assertTrue(player.contains("if (inCamp) CampRow("))
        // fx5: the Suggested pill leaves its room to the cover in a Camp; out of one it is in the chips row (4.5).
        assertTrue(File("src/main/java/app/lyrify/ui/PlayerChips.kt").readText().contains("val pill = !camp && "))
        assertTrue(player.contains("CampfireButton("))
        // The Library card sits above the friends row, the bars above the Now bar.
        assertTrue(File("src/main/java/app/lyrify/ui/HuddleEverywhere.kt").readText().contains("CampCardHost("))
        assertTrue(File("src/main/java/app/lyrify/ui/AppShell.kt").readText().contains("CampBars("))
        // Every list's tap goes through PlaybackCommands.play: in a Camp it waits there for the Camp's sheet.
        val connection = File("src/main/java/app/lyrify/player/PlayerConnection.kt").readText()
        assertTrue(connection.contains("if (campAsks(HuddleGraph.camp(context).view.value, source)) {"))
        assertTrue(File("src/main/java/app/lyrify/ui/AppShell.kt").readText().contains("        CampHost()\n"))
    }

    @Test
    fun `a tap the Camp did nothing with says why on the phone that tapped, and one another tap made, already there or cut off by a hand-over says nothing (tl3)`() {
        val said = mapOf(
            Timeline.Outcome.STALE to R.string.camp_tap_late,
            Timeline.Outcome.NOT_NAMED to R.string.camp_tap_late,
            Timeline.Outcome.REPLACED to R.string.camp_tap_late,
            Timeline.Outcome.CHAIN to R.string.camp_tap_late,
            Timeline.Outcome.GONE to R.string.camp_tap_gone,
            Timeline.Outcome.LAST to R.string.camp_tap_last,
            Timeline.Outcome.READ_FAILED to R.string.camp_tap_unread,
            Timeline.Outcome.NOT_ALLOWED to R.string.camp_host_controls,
        )
        Timeline.Outcome.entries.forEach { assertEquals("$it", said[it], campAnswerWords(it)) }
        // Each new answer once, never one standing as the app comes up nor one old by the time it shows (ReorderHandleTest);
        // in the words the owner approved (tl3-wording.md).
        assertTrue(File("src/main/java/app/lyrify/ui/CampScreen.kt").readText().contains("view.answer?.takeIf { it != told && camp.serverNow()?.let { now -> now - it.t <= ANSWER_SAID_MS } != false }?.let { answer -> campAnswerWords(answer.outcome) }"))
        val strings = File("src/main/res/values/strings_huddle.xml").readText()
        for (words in listOf("The song changed before your tap got there.", "That song was taken out of the Camp.", "No more songs in the Camp queue.", "Couldn\\'t play that song.")) assertTrue(words, ">$words<" in strings)
    }

    @Test
    fun `a host whose Camp ran out of songs says so in its pill, a member past the end waits for its host instead, and Everyone no longer promises a pause (5_7, 14_6, tl3)`() {
        assertEquals(CampSync.RanOut, campSync(host(ownQueue = false), me, missing = false, ranOut = true))
        assertEquals(CampSync.Live(1), campSync(host(ownQueue = false), me, missing = false))
        assertEquals(CampSync.Waiting, campSync(member().copy(waiting = true), me, missing = false))
        val strings = File("src/main/res/values/strings_huddle.xml").readText()
        for (words in listOf(">No songs left<", ">Add a song to keep the Camp going.<", "name=\"camp_everyone_text\">Anyone can skip, go back, pick a song, or add songs.<")) assertTrue(words, words in strings)
    }

    @Test
    fun `the Camp's sheets act on the Camp as it is when tapped`() {
        val sheets = File("src/main/java/app/lyrify/ui/CampSheets.kt").readText()
        // Seeks go through campSeek from the Camp's place.
        assertTrue(File("src/main/java/app/lyrify/ui/CampScreen.kt").readText().contains("campSeek(state, camp.serverNow() ?: System.currentTimeMillis(), ui.positionAt(SystemClock.elapsedRealtime()), at)"))
        // The Camp queue is the host's Camp queue while it hosts on its Timeline, paused just for itself too (tl3).
        assertTrue(sheets.contains("val queue = hostQueue(songs).takeIf { view.phase == CampPhase.HOSTING && !view.ownQueue }"))
        // Listen on my own skips and says so only once this phone is out of the Camp; Ask to skip says so once asked.
        assertTrue(sheets.contains("if (camp.stepOut(StepOut.OWN)) {\n                            connection.ownCopy()\n                            connection.next()"))
        assertTrue(sheets.contains("if (camp.askSkip()) toasts.show("))
        // Play just for me steps out first, so the Play after a Pause does not rejoin the Camp.
        assertTrue(sheets.contains("camp.stepOut(StepOut.OWN)\n                        val played = connection.picked(play = true)"))
        // Its copy is the member's own queue only when no pick played: a pick's Resume may still be looking up a cached
        // Opened file, the copy playing meanwhile, and a split then would leave it in Recent for Rejoin to pass by.
        val justMe = sheets.substringAfter("} else if (chosen == CampPick.JUST_ME) {").substringBefore("\n                } else {").replace(Regex("\\s+"), " ")
        assertEquals(1, justMe.split("connection.ownCopy()").size - 1)
        assertTrue(justMe, justMe.endsWith("if (played != null) { played.ahead?.invoke(played.songs) played.note?.let { toasts.show(Toast(it, R.drawable.ic_info)) } } else { connection.ownCopy() } }"))
        // Delete mine settles only once Move to trash went ahead; Decide later (or a cancelled trash) asks again when the
        // Camp ends, and is remembered above the other sheets' early returns.
        val answers = sheets.substringAfter("internal fun CampAnswerSheets(")
        assertTrue(answers.contains("onActed = { trashing?.let(camp::settled) }"))
        assertFalse(answers.contains("camp.settled(hash)\n            sheets.show("))
        assertTrue(answers.indexOf("var later by rememberSaveable(campPlayer(view) || campRejoin(view))") in 0 until answers.indexOf("view.knocks.firstOrNull()"))
    }

    @Test
    fun `the first send's note is Huddle's own setting, so it shows once for a sent song file and a Camp alike, past a restart`() {
        // 4.2 integration (a4's seam): A2's settings.huddle.sendNoteSeen, read before a start and set by its Got it.
        val sheets = File("src/main/java/app/lyrify/ui/CampSheets.kt").readText()
        assertFalse(sheets.contains("private var noteSeen"))
        assertTrue(sheets.contains("if (rules.autoSend && !read.huddle.sendNoteSeen) noted = ids to rules else start(ids, rules)"))
        val confirm = sheets.substringAfter("title = stringResource(R.string.camp_note_title),").substringBefore("onDismiss")
        assertTrue(confirm.contains("store.update { it.copy(huddle = it.huddle.copy(sendNoteSeen = true)) }"))
    }

    @Test
    fun `Delete mine or Keep both waits until the host's copy is saved, never while it streams or only plays from memory`() {
        // 4.2 integration (a4's seam on A2's SongFiles.playable; spec 2.6 "once the host's copy is saved"): playable also
        // answers a song still arriving, or one a full disk only streams, by its kjbfile:// address.
        val answers = File("src/main/java/app/lyrify/ui/CampSheets.kt").readText().substringAfter("internal fun CampAnswerSheets(")
        assertTrue(answers.contains("camp.files.playable(it)?.path?.startsWith(\"\${SongFiles.SCHEME}://\") == false"))
    }

    @Test
    fun `joining an Ask to join Camp says it asks its host, any other join says joining (cm1)`() {
        val invite = CampInvite("camp-1", "f-kit", "Kit", lantern, 1, join = CampJoin.ASK)
        val view = CampView(CampPhase.JOINING, "camp-1", "f-kit", "Kit", invites = listOf(invite))
        assertEquals(CampSync.Asking, campSync(view, HuddleState(), missing = false))
        assertEquals(CampSync.Joining, campSync(view.copy(invites = listOf(invite.copy(join = CampJoin.FREE))), HuddleState(), missing = false))
    }

    @Test
    fun `a member the host lets control skips and adds songs for everyone, the others ask (cm1)`() {
        val members = listOf(CampMember("kit", CampMemberState.LISTENING, "s-kit", controls = true), CampMember("moss", CampMemberState.LISTENING, "s-moss"))
        val view = CampView(CampPhase.LISTENING, "camp-1", "f-wren", "Wren", state(members = members))
        assertEquals(CampTap.CAMP, campTap(view, "s-kit"))
        assertEquals(CampTap.ASK, campTap(view, "s-moss"))
        assertEquals(listOf(CampPick.ADD, CampPick.JUST_ME), campPicks(view, "s-kit"))
        assertEquals(listOf(CampPick.JUST_ME), campPicks(view, "s-moss"))
    }

    @Test
    fun `the header and Camp settings say who can change songs, a member the host lets control among them (cf2)`() {
        val kit = CampMember("kit", CampMemberState.LISTENING, "s-kit", controls = true)
        val moss = CampMember("moss", CampMemberState.LISTENING, "s-moss")
        assertEquals(R.string.camp_control_you, campControlWords(host(state(members = listOf(moss))), "s-wren"))
        assertEquals(R.string.camp_control_you_others, campControlWords(host(state(members = listOf(kit, moss))), "s-wren"))
        val led = CampView(CampPhase.LISTENING, "camp-1", "f-wren", "Wren", state(members = listOf(kit, moss)))
        assertEquals("Kit, let control, changes songs with the host", R.string.camp_control_you_others, campControlWords(led, "s-kit"))
        assertEquals("Moss asks, and Kit changes songs too", R.string.camp_control_host_others, campControlWords(led, "s-moss"))
        assertEquals(R.string.camp_control_host, campControlWords(led.copy(state = state(members = listOf(moss))), "s-moss"))
        assertEquals(R.string.camp_control_all, campControlWords(led.copy(state = state(members = listOf(kit, moss), control = CampControl.EVERYONE)), "s-moss"))
        assertEquals(R.string.camp_control_all, campControlWords(host(state(control = CampControl.EVERYONE)), "s-wren"))
    }

    @Test
    fun `the Camp queue page's Add all and Save as playlist take the Camp's songs on this phone, never the copy's two`() {
        val card = { at: Int -> CardSong("Lantern Moss $at", "Made-up Band", null, 600_000) }
        val ref = { at: Int -> SongRef("/storage/emulated/0/Music/KJB test/Made up/Lantern Moss $at.mp3") }
        val state = Message.CampState("s1", 0, "camp-1", 1, 1_000, 0, true, card(1), "h-1", next = (2..4).map { CampSong(card(it), "h-$it") })
        // Lantern Moss 3 is not on this phone.
        val match = { song: CardSong -> song.title.removePrefix("Lantern Moss ").toInt().takeIf { it != 3 }?.let(ref) }
        val member = CampView(CampPhase.LISTENING, "camp-1", "f-wren", "Wren", state)
        assertEquals(listOf(ref(1), ref(2), ref(4)), campSongs(member, 1_000, { error("a member has no host rows") }, match))
        assertEquals(listOf(ref(1), ref(2), ref(4)), campSongs(member.copy(phase = CampPhase.STEPPED_OUT, away = StepOut.OWN), 1_000, { error("no host rows") }, match))
        assertEquals(emptyList<SongRef>(), campSongs(member.copy(state = null), 1_000, { error("no host rows") }, match))
        // A host on its Timeline: every song to come, those not on this phone left out.
        val host = CampView(CampPhase.HOSTING, "camp-1", state = state)
        assertEquals(listOf(ref(1), ref(2), ref(4)), campSongs(host, 1_000, { listOf(ref(1), ref(2), null, ref(4), SongRef(""), ref(2)) }) { error("a host reads its own rows") })
        // A member's verified copy of a song (the one its player plays) counts though its tags find nothing, and each song once.
        val copy3 = SongRef("/storage/emulated/0/Download/KJB/Lantern Moss 3 (copy).mp3")
        val twice = member.copy(state = state.copy(next = state.next + CampSong(card(2), "h-2")), copies = mapOf("h-3" to copy3))
        assertEquals(listOf(ref(1), ref(2), copy3, ref(4)), campSongs(twice, 1_000, { error("no host rows") }, match))
    }

    @Test
    fun `a dedication's note is cut at 60 characters where a grapheme ends, so a ZWJ emoji is never split (4_5, design 2_3)`() {
        // Man, woman and girl joined by ZWJs: one emoji of 8 characters.
        val family = "\uD83D\uDC68\u200D\uD83D\uDC69\u200D\uD83D\uDC67"
        assertEquals(8, family.length)
        assertEquals("a".repeat(52) + family, campNoteCut("a".repeat(52) + family))
        assertEquals("the family would end past 60", "a".repeat(53), campNoteCut("a".repeat(53) + family))
        assertEquals("a".repeat(59), campNoteCut("a".repeat(59) + family + "b"))
        // A flag is two letters of 2 characters each.
        val flag = "\uD83C\uDDEF\uD83C\uDDF4"
        assertEquals("a".repeat(56) + flag, campNoteCut("a".repeat(56) + flag + "b"))
        assertEquals("a".repeat(57), campNoteCut("a".repeat(57) + flag + "b"))
        assertEquals("a".repeat(Messages.CAMP_NOTE_MAX), campNoteCut("a".repeat(61)))
        assertEquals("this solo is yours 🎸", campNoteCut("this solo is yours 🎸"))
    }

    @Test
    fun `a member the host lets add nothing suggests a song once the host has the Camp's social side, never the host or one who may add (4_5, design 2_4)`() {
        assertTrue(campSuggests(member(), "s-wren", social = true))
        assertTrue(campSuggests(member(CampPhase.STEPPED_OUT, StepOut.OWN), "s-wren", social = true))
        assertFalse("a host before 4.5", campSuggests(member(), "s-wren", social = false))
        assertFalse(campSuggests(member(state = state(membersAdd = true)), "s-wren", social = true))
        assertFalse(campSuggests(member(state = state(control = CampControl.EVERYONE)), "s-wren", social = true))
        assertFalse("let control", campSuggests(member(state = state(members = listOf(CampMember("Wren", CampMemberState.LISTENING, "s-wren", controls = true)))), "s-wren", social = true))
        assertFalse(campSuggests(host(), "s-wren", social = true))
        assertFalse(campSuggests(member(CampPhase.JOINING), "s-wren", social = true))
    }

    @Test
    fun `a one-song Add is dedicated to anyone in the Camp but you, the host first, by the name you call them (4_5, design 2_3)`() {
        val members = listOf(CampMember("Auk", CampMemberState.LISTENING, "s-auk"), CampMember("Wren", CampMemberState.LISTENING, "s-wren"), CampMember("moss", CampMemberState.STEPPED_OUT, "s-moss"), CampMember("Pip", CampMemberState.LISTENING))
        val onMember = campDedicatees(member(state = state(members = members)), me)
        assertEquals(listOf("s-kit", "s-auk", "s-moss"), onMember.keys.toList())
        assertEquals(listOf("kit", "Auk B", "moss"), onMember.values.map { it.name })
        assertTrue(onMember.getValue("s-kit").host)
        assertEquals("the host is you", listOf("s-auk", "s-moss"), campDedicatees(host(state(members = members)), me).keys.toList())
        assertEquals(emptyMap<String, CampFace>(), campDedicatees(host(state()), me))
    }

    @Test
    fun `no one to dedicate an Add to while a dedicated song of yours is still to come, on a member's phone and the host's (4_5, design 2_3)`() {
        val members = listOf(CampMember("Auk", CampMemberState.LISTENING, "s-auk"))
        fun waiting(by: String, to: String?) = state(members = members).let { state -> state.copy(next = state.next + CampSong(lantern, "h-lantern-2", by, dedication = to?.let { CampDedication(it) })) }
        assertEquals(emptyMap<String, CampFace>(), campDedicatees(member(state = waiting("s-wren", "s-auk")), me))
        assertEquals(emptyMap<String, CampFace>(), campDedicatees(host(waiting("s-wren", "s-auk")), me))
        // Someone else's dedication, or a song of yours with none, leaves you yours.
        assertEquals(listOf("s-kit", "s-auk"), campDedicatees(member(state = waiting("s-kit", "s-auk")), me).keys.toList())
        assertEquals(listOf("s-kit", "s-auk"), campDedicatees(member(state = waiting("s-wren", null)), me).keys.toList())
    }

    @Test
    fun `a Camp queue's row says who its song is for, you or a friend by the name you call them, none for one this phone does not know (4_5, design 3_2)`() {
        val members = listOf(CampMember("Auk", CampMemberState.LISTENING, "s-auk"), CampMember("Wren", CampMemberState.LISTENING, "s-wren"), CampMember("moss", CampMemberState.LISTENING, "s-moss"))
        val view = member(state = state(members = members))
        fun to(self: String?) = campQueueRow(CampSong(bell, "h-bell", "s-kit", dedication = self?.let { CampDedication(it, "this solo is yours 🎸") }), view, me, now = false, local = null).to
        assertEquals("Auk B", to("s-auk")?.name)
        assertEquals("moss", to("s-moss")?.name)
        assertTrue(to("s-wren")!!.you)
        assertEquals("the host", "kit", to("s-kit")?.name)
        assertNull("one who left", to("s-gone"))
        assertNull(to(null))
    }

    @Test
    fun `a hand-over that does not go says so in a toast, one that goes says it was handed`() {
        val sheet = File("src/main/java/app/lyrify/ui/CampSheets.kt").readText().substringAfter("if (camp.leave(friend.id, bye)) {").substringBefore("\n                }")
        assertTrue(sheet.substringBefore("} else {").contains("R.string.camp_handed"))
        assertTrue(sheet.substringAfter("} else {").contains("Toast(resources.getString(R.string.camp_not_handed, friend.shownName), R.drawable.ic_info)"))
    }

    @Test
    fun `a member's row offers Add friend, Requested or Accept as design 1_5 ranks them, and nothing for a friend, the host, you or one who takes no requests`() {
        val auk = CampMember("Auk", CampMemberState.LISTENING, "s-auk", meets = true)
        val wren = HuddleState(name = "Wren", self = "s-wren", friends = listOf(friend("kit")))
        val members = listOf(auk, CampMember("Wren", CampMemberState.LISTENING, "s-wren", meets = true), CampMember("kit", CampMemberState.LISTENING, "s-kit", meets = true))
        fun meets(view: CampView = member(state = state(members = members)), huddle: HuddleState = wren) = campFaces(view, huddle).map { it.meet }
        fun slot(forSelf: String) = PendingInvite("pk", "sk", "t-$forSelf", "o-$forSelf", 0, forSelf = forSelf, campId = "camp-1")
        fun join(code: String?) = PendingJoin("j-auk", "data", "o-auk", "i-auk", "ok", "ik", "Auk", self = "s-auk", code = code)
        val asked = member(state = state(members = members)).copy(meets = listOf(CampMeet("s-auk", "Auk", "code-1")))
        // The host's face, Auk, your own row, and the host listed among the members after a hand-over.
        assertEquals(listOf(null, MeetState.ADD, null, null), meets())
        assertEquals("an own request open", listOf(null, MeetState.REQUESTED, null, null), meets(huddle = wren.copy(invites = listOf(slot("s-auk")))))
        assertEquals("their request shown", MeetState.ACCEPT, meets(asked)[1])
        assertEquals("put away by Decline or a swipe, it still opens", MeetState.ACCEPT, meets(asked.copy(meets = listOf(CampMeet("s-auk", "Auk", "code-1", declined = true))))[1])
        assertEquals("held behind an own request", MeetState.REQUESTED, meets(asked.copy(meets = listOf(CampMeet("s-auk", "Auk", "code-1", held = true))), wren.copy(invites = listOf(slot("s-auk"))))[1])
        assertEquals("an accept in flight whose code is still here", MeetState.ACCEPT, meets(asked, wren.copy(invites = listOf(slot("s-auk")), joins = listOf(join("code-1"))))[1])
        assertEquals("an accept in flight whose code is gone", MeetState.REQUESTED, meets(huddle = wren.copy(joins = listOf(join("code-1"))))[1])
        assertNull("a friend", meets(asked, wren.copy(friends = wren.friends + friend("auk")))[1])
        assertNull("one who takes no requests", meets(member(state = state(members = listOf(auk.copy(meets = false)))))[1])
        assertNull("a host before 4.7", meets(huddle = wren.copy(friends = listOf(friend("kit", level = Messages.MEET_LEVEL - 1))))[1])
        assertNull("three requests open", meets(huddle = wren.copy(invites = listOf(slot("s-1"), slot("s-2"), slot("s-3"))))[1])
        assertEquals("on the host's phone", listOf(null, null, null, null), meets(host(state(members = members))))
    }

    @Test
    fun `the F2 words are design 4_2's, and What leaves your phone says a Camp's friend requests go through its host (design 5_1)`() {
        val strings = File("src/main/res/values/strings_huddle.xml").readText()
        val words = mapOf(
            "camp_add_friend" to "Add friend",
            "camp_requested" to "Requested",
            "camp_request_accept" to "Accept",
            "camp_request_sent" to "Request sent to %1${'$'}s",
            "camp_wants_friends" to "%1${'$'}s wants to be friends",
            "camp_also_asked" to "%1${'$'}s also asked to be friends",
            "camp_wants_friends_text" to "You'll see each other's music and can send songs.",
            "camp_decline" to "Decline",
            "camp_stop_requests" to "Stop requests from %1${'$'}s",
            "camp_requests_stopped" to "No more requests from %1${'$'}s",
            "camp_request_left" to "%1${'$'}s left the Camp",
            "camp_request_ended" to "This request ended",
            "camp_request_taken" to "Someone else took this request",
            "huddle_privacy_camp_requests" to "Friend requests in a Camp go through its host.",
        )
        for ((key, text) in words) assertTrue(key, """<string name="$key">${text.replace("'", "\\'")}</string>""" in strings)
        val page = File("src/main/java/app/lyrify/ui/HuddleScreen.kt").readText()
        assertTrue(page.contains("HelpSheet(stringResource(R.string.huddle_privacy_title), stringResource(R.string.huddle_privacy), stringResource(R.string.huddle_privacy_camp_requests), onDismiss = { privacy = false })"))
    }
}
