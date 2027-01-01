package app.lyrify.cast

import app.lyrify.overnight.AiRunLog
import java.io.Closeable
import java.io.IOException
import java.net.ConnectException
import java.net.DatagramPacket
import java.net.DatagramSocket
import java.net.Inet4Address
import java.net.InetAddress
import java.net.InetSocketAddress
import java.net.Socket
import java.net.SocketAddress
import java.net.SocketTimeoutException
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.CopyOnWriteArrayList
import java.util.concurrent.CopyOnWriteArraySet
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicLong
import kotlin.concurrent.thread
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.async
import kotlinx.coroutines.cancelAndJoin
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.last
import kotlinx.coroutines.launch
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeout
import kotlinx.coroutines.withTimeoutOrNull
import kotlinx.coroutines.yield
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertThrows
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder

/** The search for DLNA TVs, their descriptions and commands over real sockets, against TVs that live on 127.0.0.1 alone ([PretendTv]). */
class DlnaTest {
    @get:Rule
    val folder = TemporaryFolder()

    private val logged = CopyOnWriteArrayList<String>()
    private val open = CopyOnWriteArrayList<Closeable>()

    /** Every socket made, and whom each was to reach. */
    private val sockets = CopyOnWriteArrayList<Socket>()
    private val reached = CopyOnWriteArrayList<InetSocketAddress>()
    private val http = DlnaHttp {
        object : Socket() {
            override fun connect(endpoint: SocketAddress, timeout: Int) {
                reached += endpoint as InetSocketAddress
                super.connect(endpoint, timeout)
            }
        }.also(sockets::add)
    }

    @After
    fun close() = open.forEach(Closeable::close)

    private fun tv(tv: PretendTv) = tv.also(open::add)

    private fun looking(to: InetSocketAddress, collectMs: Long = 800, prefix: Int = 8, http: DlnaHttp = this.http, log: (String) -> Unit = logged::add) =
        dlnaDevices(LOOPBACK, prefix, http, bind = {}, to = to, collectMs = collectMs, log = log)

    private suspend fun found(tv: PretendTv) = looking(tv.searchedAt).last()

    private fun words(text: String): (Socket) -> Unit = { it.getOutputStream().write(text.toByteArray()) }

    private fun page(text: String) = words("HTTP/1.1 200 OK\r\nContent-Length: ${text.toByteArray().size}\r\n\r\n$text")

    private fun ip(text: String) = InetAddress.getByName(text) as Inet4Address

    // Search

    @Test
    fun `a search asks for players three times and for everything once, and finds a TV once`() = runBlocking {
        val tv = tv(PretendTv())
        assertEquals("Wren's room", found(tv).single().name)
        assertEquals(listOf(PLAYER, "ssdp:all", PLAYER, PLAYER), tv.searches.map { it.lines()[4].removePrefix("ST: ") })
        assertEquals(listOf("M-SEARCH * HTTP/1.1", "HOST: 127.0.0.1:${tv.searchedAt.port}", "MAN: \"ssdp:discover\"", "MX: 2"), tv.searches[0].lines().take(4))
        assertEquals(listOf("cast: a player found, pause true, jumps true, volume true", "cast: searched, 1 answers of players, 0 refused"), logged)
    }

    @Test
    fun `an answer that names another host, a name, another way than http, a user or nothing is refused, and nobody is asked`() = runBlocking {
        for (location in listOf<(String) -> String>(
            { it.replace("127.0.0.1", "127.0.0.2") },
            { it.replace("127.0.0.1", "localhost") },
            { it.replace("http:", "https:") },
            { it.replace("127.0.0.1", "wren@127.0.0.1") },
            { it.replace("127.0.0.1", "127.1") },
            { it.replace("127.0.0.1", "127.0.0.01") },
            { "" },
        )) {
            assertEquals(0, found(tv(PretendTv(locations = { listOf(location(it)) }))).size)
        }
        assertEquals("asked for a description", emptyList<InetSocketAddress>(), reached)
        assertEquals(List(7) { "cast: searched, 0 answers of players, 4 refused" }, logged)
    }

    @Test
    fun `a TV that says what it is in its USN alone, and one that hears only the ask for everything, are found`() = runBlocking {
        assertEquals("by its USN", 1, found(tv(PretendTv(kinds = { listOf("ssdp:all" to "::$PLAYER") }))).size)
        assertEquals("by the ask for everything", 1, found(tv(PretendTv(kinds = { if (it == "ssdp:all") listOf("upnp:rootdevice" to "", PLAYER to "") else emptyList() }))).size)
        assertEquals("what is no player", 0, found(tv(PretendTv(kinds = { listOf("ssdp:all" to "::urn:schemas-upnp-org:device:Basic:1") }))).size)
    }

    @Test
    fun `at home are private addresses of the phone's own subnet alone, and not the phone's own`() {
        val all = listOf("192.168.1.7", "192.168.2.7", "10.0.0.1", "172.16.0.1", "169.254.3.4", "192.168.1.5", "8.8.8.8", "127.0.0.1", "0.0.0.0")
        fun atHome(own: String, prefix: Int) = all.filter { isAtHome(ip(own), prefix, ip(it)) }
        assertEquals(listOf("192.168.1.7"), atHome("192.168.1.5", 24))
        assertEquals(listOf("192.168.1.7", "192.168.2.7"), atHome("192.168.1.5", 16))
        assertEquals("no private address, though on the subnet", emptyList<String>(), atHome("8.8.8.1", 24))
    }

    /** Answers the first search with 10 places at each of the addresses [hosts], over and over until [enough]; nobody is there. */
    private suspend fun flooded(hosts: IntRange, prefix: Int, enough: () -> Boolean) {
        val flood = DatagramSocket(InetSocketAddress(LOOPBACK, 0)).also(open::add)
        thread(isDaemon = true) {
            val packet = DatagramPacket(ByteArray(2_000), 2_000)
            flood.receive(packet)
            repeat(20) {
                if (it == 0 || !enough()) for (host in hosts) DatagramSocket(InetSocketAddress(ip("127.0.0.$host"), 0)).use { one ->
                    for (port in 1..10) {
                        val text = "HTTP/1.1 200 OK\r\nLOCATION: http://127.0.0.$host:$port/\r\nST: $PLAYER\r\n\r\n".toByteArray()
                        one.send(DatagramPacket(text, text.size, packet.socketAddress))
                    }
                }
                Thread.sleep(50)
            }
        }
        val nobody = DlnaHttp {
            object : Socket() {
                override fun connect(endpoint: SocketAddress, timeout: Int) {
                    reached += endpoint as InetSocketAddress
                    throw ConnectException()
                }
            }
        }
        looking(InetSocketAddress(LOOPBACK, flood.localPort), collectMs = 6_000, prefix = prefix, http = nobody).last()
    }

