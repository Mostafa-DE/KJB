package app.lyrify.ui

import app.lyrify.huddle.CampControl
import app.lyrify.huddle.CampDedication
import app.lyrify.huddle.CampFetch
import app.lyrify.huddle.CampFiles
import app.lyrify.huddle.CampMember
import app.lyrify.huddle.CampMemberState
import app.lyrify.huddle.CampPhase
import app.lyrify.huddle.CampSong
import app.lyrify.huddle.CampView
import app.lyrify.huddle.CardSong
import app.lyrify.huddle.FileStage
import app.lyrify.huddle.Friend
import app.lyrify.huddle.FriendPlay
import app.lyrify.huddle.HuddleState
import app.lyrify.huddle.IncomingFile
import app.lyrify.huddle.Message
import app.lyrify.huddle.Messages
import app.lyrify.huddle.NowState
import app.lyrify.huddle.SONG_FILE_SCHEME
import app.lyrify.huddle.SongFile
import app.lyrify.huddle.StepOut
import app.lyrify.library.SongRef
import app.lyrify.player.CampPicked
import app.lyrify.player.QueueItem
import app.lyrify.player.QueueSource
import app.lyrify.player.SourceKind
import app.lyrify.player.pickedSource
import app.lyrify.sharedui.Res
import app.lyrify.sharedui.camp_control_all
import app.lyrify.sharedui.camp_control_host
import app.lyrify.sharedui.camp_control_host_others
import app.lyrify.sharedui.camp_control_you
import app.lyrify.sharedui.camp_control_you_others
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertNull
import kotlin.test.assertTrue

/** The Camp's state helpers, the part that runs on the iPhone: :app's CampScreenTest cases for them, made-up names only. */
class CampStateTest {
    private val lantern = CardSong("Paper Lantern", "Kit Calloway", "Harbour Glass", 200_000)
    private val bell = CardSong("Brass Bell", "Kit Calloway", "Harbour Glass", 180_000)

    private fun friend(name: String, level: Int = Messages.LEVEL, rename: String? = null) =
        Friend("f-$name", name, "o-$name", "i-$name", "ok", "ik", "j-$name", addedAt = 1, rename = rename, self = "s-$name", level = level)

    private val me = HuddleState(name = "Wren", self = "s-wren", friends = listOf(friend("kit"), friend("auk", rename = "Auk B"), friend("rook", level = 1)))

    private fun state(members: List<CampMember> = emptyList(), playing: Boolean = true, control: CampControl = CampControl.HOST, membersAdd: Boolean = false) =
        Message.CampState("s1", 0, "camp-1", 1, 1_000, 0, playing, lantern, "h-lantern", next = listOf(CampSong(bell, "h-bell")), control = control, membersAdd = membersAdd, members = members)

    private fun member(phase: CampPhase = CampPhase.LISTENING, away: StepOut? = null, state: Message.CampState = state()) =
        CampView(phase, "camp-1", "f-kit", "kit", state, away = away)

    private fun host(state: Message.CampState = state(), away: StepOut? = null, ownQueue: Boolean = true) =
        CampView(CampPhase.HOSTING, "camp-1", null, "Wren", state, away = away, ownQueue = ownQueue)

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

    @Test
    fun thePlayerShowsTheCampWhileThisPhoneHostsJoinsListensOrPausedAndRejoinOnItsOwnMusic() {
        assertTrue(campPlayer(host()))
        assertTrue(campPlayer(host(away = StepOut.PAUSED)))
        assertTrue(campPlayer(member()))
        assertTrue(campPlayer(member(CampPhase.JOINING)))
        assertTrue(campPlayer(member(CampPhase.STEPPED_OUT, StepOut.PAUSED)))
        assertFalse(campPlayer(member(CampPhase.STEPPED_OUT, StepOut.OWN)))
        assertFalse(campPlayer(host(away = StepOut.OWN, ownQueue = false)))
        for (phase in listOf(CampPhase.NONE, CampPhase.INVITED, CampPhase.LEFT, CampPhase.ENDED)) assertFalse(campPlayer(CampView(phase)))
        assertTrue(campRejoin(member(CampPhase.STEPPED_OUT, StepOut.OWN)))
        assertTrue(campRejoin(host(away = StepOut.OWN, ownQueue = false)))
        assertFalse(campRejoin(member(CampPhase.STEPPED_OUT, StepOut.PAUSED)))
        assertFalse(campRejoin(CampView(CampPhase.LEFT)))
    }

