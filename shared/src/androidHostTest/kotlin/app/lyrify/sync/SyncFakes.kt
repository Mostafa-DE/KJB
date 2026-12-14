package app.lyrify.sync

import app.lyrify.huddle.ClockSample
import app.lyrify.huddle.HttpAnswer
import app.lyrify.huddle.HttpPort
import app.lyrify.huddle.HttpRequest
import app.lyrify.huddle.HuddleCrypto
import app.lyrify.reading.ShelfId
import app.lyrify.reading.Stamp
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import kotlinx.serialization.json.long
import okio.Buffer
import okio.ByteString
import okio.ByteString.Companion.toByteString
import java.security.SecureRandom

// The sync tests' world (plan 11, Y2a): an in-memory server that follows 3.7, and Wren's devices, each a SyncStore that
// merges elements by stamp as LibrarySync will. Made-up people only.

/** 2026-12-14 09:00 UTC, when every test starts. */
const val T0: Long = 1_797_238_800_000L
const val HOUR_MS: Long = 60 * 60 * 1000L
val CODE_KEYS: SyncKeys = SyncAccount.derive("legal winner thank year wave sausage worth useful", rounds = 1)!!.keys

/** A favouriteSongs (22) item in bucket [n] (3.5): zero record id, depth 8; the tests' element keys stand in for songKeys. */
fun bucket(n: Int): ByteArray = SyncCodec.info(0x22, ByteArray(16), byteArrayOf(8, n.toByte(), 0, 0, 0))

/**
 * Huddle's server as sync uses it (huddle-server/API.md, "Sync", from lane Y1a), in memory, on the shared clock [now]: a
 * pull's token and seq in its JSON body, a push's in its headers; seqs given in order, 409 `pull_first` unless the push's
 * X-Sync-Seq is the account's seq, 409 `key_changed` for an item of another [keyVersion], 400 for a nonzero `replaces`;
 * the head kept as pushed, each item's write time, and a device item named by the token that pushed it. The `var`s below
 * make it lie, as HeadTest needs; [before] answers first when it gives an answer.
 */
class FakeSyncServer : HttpPort {
    class Row(val id: ByteArray, val kind: Byte, val keyVersion: Int, val blob: ByteArray, val seq: Long, val writtenAt: Long, val device: ByteArray)

    var now: Long = T0
    var keyVersion: Int = 1
    var seq: Long = 0
    val rows = LinkedHashMap<ByteString, Row>()
    val history = ArrayList<Row>()
    val heads = ArrayList<ByteArray>()
    val requests = ArrayList<HttpRequest>()
    var pageItems: Int = Int.MAX_VALUE
    var before: (suspend (HttpRequest) -> HttpAnswer?)? = null
    var hidden: (Row) -> Boolean = { false }
    var replay: (List<Row>) -> List<Row> = { it }
    var blobOf: (Row) -> ByteArray = { it.blob }
    var deviceOf: (Row) -> ByteArray = { it.device }
    var headServed: () -> ByteArray? = { heads.lastOrNull() }
    var endAt: Long? = null
    var keepHead: Boolean = false
    var seqShift: Long = 0
    private val devices = HashMap<String, ByteArray>()
    private val random = SecureRandom()

    /** A new device token and its server device id, as `open` gives them (R9). */
    fun open(): Pair<ByteArray, ByteArray> {
        val token = ByteArray(32).also(random::nextBytes)
        val device = ByteArray(16).also(random::nextBytes)
        devices[HuddleCrypto.encode(token)] = device
        return token to device
    }

    fun pushes(): List<HttpRequest> = requests.filter { it.url.endsWith("/push") }

    fun pulls(): List<HttpRequest> = requests.filter { it.url.endsWith("/pull") }

    override suspend fun exchange(request: HttpRequest): HttpAnswer {
        requests += request
        before?.invoke(request)?.let { return it }
        if (request.url.endsWith("/pull")) {
            val ask = Json.parseToJsonElement(request.body!!.decodeToString()).jsonObject
            devices[ask.getValue("token").jsonPrimitive.content] ?: return error(401, "signed_out")
            return answer(200, pull(ask.getValue("after").jsonPrimitive.long))
        }
        val device = devices[request.headers["Authorization"]?.removePrefix("Bearer ")] ?: return error(401, "signed_out")
        if (request.headers.getValue("X-Sync-Seq").toLong() != seq) return error(409, "pull_first")
        return push(request.body!!, device)
    }