    @Test
    fun `of a flood of answers 8 of one address and 32 in all are read`() = runBlocking {
        flooded(1..6, prefix = 8) { reached.size >= 32 }
        assertEquals("descriptions asked for", 32, reached.size)
        assertEquals("of one address", 8, reached.groupBy { it.address }.values.maxOf { it.size })
    }

    @Test
    fun `an answer from another subnet is refused, whatever place it names`() = runBlocking {
        flooded(1..6, prefix = 30) { reached.size >= 24 }
        assertEquals("whom it asked", listOf("127.0.0.1", "127.0.0.2", "127.0.0.3"), reached.map { it.address.hostAddress }.distinct().sortedBy { it })
    }

    @Test
    fun `a TV that is described at two places is one, and two TVs at one address are two`() = runBlocking {
        val kit = tv(PretendTv(id = "uuid:kit", name = "Kit"))
        val rook = tv(PretendTv(id = "uuid:rook", name = "Rook", locations = { own -> listOf(own, "$own?again", "${kit.base}/description.xml") }))
        assertEquals("the TVs found", listOf("Kit", "Rook"), found(rook).mapNotNull { it.name }.sorted())
        assertEquals("its two descriptions and the other's", 3, logged.count { "a player found" in it })
    }

    @Test
    fun `a TV is known again by its address and model when its id is new, and by its id or name among several`() {
        val control = DlnaService("t", placeOf("http://10.0.0.7/a", ip("10.0.0.7"))!!, null)
        fun device(id: String?, name: String = "Wren", model: String = "Lantern", address: String = "10.0.0.7") = DlnaDevice(ip(address), id, name, "Made", model, control, null, null, null, 100)
        val was = device("uuid:1")
        val new = device("uuid:2")
        assertEquals("by its address and model", new, listOf(device("uuid:3", model = "Bell"), device("uuid:1", address = "10.0.0.8"), new).again(was))
        assertNull("another model, and another address with the same id", listOf(device("uuid:1", model = "Bell"), device("uuid:1", address = "10.0.0.8")).again(was))
        val same = device("uuid:1", name = "Auk")
        assertEquals("by its id", same, listOf(new, same).again(was))
        assertEquals("by its name", new, listOf(device("uuid:4", name = "Auk"), new).again(was))
    }

    @Test
    fun `TVs whose answers or descriptions are broken, or never come, keep no other one waiting`() = runBlocking {
        val bad = listOf(tv(PretendTv(page = words("nonsense\r\n\r\n"))), tv(PretendTv(page = page("<root><device>"))), tv(PretendTv(page = { Thread.sleep(20_000) })))
        val good = tv(
            PretendTv(
                noise = listOf(ByteArray(0), ByteArray(300) { it.toByte() }, "HTTP/1.1 200 OK".toByteArray(), "HTTP/1.1 200 OK\r\nST: urn:schemas-upnp-org:device:MediaRenderer:1\r\nLOCATION: %%\r\n\r\n".toByteArray()),
                locations = { own -> bad.map { "${it.base}/description.xml" } + "http://127.0.0.1:1/" + own },
            ),
        )
        assertEquals("Wren's room", withTimeoutOrNull(20_000) { looking(good.searchedAt).first { it.isNotEmpty() } }?.single()?.name)
        assertEquals("found while the slow one is still waited for", 0, logged.count { "SocketTimeoutException" in it })
        logged.clear()
        assertEquals("the good one, to the end", 1, found(good).size)
        assertEquals(
            listOf("ConnectException", "NO_HTTP", "NO_XML", "SocketTimeoutException"),
            logged.filter { "not read" in it }.map { it.substringAfter("not read, ") }.sorted(),
        )
    }

    // Description

    @Test
    fun `a TV is described with what it can do, also in chunks, by HTTP 1_0 and by a URLBase, and one of those elsewhere counts for nothing`() = runBlocking {
        for (tv in listOf(PretendTv(), PretendTv(chunked = true), PretendTv(old = true), PretendTv(urlBase = { "$it/dir/" })).map(::tv)) {
            val device = found(tv).single()
            assertEquals(listOf("Wren's room", "Made & Up", "Lantern", "uuid:made-up"), listOf(device.name, device.maker, device.model, device.id))
            assertEquals("${tv.base}/dir/av", device.transport.control.url)
            assertEquals(listOf(true, true, true), listOf(device.pauses, device.jumps, device.hasVolume))
            assertEquals(60, device.loudest)
        }
        assertEquals(LOOPBACK, found(tv(PretendTv(urlBase = { "http://127.0.0.2/" }))).single().transport.control.host)
        assertTrue("$reached", reached.all { it.address == LOOPBACK })
    }

    @Test
    fun `what a TV lacks is read from its own words`() = runBlocking {
        val device = found(tv(PretendTv(pause = false, volumes = false, jumps = false))).single()
        assertEquals(listOf(false, false, false), listOf(device.pauses, device.jumps, device.hasVolume))
    }

    @Test
    fun `a TV's name is one short line without marks that turn text around, and none when nothing is left`() = runBlocking {
        val turned = found(tv(PretendTv(name = "\u202E Wren's\r\n\troom\u0007\u2067 ${"x".repeat(200)}"))).single()
        assertEquals("Wren's room ${"x".repeat(52)}", turned.name)
        assertNull(found(tv(PretendTv(name = "\u200F\u200B\u2060\uFEFF\u3164\u115F\u2800\u0001\n"))).single().name)
        val twin = found(tv(PretendTv(name = "Wren\u200B's\uFEFF room", id = "uuid:\u202E${"7".repeat(100)}", loudest = "2147483647"))).single()
        assertEquals("no twin that only looks the same", listOf("Wren's room", "uuid:${"7".repeat(59)}"), listOf(twin.name, twin.id))
        assertEquals("a volume that can be reckoned with", 1_000, twin.loudest)
    }

