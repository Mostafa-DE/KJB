package app.lyrify.backup

import android.app.Application
import android.content.ContentProvider
import android.content.ContentValues
import android.content.Context
import android.database.Cursor
import android.database.MatrixCursor
import android.database.sqlite.SQLiteDatabase
import android.database.sqlite.SQLiteOpenHelper
import android.net.Uri
import android.os.Looper
import android.provider.MediaStore
import androidx.datastore.dataStoreFile
import app.lyrify.books.BookPlace
import app.lyrify.downloads.DownloadState
import app.lyrify.huddle.CampHistory
import app.lyrify.huddle.Card
import app.lyrify.huddle.CardKind
import app.lyrify.huddle.CardSong
import app.lyrify.huddle.FileFriends
import app.lyrify.huddle.FilePhone
import app.lyrify.huddle.FileStage
import app.lyrify.huddle.FileStep
import app.lyrify.huddle.Friend
import app.lyrify.huddle.GoldenServer
import app.lyrify.huddle.Huddle
import app.lyrify.huddle.HuddleBackup
import app.lyrify.huddle.HuddleFiles
import app.lyrify.huddle.HuddleGraph
import app.lyrify.huddle.HuddlePhotoFiles
import app.lyrify.huddle.PastFriend
import app.lyrify.huddle.HuddleServer
import app.lyrify.huddle.Message
import app.lyrify.huddle.Messages
import app.lyrify.huddle.PhoneFiles
import app.lyrify.huddle.Received
import app.lyrify.huddle.Sent
import app.lyrify.huddle.ServerTime
import app.lyrify.huddle.SongFile
import app.lyrify.huddle.SongFiles
import app.lyrify.huddle.SongFilesGoldenPhone
import app.lyrify.huddle.SqlHuddleLog
import app.lyrify.huddle.cardMatcher
import app.lyrify.library.CollectionKind
import app.lyrify.library.Song
import app.lyrify.library.SongRef
import app.lyrify.player.PlaceFile
import app.lyrify.player.PlayerCore
import app.lyrify.player.PlayerGraph
import app.lyrify.player.Queue
import app.lyrify.player.QueueBook
import app.lyrify.player.QueueFiles
import app.lyrify.player.QueueItem
import app.lyrify.player.QueueSource
import app.lyrify.player.QueuesJson
import app.lyrify.player.Repeat
import app.lyrify.player.SourceKind
import app.lyrify.player.pickedSource
import app.lyrify.player.queuesStore
import app.lyrify.settings.LibraryTab
import app.lyrify.settings.ReceivedSongs
import app.lyrify.settings.SettingsJson
import app.lyrify.settings.ThemeChoice
import app.lyrify.stats.LoggedPlay
import app.lyrify.stats.MoodOffer
import app.lyrify.stats.OpenHelperSql
import app.lyrify.stats.PlayEvent
import app.lyrify.stats.PlaysDb
import app.lyrify.stats.PlaysSchema
import app.lyrify.stats.StatsGraph
import app.lyrify.stats.StoredPlay
import app.lyrify.tags.Settled
import java.io.ByteArrayOutputStream
import java.io.File
import java.io.IOException
import java.lang.reflect.Proxy
import java.net.ProxySelector
import java.net.SocketAddress
import java.net.URI
import java.security.SecureRandom
import java.util.concurrent.CopyOnWriteArrayList
import java.util.zip.ZipInputStream
import kotlin.random.Random
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.async
import kotlinx.coroutines.cancel
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeout
import kotlinx.coroutines.withTimeoutOrNull
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonNull
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.jsonArray
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import okio.Path.Companion.toOkioPath
import org.junit.After
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertSame
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.Robolectric
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.Config

/**
 * KJB 4.6.0 updated in place, and its backup on an empty phone: what a person would miss is there. `from-4.6.0/` was
 * written by 4.6.0's own code with made-up songs: small.sh in lyrify-bench handoff/ios/release-checks/jvm makes it again.
 */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35], application = Application::class)
class From460Test {
    private val app: Context = RuntimeEnvironment.getApplication()
    private val scope = CoroutineScope(Dispatchers.IO + SupervisorJob())
    private val stores by lazy { AppBackupStores(app) }
    private val history by lazy { SqlHuddleLog(OpenHelperSql(StatsGraph.db(app))) }
    private val photos by lazy { HuddlePhotoFiles(File(app.filesDir, "huddle-photos")) }

    private val network: ProxySelector? = ProxySelector.getDefault()
    private val asked = CopyOnWriteArrayList<URI>()

    @Before
    fun noNetwork() = ProxySelector.setDefault(object : ProxySelector() {
        override fun select(uri: URI): List<java.net.Proxy> {
            asked += uri
            throw IllegalArgumentException("no network here")
        }

        override fun connectFailed(uri: URI, address: SocketAddress, e: IOException) = Unit
    })

    @After
    fun close() {
        scope.cancel()
        ProxySelector.setDefault(network)
    }

    // The app's stores are made once in a class loader: a package name of its own gives each test another one.