    @Test
    fun aMembersCampSongIsMissingTillItHasACopyOrTheSongArrived() {
        val arrived = mutableSetOf<String>()
        val files = object : CampFiles {
            override suspend fun send(song: SongRef, friendIds: List<String>, campId: String): Boolean = false

            override suspend fun cardAgain(song: SongRef, friendId: String, campId: String): Boolean = false

            override fun uploading(hash: String): Boolean = false

            override fun room(size: Long): Boolean = true

            override fun fetch(file: SongFile, how: CampFetch, keep: suspend () -> Unit) {}

            override fun playable(hash: String): SongRef? = SongRef("$SONG_FILE_SCHEME://$hash").takeIf { hash in arrived }

            override fun ready(hash: String, fromMs: Long, lengthMs: Long): Boolean = true

            override fun played(hash: String) {}

            override fun ended() {}
        }
        assertTrue(campMissing(member(), "h-lantern", files))
        assertFalse(campMissing(member().copy(copies = mapOf("h-lantern" to SongRef("Music/Paper Lantern.mp3"))), "h-lantern", files))
        assertFalse(campMissing(host(), "h-lantern", files))
        assertFalse(campMissing(member(), null, files))
        arrived += "h-lantern"
        assertFalse(campMissing(member(), "h-lantern", files))
    }

    @Test
    fun aTappedSongsPicksAndWhyAddCannotTakeThemAtOnce() {
        assertEquals(listOf(CampPick.ADD, CampPick.NOW), campPicks(host(), null))
        assertEquals(listOf(CampPick.ADD, CampPick.NOW, CampPick.JUST_ME), campPicks(host(ownQueue = false), null))
        assertEquals(listOf(CampPick.JUST_ME), campPicks(member(), null))
        assertEquals(listOf(CampPick.ADD, CampPick.JUST_ME), campPicks(member(state = state(membersAdd = true)), null))
        assertEquals(listOf(CampPick.ADD, CampPick.JUST_ME), campPicks(member(state = state(control = CampControl.EVERYONE)), null))
        val older = me.copy(friends = listOf(friend("kit", level = Messages.FILE_LEVEL)))
        assertNull(campAddLimit(1, member(), older))
        assertNull(campAddLimit(10, member(), me))
        assertEquals(CampAddLimit.TOO_MANY, campAddLimit(11, member(), me))
        assertEquals(CampAddLimit.TOO_MANY, campAddLimit(11, member(), older))
        assertEquals(CampAddLimit.ONE_AT_A_TIME, campAddLimit(2, member(), older))
        assertNull(campAddLimit(2, member(), me.copy(friends = emptyList())), "Kit left Wren's friends")
        assertNull(campAddLimit(2, member(), null), "the Huddle not read yet")
        assertNull(campAddLimit(2, host(), older), "Wren hosts")
        val picked = List(3) { SongRef("/music/Picked $it.mp3") }
        assertEquals(picked, campPickSongs(CampPicked(picked, 0, pickedSource("3 songs"))))
        assertEquals(listOf(picked[1]), campPickSongs(CampPicked(picked, 1, QueueSource(SourceKind.SONGS, "songs", ""))))
    }