    @Test
    fun `an and that stands raw loses no TV, and one written well stays as it is`() = runBlocking {
        val found = found(tv(PretendTv(name = "Tom & Kit &amp; Wren&#39;s &nbsp;", more = "<modelURL>http://x/?a=1&b=2&amp;c=3</modelURL>")))
        assertEquals("the TV found", listOf("Tom & Kit & Wren's &nbsp;"), found.map { it.name })
        assertThrows("too many of them", DlnaFailure::class.java) { DlnaXml.of("<a>${"&".repeat(1_001)}</a>") }
        assertEquals("CDATA is as it is", "a &amp; b & c", DlnaXml.of("<a><![CDATA[a &amp; b & c]]></a>").text)
    }

    @Test
    fun `a TV that takes its commands on another host, or by a service that is none, is not found, and nobody else is asked`() = runBlocking {
        for (tv in listOf(PretendTv(control = "http://127.0.0.2:80/av"), PretendTv(transport = "urn:schemas-upnp-org:service:AVTransport:1\"&#13;&#10;X: 1"))) {
            logged.clear()
            assertEquals("a TV to command", 0, found(tv(tv)).size)
            assertEquals(listOf("cast: a player not read, NO_PLAYER"), logged.filter { "not read" in it })
        }
        assertTrue("$reached", reached.all { it.address == LOOPBACK })
    }

    @Test
    fun `a hostile description is refused, whatever it holds besides`() = runBlocking {
        val other = tv(PretendTv())
        val good = other.description()
        val hostile = listOf(
            "STATUS 302" to words("HTTP/1.1 302 Found\r\nLocation: ${other.base}/description.xml\r\nContent-Length: ${good.toByteArray().size}\r\n\r\n$good"),
            "DOCTYPE" to page(good.replace("<root", "<!DOCTYPE root [<!ENTITY b SYSTEM \"file:///etc/hostname\">]><root")),
            "TOO_LONG" to words("HTTP/1.1 200 OK\r\n\r\n$good${" ".repeat(300_000)}"),
            "TOO_LONG" to words("HTTP/1.1 200 OK\r\nContent-Length: 99999999999\r\n\r\n$good"),
            "TOO_LONG" to words("HTTP/1.1 200 OK\r\nTransfer-Encoding: chunked\r\n\r\n7fffffffffffffff\r\n$good"),
            "TOO_LONG" to words("HTTP/1.1 200 OK\r\n${"X: 1\r\n".repeat(5_000)}\r\n$good"),
            "CUT_SHORT" to words("HTTP/1.1 200 OK\r\nContent-Length: 9000\r\n\r\n$good"),
            "NO_XML" to page("<a>".repeat(5_000)),
            "NO_XML" to page(good.replace("<serviceList>", "${"<a/>".repeat(20_000)}<serviceList>")),
            "NO_XML" to page(good.replace("</root>", "")),
            "NO_HTTP" to words("hello\r\n\r\n$good"),
        )
        for ((why, page) in hostile) {
            logged.clear()
            assertEquals("a TV found in spite of $why", 0, found(tv(PretendTv(page = page))).size)
            assertEquals(listOf("cast: a player not read, $why"), logged.filter { "not read" in it })
        }
        assertTrue("$reached", reached.all { it.address == LOOPBACK })
    }

    @Test
    fun `a phone without a subnet searches for nothing`() {
        for (prefix in listOf(0, 33)) assertThrows("$prefix", IllegalArgumentException::class.java) { runBlocking { looking(InetSocketAddress(LOOPBACK, 1), prefix = prefix).last() } }
    }

    @Test
    fun `an answer that says no length and never ends is no answer, however much of it came`() {
        val holds = tv(PretendTv(page = { socket ->
            words("HTTP/1.1 200 OK\r\n\r\nhalf of")(socket)
            Thread.sleep(3_000)
        }))
        assertThrows(SocketTimeoutException::class.java) { runBlocking { http.ask(placeOf("${holds.base}/", LOOPBACK)!!, limitMs = 500) } }
    }

    @Test
    fun `a TV that doesn't read what it is told has its time in all too`() {
        val deaf = tv(PretendTv(page = { Thread.sleep(20_000) }, readsHead = false))
        val began = System.nanoTime()
        assertThrows(IOException::class.java) { runBlocking { http.ask(placeOf("${deaf.base}/", LOOPBACK)!!, post = "x".repeat(20_000_000), limitMs = 500) } }
        val took = TimeUnit.NANOSECONDS.toMillis(System.nanoTime() - began)
        assertTrue("$took ms", took in 450..10_000)
    }

    @Test
    fun `an answer that drips has its time in all`() {
        val drips = tv(PretendTv(page = { socket ->
            socket.getOutputStream().write("HTTP/1.1 200 OK\r\n\r\n".toByteArray())
            repeat(60) {
                socket.getOutputStream().write(1)
                Thread.sleep(50)
            }
        }))
        val began = System.nanoTime()
        assertThrows(IOException::class.java) { runBlocking { http.ask(placeOf("${drips.base}/", LOOPBACK)!!, limitMs = 500) } }
        val took = TimeUnit.NANOSECONDS.toMillis(System.nanoTime() - began)
        assertTrue("$took ms", took in 450..10_000)
    }

    @Test
    fun `a search, a slow description and a command waited for end at once, and their connections with them`() = runBlocking {
        val slow = tv(PretendTv(page = { Thread.sleep(20_000) }))
        val asks = tv(PretendTv(yesAfterMs = 20_000))
        val player = DlnaPlayer(http, found(asks).single(), clock, logged::add)
        val server = server()
        for (waits in listOf<suspend () -> Unit>({ looking(slow.searchedAt, collectMs = 60_000).last() }, { player.start(song(server), 0) })) {
            val before = sockets.size
            val job = launch(Dispatchers.Default) { waits() }
            withTimeout(20_000) { while (sockets.size == before || !sockets.last().isConnected) delay(10) }
            delay(200)
            val began = System.nanoTime()
            job.cancelAndJoin()
            val took = TimeUnit.NANOSECONDS.toMillis(System.nanoTime() - began)
            // A second, and room for a busy machine.
            assertTrue("ended after $took ms", took < 1_000 + 3_000)
            assertNotNull("its connection is closed", withTimeoutOrNull(4_000 - took) { while (!sockets.last().isClosed) delay(10) })
        }
    }

    // Commands