    @Test
    @Config(instrumentedPackages = ["from460.updated"])
    fun `a phone updated from 4_6_0 has everything it had`() {
        unpacked { _, _ -> null }
        started {
            kept()

            val log = StatsGraph.log(app)
            assertEquals("the play still open", listOf(Triple(WATER, 41_000L, 45_000L)), log.openPlays().map { Triple(it.play.song.name, it.play.heardMs, it.state.positionMs) })
            assertEquals("the song Keep this mood offered", listOf(listOf(LANTERN, "near", "heard", "0.5")), log.offers()?.map { listOf(File(it.song).name, it.reason, it.outcome, it.sim) })
            assertEquals("the songs downloaded or on their way", listOf("d3", "d2", "d1"), stores.downloads()?.items?.map { it.key })

            val camps = history.campHistorySince(0)!!
            assertEquals("the Camp and the time in it", listOf(Triple(true, 3_100_000L, mapOf(AUK to 2_000_000L))), camps.visits.map { Triple(it.hosted, it.inMs, it.friends) })
            assertEquals("the Camp's reaction", listOf(AUK to "🔥"), camps.reactions.map { it.friend to it.emoji })
            assertEquals("the Camp's songs", listOf("Paper Lantern"), camps.songs.map { it.song.title })
            assertEquals("the older Camp's recap", listOf(Triple(KIT, listOf("Low Water"), mapOf("🔥" to 1))), camps.recaps.map { recap -> Triple(recap.host, recap.songs.map { it.song.title }, recap.sent) })

            val sending = CopyOnWriteArrayList<String>()
            val phone = SongFilesGoldenPhone(app.filesDir, GoldenServer(), HuddleFiles.of(app).state.first().friends.first())
            val files = phone.files(scope, object : FilePhone by phone {
                override fun sendLater(fileId: String) {
                    sending += fileId
                }
            })
            files.resume()
            assertEquals("the song on its way to a friend", listOf("sent-1"), sending)
            assertEquals("the song a friend sent, saved", listOf(AUK to "Paper Lantern"), files.saved()?.map { it.friendId to it.song.title })
            assertEquals("and stays the library's, no copy to listen to first", listOf(false), files.saved()?.map { it.listen })
            assertEquals("Download songs friends send me was off", ReceivedSongs.ASK_FIRST, stores.settings()?.huddle?.received)
            assertEquals("no dot on a card from before", emptyList<Received>(), history.unplayed())
            assertEquals("the song a friend asks for", listOf(KIT to "Low Water"), files.asks.value.map { it.friendId to it.song.title })
        }
    }

    @Test
    @Config(instrumentedPackages = ["from460.listens"])
    fun `a phone of 4_6_0 that saved friends' songs at once listens first from the update on, and every song it saved stays`() {
        val music = File(app.cacheDir, "Music")
        unpacked { name, text ->
            when (name) {
                "files/datastore/settings.json" -> text.replace("\"autoDownload\":false", "\"autoDownload\":true").also { assertTrue(it != text) }
                "files/huddle-files.json" -> text.replace("/storage/emulated/0/Music", music.path)
                else -> null
            }
        }
        val saved = File(music, "Harbour Glass/01 Paper Lantern.mp3").apply { parentFile!!.mkdirs() }.apply { writeText("made up") }
        started {
            assertEquals(ReceivedSongs.LISTEN_FIRST, stores.settings()?.huddle?.received)
            // What the phone's own song files read, and what keeps a copy: its queues and playlists.
            val android = PhoneFiles(app)
            assertEquals(ReceivedSongs.LISTEN_FIRST, android.receivedSongs())
            assertEquals(WATER, android.queues().first()?.current?.current?.song?.name)
            assertEquals(listOf(WATER, LANTERN), android.playlists().first()?.favouriteSongs?.map { it.name })
            val phone = SongFilesGoldenPhone(app.filesDir, GoldenServer(), HuddleFiles.of(app).state.first().friends.first())
            var now = 1_800_000_000_000L
            for (day in listOf(0, 8, 29, 60)) {
                now = 1_800_000_000_000L + day * 86_400_000L
                val friends = object : FileFriends by phone {
                    override val time = ServerTime { 0 }.apply { heard(now) }
                }
                val files = SongFiles(
                    friends, GoldenServer(), GoldenServer(), object : FilePhone by phone {
                        override suspend fun receivedSongs(): ReceivedSongs = stores.settings()!!.huddle.received
                    },
                    File(app.filesDir, "received").toOkioPath(), File(app.filesDir, SongFilesGoldenPhone.BOOK).toOkioPath(), GoldenServer.HOST, listOf(GoldenServer.HOST), { now }, SecureRandom(), scope,
                )
                files.start()
                assertFalse("day $day", files.incoming.value.values.any { it.listen })
                assertEquals("day $day", "made up", saved.readText())
            }
        }
    }

    @Test
    @Config(instrumentedPackages = ["from460.unread"])
    fun `playlists that cannot be read now are told to the song files as not read, never as empty`() {
        assertTrue("a folder in the file's place", File(app.filesDir, "datastore/playlists.json").mkdirs())
        started { assertNull(PhoneFiles(app).playlists().first()) }
    }