    private fun pull(after: Long): ByteArray {
        val end = endAt ?: seq
        val left = rows.values.filter { it.seq in (after + 1)..end && !hidden(it) }.sortedBy { it.seq }
        val page = left.take(pageItems)
        val more = page.size < left.size
        val served = replay(page)
        val out = Buffer().writeLong(if (more) page.last().seq else end).writeByte(if (more) 1 else 0).writeInt(served.size)
        served.forEach { row ->
            val blob = blobOf(row)
            out.write(row.id).writeByte(row.kind.toInt()).writeInt(row.keyVersion).writeLong(row.seq).writeLong(row.writtenAt)
                .write(if (row.kind == SyncCodec.DEVICE) deviceOf(row) else ByteArray(16)).writeInt(blob.size).write(blob)
        }
        val head = headServed() ?: ByteArray(0)
        return out.writeInt(head.size).write(head).readByteArray()
    }

    /** [plain] stored as the item made from [info] with a head that covers it, as a device of another KJB would push it. */
    fun stored(info: ByteArray, plain: ByteArray) {
        val random = SecureRandom()
        val id = SyncCodec.itemId(CODE_KEYS, info)
        val row = Row(id, info[0], 1, HuddleCrypto.seal(CODE_KEYS.records, plain, SyncCodec.aad(id, info[0], 1, null), random), ++seq, now, ByteArray(16))
        rows[id.toByteString()] = row
        history += row
        val items = rows.values.associate { it.id.toByteString() to SyncCodec.sha(it.blob) }
        heads += SyncCodec.sealHead(CODE_KEYS, 1, SyncHead(seq, items.size, SyncCodec.digest(CODE_KEYS, items), ByteArray(16), now), random)
    }

    private fun push(body: ByteArray, device: ByteArray): HttpAnswer {
        val read = Buffer().write(body)
        val items = List(read.readInt()) {
            val id = read.readByteArray(16)
            val kind = read.readByte()
            val keyVersion = read.readInt()
            if (keyVersion != this.keyVersion) return error(409, "key_changed")
            if (read.readByteArray(16).any { it != 0.toByte() }) return error(400, "bad_request")
            Row(id, kind, keyVersion, read.readByteArray(read.readInt().toLong()), seq + 1 + it, now, device)
        }
        val head = read.readByteArray(read.readInt().toLong())
        items.forEach { row ->
            rows[row.id.toByteString()] = row
            history += row
        }
        seq += items.size
        if (!keepHead) heads += head
        return answer(200, """{"seqs":${items.map { it.seq + seqShift }}}""".encodeToByteArray())
    }

    companion object {
        fun answer(status: Int, body: ByteArray = ByteArray(0), headers: Map<String, String> = emptyMap()): HttpAnswer = HttpAnswer.Answered(status, headers, body)

        /** An error as the server answers one: `{"error": "<code>"}`. */
        fun error(status: Int, code: String): HttpAnswer = answer(status, """{"error":"$code"}""".encodeToByteArray())

        /** The seq a pull asked after, from its JSON body. */
        fun after(pull: HttpRequest): Long = Json.parseToJsonElement(pull.body!!.decodeToString()).jsonObject.getValue("after").jsonPrimitive.long
    }
}

/**
 * One of Wren's devices on [server]: its synced copy (elements by item info, merged by stamp), its clock (wall clock
 * [wallSkew] off the world's, a monotonic clock from boot) and its loop. While not [online] nothing reaches the server.
 */
class FakeDevice(val server: FakeSyncServer, private val id: ShelfId, var wallSkew: Long = 0, private val wholeKinds: Set<Byte> = WHOLE_KINDS) : SyncStore {
    var online = true
    var pulledTo = 0L
    var verified = 0L
    val items = HashMap<ByteString, ByteString>()
    var held: Map<ByteString, HeldItem> = emptyMap()
    val library = LinkedHashMap<ByteString, MutableMap<String, JsonObject>>()
    val dirty = LinkedHashSet<ByteString>()
    val provisional = HashMap<Pair<ByteString, String>, Provisional>()
    val opaque = ArrayList<PulledItem>()
    val sent = ArrayList<Outgoing>()
    var applies = 0
    val applied = ArrayList<Long>()
    val log = ArrayList<String>()
    val token: ByteArray
    val serverDevice: ByteArray
    var sample: () -> ClockSample? = { ClockSample(ticks(), server.now.toDouble(), ticks()) }
    private var boot = 1
    private var bootAt = server.now
    private var clockState: SyncClock.ClockState? = null
    var clock = SyncClock(::wall, ::ticks, boot, null)
        private set
    private var loop: SyncLoop