    private val clock = { System.nanoTime() / 1_000_000 }

    /** To a TV that takes its time for each connection. */
    private fun slowly(waits: () -> Long) = DlnaHttp {
        object : Socket() {
            override fun connect(endpoint: SocketAddress, timeout: Int) {
                Thread.sleep(waits())
                super.connect(endpoint, timeout)
            }
        }
    }

    private fun server() = SongServer(LOOPBACK, LOOPBACK, log = {}).also(open::add)

    private fun song(server: SongServer, title: String = "Paper Lantern", type: String = "audio/mpeg", artist: String? = "Wren") =
        TvSong(7, server.song(CastFile(type, 9_000, { 9_000 }) { ByteArray(9_000).inputStream() }), type, title, artist, null, null, 45_000)

    @Test
    fun `a song is loaded, played, paused, moved in and stopped, and its words arrive whole`() = runBlocking {
        val tv = tv(PretendTv())
        val player = DlnaPlayer(http, found(tv).single(), clock, logged::add)
        val song = song(server(), title = "Kit & \"Rook\" <3 'live'\u0001")
        assertTrue("silent before it", player.start(song, 0))
        assertEquals(listOf(9_000), tv.read)
        val shown = tv.shown.single()
        assertEquals(listOf("Kit & \"Rook\" <3 'live'", "Wren"), listOf("title", "artist").map { shown.all(it).single().text })
        assertEquals("no album is said where there is none", 0, shown.all("album").size)
        suspend fun look() = player.see().first!!
        assertEquals(listOf("PLAYING", song.url, 44_000L), look().let { listOf(it.state, it.url, it.durationMs) })
        player.pause()
        assertEquals("PAUSED_PLAYBACK", look().state)
        player.seek(25_000)
        assertEquals(25_000L, look().positionMs)
        player.play()
        assertEquals("PLAYING", look().state)
        player.stop()
        assertEquals("STOPPED", look().state)
        assertEquals(30, player.volume())
        assertEquals(listOf(25, 60, 0), listOf(25, 61, -1).map { player.setVolume(it).let { tv.volume } })
        assertEquals(setOf("audio/mpeg", "audio/x-flac", "audio/l16"), player.types())
    }

    @Test
    fun `a song's endless words are cut, and never in the middle of a character`() = runBlocking {
        val tv = tv(PretendTv())
        DlnaPlayer(http, found(tv).single(), clock, logged::add).start(song(server(), title = "x".repeat(299) + "\uD83C\uDFB5".repeat(100_000), artist = "&".repeat(400)), 0)
        assertEquals(listOf("x".repeat(299), "&".repeat(300)), listOf("title", "artist").map { tv.shown.single().all(it).single().text })
    }

    @Test
    fun `a TV that doesn't tell the song's place, or not in time, still says whether it plays`() = runBlocking {
        for (place in listOf<(Socket) -> Unit>(words("HTTP/1.1 500 No\r\nContent-Length: 0\r\n\r\n"), { Thread.sleep(20_000) })) {
            val player = DlnaPlayer(http, found(tv(PretendTv(place = place))).single(), clock, logged::add)
            player.start(song(server()), 0)
            val look = player.see().first
            assertEquals("what it still says", listOf("PLAYING", null, null), listOf(look?.state, look?.url, look?.positionMs))
        }
    }

    @Test
    fun `of an endless address the TV tells only the first 2048 characters are kept`() = runBlocking {
        val url = "http://127.0.0.1:4000/" + "x".repeat(200_000)
        val place = page("<Envelope><Body><GetPositionInfoResponse><TrackURI>$url</TrackURI><RelTime>0:00:07</RelTime></GetPositionInfoResponse></Body></Envelope>")
        val look = DlnaPlayer(http, found(tv(PretendTv(place = place))).single(), clock, logged::add).see().first!!
        assertEquals("the place, and how much of the address", 7_000L to 2_048, look.positionMs to look.url!!.length)
        assertTrue("its beginning", url.startsWith(look.url))
    }

    @Test
    fun `an answer of opening tags alone is read in no time`() = runBlocking {
        val tags = "<TrackMetaData>".repeat(17_000)
        val player = DlnaPlayer(http, found(tv(PretendTv(answer = page(tags)))).single(), clock, logged::add)
        val began = System.nanoTime()
        repeat(4) { assertNull(player.see().first) }
        val took = TimeUnit.NANOSECONDS.toMillis(System.nanoTime() - began)
        assertTrue("read in $took ms", took < 4_000)
    }

    @Test
    fun `a no comes with its code, and a yes after 6 seconds is waited for`() = runBlocking {
        val tv = tv(PretendTv(yesAfterMs = 6_000, refuses = setOf("audio/flac"), pause = false, jumps = false))
        val player = DlnaPlayer(http, found(tv).single(), clock, logged::add)
        val server = server()
        player.start(song(server), 0)
        player.see()
        assertEquals("REFUSED 710", failure { player.seek(1_000) })
        assertEquals("REFUSED 401", failure(player::pause))
        assertEquals("REFUSED 716", failure { player.start(song(server, type = "audio/flac"), 0) })
    }

    @Test
    fun `a song waits for the TV's silence, and moves where it is to go once it plays`() = runBlocking {
        val tv = tv(PretendTv(stopsAfterMs = 1_000))
        val player = DlnaPlayer(http, found(tv).single(), clock, logged::add)
        player.start(song(server()), 0)
        tv.told.clear()
        assertTrue("silent before the second", player.start(song(server()), 25_000))
        val turns = tv.told.filterIndexed { index, word -> index == 0 || tv.told[index - 1] != word }
        assertEquals(listOf("Stop", "PLAYING", "STOPPED", "SetAVTransportURI", "Play", "Seek", "jumped"), turns)
        val (look, end) = player.see()
        assertEquals("where it is, and no end", listOf(true, null), listOf(look!!.positionMs!! in 25_000..35_000, end))
    }

    @Test
    fun `a TV that never falls silent gets its song all the same, and is said to`() = runBlocking {
        val player = DlnaPlayer(http, found(tv(PretendTv(stopsAfterMs = 60_000, jumps = false))).single(), clock, logged::add)
        player.start(song(server()), 0)
        val began = clock()
        assertFalse("silent", player.start(song(server()), 25_000))
        assertTrue("waited ${clock() - began} ms", clock() - began in 3_900..30_000)
    }