    @Test
    @Config(instrumentedPackages = ["from460.on"])
    fun `a phone of 4_6_0 with downloading on listens first from the update on, and no song it had a card of ever goes, however far it had come`() {
        val server = GoldenServer()
        val kit = SongFilesGoldenPhone(File(app.cacheDir, "kit"), server, Friend("f-Wren", "Wren", "o", "i", "ok", "ik", "j", addedAt = 1, level = 2))
        val auk = Friend(AUK, "Auk", "o", "i", "ok", "ik", "j", addedAt = 1, level = 2)
        val music = File(app.cacheDir, "Music")
        val sent = LinkedHashMap<String, Pair<Card, ByteArray>>()
        runBlocking {
            val sending = kit.files(scope)
            for ((n, state) in listOf("SAVED", "RECEIVING", "WAITING", "HELD", "OTHER_COPY", "IN_CAMP", "NEW", "ASKED").withIndex()) {
                val bytes = Random(n).nextBytes(if (state == "RECEIVING") 2 * Messages.FILE_PART_BYTES.toInt() + 70_000 else 10_000)
                // A song of its own, but the one 4.6.0's book has a "Get Auk's copy" of: Paper Lantern, saved for good.
                sending.send(kit.song(bytes).let { if (state == "ASKED") it else it.copy(title = state) }, listOf("f-Wren"))
                assertEquals(FileStep.DONE, sending.upload("F${n + 1}".padEnd(22, 'x'), null))
                sent[state] = kit.cards.last().first to bytes
            }
            // Half of one is here, as every KJB leaves it.
            val before = SongFilesGoldenPhone(File(app.cacheDir, "before"), server, auk)
            val (half) = sent.getValue("RECEIVING")
            val files = before.files(scope)
            files.received(auk, Message.Share("m", SongFilesGoldenPhone.NOW, half))
            server.getsLeft = 1
            assertEquals(FileStep.RETRY, files.receive(half.file!!.fileId, null))
            server.getsLeft = Int.MAX_VALUE
            File(before.root, "received").copyRecursively(File(app.filesDir, "received"))
        }
        val heard = File(music, "Harbour Glass/01 Paper Lantern.mp3").apply { parentFile!!.mkdirs() }.apply { writeBytes(sent.getValue("SAVED").second) }
        var settings = ""
        unpacked { name, text ->
            when (name) {
                "files/datastore/settings.json" -> text.replace("\"autoDownload\":false", "\"autoDownload\":true").also { assertTrue(it != text) }.also { settings = it }
                "files/huddle-files.json" -> {
                    // 4.6.0's own rows, each with the file of a card really sent.
                    val book = Json.parseToJsonElement(text).jsonObject
                    val rows = book.getValue("incoming").jsonArray.map { it.jsonObject }.associateBy { it.getValue("stage").jsonPrimitive.content }
                    fun row(state: String, stage: String = state): JsonObject = rows.getValue(stage).let { row ->
                        val file = sent.getValue(state).first.file!!
                        JsonObject(
                            row + mapOf(
                                "fileId" to JsonPrimitive(file.fileId), "at" to JsonPrimitive(SongFilesGoldenPhone.NOW), "saved" to if (state == "SAVED") JsonPrimitive(heard.path) else JsonNull,
                                "song" to JsonObject(row.getValue("song").jsonObject + ("title" to JsonPrimitive(state))),
                                "file" to JsonObject(row.getValue("file").jsonObject + Json.encodeToJsonElement(SongFile.serializer(), file).jsonObject),
                            ),
                        )
                    }
                    val held = row("IN_CAMP", "HELD")
                    val camp = JsonObject(held + mapOf("stage" to JsonPrimitive("WAITING"), "friendId" to JsonNull, "temporary" to JsonPrimitive(true), "card" to held, "file" to JsonObject(held.getValue("file").jsonObject + ("campId" to JsonPrimitive("camp-1")))))
                    JsonObject(book + ("incoming" to JsonArray(listOf("SAVED", "RECEIVING", "WAITING", "HELD", "OTHER_COPY").map { row(it) } + camp))).toString()
                }
                else -> null
            }
        }
        started {
            assertEquals("downloading was on", ReceivedSongs.LISTEN_FIRST, stores.settings()?.huddle?.received)
            assertEquals("a file without it", ReceivedSongs.LISTEN_FIRST, SettingsJson.decode(settings.replace("\"autoDownload\":true,", "").also { assertTrue(it != settings) })?.huddle?.received)
            var now = SongFilesGoldenPhone.NOW
            val phone = SongFilesGoldenPhone(app.filesDir, server, auk)
            suspend fun opened(): SongFiles {
                val friends = object : FileFriends by phone {
                    override val time = ServerTime { 0 }.apply { heard(now) }
                }
                val asSet = object : FilePhone by phone {
                    override suspend fun receivedSongs(): ReceivedSongs = stores.settings()!!.huddle.received
                }
                return SongFiles(friends, server, server, asSet, File(app.filesDir, "received").toOkioPath(), File(app.filesDir, SongFilesGoldenPhone.BOOK).toOkioPath(), GoldenServer.HOST, listOf(GoldenServer.HOST), { now }, SecureRandom(), scope).also { it.start() }
            }
            val files = opened()
            for (asked in listOf("HELD", "OTHER_COPY")) files.download(sent.getValue(asked).first.file!!.fileId)
            // One whose card comes after the update is listened to first.
            val (new) = sent.getValue("NEW")
            files.received(auk, Message.Share("m", now, new))
            files.received(auk, Message.Share("m-asked", now, sent.getValue("ASKED").first))
            for (state in sent.keys - "SAVED") assertEquals(state, FileStep.DONE, files.receive(sent.getValue(state).first.file!!.fileId, null))
            val came = files.incoming.value.getValue(new.file!!.fileId)
            assertEquals(FileStage.SAVED to true, came.stage to came.listen)

            val zip = ByteArrayOutputStream().also { BackupBundle.write(stores.snapshot(), emptyList(), "4.7.0", 1, it) }.toByteArray()
            val texts = ZipInputStream(zip.inputStream()).use { all -> generateSequence { all.nextEntry }.map { all.readBytes().decodeToString() }.toList() }
            assertTrue("the backup says both settings", texts.any { "\"autoDownload\":true" in it && "\"received\":\"LISTEN_FIRST\"" in it })

            for (day in listOf(8, 29)) {
                now = SongFilesGoldenPhone.NOW + day * 86_400_000L
                val rows = opened().apply { resume() }.incoming.value
                assertEquals("day $day, the days are counted", FileStage.EXPIRED, rows.getValue(new.file!!.fileId).stage)
                for ((state, song) in sent - "NEW") {
                    val row = rows.getValue(song.first.file!!.fileId)
                    assertEquals("day $day, $state", Triple(FileStage.SAVED, false, 0L), Triple(row.stage, row.listen, row.landed))
                    assertArrayEquals("day $day, $state", song.second, File(row.saved!!).readBytes())
                    assertFalse("day $day, $state is in the library", "/listen/" in row.saved!!)
                }
            }
        }
    }

