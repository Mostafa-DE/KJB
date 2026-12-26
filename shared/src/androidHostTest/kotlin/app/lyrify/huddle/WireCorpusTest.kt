package app.lyrify.huddle

import app.lyrify.data.LyricsStatus
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test
import java.security.SecureRandom

/**
 * The wire as KJB writes it before the Huddle core moves to `:shared` (T-A6-1): every kind of message, its text and padded
 * size as today's code encodes it, read back and written again byte for byte, and sealed and opened as a friend's box.
 */
class WireCorpusTest {
    private val harbour = CardSong("Harbour Lights", "Wren", "Low Tide", 214_000)
    private val saltRoad = CardSong("Salt Road", "Auk", null, 187_500)
    private val hash = "audio-mp3:" + "c3".repeat(32)
    private val campId = "Y2FtcC13cmVuLTEyMzQ1Ng"
    private val wren = "AAECAwQFBgcICQoLDA0ODw"
    private val auk = "EBESExQVFhcYGRobHB0eHw"
    private val file = SongFile(hash, "mp3", "d3Jlbi1maWxlLTEyMzQ1Ng", "kjb-huddle.up.railway.app", 4_200_000, 5, 1_765_600_000_000, campId = campId)

    private val corpus: List<Message> = listOf(
        Message.Share("w1", 1_765_000_000_000, Card(CardKind.SONG, listOf(harbour), note = "for the drive")),
        Message.Share("w2", 1_765_000_000_001, Card(CardKind.PLAYLIST, listOf(harbour, saltRoad), name = "Coast", note = "Sunday")),
        Message.Share("w3", 1_765_000_000_002, Card(CardKind.SONG, listOf(harbour), file = file), Messages.lyrics("[00:01.00]Harbour lights\n[00:04.00]Low tide\n", harbour.durationMs, LyricsStatus.SYNCED)),
        Message.Play("w4", 1_765_000_000_003, saltRoad, favourite = true),
        Message.Bye("w5", 1_765_000_000_004),
        Message.Profile("w6", 1_765_000_000_005, "Wren", self = wren, level = Messages.LEVEL),
        Message.Now("w7", 1_765_000_000_006, harbour, NowState.PLAYING, 61_000, favourite = true, playingSince = 1_764_999_990_000, lastPlayed = 1_764_990_000_000, openCamp = campId),
        Message.CampState(
            "w8", 1_765_000_000_007, campId, seq = 12, serverMs = 1_765_000_000_250, positionMs = 30_000, playing = true,
            song = harbour, hash = hash, fileId = "d3Jlbi1maWxlLTEyMzQ1Ng", by = wren,
            next = listOf(CampSong(saltRoad, hash, by = auk, favourite = true, id = 9, dedication = CampDedication(wren, "for the road"))),
            control = CampControl.EVERYONE, membersAdd = true, join = CampJoin.ASK,
            members = listOf(CampMember("Auk", CampMemberState.LISTENING, self = auk, controls = true, drink = true), CampMember("Kit", CampMemberState.STEPPED_OUT, lost = true)),
            reactions = listOf(CampReaction("cmVhY3Qtb25lLTEyMzQ1Ng", "\uD83E\uDD18", 1_765_000_000_100, self = auk)),
            startMs = 1_764_999_970_000, c = 7, cn = 3, rev = 41, k = Timeline.Answer(5, Timeline.Outcome.HELD),
            dedication = CampDedication(auk, "this solo is yours"),
            cues = listOf(CampCue("Y3VlLW9uZS0xMjM0NTY3OA", "cheers", 1_765_000_000_120, auk)),
            gone = listOf(CampGone(auk, "rock", 1_765_000_000_050)), closing = "goodnight",
            suggestAnswer = CampSuggestAnswer("c3VnZ2VzdC0xMjM0NTY3OA", added = true),
        ),
        Message.CampReact("w9", 1_765_000_000_008, campId, listOf(CampReaction("cmVhY3QtdHdvLTEyMzQ1Ng", "\u2764\uFE0F", 1_765_000_000_200)), listOf(CampCue("Y3VlLXR3by0xMjM0NTY3OA", "riff", 1_765_000_000_210))),
        Message.CampSignal("w10", 1_765_000_000_009, campId, CampSignalType.INVITE, song = harbour, startedAt = 1_764_999_970_000, seq = 12, join = CampJoin.FREE),
        Message.CampSignal("w11", 1_765_000_000_010, campId, CampSignalType.CONTROL, action = CampAction.SEEK, positionMs = 61_000, seq = 12, t = 4, a = 3, face = Timeline.Start(7, 2)),
        Message.CampSignal("w12", 1_765_000_000_011, campId, CampSignalType.PICK, hash = hash, nth = 0, t = 5, a = 4, entry = 9),
        Message.CampSignal("w13", 1_765_000_000_012, campId, CampSignalType.HERE, hash = hash, leadMs = 420, seekLeadMs = 380, length = Timeline.Command.Length(7, 211_500), drink = true),
        Message.CampSignal("w14", 1_765_000_000_013, campId, CampSignalType.ADD, songs = listOf(CampSong(saltRoad, hash, dedication = CampDedication(auk)), CampSong(harbour, hash))),
        Message.CampSignal("w15", 1_765_000_000_014, campId, CampSignalType.ADD, song = saltRoad, hash = hash, suggest = true),
        Message.CampSignal("w16", 1_765_000_000_015, campId, CampSignalType.LEAVE, bye = "peace"),
        Message.CampSignal("w17", 1_765_000_000_016, campId, CampSignalType.END, closing = "encore"),
        Message.CampSignal("w18", 1_765_000_000_017, null, CampSignalType.WANT, song = saltRoad),
        Message.CampState(
            "w19", 1_765_000_000_018, campId, seq = 13, serverMs = 1_765_000_000_300, positionMs = 0, playing = false, song = null,
            hash = null, favourite = true, autoSend = false, membersKeep = false, ended = true,
        ),
        Message.CampSignal("w20", 1_765_000_000_019, campId, CampSignalType.JOIN),
        Message.CampSignal("w21", 1_765_000_000_020, campId, CampSignalType.STEP_OUT),
        Message.CampSignal("w22", 1_765_000_000_021, campId, CampSignalType.REJOIN),
        Message.CampSignal("w23", 1_765_000_000_022, campId, CampSignalType.ASK_SKIP, seq = 12),
        Message.CampSignal("w24", 1_765_000_000_023, campId, CampSignalType.NEED, hash = hash),
        Message.CampSignal("w25", 1_765_000_000_024, null, CampSignalType.RESEND, song = saltRoad, hash = hash, fileId = "d3Jlbi1maWxlLTEyMzQ1Ng"),
        Message.CampSignal("w26", 1_765_000_000_025, campId, CampSignalType.HAND_OVER, bye = "night"),
        Message.CampSignal("w27", 1_765_000_000_026, null, CampSignalType.NOT_HERE, song = saltRoad),
        Message.CampSignal("w28", 1_765_000_000_027, null, CampSignalType.NOT_NOW, song = saltRoad),
        Message.CampSignal("w29", 1_765_000_000_028, campId, CampSignalType.NOT_IN),
        Message.CampSignal("w30", 1_765_000_000_029, null, CampSignalType.HAVE, fileId = "d3Jlbi1maWxlLTEyMzQ1Ng"),
        Message.CampSignal("w31", 1_765_000_000_030, campId, CampSignalType.REMOVE, entry = 9, t = 6, a = 5, face = Timeline.Start(7, 2)),
        Message.CampSignal(
            "w32", 1_765_000_000_031, campId, CampSignalType.ADD, song = harbour, hash = hash, favourite = true,
            dedication = CampDedication(auk, "for the drive"),
        ),
    )