    @Test
    fun theHeaderSaysWhoCanChangeSongsAMemberTheHostLetsControlAmongThem() {
        val kit = CampMember("kit", CampMemberState.LISTENING, "s-kit", controls = true)
        val moss = CampMember("moss", CampMemberState.LISTENING, "s-moss")
        assertEquals(Res.string.camp_control_you, campControlWords(host(state(members = listOf(moss))), "s-wren"))
        assertEquals(Res.string.camp_control_you_others, campControlWords(host(state(members = listOf(kit, moss))), "s-wren"))
        val led = CampView(CampPhase.LISTENING, "camp-1", "f-wren", "Wren", state(members = listOf(kit, moss)))
        assertEquals(Res.string.camp_control_you_others, campControlWords(led, "s-kit"))
        assertEquals(Res.string.camp_control_host_others, campControlWords(led, "s-moss"))
        assertEquals(Res.string.camp_control_host, campControlWords(led.copy(state = state(members = listOf(moss))), "s-moss"))
        assertEquals(Res.string.camp_control_all, campControlWords(led.copy(state = state(members = listOf(kit, moss), control = CampControl.EVERYONE)), "s-moss"))
    }

    @Test
    fun aMemberIsAskedOncePerJoinToKeepTheSongsAndSuggestsWhenItMayNotAdd() {
        assertTrue(campKeepAsk(member()))
        assertTrue(campKeepAsk(member(CampPhase.JOINING)))
        assertTrue(campKeepAsk(member(CampPhase.STEPPED_OUT, StepOut.PAUSED)))
        assertFalse(campKeepAsk(member().copy(keep = false)), "answered")
        assertFalse(campKeepAsk(member(CampPhase.JOINING).copy(state = null)), "no state yet")
        assertFalse(campKeepAsk(member(state = state().copy(membersKeep = false))))
        assertFalse(campKeepAsk(member(state = state().copy(autoSend = false))))
        assertFalse(campKeepAsk(host()))
        assertTrue(campSuggests(member(), "s-wren", social = true))
        assertFalse(campSuggests(member(), "s-wren", social = false), "a host before 4.5")
        assertFalse(campSuggests(member(state = state(membersAdd = true)), "s-wren", social = true))
        assertFalse(campSuggests(host(), "s-wren", social = true))
    }

    @Test
    fun startInviteAndLeaveListTheFriendsWhoCanJoinAndTheHeirsWhoAreFriends() {
        assertEquals(listOf(friend("kit"), friend("auk", rename = "Auk B")) to listOf(friend("rook", level = 1)), campFriends(me))
        val many = HuddleState(friends = (1..12).map { friend("f$it") })
        assertEquals((1..9).map { "f-f$it" }.toSet(), campInvited(campFriends(many).first, null))
        assertEquals(setOf("f-auk"), campInvited(campFriends(me).first, "f-auk"))
        assertEquals(setOf("f-kit", "f-auk"), campInvited(campFriends(me).first, "f-rook"))
        val juniper = friend("juniper")
        val huddle = me.copy(friends = me.friends + juniper)
        val members = listOf(CampMember("kit", CampMemberState.LISTENING, "s-kit"))
        assertEquals(listOf(juniper) to listOf(friend("auk", rename = "Auk B")), campInvitable(host(state(members = members)).copy(invitedFriends = setOf("f-kit", "f-auk")), huddle))
        val asked = member(state = state(members = listOf(CampMember("moss", CampMemberState.LISTENING, "s-moss")))).copy(brought = setOf("s-auk"))
        assertEquals(listOf(juniper) to listOf(friend("auk", rename = "Auk B")), campInvitable(asked, huddle.copy(friends = huddle.friends + friend("moss"))))
        val heirs = listOf(CampMember("moss", CampMemberState.LISTENING, "s-moss"), CampMember("auk", CampMemberState.LISTENING, "s-auk"), CampMember("kit", CampMemberState.STEPPED_OUT, "s-kit"))
        assertEquals(listOf(friend("auk", rename = "Auk B"), friend("kit")), campHeirs(host(state(members = heirs)), me))
    }