    @Test
    @Config(instrumentedPackages = ["from460.mark"])
    fun `KJB's backup holds nothing of a Listen first copy, so none brings its mark back`() {
        val copy = """{"fileId":"file-listen","friendId":"$AUK","song":{"title":"Glass Tide","artist":"Mira Solen","album":null,"durationMs":180000},"file":{"hash":"h","ext":"mp3","fileId":"file-listen","host":"kjb.test","size":7,"parts":1,"expiresAt":1},"stage":"SAVED","saved":"/data/listen/file-listen.mp3","at":1,"listen":true,"landed":1}"""
        unpacked { name, text -> if (name == "files/huddle-files.json") text.replace("\"incoming\":[", "\"incoming\":[$copy,").also { assertTrue(it != text) } else null }
        started {
            val phone = SongFilesGoldenPhone(app.filesDir, GoldenServer(), HuddleFiles.of(app).state.first().friends.first())
            assertEquals("here, and marked", listOf(true), phone.files(scope, phone).saved()!!.filter { it.fileId == "file-listen" }.map { it.listen })
            val zip = ByteArrayOutputStream().also { BackupBundle.write(stores.snapshot(), emptyList(), "4.7.0", 1, it) }.toByteArray()
            val texts = ZipInputStream(zip.inputStream()).use { all -> generateSequence { all.nextEntry }.map { all.readBytes().decodeToString() }.toList() }
            assertTrue("the backup is a whole one", texts.any { "Paper Lantern" in it })
            assertTrue("4.6.0 given it goes on asking before a download", texts.any { "\"autoDownload\":false" in it })
            assertEquals(emptyList<String>(), listOf("file-listen", "Glass Tide", "\"landed\"").filter { word -> texts.any { word in it } })
        }
    }

    @Test
    @Config(instrumentedPackages = ["from460.queues"])
    fun `a queue of a phone of 4_6_0 comes back with its songs`() {
        val campId = "Y2FtcC1vbmUtMTIzNDU2Nw"
        val songs = listOf(LANTERN, BELL).mapIndexed { i, name -> QueueItem(i + 1L, SongRef("/storage/emulated/0/Music/Harbour Glass/$name")) }
        val camp = QueueSource(SourceKind.CAMP, campId, "Auk")
        val first = QueueBook(listOf(Queue("q1", camp, songs, index = 1, positionMs = 30_000)), saved = listOf("q1"), nextId = 2, nextUid = 3)
        val words = listOf("Harbour nights", "Kit from the pier", "auk's camp · 9:30 PM", "From Rook · 21:30", "Rook")
        val book = (words.map { it to pickedSource("") } + ("Auk" to camp.copy(kind = SourceKind.PICKED))).fold(first) { now, (word, source) -> now.newQueue(word, songs.map { it.song }, source, now = 1)!!.book }
        unpacked { name, _ -> if (name == "files/datastore/queues.json") QueuesJson.encode(book) else null }
        started(huddle = true) {
            assertTrue(HuddleFiles.of(app).change { it.copy(past = it.past + PastFriend("f9", "Rook", leftAt = 1)) })
            val bytes = Backups.make(app)!!.bytes
            val files = BackupFixtures.entries(bytes)
            assertTrue("Huddle's part", HuddleBackup.locked(files.single { it.first == BackupBundle.HUDDLE }.second))
            // Auk & Rook: an artist in the settings of that phone.
            assertEquals("the sections", emptyList<String>(), files.filterNot { it.first == BackupBundle.HUDDLE }.filter { (_, text) -> listOf("Auk", "Kit from the pier", "Rook", campId).any { text.replace("Auk & Rook", "").contains(it, ignoreCase = true) } }.map { it.first })
            val queues = BackupFixtures.contents(bytes).queues!!.queues
            assertEquals("the songs", List(7) { "" to listOf(LANTERN, BELL) }, queues.map { queue -> queue.source.name to queue.items.map { it.song.name } })
            assertEquals("the words", listOf(null, "Harbour nights") + List(5) { null }, queues.map { it.name })
            assertEquals("the phone's own", book.queues.map { it.source to it.name }, stores.queues()?.queues?.map { it.source to it.name })
        }
    }