    @Test
    fun `no look comes between a jump and what the watch is told of it`() = runBlocking {
        val tv = tv(PretendTv(slow = mapOf("Seek" to 1_000)))
        val player = DlnaPlayer(http, found(tv).single(), clock, logged::add)
        player.start(song(server()), 0)
        tv.told.clear()
        val jump = launch(Dispatchers.Default) { player.seek(25_000) }
        withTimeout(10_000) { while (tv.told.isEmpty()) delay(10) }
        player.see()
        jump.join()
        assertEquals(listOf("Seek", "jumped", "PLAYING"), tv.told)
    }

    /** What came of [call]: the reason and code of a failure, null of none. */
    private suspend fun failure(call: suspend () -> Unit) = try {
        call()
        null
    } catch (e: DlnaFailure) {
        listOfNotNull(e.why, e.code).joinToString(" ")
    }

    /** Whether [call] fails as the TV doesn't answer; not when that takes far too long. */
    private suspend fun givenUp(call: suspend () -> Unit) = withTimeoutOrNull(18_000) { runCatching { call() }.exceptionOrNull() is SocketTimeoutException } ?: false

    /** What KJB itself may say meanwhile, and what the TV says once it did. */
    private val ownWords = listOf<Pair<String, suspend DlnaPlayer.() -> Unit>>("STOPPED" to { stop() }, "PAUSED_PLAYBACK" to { pause() })

    @Test
    fun `KJB's own stop or pause gives a start up, whatever the TV is at`() = runBlocking {
        for ((says, command) in ownWords) for ((at, slow) in listOf("SetAVTransportURI" to 1_000L, "Play" to 1_000L, "SetAVTransportURI done" to 0L, "Play done" to 0L)) {
            val tv = tv(PretendTv(slow = mapOf(at to slow)))
            val device = found(tv).single()
            lateinit var player: DlnaPlayer
            player = DlnaPlayer(http, device, clock) { line -> if (slow == 0L && at in line) runBlocking { failure { player.command() } } }
            val start = async(Dispatchers.Default) { failure { player.start(song(server()), 0) } }
            if (slow > 0) {
                withTimeout(10_000) { while (at !in tv.told) delay(10) }
                failure { player.command() }
            }
            val why = start.await()
            delay(200)
            assertEquals("$says at $at", listOf("STOPPED", "GIVEN_UP", null), listOf(tv.says, why, player.see().second))
        }
    }

    @Test
    fun `another song gives up the start before it`() = runBlocking {
        val tv = tv(PretendTv(slow = mapOf("Play" to 1_000)))
        val player = DlnaPlayer(http, found(tv).single(), clock, logged::add)
        val first = async(Dispatchers.Default) { failure { player.start(song(server()), 0) } }
        withTimeout(10_000) { while ("Play" !in tv.told) delay(10) }
        val second = song(server())
        assertNull("the second", failure { player.start(second, 0) })
        assertEquals("the first, and what plays", listOf("GIVEN_UP", second.url), listOf(first.await(), player.see().first?.url))
    }

    @Test
    fun `a stop and a pause win over a play that still waits its turn`() = runBlocking {
        for ((says, command) in ownWords) {
            val tv = tv(PretendTv(slow = mapOf("GetTransportInfo" to 1_000)))
            val player = DlnaPlayer(http, found(tv).single(), clock, logged::add)
            player.start(song(server()), 0)
            player.pause()
            val look = launch(Dispatchers.Default) { player.see() }
            delay(300)
            val play = launch(Dispatchers.Default) { failure(player::play) }
            delay(300)
            player.command()
            look.join()
            play.join()
            assertEquals("and no Play but the start's", listOf(says, 1), listOf(tv.says, tv.told.count { it == "Play" }))
        }
    }

    @Test
    fun `nothing is sent and the caller told when no song of KJB's is on`() = runBlocking {
        val tv = tv(PretendTv(slow = mapOf("SetAVTransportURI" to 1_000)))
        val player = DlnaPlayer(http, found(tv).single(), clock, logged::add)
        player.start(song(server()), 42_000)
        tv.told.clear()
        val next = async(Dispatchers.Default) { failure { player.start(song(server()), 0) } }
        withTimeout(10_000) { while ("SetAVTransportURI" !in tv.told) delay(10) }
        player.pause()
        assertEquals("a pause and a play during a start", false, player.play())
        assertEquals("GIVEN_UP", next.await())
        player.start(song(server()), 42_000)
        player.stop()
        assertEquals("after a stop", false to false, player.play() to player.seek(1_000))
        player.start(song(server()), 42_000)
        player.see()
        tv.ends()
        withTimeout(10_000) { while (player.see().second == null) delay(10) }
        assertEquals("after an end", false to false, player.play() to player.seek(1_000))
        assertEquals("the starts' own alone", listOf(2, 2), listOf("Play", "Seek").map { word -> tv.told.count { it == word } })
    }

    @Test
    fun `a start and a jump that are out of date when their turn comes send nothing`() = runBlocking {
        val tv = tv(PretendTv(slow = mapOf("GetTransportInfo" to 500)))
        val player = DlnaPlayer(http, found(tv).single(), clock, logged::add)
        player.start(song(server()), 0)
        tv.told.clear()
        val look = launch { player.see() }
        yield()
        val old = listOf<suspend () -> Unit>({ player.seek(25_000) }, { player.play() }, { player.start(song(server()), 0) }).map { async { failure(it) } }
        yield()
        player.start(song(server()), 0)
        look.join()
        assertEquals("the old ones", List(3) { "GIVEN_UP" }, old.map { it.await() })
        assertEquals("the new one's alone", listOf("Stop", "SetAVTransportURI", "Play"), tv.told.filter { it !in setOf("PLAYING", "STOPPED") })
        assertEquals("PLAYING", player.see().first?.state)
    }

    @Test
    fun `a song picked after a stop doesn't wait for the yes to the one before it`() = runBlocking {
        val tv = tv(PretendTv(slow = mapOf("Play" to 30_000)))
        val player = DlnaPlayer(http, found(tv).single(), clock, logged::add)
        val old = launch(Dispatchers.Default) { runCatching { player.start(song(server()), 0) } }
        withTimeout(10_000) { while ("Play" !in tv.told) delay(10) }
        player.stop()
        val began = clock()
        old.cancel()
        val next = launch(Dispatchers.Default) { failure { player.start(song(server()), 0) } }
        withTimeoutOrNull(20_000) { while (tv.told.count { it == "SetAVTransportURI" } < 2) delay(10) }
        assertTrue("after ${clock() - began} ms", clock() - began < 15_000)
        next.cancelAndJoin()
    }

