package app.lyrify.ui

import app.lyrify.R
import app.lyrify.huddle.CampControl
import app.lyrify.huddle.CampMember
import app.lyrify.huddle.CampMemberState
import app.lyrify.huddle.CampPhase
import app.lyrify.huddle.CampSong
import app.lyrify.huddle.CampView
import app.lyrify.huddle.CardSong
import app.lyrify.huddle.FileSeal
import app.lyrify.huddle.FileStage
import app.lyrify.huddle.Friend
import app.lyrify.huddle.HuddleState
import app.lyrify.huddle.IncomingFile
import app.lyrify.huddle.Message
import app.lyrify.huddle.Messages
import app.lyrify.huddle.NowState
import app.lyrify.huddle.SongFile
import app.lyrify.huddle.SongFiles
import app.lyrify.huddle.StepOut
import app.lyrify.huddle.Timeline
import app.lyrify.library.SongRef
import org.jetbrains.compose.resources.StringResource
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
    private val shared = sharedResources<StringResource>("getAllStringResources")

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
        // Another friend's card of the same song, left on the server or coming too, says nothing of the Camp's own file.
        for (stage in listOf(FileStage.HELD, FileStage.WAITING, FileStage.RECEIVING)) {
            val card = mapOf("file-0" to IncomingFile("file-0", "f-rook", lantern, file.copy(fileId = "file-0"), stage))
            assertNull("the Camp's own failed, a friend's is $stage", campGetting(filling, lantern, "h-lantern", card + entry(FileStage.FAILED), emptyMap()))
            assertEquals("the Camp's own comes, a friend's is $stage", CampGetting(lantern, "kit", 0.5f), campGetting(filling, lantern, "h-lantern", card + entry(FileStage.RECEIVING, got = 31), emptyMap()))
        }
        val old = mapOf("file-0" to IncomingFile("file-0", "f-rook", lantern, file.copy(fileId = "file-0"), FileStage.EXPIRED))
        assertEquals("their old card gone, the Camp's own still asked for", CampGetting(lantern, "kit", null), campGetting(filling, lantern, "h-lantern", old, emptyMap()))
        assertNull("in step, nothing to say", campGetting(member(), lantern, "h-lantern", entry(FileStage.RECEIVING, got = 31), emptyMap()))
        // The pill: Getting while it comes, else the member's own music.
        assertEquals(CampSync.Getting, campSync(filling, me, missing = false, getting = true))
        assertEquals(CampSync.Filling, campSync(filling, me, missing = true))
        val strings = File("../shared-ui/src/commonMain/composeResources/values/strings_huddle.xml").readText()
        assertTrue(">Getting %1\$s from %2\$s<" in strings)
        assertFalse("no more Filling in", "Filling in" in strings)
    }

    @Test
    fun `reactions float up from the song's details over the cover in a Camp only, their words in strings_huddle`() {
        val player = File("../shared-ui/src/commonMain/kotlin/app/lyrify/ui/PlayerScreen.kt").readText()
        assertTrue(player.contains("if (inCamp) CampReactions("))
        val strings = File("../shared-ui/src/commonMain/composeResources/values/strings_huddle.xml").readText()
        for (words in listOf(">React<", ">Close reactions<", ">Love<", ">Fire<", ">Laugh<", ">Wow<", ">Clap<", ">Rock on<", ">Pig face<", ">Pig<", ">Angry<", ">Guitar<", ">Dance<", ">Cry<", ">Tear<", ">Drum<", ">Mind blown<", ">Heart hands<", ">Sleepy<", ">Cool<", ">More reactions<", ">Fewer reactions<")) {
            assertTrue(words, words in strings)
        }
    }

    @Test
    fun `the part's A and B handles go with the seek bar their stems reach into`() {
        // Grok's review of rp1, round 3: the handles were a line of the details over the bar, so with three rows open and
        // them clear of the picker their stems stood in the bar's empty place.
        val player = File("../shared-ui/src/commonMain/kotlin/app/lyrify/ui/PlayerScreen.kt").readText()
        // Not in a Camp, whose songs never move to or loop a part (sense audit M-7).
        assertTrue(Regex("""seek = \{\s*if \(!inCamp\) PartHandles\(ui, extras\.extras\)\s*ProgressBar\(""").containsMatchIn(player))
        // Nor its band on the bar, nor the speed and part chips (sense fix round 1, F3 and F4).
        assertTrue(player.contains("marks = { BarMarks(ui, inCamp); ChapterTicks(ui) }"))
        assertTrue(player.contains("PlayerChips(ui, extras, inCamp)"))
        val chips = File("../shared-ui/src/commonMain/kotlin/app/lyrify/ui/PlayerChips.kt").readText().substringAfter("fun BarMarks(")
        assertTrue(chips.contains("state.part?.takeIf { partShown(it, path) && !camp && duration > 0 }"))
        assertEquals(1, Regex("""PartHandles\(ui, extras\.extras\)""").findAll(player).count())
    }

    @Test
    fun `each of the eighteen reactions has its words and its own Noto art, 128 px, animated but the pig face, all under 2_2 MB`() {
        assertEquals(18, Messages.CAMP_REACTIONS.size)
        assertEquals(Messages.CAMP_REACTIONS.size, REACTION_WORDS.size)
        assertEquals(Messages.CAMP_REACTIONS.size, REACTION_WORDS.distinct().size)
        assertEquals(Messages.CAMP_REACTIONS.size, REACTION_ART.distinct().size)
        // Each emoji's own art in Messages.CAMP_REACTIONS' order, on both phones: the iPhone reads the same files by name.
        val artOf = mapOf(
            "❤️" to "love", "🔥" to "fire", "😂" to "laugh", "😮" to "wow", "👏" to "clap", "🤘" to "rock",
            "🐷" to "pig_face", "🐖" to "pig", "😡" to "angry", "🎸" to "guitar", "💃" to "dance", "😭" to "cry",
            "😢" to "tear", "🥁" to "drum", "🤯" to "mindblown", "🫶" to "hearthands", "😴" to "sleepy", "😎" to "cool",
        )
        assertEquals(Messages.CAMP_REACTIONS.toSet(), artOf.keys)
        val names = Messages.CAMP_REACTIONS.map { artOf.getValue(it) }
        assertEquals(names.map { if (it == "pig_face") app.lyrify.sharedui.R.drawable.reaction_pig_face else app.lyrify.sharedui.R.raw::class.java.getField("reaction_$it").getInt(null) }, REACTION_ART)
        val iosArt = File("../shared-ui/src/iosMain/kotlin/app/lyrify/ui/PlatformUi.ios.kt").readText().substringAfter("private val reactionPictures = listOf(").substringBefore(")")
        assertEquals(names.map { "reaction_$it" }, Regex("\"(reaction_\\w+)\\.(?:webp|png)\"").findAll(iosArt).map { it.groupValues[1] }.toList())
        // The pig face, which Noto does not animate: its still Noto image, a PNG of 128 px, bounced by the app.
        val pigFace = File("../shared-ui/src/androidMain/res/drawable-nodpi/reaction_pig_face.png")
        val png = pigFace.readBytes()
        assertEquals(listOf(0x89, 0x50, 0x4E, 0x47), png.take(4).map { it.toInt() and 0xFF })
        assertEquals(128, java.nio.ByteBuffer.wrap(png, 16, 4).int)
        assertEquals(128, java.nio.ByteBuffer.wrap(png, 20, 4).int)
        // res/raw holds the seventeen others and nothing else; each a WebP with an animation (VP8X with its animation flag,
        // ANIM and its frames), on a canvas of 128 px: sharp at 32 dp on the densest screens.
        val art = File("../shared-ui/src/androidMain/res/raw").listFiles().orEmpty().sortedBy { it.name }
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
    fun `each of the six hearts has its TalkBack words and no Noto art, so it shows as the phone's emoji, and never takes the first row (4_5)`() {
        assertEquals(6, Messages.CAMP_HEARTS.size)
        assertEquals(Messages.CAMP_HEARTS.size, HEART_WORDS.distinct().size)
        assertTrue(HEART_WORDS.none { it in REACTION_WORDS })
        assertTrue(Messages.CAMP_HEARTS.none { it in Messages.CAMP_REACTIONS })
        val strings = File("../shared-ui/src/commonMain/composeResources/values/strings_huddle.xml").readText()
        for (words in listOf(">Heart eyes<", ">Smiling with hearts<", ">Purple heart<", ">Black heart<", ">Broken heart<", ">Holding back tears<")) {
            assertTrue(words, words in strings)
        }
        // The hearts stay in their own row (the owner's mockup): sent most, the first row is still of the eighteen.
        assertEquals(Messages.CAMP_REACTIONS.chunked(6), campReactionRows(Messages.CAMP_HEARTS.associateWith { 9 }))
    }

    @Test
    fun `a phrase reads its own words, and a swear line its clean twin for a reader with Clean words on (4_5, design 2_2)`() {
        val lines = listOf("riff" to shared.getValue("camp_cue_riff"), "solo" to shared.getValue("camp_cue_solo"), "up" to shared.getValue("camp_cue_up"), "wait" to shared.getValue("camp_cue_wait"), "again" to shared.getValue("camp_cue_again"), "who" to shared.getValue("camp_cue_who"))
        val loud = listOf("shit" to shared.getValue("camp_cue_shit"), "fuck" to shared.getValue("camp_cue_fuck"), "fyeah" to shared.getValue("camp_cue_fyeah"), "holy" to shared.getValue("camp_cue_holy"), "damn" to shared.getValue("camp_cue_damn"))
        val clean = listOf("whoa" to shared.getValue("camp_cue_whoa"), "hellyeah" to shared.getValue("camp_cue_hellyeah"), "noway" to shared.getValue("camp_cue_noway"))
        val all = lines + loud + clean + ("skip" to shared.getValue("camp_cue_skip"))
        assertTrue(all.all { (code, _) -> code in Messages.CAMP_CUES })
        all.forEach { (code, words) -> assertEquals(code, words, cueWords(code, clean = false)) }
        (lines + clean + ("skip" to shared.getValue("camp_cue_skip"))).forEach { (code, words) -> assertEquals(code, words, cueWords(code, clean = true)) }
        // The owner's mockup's CLEANMAP.
        assertEquals(
            listOf(shared.getValue("camp_cue_whoa"), shared.getValue("camp_cue_hellyeah"), shared.getValue("camp_cue_hellyeah"), shared.getValue("camp_cue_noway"), shared.getValue("camp_cue_whoa")),
            loud.map { (code, _) -> cueWords(code, clean = true) },
        )
        assertNull(cueWords("zap", clean = false))
        assertNull(cueWords("zap", clean = true))
        val strings = File("../shared-ui/src/commonMain/composeResources/values/strings_huddle.xml").readText()
        for (words in listOf(
            ">This riff! 🎸<", ">Solo time 🔥<", ">Turn it up 🔊<", ">Wait for it…<", ">Play it again<", ">Who's this?<",
            ">Shiiiit 🤯<", ">Fuuuuck 🔥<", ">Fuck yeah 🤘<", ">Holy shit 😱<", ">Damn! 🔥<", ">Whoa 🤯<", ">Hell yeah 🤘<", ">No way 😱<", ">Skip?<",
            ">Celebrate<", ">Just you<", ">Clean words<", ">Swaps the swear lines for Whoa 🤯, Hell yeah 🤘 and No way 😱<",
        )) {
            assertTrue(words, words in strings)
        }
    }

    @Test
    fun `the header's pill and the Members sheet ask campMissing about the Camp's song playing now`() {
        // campMissing's cases are CampStateTest's (U2d0b-2): its two readers pass the song playing and the app's Camp files.
        val screen = File("../shared-ui/src/commonMain/kotlin/app/lyrify/ui/CampScreen.kt").readText()
        assertTrue(screen.contains("val playing = place?.hash\n    val missing = campMissing(view, playing, camp.files)"))
        assertTrue(screen.contains("sync = campSync(view, huddle, missing,"))
        val sheets = File("../shared-ui/src/commonMain/kotlin/app/lyrify/ui/CampSheets.kt").readText()
        assertTrue(sheets.contains("val playing = view.state?.let { state -> campPlace(state, camp.serverNow() ?: now)?.hash }"))
        // Your own row says nothing of the song while joining, nor of one that never comes.
        assertTrue(sheets.contains("getting = campMissing(view, playing, camp.files).takeIf { view.phase != CampPhase.JOINING && (!it || campComes(view, playing, incoming, streaming)) },"))
    }

    @Test
    fun `for a song tapped in a Camp the host adds it, plays it now in the Camp or just for itself, a member adds it when let and else plays it just for themselves`() {
        assertEquals(listOf(CampPick.ADD, CampPick.NOW), campPicks(host(), null))
        assertEquals(listOf(CampPick.ADD, CampPick.NOW, CampPick.JUST_ME), campPicks(host(ownQueue = false), null))
        // A Timeline host's Play it now goes to the Camp (tl3), its false said as an add that could not be.
        val sheets = File("../shared-ui/src/commonMain/kotlin/app/lyrify/ui/CampSheets.kt").readText().replace(Regex("\\s+"), " ")
        assertTrue(
            sheets.contains(
                "if (camp.playNow(refs)) { nav.show(FullScreen.Player) gone?.ahead?.invoke(taken) gone?.note?.let { toasts.show(Toast(it, glyph(Glyph.INFO))) } } " +
                    "else { toasts.show(Toast(campAddedWords(false, refs.size, title), glyph(Glyph.LOCAL_FIRE_DEPARTMENT))) }",
            ),
        )
        assertEquals(listOf(CampPick.JUST_ME), campPicks(member(), null))
        assertEquals(listOf(CampPick.ADD, CampPick.JUST_ME), campPicks(member(state = state(membersAdd = true)), null))
        assertEquals(listOf(CampPick.ADD, CampPick.JUST_ME), campPicks(member(state = state(control = CampControl.EVERYONE)), null))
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
        val words = File("../shared-ui/src/commonMain/composeResources/values/strings_huddle.xml").readText().substringAfter("name=\"camp_sync_streaming\">").substringBefore("</string>")
        // Short enough to stay whole beside one face at 360 dp and font 1.5, as "Getting Kit's copy" does (renders).
        assertEquals("Not saved, no room", words)
        val streamed = SongRef("${SongFiles.SCHEME}://file-1")
        assertEquals(CampWait.NO_ROOM, campWaitWords(streamed, emptyMap(), mapOf("file-1" to "h-lantern"), member()))
        assertEquals("a song file still arriving waits", CampWait.DOWNLOAD, campWaitWords(streamed, emptyMap(), mapOf("file-2" to "h-bell"), member()))
        // The heart and More (CampRow) and the cover's double tap all say it with the same words.
        for ((file, start) in listOf("../shared-ui/src/commonMain/kotlin/app/lyrify/ui/CampScreen.kt" to "fun CampRow(", "../shared-ui/src/commonMain/kotlin/app/lyrify/ui/PlayerCover.kt" to "fun CoverFace(")) {
            val body = File(file).readText().substringAfter(start).substringBefore("\n}\n")
            assertTrue(file, Regex("campWaitWords\\((ui\\.item\\.)?song, incoming, streaming, ").containsMatchIn(body))
        }
        // With nothing loaded, the heart and More ask what the Camp's bar asks.
        for (start in listOf("fun CampRow(", "fun CampBars(")) {
            assertTrue(start, "campNoSong(view, " in File("../shared-ui/src/commonMain/kotlin/app/lyrify/ui/CampScreen.kt").readText().substringAfter(start).substringBefore("\n}\n"))
        }
    }

    @Test
    fun `a Camp song this phone will not keep says why in plain words, each case its own`() {
        // fx12 (the lead): one long sentence for every case was cut in the one-line toast; each case says its own reason.
        val arriving = SongRef("${SongFiles.SCHEME}://file-1")
        val file = SongFile("h-lantern", "mp3", "file-1", "huddle.example", 4_000_000, parts = 1, expiresAt = 9_999, key = "key", token = "token")
        fun stage(stage: FileStage) = campWaitWords(arriving, mapOf("file-1" to IncomingFile("file-1", null, lantern, file, stage)), emptyMap(), member())
        assertEquals(CampWait.NO_ROOM, stage(FileStage.NO_ROOM))
        // Huddle's own words for a song file that could not be received or expired.
        assertEquals(CampWait.FAILED, stage(FileStage.FAILED))
        assertEquals(CampWait.EXPIRED, stage(FileStage.EXPIRED))
        assertEquals(CampWait.DOWNLOAD, stage(FileStage.RECEIVING))
        val strings = File("../shared-ui/src/commonMain/composeResources/values/strings_huddle.xml").readText()
        fun words(name: String) = strings.substringAfter("name=\"$name\">").substringBefore("</string>")
        assertEquals("No room on your phone", words("camp_not_saved_room"))
        assertEquals("Couldn't receive this song", words("huddle_file_failed"))
        assertEquals("This song expired", words("huddle_file_expired"))
        assertEquals("Available once downloaded", words("camp_wait_download"))
        // The download icon only while it downloads; the reasons it is not saved get the info icon, the heart's and the cover's alike.
        val row = File("../shared-ui/src/commonMain/kotlin/app/lyrify/ui/CampScreen.kt").readText().substringAfter("fun CampRow(").substringBefore("\n}\n")
        assertTrue(row.contains("Toast(wait, if (reason == CampWait.DOWNLOAD) glyph(Glyph.DOWNLOAD) else glyph(Glyph.INFO))"))
        val cover = File("../shared-ui/src/commonMain/kotlin/app/lyrify/ui/PlayerCover.kt").readText().substringAfter("fun CoverFace(").substringBefore("\n}\n")
        assertTrue(cover.contains("FavouriteTarget.Unavailable(wait, if (reason == CampWait.DOWNLOAD) glyph(Glyph.DOWNLOAD) else glyph(Glyph.INFO), "))
    }

    /** Sense audit M-11: only a friend on 4.4 sees or joins an open Camp (ss1), as camp_invite_none says. */
    @Test
    fun `Who can join's lines name KJB 4_4, the KJB a friend needs to see and join Wren's Camp`() {
        val strings = File("../shared-ui/src/commonMain/composeResources/values/strings_huddle.xml").readText()
        fun words(name: String) = strings.substringAfter("name=\"$name\">").substringBefore("</string>")
        assertEquals("Friends with KJB 4.4 or newer see your Camp in KJB and ask to join. You let them in.", words("camp_join_ask_text"))
        assertEquals("Friends with KJB 4.4 or newer see your Camp in KJB and join right away, up to 10 people.", words("camp_join_free_text"))
    }

    @Test
    fun `the host's Friends can keep the songs is kept for the next Camp, as its other start choices are`() {
        // fx14: stored at the start and at each change in Camp settings.
        val sheets = File("../shared-ui/src/commonMain/kotlin/app/lyrify/ui/CampSheets.kt").readText()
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
        val strings = File("../shared-ui/src/commonMain/composeResources/values/strings_huddle.xml").readText()
        assertEquals("Temporary copy", strings.substringAfter("name=\"camp_sync_temporary\">").substringBefore("</string>"))
        for (stage in listOf(FileStage.WAITING, FileStage.RECEIVING, FileStage.SAVED)) {
            assertEquals(CampWait.SAVE_ASK, campWaitWords(playing, entry(stage), emptyMap(), temporary))
            assertEquals(CampWait.TEMP_HOST, campWaitWords(playing, entry(stage), emptyMap(), temporary.copy(state = state().copy(membersKeep = false))))
        }
        assertNull("a temporary copy landed is not this phone's song", campOwnSong(playing, entry(FileStage.SAVED)))
        assertEquals(CampWait.FAILED, campWaitWords(playing, entry(FileStage.FAILED), emptyMap(), temporary))
        // Saved meanwhile (Save): it waits for the download as any Camp song (fx5).
        assertEquals(CampWait.DOWNLOAD, campWaitWords(playing, entry(FileStage.RECEIVING, temporary = false), emptyMap(), temporary))
        assertEquals("a full disk is still no room", CampWait.NO_ROOM, campWaitWords(playing, emptyMap(), mapOf("file-1" to "h-lantern"), member()))
        // The heart, More and the cover's double tap offer Save for it (CampSaveAsk).
        val row = File("../shared-ui/src/commonMain/kotlin/app/lyrify/ui/CampScreen.kt").readText().substringAfter("fun CampRow(").substringBefore("\n}\n")
        // Your own Listen first copy playing in a Camp: the heart and More open Keep this song? too.
        assertEquals(2, Regex("reason == CampWait.SAVE_ASK \\|\\| reason == CampWait.KEEP_ASK").findAll(row).count())
        val cover = File("../shared-ui/src/commonMain/kotlin/app/lyrify/ui/PlayerCover.kt").readText().substringAfter("fun CoverFace(").substringBefore("\n}\n")
        assertTrue(cover.contains("ask = { saving = true }.takeIf { reason == CampWait.SAVE_ASK || reason == CampWait.KEEP_ASK }"))
        // A friend's Listen first copy is no song here till Keep, and asks Keep this song? in Save's place.
        val listen = mapOf("file-1" to IncomingFile("file-1", "f-kit", lantern, file, FileStage.SAVED, saved = "/data/listen/file-1.mp3", listen = true))
        assertNull(campOwnSong(playing, listen))
        assertEquals(CampWait.KEEP_ASK, campWaitWords(playing, listen, emptyMap(), member()))
        for (stage in listOf(FileStage.WAITING, FileStage.RECEIVING)) {
            assertEquals("still coming: nothing to keep yet", CampWait.DOWNLOAD, campWaitWords(playing, mapOf("file-1" to listen.getValue("file-1").copy(stage = stage, saved = null)), emptyMap(), member()))
        }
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
        val title = File("../shared-ui/src/commonMain/kotlin/app/lyrify/ui/PlayerCover.kt").readText().substringAfter("fun TitleAndLinks(").substringBefore("\n}\n")
        assertFalse(title.contains("Glyph."))
        assertFalse(title.contains("R.drawable."))
        // fx5 (items 1 and 14): the pill, the cover's faces and the Now bar's face.
        val everywhere = File("../shared-ui/src/commonMain/kotlin/app/lyrify/ui/HuddleEverywhere.kt").readText()
        assertEquals(3, Regex("friendsOn\\(state, now, title, artist, campMemberIds\\(rememberCampView\\(\\), state\\)\\)").findAll(everywhere).count())
    }

    @Test
    fun `a member's Leave on the Camp's row outlives the row, so the host hears it`() {
        // Grok review of fx5: camp.leave() makes this phone LEFT before it posts LEAVE, which takes the row away; a launch on
        // the row's own scope was cancelled with it and the host never heard. The activity's scope, as Camp settings' Leave.
        val row = File("../shared-ui/src/commonMain/kotlin/app/lyrify/ui/CampScreen.kt").readText().substringAfter("fun CampRow(").substringBefore("\n}\n")
        assertTrue(row.contains("lifecycle.launch {\n                    if (camp.leave())"))
        // More's sheet acts on this phone's own copy, as the library knows it (Share and Send need it).
        assertTrue(File("../shared-ui/src/commonMain/kotlin/app/lyrify/ui/PlayerScreen.kt").readText().contains("ui.copy(item = ui.item.copy(song = own), song = ui.library?.resolver?.find(own) ?: ui.song)"))
    }

    @Test
    fun `a collection's Play next while hosting runs in the activity's scope, so leaving the page never cuts the add (u3-6)`() {
        val playNext = File("../shared-ui/src/commonMain/kotlin/app/lyrify/ui/CollectionPages.kt").readText().substringAfter("private fun rememberPlayNext(").substringBefore("\n}\n")
        assertTrue(playNext.contains("val lasting = LocalLifecycleOwner.current.lifecycleScope"))
        assertFalse(playNext.contains("rememberCoroutineScope()"))
    }

    @Test
    fun `the host's copy's page adds and saves the Camp queue's songs as it shows them, not the copy's (u3-24)`() {
        // The songs themselves: campSongs (:shared-ui's CampSheetsTest), a member's copy's page too (PR #5).
        val page = File("../shared-ui/src/commonMain/kotlin/app/lyrify/ui/QueueScreens.kt").readText().substringAfter("fun OneQueuePage(").substringBefore("\n}\n")
        assertTrue(page.contains("val shown = queue?.let { if (campCopy(view, it, playing = id == book.currentId)) it.copy(items = rememberCampSongs()"))
        assertTrue(page.contains("onAddAll = { sheets.show(OpenSheet.AddTo(shown.items.map { it.song }"))
        assertTrue(page.contains("QueueDialogs(dialog, if (dialog == QueueDialog.SAVE_AS_PLAYLIST) saving ?: shown else queue,"))
    }

    @Test
    fun `the cover's double tap acts on this phone's own copy, and while a Camp song still arrives says why instead`() {
        // fx5 (the lead, after r3): it favourited the temporary kjbfile:// address. The same choice as the Camp's heart.
        val cover = File("../shared-ui/src/commonMain/kotlin/app/lyrify/ui/PlayerCover.kt").readText().substringAfter("fun CoverFace(").substringBefore("\n}\n")
        assertTrue(cover.contains("campOwnSong(ui.item.song, incoming)?.let(FavouriteTarget::Song) ?: FavouriteTarget.Unavailable("))
        // The app's double taps say the reason, with no favourite kept.
        assertTrue(File("../shared-ui/src/commonMain/kotlin/app/lyrify/ui/SongActions.kt").readText().contains("is FavouriteTarget.Unavailable -> Outcome(Said.Unavailable(target.reason, target.icon))"))
    }

    @Test
    fun `the Camp's words are in strings_huddle, its own block, with the names the mockup uses`() {
        val strings = File("src/main/res/values/strings_huddle.xml").readText() + File("../shared-ui/src/commonMain/composeResources/values/strings_huddle.xml").readText()
        for (words in listOf(
            ">Start a Camp<", ">Your Camp<", ">Camp with %1\$s<", ">Rejoin<", ">Ask to skip<", ">Listen on my own<", ">Add to the Camp<", ">Play just for me<",
            ">Playing your music. You'll rejoin Camp at the next song you have.<", ">Or pass the mic and leave<", ">End for everyone<",
            ">Send only songs you're allowed to share.<", ">My speaker is late<", ">Delete mine<", ">Keep both<", ">added by %1\$s<", ">added by you<",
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
        val player = File("../shared-ui/src/commonMain/kotlin/app/lyrify/ui/PlayerScreen.kt").readText()
        assertTrue(player.contains("if (inCamp) CampHeader("))
        assertTrue(player.contains("if (inCamp) CampRow("))
        // fx5: the Suggested pill leaves its room to the cover in a Camp; out of one it is in the chips row (4.5).
        assertTrue(File("../shared-ui/src/commonMain/kotlin/app/lyrify/ui/PlayerChips.kt").readText().contains("val pill = !camp && "))
        assertTrue(player.contains("CampfireButton("))
        // The Library card sits above the friends row, the bars above the Now bar.
        assertTrue(File("../shared-ui/src/commonMain/kotlin/app/lyrify/ui/HuddleEverywhere.kt").readText().contains("CampCardHost("))
        assertTrue(File("src/main/java/app/lyrify/ui/AndroidShell.kt").readText().contains("CampBars("))
        // Every list's tap goes through PlaybackCommands.play: in a Camp it waits there for the Camp's sheet.
        assertTrue(File("../shared-ui/src/commonMain/kotlin/app/lyrify/ui/OwnPlayerPort.kt").readText().contains("if (campAsks(camp(), source)) {"))
        assertTrue(File("src/main/java/app/lyrify/player/PlayerConnection.kt").readText().contains("camp = { HuddleGraph.camp(context).view.value },"))
        assertTrue(File("src/main/java/app/lyrify/ui/AndroidShell.kt").readText().contains("        CampHost()\n"))
    }

    @Test
    fun `a tap the Camp did nothing with says why on the phone that tapped, and one another tap made, already there or cut off by a hand-over says nothing (tl3)`() {
        val said = mapOf(
            Timeline.Outcome.STALE to shared.getValue("camp_tap_late"),
            Timeline.Outcome.NOT_NAMED to shared.getValue("camp_tap_late"),
            Timeline.Outcome.REPLACED to shared.getValue("camp_tap_late"),
            Timeline.Outcome.CHAIN to shared.getValue("camp_tap_late"),
            Timeline.Outcome.GONE to shared.getValue("camp_tap_gone"),
            Timeline.Outcome.LAST to shared.getValue("camp_tap_last"),
            Timeline.Outcome.READ_FAILED to shared.getValue("camp_tap_unread"),
            Timeline.Outcome.NOT_ALLOWED to shared.getValue("camp_host_controls"),
        )
        Timeline.Outcome.entries.forEach { assertEquals("$it", said[it], campAnswerWords(it)) }
        // Each new answer once, never one standing as the app comes up nor one old by the time it shows (ReorderHandleTest);
        // in the words the owner approved (tl3-wording.md).
        assertTrue(File("../shared-ui/src/commonMain/kotlin/app/lyrify/ui/CampScreen.kt").readText().contains("view.answer?.takeIf { it != told && camp.serverNow()?.let { now -> now - it.t <= ANSWER_SAID_MS } != false }?.let { answer -> campAnswerWords(answer.outcome) }"))
        val strings = File("../shared-ui/src/commonMain/composeResources/values/strings_huddle.xml").readText()
        for (words in listOf("The song changed before your tap got there.", "That song was taken out of the Camp.", "No more songs in the Camp queue.", "Couldn't play that song.")) assertTrue(words, ">$words<" in strings)
    }

    @Test
    fun `a host whose Camp ran out of songs says so in its pill, a member past the end waits for its host instead, and Everyone no longer promises a pause (5_7, 14_6, tl3)`() {
        assertEquals(CampSync.RanOut, campSync(host(ownQueue = false), me, missing = false, ranOut = true))
        assertEquals(CampSync.Live(1), campSync(host(ownQueue = false), me, missing = false))
        assertEquals(CampSync.Waiting, campSync(member().copy(waiting = true), me, missing = false))
        val strings = File("../shared-ui/src/commonMain/composeResources/values/strings_huddle.xml").readText()
        for (words in listOf(">No songs left<", ">Add a song to keep the Camp going.<", "name=\"camp_everyone_text\">Anyone can skip, go back, pick a song, or add songs.<")) assertTrue(words, words in strings)
    }

    @Test
    fun `with nothing loaded the pill never says In sync, and Getting only while the Camp's song can come`() {
        fun pill(view: CampView, missing: Boolean = false, streams: Boolean = false, temporary: Boolean = false, getting: Boolean = false, ranOut: Boolean = false, loaded: Boolean = false) =
            campSync(view, me, missing, streams, temporary, getting, ranOut = ranOut, loaded = loaded)
        val none = member(state = state(autoSend = false))
        val rows = listOf(
            // An older KJB's host names no song, playing, once its own queue is empty or on a podcast.
            Triple("a host with no song to name", CampSync.Waiting, pill(member(state = state().copy(song = null, hash = null)))),
            Triple("past the last song's end, the host not yet quiet", CampSync.Waiting, pill(member())),
            Triple("a host gone quiet", CampSync.Waiting, pill(member().copy(waiting = true), missing = true)),
            Triple("not looked up yet, the host sends", CampSync.Getting, pill(member(), missing = true)),
            Triple("not looked up yet, the host sends none", CampSync.Waiting, pill(none, missing = true)),
            Triple("on its way", CampSync.Getting, pill(member().copy(filling = true), missing = true, getting = true)),
            Triple("its file ended", CampSync.Waiting, pill(member().copy(filling = true), missing = true)),
            Triple("the host sends none", CampSync.Waiting, pill(none.copy(filling = true), missing = true)),
            Triple("here, not put on yet", CampSync.Waiting, pill(member())),
            Triple("only streaming, not put on yet", CampSync.Waiting, pill(member(), streams = true)),
            Triple("a temporary copy, not put on yet", CampSync.Waiting, pill(member(), temporary = true)),
            Triple("a weak connection", CampSync.Waiting, pill(member().copy(weak = true))),
            Triple("paused here", CampSync.PausedHere, pill(member(CampPhase.STEPPED_OUT, StepOut.PAUSED))),
            Triple("paused for everyone", CampSync.PausedForEveryone, pill(member(state = state(playing = false)))),
            Triple("a host whose songs play for the others", CampSync.Live(1), pill(host(ownQueue = false).copy(filling = true))),
            Triple("a host whose songs ran out", CampSync.RanOut, pill(host(ownQueue = false), ranOut = true)),
            Triple("a song loaded, in step", CampSync.InSync, pill(member(), loaded = true)),
            Triple("a song loaded, not looked up yet", CampSync.Getting, pill(none, missing = true, loaded = true)),
        )
        assertEquals(rows.associate { (state, words, _) -> state to words }, rows.associate { (state, _, pill) -> state to pill })
    }

    @Test
    fun `the Camp's sheets act on the Camp as it is when tapped`() {
        val sheets = File("../shared-ui/src/commonMain/kotlin/app/lyrify/ui/CampSheets.kt").readText()
        // Seeks go through campSeek from the Camp's place.
        assertTrue(File("../shared-ui/src/commonMain/kotlin/app/lyrify/ui/CampScreen.kt").readText().contains("campSeek(state, camp.serverNow() ?: Clock.System.now().toEpochMilliseconds(), ui.positionAt(sinceBootNanos() / 1_000_000), at)"))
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
        assertTrue(justMe, justMe.endsWith("if (played != null) { played.ahead?.invoke(played.songs) played.note?.let { toasts.show(Toast(it, glyph(Glyph.INFO))) } } else { connection.ownCopy() } }"))
        // Delete mine settles its own song only, once Move to trash went ahead; Decide later (or a cancelled trash) asks again when the
        // Camp ends, and is remembered above the other sheets' early returns.
        val answers = sheets.substringAfter("fun CampAnswerSheets(")
        assertTrue(answers.contains("val hash = trashing\n        SongSheetsHost(it, onLeft = { later = later - hash.orEmpty() }) { hash?.let(camp::settled) }"))
        assertFalse(answers.contains("camp.settled(hash)\n                sheets.show("))
        assertTrue(answers.indexOf("var later by rememberSaveable(campPlayer(view) || campRejoin(view))") in 0 until answers.indexOf("view.knocks.firstOrNull()"))
    }

    @Test
    fun `the first send's note is Huddle's own setting, so it shows once for a sent song file and a Camp alike, past a restart`() {
        // 4.2 integration (a4's seam): A2's settings.huddle.sendNoteSeen, read before a start and set by its Got it.
        val sheets = File("../shared-ui/src/commonMain/kotlin/app/lyrify/ui/CampSheets.kt").readText()
        assertFalse(sheets.contains("private var noteSeen"))
        assertTrue(sheets.contains("if (rules.autoSend && !read.huddle.sendNoteSeen) noted = ids to rules else start(ids, rules)"))
        val confirm = sheets.substringAfter("title = stringResource(Res.string.camp_note_title),").substringBefore("onDismiss")
        assertTrue(confirm.contains("store.update { it.copy(huddle = it.huddle.copy(sendNoteSeen = true)) }"))
    }

    @Test
    fun `Delete mine or Keep both waits until the host's copy is saved, never while it streams or only plays from memory`() {
        // 4.2 integration (a4's seam on A2's SongFiles.playable; spec 2.6 "once the host's copy is saved"): playable also
        // answers a song still arriving, or one a full disk only streams, by its kjbfile:// address.
        val answers = File("../shared-ui/src/commonMain/kotlin/app/lyrify/ui/CampSheets.kt").readText().substringAfter("fun CampAnswerSheets(")
        assertTrue(answers.contains("camp.files.playable(it)?.path?.startsWith(\"\$SONG_FILE_SCHEME://\") == false"))
    }

    @Test
    fun `the header and Camp settings say who can change songs, a member the host lets control among them (cf2)`() {
        val words = sharedResources<StringResource>("getAllStringResources")
        val kit = CampMember("kit", CampMemberState.LISTENING, "s-kit", controls = true)
        val moss = CampMember("moss", CampMemberState.LISTENING, "s-moss")
        assertEquals(words.getValue("camp_control_you"), campControlWords(host(state(members = listOf(moss))), "s-wren"))
        assertEquals(words.getValue("camp_control_you_others"), campControlWords(host(state(members = listOf(kit, moss))), "s-wren"))
        val led = CampView(CampPhase.LISTENING, "camp-1", "f-wren", "Wren", state(members = listOf(kit, moss)))
        assertEquals("Kit, let control, changes songs with the host", words.getValue("camp_control_you_others"), campControlWords(led, "s-kit"))
        assertEquals("Moss asks, and Kit changes songs too", words.getValue("camp_control_host_others"), campControlWords(led, "s-moss"))
        assertEquals(words.getValue("camp_control_host"), campControlWords(led.copy(state = state(members = listOf(moss))), "s-moss"))
        assertEquals(words.getValue("camp_control_all"), campControlWords(led.copy(state = state(members = listOf(kit, moss), control = CampControl.EVERYONE)), "s-moss"))
        assertEquals(words.getValue("camp_control_all"), campControlWords(host(state(control = CampControl.EVERYONE)), "s-wren"))
    }

    @Test
    fun `a hand-over that does not go says so in a toast, one that goes says it was handed`() {
        val sheet = File("../shared-ui/src/commonMain/kotlin/app/lyrify/ui/CampSheets.kt").readText().substringAfter("if (camp.leave(friend.id, bye)) {").substringBefore("\n                }")
        assertTrue(sheet.substringBefore("} else {").contains("Res.string.camp_handed"))
        val refused = sheet.substringAfter("} else {").lines().map { it.trim() }
        assertTrue(refused.any { it.startsWith("camp.has(friend.id) -> toasts.show(Toast(getString(Res.string.camp_not_handed_yet, friend.shownName)") })
        assertTrue(refused.any { it.startsWith("else -> toasts.show(Toast(getString(Res.string.camp_not_handed, friend.shownName)") })
    }

    @Test
    fun `the Camp's rules are kept for the next Camp only when the Camp took them T-A11-4`() {
        val sheet = File("../shared-ui/src/commonMain/kotlin/app/lyrify/ui/CampSheets.kt").readText().substringAfter("onRules = { rules ->").substringBefore("\n                },")
        assertTrue(sheet.contains("if (camp.changeRules(rules)) store.update"))
    }

    @Test
    fun `the F2 words are design 4_2's, and What leaves your phone says a Camp's friend requests go through its host (design 5_1)`() {
        val strings = File("src/main/res/values/strings_huddle.xml").readText() + File("../shared-ui/src/commonMain/composeResources/values/strings_huddle.xml").readText()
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
        for ((key, text) in words) assertTrue(key, """<string name="$key">${text.replace("'", "\\'")}</string>""" in strings || """<string name="$key">$text</string>""" in strings)
    }
}