    @Test
    @Config(instrumentedPackages = ["from460.words"])
    fun `a queue of a phone of 4_6_0 comes back with its own words when Huddle was not read`() {
        val book = QueueBook().newQueue("Kit from the pier", listOf(SongRef("/storage/emulated/0/Music/Harbour Glass/$LANTERN")), pickedSource(""), now = 1)!!.book
        unpacked { name, _ -> if (name == "files/datastore/queues.json") QueuesJson.encode(book) else if (name == "files/datastore/huddle.json") "{" else null }
        started(huddle = true) {
            val bytes = Backups.make(app)!!.bytes
            assertEquals("Huddle's part", emptyList<String>(), BackupFixtures.entries(bytes).map { it.first }.filter { it == BackupBundle.HUDDLE })
            assertEquals(listOf("Kit from the pier"), BackupFixtures.contents(bytes).queues?.queues?.map { it.name })
        }
    }

    @Test
    fun `the phone's own backup and its move to a new phone take none of KJB's files`() {
        val manifest = File("src/main/AndroidManifest.xml").readText()
        assertTrue("android:allowBackup=\"false\"" in manifest && "android:fullBackupContent=\"false\"" in manifest && "android:dataExtractionRules=\"@xml/data_extraction_rules\"" in manifest)
        val rules = File("src/main/res/xml/data_extraction_rules.xml").readText()
        for (kind in listOf("cloud-backup", "device-transfer")) {
            val left = rules.substringAfter("<$kind>").substringBefore("</$kind>")
            assertEquals(kind, listOf("root", "file", "database", "sharedpref", "external"), Regex("""<exclude domain="(\w+)" />""").findAll(left).map { it.groupValues[1] }.toList())
            assertFalse(kind, "<include" in left)
        }
    }

    @Test
    @Config(instrumentedPackages = ["from460.played"])
    fun `a counted play marks a friend's card played, one from while Huddle did not listen and one heard now`() {
        unpacked { _, _ -> null }
        started(huddle = true) {
            StatsGraph.db(app).writableDatabase.execSQL("UPDATE huddle_cards SET played = 0 WHERE id = 'm1'")
            val now = 1_800_100_000_000L // After every play of that log.
            val bell = CardSong("Tide Bell", "Kit Calloway", "Harbour Glass", 187_500)
            assertTrue(history.keep(listOf(Received("m7", KIT, now, Card(CardKind.SONG, listOf(bell)), played = false)), emptyList(), playsFrom = 0))
            assertEquals(setOf("m1", "m7"), history.unplayed()?.map { it.id }?.toSet())
            val songs = listOf(CardSong("Paper Lantern", "Kit Calloway", "Harbour Glass", 201_000) to LANTERN, bell to BELL).map { (song, name) ->
                Song(SongRef("/storage/emulated/0/Music/Harbour Glass/$name"), song.title, song.artist, song.album, null, song.durationMs, null, null, null, null, "Music/Harbour Glass/", null, null, 1, "audio/mpeg")
            }
            HuddleGraph.putMatcher(MutableStateFlow(cardMatcher(songs)))
            val made = HuddleGraph.huddle(app)
            fun Any.part(name: String): Any? = javaClass.getDeclaredField(name).apply { isAccessible = true }.get(this)
            // One clock of the server's: told by the answers over HTTP and the live link, read by the song files.
            val time = (HuddleGraph.files(app).part("friends") as FileFriends).time
            assertSame(time, made.part("server")!!.part("time"))
            assertSame(time, made.part("socket")!!.part("time"))
            suspend fun left(ids: List<String>) = withTimeoutOrNull(40_000) { while (history.unplayed()?.map { it.id } != ids) delay(20) }.let { history.unplayed()?.map { card -> card.id } }
            assertEquals("the play log has a counted play of m1's song since it came, none of m7's", listOf("m7"), left(listOf("m7")))

            val counter = StatsGraph.counter(app)
            val ref = songs.last().ref
            counter.onEvent(PlayEvent.Started(1, ref, now, 187_500))
            counter.onEvent(PlayEvent.Position(1, ref, now, 0, playing = true))
            counter.onEvent(PlayEvent.Position(1, ref, now + 180_000, 180_000, playing = true))
            counter.onEvent(PlayEvent.Ended(1, ref, now + 187_500, 187_500))
            assertEquals(emptyList<String>(), left(emptyList()))
        }
    }