    @Test
    fun `a play without an answer is followed by a stop, or by the pause that came meanwhile`() = runBlocking {
        val tv = tv(PretendTv(hangsUp = setOf("Play")))
        assertEquals("CUT_SHORT", failure { DlnaPlayer(http, found(tv).single(), clock, logged::add).start(song(server()), 0) })
        assertEquals("STOPPED", tv.says)
        val hangsUp = CopyOnWriteArraySet<String>()
        val slow = ConcurrentHashMap<String, Long>()
        val other = tv(PretendTv(hangsUp = hangsUp, slow = slow))
        val player = DlnaPlayer(http, found(other).single(), clock, logged::add)
        player.start(song(server()), 0)
        player.pause()
        hangsUp += "Play"
        slow["Play"] = 1_000
        val play = async(Dispatchers.Default) { failure { player.play() } }
        withTimeout(10_000) { while (other.told.count { it == "Play" } < 2) delay(10) }
        player.pause()
        assertEquals("CUT_SHORT" to "PAUSED_PLAYBACK", play.await() to other.says)
    }

    @Test
    fun `a TV that can't be reached is tried once, for 5 seconds`() = runBlocking {
        val limits = CopyOnWriteArrayList<Int>()
        val nowhere = DlnaHttp {
            object : Socket() {
                override fun connect(endpoint: SocketAddress, timeout: Int) {
                    limits += timeout
                    throw SocketTimeoutException()
                }
            }
        }
        val player = DlnaPlayer(nowhere, found(tv(PretendTv())).single(), clock, logged::add)
        val failed = runCatching { player.start(song(server()), 0) }.exceptionOrNull()
        assertEquals(listOf(5_000) to ConnectException::class, limits to failed!!::class)
    }

    @Test
    fun `KJB's own stop or pause that is slow to arrive doesn't hit the next song`() = runBlocking {
        for ((says, command) in ownWords) {
            val slow = ConcurrentHashMap<String, Long>()
            val tv = tv(PretendTv(slow = slow))
            val player = DlnaPlayer(http, found(tv).single(), clock, logged::add)
            player.start(song(server()), 0)
            tv.told.clear()
            listOf("Stop", "Pause").associateWithTo(slow) { 1_500L }
            val own = launch(Dispatchers.Default) { player.command() }
            withTimeout(10_000) { while (tv.told.isEmpty()) delay(10) }
            slow.clear()
            player.start(song(server()), 0)
            own.join()
            assertEquals("after a late $says", "PLAYING", tv.says)
        }
    }

    @Test
    fun `a TV that never answers KJB's stop or pause leaves one line for each`() = runBlocking {
        val player = DlnaPlayer(slowly { 300 }, found(tv(PretendTv(slow = mapOf("Stop" to 60_000, "Pause" to 60_000)))).single(), clock, logged::add)
        logged.clear()
        val began = clock()
        val failed = ownWords.map { (_, command) -> async(Dispatchers.Default) { givenUp { player.command() } } }.map { it.await() }
        assertTrue("after ${clock() - began} ms", clock() - began in 4_900..15_000)
        val lines = listOf("Pause", "Stop").map { "cast: $it failed, # ms, SocketTimeoutException" }
        assertEquals("thrown, and logged", listOf(true, true) to lines, failed to logged.map { it.replace(Regex("\\d+"), "#") }.sorted())
    }

    @Test
    fun `KJB's own stop or pause has 5 seconds in all, and none hits the next song`() = runBlocking {
        for ((says, command) in ownWords) {
            val slow = ConcurrentHashMap<String, Long>()
            val connects = AtomicLong()
            val tv = tv(PretendTv(slow = slow, drops = true))
            val player = DlnaPlayer(slowly { connects.getAndSet(0) }, found(tv).single(), clock, logged::add)
            player.start(song(server()), 0)
            tv.told.clear()
            listOf("Stop", "Pause").associateWithTo(slow) { 4_000L }
            connects.set(3_000)
            launch(Dispatchers.Default) { runCatching { player.command() } }
            withTimeout(10_000) { while (connects.get() > 0) delay(10) }
            val next = launch(Dispatchers.Default) { player.start(song(server()), 0) }
            withTimeout(10_000) { while (tv.told.isEmpty()) delay(10) }
            slow.clear()
            next.join()
            withTimeoutOrNull(10_000) { while ("dropped" !in tv.told) delay(10) }
            assertEquals("after a $says that is over, and that the TV dropped", "PLAYING" to true, tv.says to ("dropped" in tv.told))
        }
    }

    @Test
    fun `where the song is to go changes while the TV loads and refuses it`() = runBlocking {
        val player = DlnaPlayer(http, found(tv(PretendTv(loadsMs = 1_000))).single(), clock, logged::add)
        player.start(song(server()), 10_000)
        val refused = failure { player.seek(30_000) }
        delay(1_100)
        player.see()
        assertEquals(null to true, refused to (player.see().first!!.positionMs!! >= 30_000))
    }

    @Test
    fun `near the end KJB's own stop is no end, also for a look under way, and the song's own is told once`() = runBlocking {
        var now = 0L
        suspend fun nearEnd(tv: PretendTv) = DlnaPlayer(http, found(tv).single(), { now }, logged::add).also {
            now = 0
            it.start(song(server()), 42_000)
            now = 11_000
            assertEquals("plays", null to "PLAYING", it.see().let { (look, end) -> end to look?.state })
        }
        val stopped = nearEnd(tv(PretendTv()))
        stopped.stop()
        assertNull("after a stop", stopped.see().second)
        val looking = nearEnd(tv(PretendTv(slow = mapOf("GetTransportInfo" to 1_000))))
        val look = async(Dispatchers.Default) { looking.see() }
        delay(300)
        looking.stop()
        assertEquals("under way", null to "STOPPED", look.await().let { (look, end) -> end to look?.state })
        val tv = tv(PretendTv())
        val ended = nearEnd(tv)
        tv.ends()
        assertEquals("its own end", listOf(DlnaEnd.NEXT, null), List(2) { ended.see().second })
    }

