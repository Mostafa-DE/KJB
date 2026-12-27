package app.lyrify.huddle

import app.lyrify.SecureRandom
import app.lyrify.settings.HuddleSettings
import kotlinx.coroutines.runBlocking
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonNull
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.contentOrNull
import kotlinx.serialization.json.jsonArray
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test
import java.io.File
import javax.xml.parsers.DocumentBuilderFactory

/**
 * iosApp/NotifyTests/messages.json: what the iPhone's notification extension, which has no Kotlin, must read as KJB does.
 * Messages sealed here, each with the words Android's notification has for it; MessagesTest.swift opens the same file. Here
 * each is what KJB seals and says today.
 */
class NotifyGoldenTest {
    private class Case(val what: String, val plain: ByteArray, val friend: Friend = kit, val chosen: Boolean = false, val spoil: ((ByteArray) -> ByteArray)? = null)

    private val harbour = CardSong("Harbour Lights", "Auk", "Low Tide", 214_000)
    private val saltRoad = CardSong("Salt Road", null, null, 187_500)
    private val hash = "audio-mp3:" + "c3".repeat(32)
    private val campId = "Y2FtcC13cmVuLTEyMzQ1Ng"
    private val fileId = "d3Jlbi1maWxlLTEyMzQ1Ng"
    private val file = SongFile(hash, "mp3", fileId, "huddle.invalid", 4_200_000, 5, 1_765_600_000_000)

    private fun sent(card: Card) = Messages.encode(Message.Share("m", AT, card))
    private fun signal(type: CampSignalType, song: CardSong? = null, hash: String? = null, fileId: String? = null, join: CampJoin = CampJoin.INVITE) =
        Messages.encode(Message.CampSignal("m", AT, campId.takeIf { type !in setOf(CampSignalType.RESEND, CampSignalType.WANT, CampSignalType.HAVE) }, type, song = song, hash = hash, startedAt = AT.takeIf { type == CampSignalType.INVITE }, fileId = fileId, join = join))

    /** A message as no KJB of today writes it, padded as one. */
    private fun raw(json: String) = json.encodeToByteArray().let { it + 0x80.toByte() + ByteArray(1023 - it.size) }
    private fun card(fields: String) = raw("""{"v":1,"i":"m","t":1,"k":"share","c":{"k":"song","s":[{"t":"Harbour Lights","d":1}]$fields}}""")