    @Test
    @Config(instrumentedPackages = ["from460.back"])
    fun `the play log of 4_6_0 keeps every row through the update, 4_6_0 put back over it, and the next update`() {
        unpacked { _, _ -> null }
        // 4.6.0's own helper: version 12, a newer file left as it is.
        fun <T> as460(work: (SQLiteDatabase) -> T): T = object : SQLiteOpenHelper(app, PlaysSchema.NAME, null, 12) {
            override fun onCreate(db: SQLiteDatabase) = error("a new file")
            override fun onUpgrade(db: SQLiteDatabase, oldVersion: Int, newVersion: Int) = error("from $oldVersion")
            override fun onDowngrade(db: SQLiteDatabase, oldVersion: Int, newVersion: Int) = Unit
        }.apply { setWriteAheadLoggingEnabled(true) }.use { work(it.writableDatabase) }
        fun <T> updated(work: (SQLiteDatabase) -> T): T = PlaysDb(app).use { work(it.writableDatabase) }

        val columns = as460 { db -> tables(db).associateWith { rows(db, "PRAGMA table_info($it)").map { row -> row[1]!! } } }
        assertEquals("every table 4.6.0 has", 12, columns.size)
        fun all(db: SQLiteDatabase) = columns.mapValues { (table, names) -> rows(db, "SELECT ${names.joinToString()} FROM $table ORDER BY 1, 2") }
        val before = as460(::all)
        assertEquals("rows in every table", emptyList<String>(), before.filterValues { it.isEmpty() }.keys.toList())

        updated { db ->
            assertEquals(14, db.version)
            assertEquals(before, all(db))
            assertEquals("the cards from before are played", listOf(listOf("0")), rows(db, "SELECT count(*) FROM huddle_cards WHERE played = 0"))
            assertEquals("no play from before is written since", listOf(listOf("0")), rows(db, PlaysSchema.WRITES))
        }
        val back = as460 { db ->
            assertEquals(before, all(db))
            // Its statements, word for word.
            db.execSQL("INSERT INTO plays (path, started_at, heard_ms, counted) VALUES ('/storage/emulated/0/Music/New.mp3', 1800000500000, 60000, 1)")
            db.execSQL("INSERT OR IGNORE INTO huddle_cards (id, friend, sent, at, card, opened, dismissed, delivered) SELECT 'm9', friend, sent, 1800000500000, card, 0, 0, 1 FROM huddle_cards WHERE id = 'm1'")
            all(db)
        }
        assertEquals(before.getValue("plays").size + 1, back.getValue("plays").size)
        updated { db ->
            assertEquals(14, db.version)
            assertEquals(back, all(db))
            assertEquals("the play 4.6.0 wrote is numbered", listOf(listOf("1")), rows(db, PlaysSchema.WRITES))
            assertEquals("a card it took reads played", listOf(listOf("1")), rows(db, "SELECT played FROM huddle_cards WHERE id = 'm9'"))
        }
    }

    @Test
    @Config(instrumentedPackages = ["from460.restored"])
    fun `a backup of 4_6_0 brings everything back on an empty phone`() = started {
        val contents = (BackupBundle.read(resource("backup.zip")) as BackupRead.Read).contents
        assertEquals("the backup has every section", Section.entries.toSet(), contents.sections.toSet())
        // As BackupScreens restores: Huddle first, then the sections.
        val server = Proxy.newProxyInstance(javaClass.classLoader, arrayOf(HuddleServer::class.java)) { _, method, _ -> error("the server was asked: ${method.name}") } as HuddleServer
        val huddle = Huddle(HuddleFiles.of(app), server, "huddle.invalid", listOf("huddle.invalid"), System::currentTimeMillis, SecureRandom(), scope, history, photos = photos, opens = { true })
        assertEquals("the friends in the backup", 2, huddle.restore(contents.huddle!!, MADE_UP_PASSPHRASE.toCharArray()))
        // The same songs in other folders, and the tone's file: an album settled and a tone come back only onto their files.
        val library = BackupFixtures.library.map { song ->
            val file = File(app.cacheDir, song.path).apply { parentFile!!.mkdirs() }.apply { writeText("made up") }
            song.copy(ref = SongRef(file.path, song.ref.mediaStoreId))
        }
        Robolectric.setupContentProvider(ToneFile::class.java, MediaStore.AUTHORITY)
        val result = Backups.restore(app, RestorePlan(contents, library), contents.sections.toSet(), huddleBack = true)
        assertEquals("every section came back", contents.sections.toSet(), result.restored.toSet())

        kept()

        assertEquals("the songs downloaded, none on its way", listOf("d2", "d1"), stores.downloads()?.items?.map { it.key })
        // A backup leaves these out; a new phone has a place for them.
        assertEquals("a place for the play still open, none yet", emptyList<StoredPlay>(), StatsGraph.log(app).openPlays())
        assertEquals("a place for songs offered, none yet", emptyList<MoodOffer>(), StatsGraph.log(app).offers())
        assertEquals("a place for Camps, none yet", CampHistory(), history.campHistorySince(0))
    }