    @Test
    fun aOneSongAddIsDedicatedToAnyoneButYouTheHostFirstEachByTheFaceThisPhoneKnows() {
        val members = listOf(CampMember("Auk", CampMemberState.LISTENING, "s-auk"), CampMember("Wren", CampMemberState.LISTENING, "s-wren"), CampMember("moss", CampMemberState.STEPPED_OUT, "s-moss"), CampMember("Pip", CampMemberState.LISTENING))
        val onMember = campDedicatees(member(state = state(members = members)), me)
        assertEquals(listOf("s-kit", "s-auk", "s-moss"), onMember.keys.toList())
        assertEquals(listOf("kit", "Auk B", "moss"), onMember.values.map { it.name })
        assertEquals(listOf("s-auk", "s-moss"), campDedicatees(host(state(members = members)), me).keys.toList(), "the host is you")
        val mine = state(members = members).let { it.copy(next = it.next + CampSong(lantern, "h-lantern-2", "s-wren", dedication = CampDedication("s-auk"))) }
        assertEquals(emptyMap(), campDedicatees(member(state = mine), me))
        assertEquals("Auk B", campReactor(member(state = state(members = members)), me, "s-auk")?.name)
        assertNull(campReactor(member(state = state(members = members)), me, "s-gone"))
    }

    @Test
    fun aCampSongWithNoOwnCopySaysWhyEachCaseItsOwn() {
        val arriving = SongRef("$SONG_FILE_SCHEME://file-1")
        val file = SongFile("h-lantern", "mp3", "file-1", "huddle.example", 4_000_000, parts = 1, expiresAt = 9_999, key = "key", token = "token")
        fun entry(stage: FileStage, temporary: Boolean = false) = mapOf("file-1" to IncomingFile("file-1", null, lantern, file, stage, temporary = temporary))
        assertEquals(CampWait.FAILED, campWaitWords(arriving, entry(FileStage.FAILED), emptyMap(), member()))
        assertEquals(CampWait.EXPIRED, campWaitWords(arriving, entry(FileStage.EXPIRED), emptyMap(), member()))
        assertEquals(CampWait.NO_ROOM, campWaitWords(arriving, entry(FileStage.NO_ROOM), emptyMap(), member()))
        assertEquals(CampWait.DOWNLOAD, campWaitWords(arriving, entry(FileStage.RECEIVING), emptyMap(), member()))
        assertEquals(CampWait.SAVE_ASK, campWaitWords(arriving, entry(FileStage.SAVED, temporary = true), emptyMap(), member()))
        assertEquals(CampWait.TEMP_HOST, campWaitWords(arriving, entry(FileStage.SAVED, temporary = true), emptyMap(), member(state = state().copy(membersKeep = false))))
        assertEquals(CampWait.NO_ROOM, campWaitWords(arriving, emptyMap(), mapOf("file-1" to "h-lantern"), member()), "it only streams")
        assertEquals(CampWait.DOWNLOAD, campWaitWords(arriving, emptyMap(), mapOf("file-2" to "h-bell"), member()))
    }

    @Test
    fun withNothingLoadedTheCampsSongSaysWhyItIsNotHereAndNothingWhileJoining() {
        val file = SongFile("h-lantern", "mp3", "file-1", "huddle.example", 4_000_000, parts = 1, expiresAt = 9_999, key = "key", token = "token")
        fun entry(stage: FileStage, from: String? = null) = mapOf("file-1" to IncomingFile("file-1", from, lantern, file, stage))
        val sends = member(state = state().copy(autoSend = true))
        val none = member(state = state().copy(autoSend = false))
        fun why(view: CampView, incoming: Map<String, IncomingFile> = emptyMap(), streaming: Map<String, String> = emptyMap(), hash: String? = "h-lantern") = campNoSong(view, hash, incoming, streaming)
        assertEquals(CampWait.DOWNLOAD, why(sends))
        assertEquals(CampWait.NOT_SENDING, why(none))
        for (view in listOf(sends, none)) {
            val who = "sends: ${view.state?.autoSend}"
            assertEquals(CampWait.DOWNLOAD, why(view, entry(FileStage.RECEIVING)), who)
            assertEquals(CampWait.DOWNLOAD, why(view, streaming = mapOf("file-2" to "h-lantern")), who)
            assertEquals(CampWait.FAILED, why(view, entry(FileStage.FAILED)), who)
            assertEquals(CampWait.EXPIRED, why(view, entry(FileStage.EXPIRED)), who)
            assertEquals(CampWait.NO_ROOM, why(view, entry(FileStage.NO_ROOM)), who)
            // The state can be here before the server's clock is: joining still.
            for (incoming in listOf(emptyMap(), entry(FileStage.RECEIVING), entry(FileStage.EXPIRED))) assertNull(why(view.copy(phase = CampPhase.JOINING), incoming), who)
        }
        assertEquals(CampWait.NOT_SENDING, why(none, entry(FileStage.EXPIRED, from = "f-rook")), "a friend's old card")
        // A friend's card on the server till a tap on it brings nothing by itself, nor did it fail.
        for (stage in listOf(FileStage.HELD, FileStage.OTHER_COPY)) {
            assertEquals(CampWait.NOT_SENDING, why(none, entry(stage, from = "f-rook")), "$stage")
            assertEquals(CampWait.DOWNLOAD, why(sends, entry(stage, from = "f-rook")), "$stage, the host's own to come")
            assertNull(campGetting(none.copy(filling = true), lantern, "h-lantern", entry(stage, from = "f-rook"), emptyMap()), "$stage")
        }
        assertEquals(CampWait.NOT_HERE, why(host()))
        assertEquals(CampWait.EXPIRED, why(host(), entry(FileStage.EXPIRED)))
        assertNull(why(sends, hash = null), "no song left")
        assertEquals(CampWait.NOT_SENDING, why(none, hash = null))
    }