    /** Messages with a photo or a cover: [NowCover] is equal by identity, so these read back as the same bytes. */
    private val covered: List<Message> = listOf(
        Message.Profile(
            "w33", 1_765_000_000_032, "Wren", taken = true, self = wren, push = "fcm:" + "Aa0_-".repeat(24), level = Messages.LEVEL,
            photo = NowCover(ByteArray(48) { (it * 7).toByte() }),
        ),
        Message.Now("w34", 1_765_000_000_033, saltRoad, NowState.PAUSED, 12_000, cover = NowCover(ByteArray(64) { (it * 5 + 1).toByte() })),
    )

    private fun friend(id: String, name: String) = Friend(
        id = id, name = name, outBox = "out-$id", inBox = "in-$id", outKey = "ok-$id", inKey = "ik-$id", joinId = "join-$id",
        addedAt = 1_000, rename = "Puffin", sharePlays = true, lastSentAt = 2_000, seen = listOf("w1", "w2"),
    )

    private val card = Card(CardKind.SONG, listOf(harbour), note = "for the drive")

    private val state = HuddleState(
        name = "Wren",
        friends = listOf(friend("f1", "Auk"), friend("f2", "Kit")),
        invites = listOf(PendingInvite("pub", "private-key-1", "tok", "owner-id-1", 3_000, card)),
        inbox = listOf(Received("w9", "f1", 4_000, card, opened = true)),
        plays = listOf(FriendPlay("f2", 5_000, saltRoad)),
        outbox = listOf(Outgoing("w10", "out-f1", "data", Kind.PLAY, 6_000, 6_500)),
        privateUntil = HuddleState.FOREVER,
        backupKey = BackupKey("salt", 1_000, "key"),
        past = listOf(PastFriend("f3", "Kea", 7_000)),
    )