    /** 4.6.0's phone here, a file's text as [change] gives it, or as it is for null. */
    private fun unpacked(change: (name: String, text: String) -> String?) = ZipInputStream(resource("phone.zip")).use { zip ->
        generateSequence { zip.nextEntry }.filterNot { it.isDirectory }.forEach { entry ->
            val bytes = zip.readBytes()
            File(app.dataDir, entry.name).apply { parentFile!!.mkdirs() }.writeBytes(change(entry.name, bytes.decodeToString())?.encodeToByteArray() ?: bytes)
        }
    }

    private fun rows(db: SQLiteDatabase, sql: String): List<List<String?>> = db.rawQuery(sql, null).use { rows -> buildList { while (rows.moveToNext()) add(List(rows.columnCount) { rows.getString(it) }) } }

    private fun tables(db: SQLiteDatabase): List<String> = rows(db, "SELECT name FROM sqlite_master WHERE type = 'table' AND name NOT IN ('android_metadata', 'sqlite_sequence')").map { it[0]!! }

    /** What an update and a backup both keep. */
    private suspend fun kept() {
        val lists = stores.playlists()!!
        assertEquals(
            "the playlists, their songs in order",
            listOf("Road trip" to listOf(LANTERN, BELL, LANTERN), "Night drive" to listOf(WATER), "Everything" to EVERYTHING),
            lists.playlists.map { list -> list.name to list.songs.map { it.name } },
        )
        assertEquals("the favourite songs", listOf(WATER, LANTERN), lists.favouriteSongs.map { it.name })
        assertEquals(
            "the favourite artists and playlists", listOf(CollectionKind.ARTIST to "Mira Solen", CollectionKind.PLAYLIST to "Road trip"),
            lists.favouriteCollections.map { favourite -> favourite.kind to (lists.playlists.find { it.id == favourite.key }?.name ?: favourite.key) },
        )

        val queues = stores.queues()!!
        assertEquals(
            "the queues, their songs in order",
            listOf("Everything" to EVERYTHING, "Songs" to listOf(BELL, WATER), "Ferry songs" to listOf(WATER), "Harbour Glass" to listOf(LANTERN, BELL)),
            queues.listed.map { queue -> (queue.name ?: queue.source.name) to queue.items.map { it.song.name } },
        )
        assertEquals("the song playing and its place", WATER to 95_000L, queues.current?.let { it.current?.song?.name to it.positionMs })
        assertEquals("the place in the queue before", BELL to 30_000L, queues.listed.last().let { it.current?.song?.name to it.positionMs })
        assertEquals("Repeat", Repeat.ALL, stores.repeat())

        val books = stores.books()!!
        assertEquals("the place in a book", BookPlace(1, 600_000), books.books.values.single { it.title == "Lantern Keeper" }.place)
        assertEquals("a book's speed", 1.5f, books.books.values.single { it.title == "The Salt Archive" }.speed?.speed)
        assertEquals("the books finished", listOf("The Salt Archive"), books.books.values.filter { it.finished }.map { it.title })
        assertEquals("the song marked as a book", listOf(WATER), books.marks.songs.map { File(it).name })
        assertEquals("the time heard in books", listOf(KEEPER to 900_000L, ARCHIVE to 300_000L), stores.bookPlays()?.sortedBy { it.startedAt }?.map { it.song.name to it.heardMs })

        assertEquals("every play", 10, stores.plays()?.size)
        assertEquals(
            "the last plays", listOf(Triple(LANTERN, 150_000L, true), Triple(BELL, 20_000L, false), Triple(LANTERN, 201_000L, true)),
            stores.plays()?.sortedBy(LoggedPlay::startedAt)?.takeLast(3)?.map { Triple(it.song.name, it.heardMs, it.counted) },
        )

        val songs = stores.songState()!!
        assertEquals("the bookmarks", mapOf(LANTERN to listOf(30_000L to "Chorus", 95_000L to "")), songs.bookmarks.entries.associate { (path, marks) -> File(path).name to marks.map { it.positionMs to it.note } })
        assertEquals("a song's own speed", mapOf(WATER to 0.75f), songs.speeds.entries.associate { (path, speed) -> File(path).name to speed.speed })
        assertEquals("the equalizer presets", listOf("Night"), stores.equalizer()?.presets?.map { it.name })
        assertEquals("the song whose lyrics were turned down", listOf(WATER), stores.ledger()?.entries?.values?.filter { it.declined }?.map { File(it.path).name })
        assertEquals("the tones", listOf("Low Water (KJB)"), stores.tones()?.tones?.values?.map { it.name })
        assertEquals("the songs that are no duplicates", setOf("11,12"), stores.duplicates()?.notDuplicates)
        assertEquals("the albums done and skipped", mapOf("Harbour Glass" to Settled.DONE, "Night Ferry" to Settled.SKIPPED), stores.coversTags()?.albums?.associate { it.title to it.state })
        assertEquals("the names kept apart", listOf("Kit Calloway" to "Kit Galloway"), stores.keptApart()?.map { it.a to it.b })
        assertEquals("the searches", listOf("harbour", "mira"), stores.searches())
        val downloads = stores.downloads()!!
        assertEquals("where a download was saved", listOf(LANTERN), downloads.items.mapNotNull { (it.state as? DownloadState.Done)?.path }.map { File(it).name })
        assertEquals("the folder for downloads", "Music/Saved", downloads.settings.audioFolder)

        val settings = stores.settings()!!
        assertEquals("the skip back", 15, settings.playback.skipBackSeconds)
        assertEquals("when a play counts", 70, settings.playback.countPlayAfterPercent)
        assertEquals("the crossfade", 4, settings.audio.crossfadeSeconds)
        assertEquals("the theme", ThemeChoice.LIGHT, settings.display.theme)
        assertEquals("the library's first tab", LibraryTab.GENRES, settings.library.tabs.first().tab)

        val huddle = HuddleFiles.of(app).state.first()
        assertEquals("your name in Huddle", "Wren", huddle.name)
        assertEquals("the friends, by the names you gave them", listOf("Auk", "Kit from the pier"), huddle.friends.map { it.rename ?: it.name })
        assertEquals("who hears what you play", listOf(true, false), huddle.friends.map { it.sharePlays })
        assertEquals("your photo and a friend's", setOf("own", AUK), photos.load().keys)
        assertEquals(
            "the cards sent and received", mapOf("m1" to Triple(false, AUK, listOf("Paper Lantern")), "m2" to Triple(true, KIT, listOf("Paper Lantern", "Low Water"))),
            history.cards(0, 100)?.associate { card -> card.id to Triple(card is Sent, card.friend, card.card.songs.map(CardSong::title)) },
        )
        assertEquals("a card from before reads played", listOf(true), history.received(0, 100)?.map { it.played })
        assertEquals("what a friend played", listOf(AUK to "Low Water"), history.plays(null, 0, 100)?.map { it.friend to it.song.title })
    }