    @Test
    fun aCampQueuesRowSaysWhoAddedItsSongYouAFriendByTheNameYouCallThemElseTheNameTheyGoByAHeartOnlyBesideSomeoneElsesAddKnown() {
        val members = listOf(CampMember("Quill", CampMemberState.LISTENING, "s-quill"), CampMember("moss", CampMemberState.STEPPED_OUT, "s-moss"))
        val view = member(state = state(members = members))
        val you = me.copy(friends = me.friends + friend("quill", rename = "Quillon"))
        fun row(by: String?, favourite: Boolean = true) = campQueueRow(CampSong(bell, "h-bell", by, favourite), view, you, now = false, local = null)
        // Your own add's heart is the row's own big one, live: no second one from when you added it.
        assertEquals(CampQueueRow(bell, null, now = false, local = null, you = true), row("s-wren"))
        assertEquals(CampQueueRow(bell, "kit", now = false, local = null, favourite = true), row("s-kit"), "the host, your friend")
        assertEquals("Quillon", row("s-quill").by, "a friend you renamed")
        assertEquals("moss", row("s-moss").by, "a member who is not your friend, by the name they gave, or its stand-in")
        assertTrue(row("s-moss").favourite)
        assertEquals(CampQueueRow(bell, null, now = false, local = null), row("s-gone"), "one who left and is not your friend")
        assertEquals(CampQueueRow(bell, null, now = false, local = null), row(null), "a 4.2 host's state")
        assertFalse(row("s-kit", favourite = false).favourite)
        // The host's own queue's rows: the song in it, playing now.
        val item = QueueItem(7, SongRef("/storage/emulated/0/Music/Brass Bell.mp3"))
        assertEquals(CampQueueRow(bell, null, now = true, local = null, item = item, you = true), campQueueRow(CampSong(bell, "", "s-wren"), host(), me, now = true, local = null, item))
    }

    @Test
    fun aCampQueuesRowSaysWhoItsSongIsForYouOrAFriendByTheNameYouCallThemNoneForOneThisPhoneDoesNotKnow() {
        val members = listOf(CampMember("Auk", CampMemberState.LISTENING, "s-auk"), CampMember("Wren", CampMemberState.LISTENING, "s-wren"), CampMember("moss", CampMemberState.LISTENING, "s-moss"))
        val view = member(state = state(members = members))
        fun to(self: String?) = campQueueRow(CampSong(bell, "h-bell", "s-kit", dedication = self?.let { CampDedication(it, "this solo is yours 🎸") }), view, me, now = false, local = null).to
        assertEquals("Auk B", to("s-auk")?.name)
        assertEquals("moss", to("s-moss")?.name)
        assertTrue(to("s-wren")!!.you)
        assertEquals("kit", to("s-kit")?.name, "the host")
        assertNull(to("s-gone"), "one who left")
        assertNull(to(null))
    }
}