    /** Each message's text and padded size as KJB writes them today. */
    private val written: Map<String, Pair<Int, String>> = mapOf(
        "w1" to (1_024 to """{"v":1,"i":"w1","t":1765000000000,"k":"share","c":{"k":"song","m":"for the drive","s":[{"t":"Harbour Lights","a":"Wren","l":"Low Tide","d":214000}]}}"""),
        "w2" to (1_024 to """{"v":1,"i":"w2","t":1765000000001,"k":"share","c":{"k":"playlist","n":"Coast","m":"Sunday","s":[{"t":"Harbour Lights","a":"Wren","l":"Low Tide","d":214000},{"t":"Salt Road","a":"Auk","d":187500}]}}"""),
        "w3" to (1_024 to """{"v":1,"i":"w3","t":1765000000002,"k":"share","c":{"k":"song","s":[{"t":"Harbour Lights","a":"Wren","l":"Low Tide","d":214000}],"f":{"h":"audio-mp3:c3c3c3c3c3c3c3c3c3c3c3c3c3c3c3c3c3c3c3c3c3c3c3c3c3c3c3c3c3c3c3c3","x":"mp3","g":"d3Jlbi1maWxlLTEyMzQ1Ng","o":"kjb-huddle.up.railway.app","z":4200000,"b":5,"e":1765600000000,"c":"Y2FtcC13cmVuLTEyMzQ1Ng"}}}"""),
        "w4" to (1_024 to """{"v":1,"i":"w4","t":1765000000003,"k":"play","s":{"t":"Salt Road","a":"Auk","d":187500},"f":true}"""),
        "w5" to (1_024 to """{"v":1,"i":"w5","t":1765000000004,"k":"bye"}"""),
        "w6" to (1_024 to """{"v":1,"i":"w6","t":1765000000005,"k":"profile","n":"Wren","w":"AAECAwQFBgcICQoLDA0ODw","g":7}"""),
        "w7" to (1_024 to """{"v":1,"i":"w7","t":1765000000006,"k":"now","s":{"t":"Harbour Lights","a":"Wren","l":"Low Tide","d":214000},"e":"playing","p":61000,"f":true,"ps":1764999990000,"pl":1764990000000,"oc":"Y2FtcC13cmVuLTEyMzQ1Ng"}"""),
        "w8" to (8_000 to """{"v":1,"i":"w8","t":1765000000007,"k":"camp","q":{"c":"Y2FtcC13cmVuLTEyMzQ1Ng","o":12,"r":1765000000250,"p":30000,"b":true,"s":{"t":"Harbour Lights","a":"Wren","l":"Low Tide","d":214000},"h":"audio-mp3:c3c3c3c3c3c3c3c3c3c3c3c3c3c3c3c3c3c3c3c3c3c3c3c3c3c3c3c3c3c3c3c3","g":"d3Jlbi1maWxlLTEyMzQ1Ng","w":"AAECAwQFBgcICQoLDA0ODw","n":[{"s":{"t":"Salt Road","a":"Auk","d":187500},"h":"audio-mp3:c3c3c3c3c3c3c3c3c3c3c3c3c3c3c3c3c3c3c3c3c3c3c3c3c3c3c3c3c3c3c3c3","w":"EBESExQVFhcYGRobHB0eHw","f":true,"i":9,"dd":{"t":"AAECAwQFBgcICQoLDA0ODw","m":"for the road"}}],"y":"everyone","d":true,"m":[{"n":"Auk","e":"listening","w":"EBESExQVFhcYGRobHB0eHw","c":true,"dk":true},{"n":"Kit","e":"stepped_out","lc":true}],"j":"ask","x":[{"i":"cmVhY3Qtb25lLTEyMzQ1Ng","e":"${"\uD83E\uDD18"}","r":1765000000100,"w":"EBESExQVFhcYGRobHB0eHw"}],"st":1764999970000,"i":7,"cn":3,"rv":41,"ka":{"t":5,"e":"held"},"dd":{"t":"EBESExQVFhcYGRobHB0eHw","m":"this solo is yours"},"xs":[{"i":"Y3VlLW9uZS0xMjM0NTY3OA","c":"cheers","r":1765000000120,"w":"EBESExQVFhcYGRobHB0eHw"}],"gn":[{"w":"EBESExQVFhcYGRobHB0eHw","b":"rock","r":1765000000050}],"cl":"goodnight","sa":{"i":"c3VnZ2VzdC0xMjM0NTY3OA","o":"added"}}}"""),
        "w9" to (1_024 to """{"v":1,"i":"w9","t":1765000000008,"k":"react","q":{"c":"Y2FtcC13cmVuLTEyMzQ1Ng","x":[{"i":"cmVhY3QtdHdvLTEyMzQ1Ng","e":"${"\u2764"}${"\uFE0F"}","r":1765000000200}],"xs":[{"i":"Y3VlLXR3by0xMjM0NTY3OA","c":"riff","r":1765000000210}]}}"""),
        "w10" to (1_024 to """{"v":1,"i":"w10","t":1765000000009,"k":"signal","q":{"c":"Y2FtcC13cmVuLTEyMzQ1Ng","y":"invite","s":{"t":"Harbour Lights","a":"Wren","l":"Low Tide","d":214000},"r":1764999970000,"o":12,"j":"free"}}"""),
        "w11" to (1_024 to """{"v":1,"i":"w11","t":1765000000010,"k":"signal","q":{"c":"Y2FtcC13cmVuLTEyMzQ1Ng","y":"control","o":12,"a":"seek","p":61000,"t":4,"tb":3,"fi":7,"cn":2}}"""),
        "w12" to (1_024 to """{"v":1,"i":"w12","t":1765000000011,"k":"signal","q":{"c":"Y2FtcC13cmVuLTEyMzQ1Ng","y":"pick","h":"audio-mp3:c3c3c3c3c3c3c3c3c3c3c3c3c3c3c3c3c3c3c3c3c3c3c3c3c3c3c3c3c3c3c3c3","n":0,"t":5,"tb":4,"i":9}}"""),
        "w13" to (1_024 to """{"v":1,"i":"w13","t":1765000000012,"k":"signal","q":{"c":"Y2FtcC13cmVuLTEyMzQ1Ng","y":"here","h":"audio-mp3:c3c3c3c3c3c3c3c3c3c3c3c3c3c3c3c3c3c3c3c3c3c3c3c3c3c3c3c3c3c3c3c3","l":420,"ls":380,"dl":[7,211500],"dk":true}}"""),
        "w14" to (4_000 to """{"v":1,"i":"w14","t":1765000000013,"k":"signal","q":{"c":"Y2FtcC13cmVuLTEyMzQ1Ng","y":"add","n":[{"s":{"t":"Salt Road","a":"Auk","d":187500},"h":"audio-mp3:c3c3c3c3c3c3c3c3c3c3c3c3c3c3c3c3c3c3c3c3c3c3c3c3c3c3c3c3c3c3c3c3","dd":{"t":"EBESExQVFhcYGRobHB0eHw"}},{"s":{"t":"Harbour Lights","a":"Wren","l":"Low Tide","d":214000},"h":"audio-mp3:c3c3c3c3c3c3c3c3c3c3c3c3c3c3c3c3c3c3c3c3c3c3c3c3c3c3c3c3c3c3c3c3"}]}}"""),
        "w15" to (1_024 to """{"v":1,"i":"w15","t":1765000000014,"k":"signal","q":{"c":"Y2FtcC13cmVuLTEyMzQ1Ng","y":"add","s":{"t":"Salt Road","a":"Auk","d":187500},"h":"audio-mp3:c3c3c3c3c3c3c3c3c3c3c3c3c3c3c3c3c3c3c3c3c3c3c3c3c3c3c3c3c3c3c3c3","sg":true}}"""),
        "w16" to (1_024 to """{"v":1,"i":"w16","t":1765000000015,"k":"signal","q":{"c":"Y2FtcC13cmVuLTEyMzQ1Ng","y":"leave","by":"peace"}}"""),
        "w17" to (1_024 to """{"v":1,"i":"w17","t":1765000000016,"k":"signal","q":{"c":"Y2FtcC13cmVuLTEyMzQ1Ng","y":"end","cl":"encore"}}"""),
        "w18" to (1_024 to """{"v":1,"i":"w18","t":1765000000017,"k":"signal","q":{"y":"want","s":{"t":"Salt Road","a":"Auk","d":187500}}}"""),
        "w19" to (8_000 to """{"v":1,"i":"w19","t":1765000000018,"k":"camp","q":{"c":"Y2FtcC13cmVuLTEyMzQ1Ng","o":13,"r":1765000000300,"p":0,"b":false,"f":true,"y":"host","u":false,"k":false,"z":true}}"""),
        "w20" to (1_024 to """{"v":1,"i":"w20","t":1765000000019,"k":"signal","q":{"c":"Y2FtcC13cmVuLTEyMzQ1Ng","y":"join"}}"""),
        "w21" to (1_024 to """{"v":1,"i":"w21","t":1765000000020,"k":"signal","q":{"c":"Y2FtcC13cmVuLTEyMzQ1Ng","y":"step_out"}}"""),
        "w22" to (1_024 to """{"v":1,"i":"w22","t":1765000000021,"k":"signal","q":{"c":"Y2FtcC13cmVuLTEyMzQ1Ng","y":"rejoin"}}"""),
        "w23" to (1_024 to """{"v":1,"i":"w23","t":1765000000022,"k":"signal","q":{"c":"Y2FtcC13cmVuLTEyMzQ1Ng","y":"ask_skip","o":12}}"""),
        "w24" to (1_024 to """{"v":1,"i":"w24","t":1765000000023,"k":"signal","q":{"c":"Y2FtcC13cmVuLTEyMzQ1Ng","y":"need","h":"audio-mp3:c3c3c3c3c3c3c3c3c3c3c3c3c3c3c3c3c3c3c3c3c3c3c3c3c3c3c3c3c3c3c3c3"}}"""),
        "w25" to (1_024 to """{"v":1,"i":"w25","t":1765000000024,"k":"signal","q":{"y":"resend","s":{"t":"Salt Road","a":"Auk","d":187500},"h":"audio-mp3:c3c3c3c3c3c3c3c3c3c3c3c3c3c3c3c3c3c3c3c3c3c3c3c3c3c3c3c3c3c3c3c3","g":"d3Jlbi1maWxlLTEyMzQ1Ng"}}"""),
        "w26" to (1_024 to """{"v":1,"i":"w26","t":1765000000025,"k":"signal","q":{"c":"Y2FtcC13cmVuLTEyMzQ1Ng","y":"hand_over","by":"night"}}"""),
        "w27" to (1_024 to """{"v":1,"i":"w27","t":1765000000026,"k":"signal","q":{"y":"not_here","s":{"t":"Salt Road","a":"Auk","d":187500}}}"""),
        "w28" to (1_024 to """{"v":1,"i":"w28","t":1765000000027,"k":"signal","q":{"y":"not_now","s":{"t":"Salt Road","a":"Auk","d":187500}}}"""),
        "w29" to (1_024 to """{"v":1,"i":"w29","t":1765000000028,"k":"signal","q":{"c":"Y2FtcC13cmVuLTEyMzQ1Ng","y":"not_in"}}"""),
        "w30" to (1_024 to """{"v":1,"i":"w30","t":1765000000029,"k":"signal","q":{"y":"have","g":"d3Jlbi1maWxlLTEyMzQ1Ng"}}"""),
        "w31" to (1_024 to """{"v":1,"i":"w31","t":1765000000030,"k":"signal","q":{"c":"Y2FtcC13cmVuLTEyMzQ1Ng","y":"remove","t":6,"tb":5,"fi":7,"cn":2,"i":9}}"""),
        "w32" to (1_024 to """{"v":1,"i":"w32","t":1765000000031,"k":"signal","q":{"c":"Y2FtcC13cmVuLTEyMzQ1Ng","y":"add","s":{"t":"Harbour Lights","a":"Wren","l":"Low Tide","d":214000},"h":"audio-mp3:c3c3c3c3c3c3c3c3c3c3c3c3c3c3c3c3c3c3c3c3c3c3c3c3c3c3c3c3c3c3c3c3","f":true,"dd":{"t":"EBESExQVFhcYGRobHB0eHw","m":"for the drive"}}}"""),
        "w33" to (4_000 to """{"v":1,"i":"w33","t":1765000000032,"k":"profile","n":"Wren","x":true,"w":"AAECAwQFBgcICQoLDA0ODw","u":"fcm:Aa0_-Aa0_-Aa0_-Aa0_-Aa0_-Aa0_-Aa0_-Aa0_-Aa0_-Aa0_-Aa0_-Aa0_-Aa0_-Aa0_-Aa0_-Aa0_-Aa0_-Aa0_-Aa0_-Aa0_-Aa0_-Aa0_-Aa0_-Aa0_-","g":7,"ph":"AAcOFRwjKjE4P0ZNVFtiaXB3foWMk5qhqK-2vcTL0tng5-71_AMKERgfJi00O0JJ"}"""),
        "w34" to (10_240 to """{"v":1,"i":"w34","t":1765000000033,"k":"now","s":{"t":"Salt Road","a":"Auk","d":187500},"e":"paused","p":12000,"j":"AQYLEBUaHyQpLjM4PUJHTFFWW2Blam90eX6DiI2Sl5yhpquwtbq_xMnO09jd4ufs8fb7AAUKDxQZHiMoLTI3PA"}"""),
    )