    init {
        server.open().let { (token, device) ->
            this.token = token
            serverDevice = device
        }
        loop = newLoop()
    }

    fun wall(): Long = server.now + wallSkew

    fun ticks(): Long = (server.now - bootAt) * 1_000_000

    /** The phone restarts: a new boot, the monotonic clock from zero, the clock's last good sample kept (3.4 `meta`). */
    fun reboot() {
        clockState = clock.state
        boot++
        bootAt = server.now
        clock = SyncClock(::wall, ::ticks, boot, clockState)
        loop = newLoop()
    }

    suspend fun sync(): SyncResult = loop.sync()

    /** A local edit of [key] in the item made from [info], stamped now by the device's clock or at [at]. */
    fun edit(info: ByteArray, key: String, value: String, at: Long = clock.now()) {
        val where = info.toByteString()
        library.getOrPut(where) { LinkedHashMap() }[key] = element(value, at)
        clock.provisional()?.let { provisional[where to key] = it } ?: provisional.remove(where to key)
        dirty += where
    }

    fun value(info: ByteArray, key: String): String? = library[info.toByteString()]?.get(key)?.get("value")?.jsonPrimitive?.content

    fun element(value: String, at: Long): JsonObject = JsonObject(mapOf("value" to JsonPrimitive(value), "stamp" to JsonPrimitive("$at:${id.hex}")))

    override suspend fun state(): SyncState = SyncState(pulledTo, verified, items.toMap(), held)

    override suspend fun apply(pull: SyncPull) {
        applies++
        pull.items.forEach { pulled ->
            applied += pulled.item.seq
            items[pulled.item.id.toByteString()] = SyncCodec.sha(pulled.item.blob)
            pulled.elements?.let { merge(pulled.plain.info, it) } ?: opaque.add(pulled)
        }
        pull.due.forEach { merge(it.info, it.elements) }
        held = pull.held
        pulledTo = pull.pulledTo
        verified = pull.verified
    }

    override suspend fun outbox(): List<Outgoing> = dirty.map { Outgoing(it.toByteArray(), JsonObject(library.getValue(it))) }

    override suspend fun pushed(items: List<Pair<Outgoing, SyncItem>>, pulledTo: Long, verified: Long) {
        items.forEach { (out, item) ->
            sent += out
            this.items[item.id.toByteString()] = SyncCodec.sha(item.blob)
            dirty -= out.info.toByteString()
        }
        this.pulledTo = pulledTo
        this.verified = verified
    }

    override suspend fun restamp(at: (Provisional) -> Long) {
        provisional.forEach { (where, record) ->
            val elements = library.getValue(where.first)
            elements[where.second] = element(elements.getValue(where.second).getValue("value").jsonPrimitive.content, at(record))
        }
        provisional.clear()
    }

    private fun merge(info: ByteArray, elements: JsonObject) {
        val where = info.toByteString()
        val mine = library.getOrPut(where) { LinkedHashMap() }
        elements.forEach { (key, element) ->
            // A manifest's own fields are Y4b's; this fake merges element objects only.
            val incoming = element as? JsonObject ?: return@forEach
            if (mine[key]?.let { stampOf(it) < stampOf(incoming) } != false) {
                mine[key] = incoming
                provisional.remove(where to key)
            }
        }
    }

    private fun newLoop(): SyncLoop {
        val http = HttpPort { request -> if (online) server.exchange(request) else HttpAnswer.Failed("offline") }
        return SyncLoop("sync.example.org", "KJB test", http, SyncBinding(token, serverDevice, CODE_KEYS, 1), this, wholeKinds, clock, { if (online) sample() else null }, SecureRandom(), log::add)
    }

    companion object {
        fun stampOf(element: JsonObject): Stamp = element.getValue("stamp").jsonPrimitive.content.split(':').let { Stamp(it[0].toLong(), ShelfId(it[1])) }
    }
}

/** Wren's devices, each with its own KJB device id. */
/** The plan's whole kinds (3.5, "Where stamps sit"): settings 0x20, playlist 0x21 and device 0x0b. */
val WHOLE_KINDS: Set<Byte> = setOf(0x20, 0x21, SyncCodec.DEVICE)

fun wrens(server: FakeSyncServer, count: Int): List<FakeDevice> = List(count) { FakeDevice(server, ShelfId("%032x".format(it + 1))) }