    /** [work] with KJB's stores on this phone. The app's own player asks the Camp about its queue, which makes Huddle's graph: this one has no Camp. [huddle]: [work] makes it itself. */
    private fun started(huddle: Boolean = false, work: suspend () -> Unit) {
        val clock = System::currentTimeMillis
        val queues = queuesStore(app.dataStoreFile("queues.json"), app.filesDir, scope, clock, ::println)
        val files = QueueFiles(queues, PlaceFile(File(app.filesDir, "playback.json"), ::println), Dispatchers.IO, ::println)
        val core = PlayerCore(files, CoroutineScope(Dispatchers.Main.immediate + SupervisorJob()), clock, log = ::println)
        PlayerGraph::class.java.getDeclaredField("core").apply { isAccessible = true }.set(PlayerGraph, core)
        val done = scope.async { withTimeout(60_000) { work() } }
        while (!done.isCompleted) {
            shadowOf(Looper.getMainLooper()).idle()
            Thread.sleep(5)
        }
        runBlocking { done.await() }
        if (huddle) return
        assertNull("Huddle's graph was made", HuddleGraph::class.java.getDeclaredField("huddle").apply { isAccessible = true }.get(HuddleGraph))
        assertEquals("addresses asked for", emptyList<URI>(), asked)
    }

    /** MediaStore with the file of the tone in the backup alone. */
    class ToneFile : ContentProvider() {
        override fun onCreate(): Boolean = true

        override fun query(uri: Uri, projection: Array<out String>?, selection: String?, selectionArgs: Array<out String>?, sortOrder: String?): Cursor? =
            if (selectionArgs.contentEquals(arrayOf("Ringtones/", "Low Water (KJB).m4a", "480000"))) MatrixCursor(projection).apply { addRow(listOf(501L)) } else null

        override fun getType(uri: Uri): String? = null

        override fun insert(uri: Uri, values: ContentValues?): Uri? = null

        override fun delete(uri: Uri, selection: String?, selectionArgs: Array<out String>?): Int = 0

        override fun update(uri: Uri, values: ContentValues?, selection: String?, selectionArgs: Array<out String>?): Int = 0
    }

    private fun resource(name: String) = checkNotNull(javaClass.getResourceAsStream("/from-4.6.0/$name")) { name }

    private val SongRef.name: String get() = File(path).name

    private companion object {
        const val MADE_UP_PASSPHRASE = "low tide at noon"
        const val LANTERN = "01 Paper Lantern.mp3"
        const val BELL = "02 Tide Bell.mp3"
        const val WATER = "01 Low Water.mp3"
        const val ARCHIVE = "The Salt Archive.m4b"
        const val KEEPER = "01.mp3"
        val EVERYTHING = listOf(LANTERN, BELL, WATER, ARCHIVE, KEEPER, "02.mp3")
        const val AUK = "f1"
        const val KIT = "f2"
    }
}