    /** Boxes a friend's KJB sealed today, under [key] to the mailbox [mailbox]. */
    private val sealedToday: Map<String, String> = mapOf(
        "w4" to "AbuykBXHkZLF3mB2wkUAH1SnwuPrAmOIBezHLM27Vbl5HzljIzmNwghE4iATTVZKYabs5xL6XF4j0RfGLd4IuFNK9yLAvvruoamLv-6hZO0Q_1eDL3g0dlV1n7bdt1hodF2u3j_kH22h_4X_LFKvPDXxOcp5Fwfi4UPuqqUdyNOpXtS8gtacfi002lwJsbRyLpYfsSnqmAXCwkCH3ehLPCvv-vu47YGBgOIyPw4aue1F79iCo3fTJvcZp5UbJDjrZ31IevMbaIlWPsEXE-P9lotR1luZwSgLO0qqPn7KphfrZ_Mqs0oRDrLbteCl2DzbOOWgulmqUuusqFsSWru7F1xH4Zh_uvppmTyz25oAoAzI4btq8Cy4Tdc4HFiUhOAZgYvFlqPkVKTIbShG7iNG9P1s38VOlkpF6zhN0b_f1nNThF81oWw92qRnNX6itktdwJfmboT6c9chUHAEpkI6_ZGtVlJLTU6mTFhgOhS-lRfDxTj5tYfnJ0lxsBDEmvL_wNe3N0vGUWbMmIUwOpr5zlqubE6vUYm3rO52SeDVgyyV1ydS0gzEVhAxVg_YBRwtIpuotEIpzPErOcsdOgJOslsDRWdjMWVsaH_aCSYmRU5kBkA09s8LcQARaUlyWUbVR2xmlJqV2fxMDtscxp9hRkNyh78iPCwrYKAxD33s4ykbbuVT9ZC3FiY9F62jHK_McLl_IzDV0-S2xSL_R5Qf3Yv-nhCFKoIq0QLaQsR09-Ile2neSVRpZaq65BbPRaj5XZhYKtlpCI2TnQ0dracbcllf90C_myvIW5YKgn715_OEqPEH9Tp7h1XwXBx-EN1yxIQLIhZLjhL7mt-m6Hmq5vrubG39MUxdFwY1hnUi09CgaLSSjLcNFRnjLB-8G4VsEOmfkFT78jbcPzmjOt15SVzsmy_4ri3FC5W2lv8CI0fyjafbz0ITH-SgTha5LShpsZtJ0qlCmMCIzvA0cJPuIHuc6bkAOdc510VBeJt_BbdU3BXx1RiZCGc0rPjJclNxAP9-83wKuEPiMZSQafP4ia-HH7nGItGCenqSo6nGieeIcmVWn6vKLTJAFN3kFiugXHErF9QORbscJ0R0FeXj8MrP6ZLMm3-ASzP3jndKQ6GwfSB0lUxZV_I9_wf8LqodlxML6K2jVQZttg5hq2s8crrxce906m5__YlFjCU1_4jywqyuWMmUOIT1Xwz3EftQszPGI3tX3k9g-1Ypc8sTxwmmZ19DBIPAYeV0fPWyNy_HO-KBok-_ZCcaGbHR0b1bHxGeCfV_v23jUEMqRZzvi96wLENbwVxB9MrhhD-necDV6_r5PsGPSLI6ot6hJlZfIvEzmTpgcT1ng_f-Zi_v_7RFXoUBbpo2QQv4W9-tdK3NbqGX5tPhlWOmlzyP",
        "w5" to "AazTgLQH0uZD-ChzIe96IQy3G8trj1_RXuGBPbt-5arJWmYE3biPBwYpolnyLYIfKStc1XDTt97la-0m7mXewkkLHKqpfGBjbrcRhajsRH0hq5ZXXM1pm6-KDFmYEVNwaA7L9X0jK5oFV_oZ8dmhITdjugE7KBxiA2LBO2vv6OZ012HHtOufkPym3ShAdZskaWZRk-AIUCWfMkPCsCzizJszjFEdjCXxML3inOekhODHjszTUtH5V6Bw1ujf_3L-nD55Y6Z6r394qmQt_B-ROVu2jMdxlU5HZofh8ZYhSErbXl8I-ktoSWrbEo10kBSHTyn81wT3eXiXxwM11oOJ6TwcFSYNJq9Xd_tgMFyGNpYD-xXfB_nk1sxK0hKIH5RwC1aUxss2wCi2XGZbVaMJKHGXnQdWOjdGZJd0tm2VxTIshzUMMascmyYkxeCGJZ64HpqTXJVGM5g6mA8jVmjKsrw9l-4MxCteApgyv8tCyCu5rmbxaXLk-F5Z9LALhzhJTqBczBgvZSoF8eV-YeiFAtmVUgw0YKUcpLlYvliWyFmmykTW6_ZzT1LKGQ7iPOHHKcFe3iirEa2eDiFONsnISAvEuxVSWEsTrcrOaPYzDq9tZXzSaWvZz7RQ9Tucy0TM5IUO_CRfGOuR8axUT2gKi_NZJsqhLkfpYHrh_VF9dnsgLswmjpraKZPThJ-4MGdFfAuPLPcjo2G30AQEaP-J95NkzlsoOyqPL_PeJORY-qUMFexBCYkQqJNCyyNjtTOfuOAw_4MzwiJ6QlpimBTnz6PaCCXn6Y9RLeHIXrhXJJ956mPmO42uHsTbl9VfGwLNhRgmR8Q2wj_w_ZyB10PcuyPdTdZM_f3KtE-5MacY6l36XyR3ODf8aExSXNDPAR7eflJ3AXGApmuk0kmCj8-jiibyUBkiR3rHHRwLroFQeezVxZAZNxKv7uk-1i_MaFUWm8JoDK2j4T1-XY5R1i8kuh52i7Z7CJ5GS8kV8guq5RXMXtHJtRL579CfrMWRI3itUzZ64XC79xY8SY0hjPORFOdmTB9QODjtedzvO2RjzbC9koBmn-sJDfRpz8FTCNBZKCbWvZoDkK1HtJ_LAGsiBGxnx8GaMjfYacKkRHtV1pZwZK-0s_XIH1zK2vwUhSiYU0VkkT4xC6_VtSdMpsvlqX6-dbxBM6kIIY0djTEaH_WJWaXNnoqGIM0vq-M0Pd8JOvnhOUnfj5_z3Weo7am71PgAULFG7827QcPsSartcdpjjbizU2qLirSjUUvePR3EVC6NXiXjSb8FaXewszYPqkr75yHFJTSZwqSrnvHeK2FONJE2xXgUFU6fSROIE8fJonJuGdy9L9drOE5eMPgyHp6JFgCwu7TuOVPSBRtE9CvOjVU13bo5y62imtwN",
    )