    @Test
    fun `a song is sent to a TV that refuses the first look, never answers a stop or never says what it does`() = runBlocking {
        for ((quiet, tv) in listOf(true to PretendTv(refusesLooks = 1), true to PretendTv(slow = mapOf("Stop" to 60_000)), false to PretendTv(slow = mapOf("GetTransportInfo" to 60_000)))) {
            val player = DlnaPlayer(http, found(tv(tv)).single(), clock, logged::add)
            val began = clock()
            val silent = try {
                player.start(song(server()), 0)
            } catch (e: IOException) {
                e.inShort
            }
            assertEquals("silent, and its song", listOf(quiet, "PLAYING"), listOf(silent, tv.says))
            assertTrue("${clock() - began} ms", clock() - began < 18_000)
        }
    }

    @Test
    fun `a TV that can't be reached for one look after its stop gets its song`() = runBlocking {
        val tv = tv(PretendTv())
        var connects = 0
        val once = DlnaHttp {
            object : Socket() {
                override fun connect(endpoint: SocketAddress, timeout: Int) {
                    if (++connects == 2) throw ConnectException()
                    super.connect(endpoint, timeout)
                }
            }
        }
        val silent = runCatching { DlnaPlayer(once, found(tv).single(), clock, logged::add).start(song(server()), 0) }.getOrNull()
        assertEquals("silent, and its song", true to "PLAYING", silent to tv.says)
    }

    /** A TV that does what [held] names only once told to, and KJB's song on it, 3 seconds before its end; the time is [now]'s. */
    private suspend fun nearEnd(held: ConcurrentHashMap<String, CountDownLatch>, now: AtomicLong, http: DlnaHttp = this.http, noTo: Set<String> = emptySet()): Pair<PretendTv, DlnaPlayer> {
        held.clear()
        now.set(0)
        val tv = tv(PretendTv(held = held, noTo = noTo))
        val player = DlnaPlayer(http, found(tv).single(), now::get, logged::add)
        player.start(song(server()), 42_000)
        now.set(1_000)
        player.see()
        return tv to player
    }

    /** What it says in the 3 looks after the song stopped on [tv]. */
    private suspend fun DlnaPlayer.endOf(tv: PretendTv, now: AtomicLong): DlnaEnd? {
        tv.ends()
        return List(3) {
            now.addAndGet(1_000)
            see().second
        }.firstNotNullOfOrNull { it }
    }

    @Test
    fun `a pause counts from the TV's yes too, unless the person pressed play since`() = runBlocking {
        val now = AtomicLong()
        val held = ConcurrentHashMap<String, CountDownLatch>()
        suspend fun PretendTv.told(action: String, times: Int = 1) = withTimeout(10_000) { while (told.count { it == action } < times) delay(10) }

        val (late, player) = nearEnd(held, now)
        val yes = CountDownLatch(1).also { held["Pause"] = it }
        val pause = launch(Dispatchers.Default) { player.pause() }
        late.told("Pause")
        now.set(4_000)
        assertEquals("still plays", "PLAYING", player.see().first?.state)
        yes.countDown()
        pause.join()
        assertEquals("stopped after a yes that came late", DlnaEnd.STOPPED, player.endOf(late, now))

        val (none, stops) = nearEnd(held, now)
        val never = CountDownLatch(1).also { held["Pause"] = it }
        val before = launch(Dispatchers.Default) { stops.pause() }
        none.told("Pause")
        assertEquals("stopped before the yes", DlnaEnd.STOPPED, stops.endOf(none, now))
        never.countDown()
        before.join()

        val (twice, second) = nearEnd(held, now)
        val played = CountDownLatch(1).also { held["Play"] = it }
        val play = launch(Dispatchers.Default) { second.play() }
        twice.told("Play", times = 2)
        second.pause()
        now.set(11_000)
        played.countDown()
        play.join()
        twice.plays()
        assertEquals("still plays", "PLAYING", second.see().first?.state)
        assertEquals("stopped after the pause that a late play had to be sent", DlnaEnd.STOPPED, second.endOf(twice, now))

        val (on, third) = nearEnd(held, now)
        val old = CountDownLatch(1).also { held["Pause"] = it }
        val paused = launch(Dispatchers.Default) { third.pause() }
        on.told("Pause")
        third.play()
        old.countDown()
        paused.join()
        assertEquals("played on since", DlnaEnd.NEXT, third.endOf(on, now))
    }

    @Test
    fun `a pause without an answer counts for 15 seconds more, as the TV may still do it`() = runBlocking {
        val now = AtomicLong()
        val held = ConcurrentHashMap<String, CountDownLatch>()
        for ((says, gapMs, end) in listOf(Triple("does it late", 1_000L, DlnaEnd.STOPPED), Triple("never does it", 20_000L, DlnaEnd.NEXT))) {
            val connects = AtomicLong()
            val (tv, player) = nearEnd(held, now, slowly { connects.getAndSet(0) })
            held["Pause"] = CountDownLatch(1)
            connects.set(2_000)
            val pause = async(Dispatchers.Default) { givenUp { player.pause() } }
            withTimeout(10_000) { while ("Pause" !in tv.told) delay(10) }
            now.set(4_000)
            assertEquals("still plays", "PLAYING", player.see().first?.state)
            now.set(6_000)
            assertTrue("given up", pause.await())
            now.addAndGet(gapMs)
            assertEquals("a TV that $says", end, player.endOf(tv, now))
        }
        val (tv, player) = nearEnd(held, now)
        val played = CountDownLatch(1).also { held["Play"] = it }
        val play = async(Dispatchers.Default) { givenUp { player.play() } }
        withTimeout(10_000) { while (tv.told.count { it == "Play" } < 2) delay(10) }
        // Answered at once, so that only the one the late play has to be sent stays without an answer.
        player.pause()
        held["Pause"] = CountDownLatch(1)
        now.set(4_000)
        played.countDown()
        assertTrue("the pause was answered, and the one that the late play had to be sent given up", play.await())
        now.set(7_000)
        assertEquals("still plays", "PLAYING", player.also { tv.plays() }.see().first?.state)
        assertEquals("and stopped", DlnaEnd.STOPPED, player.endOf(tv, now))

        val (on, other) = nearEnd(held, now)
        held["Pause"] = CountDownLatch(1)
        val old = async(Dispatchers.Default) { givenUp { other.pause() } }
        withTimeout(10_000) { while ("Pause" !in on.told) delay(10) }
        other.play()
        assertTrue("given up after a play", old.await())
        assertEquals("played on since", DlnaEnd.NEXT, other.endOf(on, now))

        for ((says, looks, end) in listOf(Triple("8 seconds later", true, DlnaEnd.NEXT), Triple("before a look says that it plays", false, DlnaEnd.STOPPED))) {
            val noTo = CopyOnWriteArraySet<String>()
            val (plays, last) = nearEnd(held, now, noTo = noTo)
            held["Pause"] = CountDownLatch(1)
            now.set(6_000)
            assertTrue("lost", givenUp { last.pause() })
            noTo += "Play"
            assertEquals("as it still plays", "REFUSED 701", failure { last.play() })
            if (looks) {
                now.set(9_000)
                assertEquals("still plays", "PLAYING", last.see().first?.state)
                now.set(13_000)
            }
            assertEquals("a play that the TV refuses, and its end $says", end, last.endOf(plays, now))
        }
    }

