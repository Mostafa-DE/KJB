package app.lyrify.backup

import android.app.Application
import android.content.ContentProvider
import android.content.ContentValues
import android.content.Context
import android.database.Cursor
import android.database.MatrixCursor
import android.net.Uri
import android.os.Looper
import android.provider.MediaStore
import androidx.datastore.dataStoreFile
import app.lyrify.books.BookPlace
import app.lyrify.downloads.DownloadState
import app.lyrify.huddle.CampHistory
import app.lyrify.huddle.CardSong
import app.lyrify.huddle.FilePhone
import app.lyrify.huddle.GoldenServer
import app.lyrify.huddle.Huddle
import app.lyrify.huddle.HuddleFiles
import app.lyrify.huddle.HuddleGraph
import app.lyrify.huddle.HuddlePhotoFiles
import app.lyrify.huddle.HuddleServer
import app.lyrify.huddle.Sent
import app.lyrify.huddle.SongFilesGoldenPhone
import app.lyrify.huddle.SqlHuddleLog
import app.lyrify.library.CollectionKind
import app.lyrify.library.SongRef
import app.lyrify.player.PlaceFile
import app.lyrify.player.PlayerCore
import app.lyrify.player.PlayerGraph
import app.lyrify.player.QueueFiles
import app.lyrify.player.Repeat
import app.lyrify.player.queuesStore
import app.lyrify.settings.LibraryTab
import app.lyrify.settings.ThemeChoice
import app.lyrify.stats.LoggedPlay
import app.lyrify.stats.MoodOffer
import app.lyrify.stats.OpenHelperSql
import app.lyrify.stats.StatsGraph
import app.lyrify.stats.StoredPlay
import app.lyrify.tags.Settled
import java.io.File
import java.io.IOException
import java.lang.reflect.Proxy
import java.net.ProxySelector
import java.net.SocketAddress
import java.net.URI
import java.security.SecureRandom
import java.util.concurrent.CopyOnWriteArrayList
import java.util.zip.ZipInputStream
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.async
import kotlinx.coroutines.cancel
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeout
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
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
        ZipInputStream(resource("phone.zip")).use { zip ->
            generateSequence { zip.nextEntry }.filterNot { it.isDirectory }.forEach { entry ->
                File(app.dataDir, entry.name).apply { parentFile!!.mkdirs() }.outputStream().use(zip::copyTo)
            }
        }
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
            assertEquals("the song a friend asks for", listOf(KIT to "Low Water"), files.asks.value.map { it.friendId to it.song.title })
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
        assertEquals("what a friend played", listOf(AUK to "Low Water"), history.plays(null, 0, 100)?.map { it.friend to it.song.title })
    }

    /** [work] with KJB's stores on this phone. The app's own player asks the Camp about its queue, which makes Huddle's graph: this one has no Camp. */
    private fun started(work: suspend () -> Unit) {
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