    private val key = ByteArray(32) { it.toByte() }
    private val mailbox = "out-wren".encodeToByteArray()

    @Test
    fun `every kind of message writes as KJB writes it today, padded with zeros, and reads back as it was sent`() {
        assertEquals((corpus + covered).map { it.id }, written.keys.toList())
        for (message in corpus + covered) {
            val (size, text) = written.getValue(message.id)
            val plain = text.encodeToByteArray()
            val bytes = Messages.encode(message)
            assertArrayEquals(message.id, plain + byteArrayOf(0x80.toByte()) + ByteArray(size - plain.size - 1), bytes)
            if (message in covered) {
                assertArrayEquals(message.id, bytes, Messages.decode(bytes)?.let(Messages::encode))
            } else {
                assertEquals(message.id, message, Messages.decode(bytes))
            }
        }
    }

    @Test
    fun `every kind of message seals to a friend's mailbox and opens there only, and a box sealed today still opens`() {
        for (message in corpus) {
            val sealed = HuddleCrypto.seal(key, Messages.encode(message), mailbox, SecureRandom())
            assertEquals(message.id, message, HuddleCrypto.open(key, sealed, mailbox)?.let(Messages::decode))
            assertNull(message.id, HuddleCrypto.open(key, sealed, "out-auk".encodeToByteArray()))
        }
        for ((id, box) in sealedToday) {
            assertEquals(id, corpus.first { it.id == id }, HuddleCrypto.open(key, HuddleCrypto.decode(box)!!, mailbox)?.let(Messages::decode))
        }
    }