    @Test
    fun `the player tells the watch of a pause and a play, and goes on looking after a stop at the TV`() = runBlocking {
        var now = 0L
        val tv = tv(PretendTv())
        val player = DlnaPlayer(http, found(tv).single(), { now }, logged::add)
        suspend fun ends(at: Long) = player.see().second.also { now = at }
        player.start(song(server()), 42_000)
        now = 1_000
        ends(1_500)
        player.pause()
        tv.ends()
        assertEquals("stopped in a pause near the end", listOf(null, DlnaEnd.STOPPED), listOf(ends(3_000), ends(60_000)))
        assertEquals("where it was", true, player.place!! in 42_000..44_000)
        tv.plays()
        assertEquals("played on with the remote", listOf(DlnaEnd.BACK, null), listOf(ends(61_000), ends(62_000)))
        player.pause()
        player.play()
        now = 62_500
        tv.ends()
        assertEquals("KJB had it play on", listOf(null, null, DlnaEnd.NEXT), listOf(ends(63_000), ends(64_000), ends(65_000)))
        player.stop()
        assertNull(player.place)
    }

    @Test
    fun `a TV that is paused or loads after a stop is not silent`() = runBlocking {
        val tv = tv(PretendTv(stopsAs = "PAUSED_PLAYBACK"))
        val player = DlnaPlayer(http, found(tv).single(), clock, logged::add)
        player.start(song(server()), 0)
        assertFalse(player.start(song(server()), 0))
    }

    @Test
    fun `a jump refused while the TV loads is tried once more when it plays, but not late or after a pause`() = runBlocking {
        var now = 0L
        suspend fun placeAfter(meanwhile: suspend (DlnaPlayer) -> Unit): Pair<Int, Boolean> {
            val tv = tv(PretendTv(loadsMs = 1_000))
            now = 0
            val player = DlnaPlayer(http, found(tv).single(), { now }, logged::add)
            player.start(song(server()), 25_000)
            player.see()
            meanwhile(player)
            delay(1_100)
            repeat(3) { player.see() }
            return tv.told.count { it == "Seek" } to (player.see().first!!.positionMs!! >= 25_000)
        }
        assertEquals("once more", 2 to true, placeAfter { })
        assertEquals("too late", 1 to false, placeAfter { now = 11_000 })
        assertEquals("said once", 1, logged.count { it == "cast: the song plays from its start" })
        assertEquals("after a pause", 1 to false, placeAfter {
            it.pause()
            it.play()
        })
    }

    @Test
    fun `a song's words that no XML could hold are cut out of an answer`() = runBlocking {
        val told = "<e><Body><GetTransportInfoResponse><CurrentTransportState>PLAYING</CurrentTransportState><TrackMetaData><a <b> & </TrackMetaData></GetTransportInfoResponse></Body></e>"
        assertEquals("PLAYING", DlnaPlayer(http, found(tv(PretendTv(answer = page(told)))).single(), clock, logged::add).see().first?.state)
    }

    @Test
    fun `times are read and written as UPnP has them`() {
        assertEquals(listOf("0:00:25", "1:01:01"), listOf(25_400L, 3_661_000L).map(DlnaPlayer::clock))
        assertEquals(listOf(25_000L, 3_661_500L, 45_000L, null, null), listOf("0:00:25", "1:01:01.5", "00:00:45.000", "NOT_IMPLEMENTED", "").map(DlnaPlayer::millis))
    }

    @Test
    fun `the log knows every line of a session, and holds no name, address, id or title`() = runBlocking {
        val log = TvLog(AiRunLog(folder.newFile("tv.log"), clock = { 0 }), "KJB 1", CoroutineScope(Dispatchers.Unconfined)) { 0 }
        val elsewhere = tv(PretendTv(control = "http://127.0.0.2/a"))
        val tv = tv(PretendTv(refuses = setOf("audio/flac"), locations = { own -> listOf(own, "${elsewhere.base}/description.xml", "http://127.0.0.2/", "http://127.0.0.1:1/") }))
        val player = DlnaPlayer(http, looking(tv.searchedAt, log = log::dlna).last().single(), clock, log::dlna)
        val server = server()
        player.start(song(server), 0)
        player.see()
        val looks = log.text()
        repeat(100) { player.volume() }
        assertEquals("after 100 looks at the volume", looks, log.text())
        player.types()
        assertThrows(DlnaFailure::class.java) { runBlocking { player.start(song(server, type = "audio/flac"), 0) } }
        tv.close()
        assertThrows(IOException::class.java) { runBlocking { player.stop() } }
        assertEquals(
            listOf(
                "GetProtocolInfo done, # ms", "Play done, # ms", "SetAVTransportURI done, # ms", "SetAVTransportURI failed, # ms, REFUSED #", "Stop done, # ms", "Stop done, # ms", "Stop failed, # ms, ConnectException",
                "a player found, pause true, jumps true, volume true", "a player not read, ConnectException", "a player not read, NO_PLAYER", "searched, # answers of players, # refused",
                "silent after # ms", "silent after # ms",
            ),
            log.text().lines().filter { it.isNotEmpty() }.map { it.substring("01-01 00:00:00 ".length).replace(Regex("""\d+"""), "#") }.sorted(),
        )
        for (secret in listOf("Wren", "Lantern", "Made", "uuid", "127.0", "http:")) assertFalse(secret, secret in log.text())
    }
}