    private val cases = listOf(
        Case("a song", sent(Card(CardKind.SONG, listOf(harbour)))),
        Case("a song with a note", sent(Card(CardKind.SONG, listOf(harbour), note = "for the \"drive\"\n\uD83E\uDD18"))),
        Case("a song with its file", sent(Card(CardKind.SONG, listOf(harbour), file = file))),
        Case("a Camp's song file", sent(Card(CardKind.SONG, listOf(harbour), file = file.copy(campId = campId)))),
        Case("a song file whose Camp has no id", sent(Card(CardKind.SONG, listOf(harbour), file = file.copy(campId = campId))).toString(Charsets.ISO_8859_1).replace(campId, "-".repeat(21) + "!").toByteArray(Charsets.ISO_8859_1)),
        Case("an album", sent(Card(CardKind.ALBUM, listOf(harbour, saltRoad), name = "Low Tide", note = "all of it"))),
        Case("an album without its name", sent(Card(CardKind.ALBUM, listOf(saltRoad, harbour)))),
        Case("a playlist", sent(Card(CardKind.PLAYLIST, listOf(harbour, saltRoad), name = "Coast"))),
        Case("a friend you named", sent(Card(CardKind.SONG, listOf(harbour))), friend = rook),
        Case("a Camp", signal(CampSignalType.INVITE, harbour)),
        Case("a Camp of a KJB before 4.4", signal(CampSignalType.INVITE, harbour), friend = rook),
        Case("an open Camp with that setting off", signal(CampSignalType.INVITE, harbour, join = CampJoin.FREE)),
        Case("an open Camp with that setting on", signal(CampSignalType.INVITE, harbour, join = CampJoin.FREE), chosen = true),
        Case("a Camp friends ask to join with that setting off", signal(CampSignalType.INVITE, harbour, join = CampJoin.ASK)),
        Case("a Camp a newer KJB opens another way", raw("""{"v":1,"i":"m","t":1,"k":"signal","q":{"c":"$campId","y":"invite","s":{"t":"Harbour Lights","d":1},"r":1,"j":"newer"}}""")),
        Case("a Camp without its start", raw("""{"v":1,"i":"m","t":1,"k":"signal","q":{"c":"$campId","y":"invite","s":{"t":"Harbour Lights","d":1}}}""")),
        Case("a Camp without its id", raw("""{"v":1,"i":"m","t":1,"k":"signal","q":{"y":"invite","s":{"t":"Harbour Lights","d":1},"r":1}}""")),
        Case("an ask for a song again", signal(CampSignalType.RESEND, harbour, hash, fileId)),
        Case("an ask for a song again without its artist", signal(CampSignalType.RESEND, saltRoad, hash, fileId)),
        Case("an ask for a song again without its file", raw("""{"v":1,"i":"m","t":1,"k":"signal","q":{"y":"resend","s":{"t":"Harbour Lights","d":1},"h":"$hash"}}""")),
        Case("a want of your copy", signal(CampSignalType.WANT, harbour)),
        Case("a want of your copy sent at once", signal(CampSignalType.WANT, harbour), chosen = true),
        Case("a need of a card's file", signal(CampSignalType.WANT, harbour, fileId = fileId)),
        Case("a file now there", signal(CampSignalType.HAVE, fileId = fileId)),
        Case("a join", signal(CampSignalType.JOIN)),
        Case("a Camp's end", signal(CampSignalType.END)),
        Case("a play", Messages.encode(Message.Play("m", AT, harbour))),
        Case("a goodbye", Messages.encode(Message.Bye("m", AT))),
        Case("a profile", Messages.encode(Message.Profile("m", AT, "Auk", level = 9))),
        Case("what a friend hears now", Messages.encode(Message.Now("m", AT, harbour, NowState.PLAYING, 1))),
        Case("a Camp's state", Messages.encode(Message.CampState("m", AT, campId, 1, AT, 0, playing = true, song = harbour, hash = hash))),
        Case("marks and spaces a title may not have", raw("""{"v":1,"i":"m","t":1,"k":"share","c":{"k":"song","s":[{"t":"\u00a0 Harbour\u202e\u0007\u2066 Lights\u2003","d":1}],"m":"  \u0085 "}}""")),
        Case("a title too long", raw("""{"v":1,"i":"m","t":1,"k":"share","c":{"k":"song","s":[{"t":"${"a".repeat(199)}\uD83E\uDD18b","d":1}]}}""")),
        Case("a note too long", card(""","m":"${"b ".repeat(255)}"""")),
        Case("a title of nothing", raw("""{"v":1,"i":"m","t":1,"k":"share","c":{"k":"song","s":[{"t":" ","d":1}]}}""")),
        Case("a kind of card a newer KJB sends", raw("""{"v":1,"i":"m","t":1,"k":"share","c":{"k":"artist","s":[{"t":"Harbour Lights","d":1}]}}""")),
        Case("a card without a song", raw("""{"v":1,"i":"m","t":1,"k":"share","c":{"k":"song","s":[]}}""")),
        Case("a card with one song that does not read", raw("""{"v":1,"i":"m","t":1,"k":"share","c":{"k":"album","s":[{"t":"Harbour Lights","d":1},{"t":"Salt Road","d":"1"}]}}""")),
        Case("a card whose note is a number", card(""","m":5""")),
        Case("a kind a newer KJB sends", raw("""{"v":1,"i":"m","t":1,"k":"newer","c":{"k":"song","s":[{"t":"Harbour Lights","d":1}]}}""")),
        Case("a version a newer KJB sends", raw("""{"v":2,"i":"m","t":1,"k":"share","c":{"k":"song","s":[{"t":"Harbour Lights","d":1}]}}""")),
        Case("a version that is no number", raw("""{"v":true,"i":"m","t":1,"k":"share","c":{"k":"song","s":[{"t":"Harbour Lights","d":1}]}}""")),
        Case("a message without its id", raw("""{"v":1,"t":1,"k":"share","c":{"k":"song","s":[{"t":"Harbour Lights","d":1}]}}""")),
        Case("no object", raw("[1]")),
        Case("no JSON", raw("Harbour Lights")),
        Case("no end", ByteArray(1024) { 'a'.code.toByte() }),
        Case("an end that is not the mark", raw("""{"v":1,"i":"m","t":1,"k":"share","c":{"k":"song","s":[{"t":"Harbour Lights","d":1}]}}""").map { if (it == 0x80.toByte()) 0x81.toByte() else it }.toByteArray()),
        Case("nothing but zeros", ByteArray(1024)),
        Case("a changed box", sent(Card(CardKind.SONG, listOf(harbour)))) { box -> box.copyOf().also { it[40] = (it[40].toInt() xor 1).toByte() } },
        Case("a box cut short", sent(Card(CardKind.SONG, listOf(harbour)))) { it.copyOf(it.size - 1) },
        Case("a box of a few bytes", sent(Card(CardKind.SONG, listOf(harbour)))) { it.copyOf(20) },
        Case("a box of nothing", sent(Card(CardKind.SONG, listOf(harbour)))) { ByteArray(0) },
        Case("a box of a newer format", sent(Card(CardKind.SONG, listOf(harbour)))) { box -> box.copyOf().also { it[0] = 2 } },
        Case("a box sealed with another key", sent(Card(CardKind.SONG, listOf(harbour)))) { HuddleCrypto.seal(ByteArray(32) { 1 }, sent(Card(CardKind.SONG, listOf(harbour))), kit.inBox.encodeToByteArray(), SecureRandom()) },
        Case("a box sealed for another mailbox", sent(Card(CardKind.SONG, listOf(harbour)))) { HuddleCrypto.seal(KEY, sent(Card(CardKind.SONG, listOf(harbour))), rook.inBox.encodeToByteArray(), SecureRandom()) },
    )

    @Test
    fun `the golden messages are what KJB seals today and say what Android's notification does`() {
        val golden = File("../iosApp/NotifyTests/messages.json")
        val made = File("build/notify-messages.json")
        val held = golden.takeIf(File::isFile)?.let { Json.parseToJsonElement(it.readText()).jsonObject }
        val boxes = held?.get("messages")?.jsonArray.orEmpty().map { it.jsonObject }.associateBy { it.said("what") }
        // Written again where a message or its words changed: a sealed box differs each time, so one that still opens to the same stays.
        val now = JsonObject(
            mapOf(
                "items" to JsonArray(listOf(false, true).map { JsonPrimitive(notifyItem(HuddleState(friends = listOf(kit, rook)), it.settings())) }),
                "inviteShownMs" to JsonPrimitive(INVITE_SHOWN_MS),
                "messages" to JsonArray(
                    cases.map { case ->
                        val box = boxes[case.what]?.said("data")?.takeIf { case.holds(it) } ?: HuddleCrypto.encode(HuddleCrypto.seal(KEY, case.plain, case.friend.inBox.encodeToByteArray(), SecureRandom()).let { case.spoil?.invoke(it) ?: it })
                        val words = words(case, box)
                        JsonObject(
                            mapOf(
                                "what" to JsonPrimitive(case.what), "box" to JsonPrimitive(case.friend.inBox), "item" to JsonPrimitive(if (case.chosen) 1 else 0), "data" to JsonPrimitive(box),
                                "title" to (words?.first?.let(::JsonPrimitive) ?: JsonNull), "body" to (words?.second?.let(::JsonPrimitive) ?: JsonNull),
                            ),
                        )
                    },
                ),
            ),
        )
        made.writeText(PRETTY.encodeToString(JsonObject.serializer(), now) + "\n")
        assertEquals("copy shared/${made.path} over it and run MessagesTest.swift", made.readText(), golden.takeIf(File::isFile)?.readText())
    }

    @Test
    fun `each kind of message says what it should`() {
        val said = cases.filter { it.spoil == null }.associate { it.what to words(it, HuddleCrypto.encode(HuddleCrypto.seal(KEY, it.plain, it.friend.inBox.encodeToByteArray(), SecureRandom()))) }
        assertEquals("Kit sent you a song" to "Harbour Lights\nfor the \"drive\"\uD83E\uDD18", said["a song with a note"])
        assertEquals("Kit sent you an album" to "Low Tide\nall of it", said["an album"])
        assertEquals("Kit sent you a playlist" to "Coast", said["a playlist"])
        assertEquals("Rookie sent you a song" to "Harbour Lights", said["a friend you named"])
        assertEquals("Kit sent you a song" to "Harbour Lights", said["a song file whose Camp has no id"])
        assertEquals("Kit started a Camp. Join?" to "Harbour Lights", said["a Camp"])
        assertEquals("Kit started a Camp. Join?" to "Harbour Lights", said["an open Camp with that setting on"])
        assertEquals("Kit asks for Harbour Lights again" to "Auk", said["an ask for a song again"])
        assertEquals("Kit wants your copy of Harbour Lights" to "Auk", said["a want of your copy"])
        for (none in listOf("a Camp's song file", "a Camp of a KJB before 4.4", "an open Camp with that setting off", "a want of your copy sent at once", "a need of a card's file", "a file now there", "a join", "a play", "a goodbye")) assertNull(none, said[none])
    }

    /** Whether [box] is this case's: it opens to the same, or is spoilt still. */
    private fun Case.holds(box: String): Boolean {
        val opened = HuddleCrypto.decode(box)?.let { HuddleCrypto.open(KEY, it, friend.inBox.encodeToByteArray()) }
        return if (spoil == null) opened.contentEquals(plain) else opened == null
    }

    /** Android's title and text (HuddlePush.kt) of what [box] holds, null for no notification. */
    private fun words(case: Case, box: String): Pair<String, String>? = runBlocking {
        val message = HuddleCrypto.decode(box)?.let { HuddleCrypto.open(KEY, it, case.friend.inBox.encodeToByteArray()) }?.let(Messages::decode) ?: return@runBlocking null
        val settings = case.chosen.settings()
        // As SongFiles keeps an ask with that setting on; the extension can't know whether you have the song.
        val asks = { listOfNotNull((message as? Message.CampSignal)?.song?.takeIf { settings.askFirst }?.let { ResendAsk(case.friend.id, it, hash = null, fileId = null, at = AT) }) }
        when (val notice = noticeOf(case.friend, message, asks) { settings.openCamps }) {
            is PushNotice.CampStarted -> string("huddle_camp_started", notice.name) to notice.song.title
            is PushNotice.CardSent -> string("huddle_sent_${notice.card.kind.name.lowercase()}", notice.name) to listOfNotNull(notice.card.name ?: notice.card.songs.first().title, notice.card.note).joinToString("\n")
            is PushNotice.SongAsked -> string(if (notice.copy) "huddle_file_wants" else "huddle_file_asks", notice.name, notice.song.title) to notice.song.artist.orEmpty()
            null -> null
        }
    }

    private fun Boolean.settings() = HuddleSettings(openCamps = this, askFirst = !this)

    private fun JsonObject.said(key: String) = getValue(key).jsonPrimitive.contentOrNull

    private companion object {
        const val AT = 1_765_000_000_000
        val KEY = ByteArray(32) { (it * 7).toByte() }
        val kit = Friend("f-kit", "Kit", "out-kit", "in-kit", "", HuddleCrypto.encode(KEY), "join-kit", addedAt = 1, level = Messages.CAMP_LEVEL)
        val rook = Friend("f-rook", "Rook", "out-rook", "in-rook", "", HuddleCrypto.encode(KEY), "join-rook", addedAt = 1, rename = "Rookie", level = Messages.CAMP_LEVEL - 1)
        val PRETTY = Json { prettyPrint = true }

        val strings: Map<String, String> = DocumentBuilderFactory.newInstance().newDocumentBuilder().parse(File("../app/src/main/res/values/strings_huddle.xml")).getElementsByTagName("string").let { all ->
            (0 until all.length).associate { all.item(it).attributes.getNamedItem("name").nodeValue to all.item(it).textContent.replace("\\'", "'") }
        }

        fun string(name: String, vararg with: String): String = strings.getValue(name).format(*with)
    }
}