    @Test
    fun `Huddle's state writes to huddle json as KJB writes it today, and reads back to itself`() {
        val text = """{"schemaVersion":2,"name":"Wren","friends":[{"id":"f1","name":"Auk","outBox":"out-f1","inBox":"in-f1","outKey":"ok-f1","inKey":"ik-f1","joinId":"join-f1","addedAt":1000,"rename":"Puffin","sharePlays":true,"lastSentAt":2000,"seen":["w1","w2"],"seenPlays":[],"taken":null,"asksNewName":false,"notOpenedReads":0,"self":null,"push":null,"level":1,"lastPlayed":null},{"id":"f2","name":"Kit","outBox":"out-f2","inBox":"in-f2","outKey":"ok-f2","inKey":"ik-f2","joinId":"join-f2","addedAt":1000,"rename":"Puffin","sharePlays":true,"lastSentAt":2000,"seen":["w1","w2"],"seenPlays":[],"taken":null,"asksNewName":false,"notOpenedReads":0,"self":null,"push":null,"level":1,"lastPlayed":null}],"invites":[{"publicKey":"pub","privateKey":"private-key-1","token":"tok","owner":"owner-id-1","madeAt":3000,"card":{"kind":"SONG","songs":[{"title":"Harbour Lights","artist":"Wren","album":"Low Tide","durationMs":214000}],"name":null,"note":"for the drive","file":null},"linked":null,"forSelf":null,"campId":null,"ended":false}],"inbox":[{"id":"w9","friend":"f1","at":4000,"card":{"kind":"SONG","songs":[{"title":"Harbour Lights","artist":"Wren","album":"Low Tide","durationMs":214000}],"name":null,"note":"for the drive","file":null},"opened":true,"dismissed":false,"played":true}],"plays":[{"friend":"f2","at":5000,"song":{"title":"Salt Road","artist":"Auk","album":null,"durationMs":187500},"favourite":false}],"outbox":[{"id":"w10","box":"out-f1","data":"data","kind":"PLAY","at":6000,"notBefore":6500,"card":null}],"joins":[],"privateUntil":9223372036854775807,"backupKey":{"salt":"salt","rounds":1000,"key":"key"},"joined":[],"past":[{"id":"f3","name":"Kea","leftAt":7000}],"self":null,"level":1,"push":null,"dropping":[],"stopped":[],"playsRead":null}"""
        assertEquals(text, HuddleJson.encode(state))
        assertEquals(state, HuddleJson.decode(text))
    }
}
