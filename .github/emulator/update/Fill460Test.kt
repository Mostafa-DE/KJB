package app.lyrify.backup

import android.app.Application
import android.content.Context
import android.os.Looper
import androidx.datastore.dataStoreFile
import androidx.test.core.app.ApplicationProvider
import app.lyrify.books.BookEntry
import app.lyrify.huddle.Card
import app.lyrify.huddle.CardKind
import app.lyrify.huddle.CardSong
import app.lyrify.huddle.FileStage
import app.lyrify.huddle.Friend
import app.lyrify.huddle.FriendPlay
import app.lyrify.huddle.HuddleFiles
import app.lyrify.huddle.HuddleGraph
import app.lyrify.huddle.HuddlePhotoFiles
import app.lyrify.huddle.HuddlePhotos
import app.lyrify.huddle.HuddleState
import app.lyrify.huddle.IncomingFile
import app.lyrify.huddle.NowCover
import app.lyrify.huddle.PastFriend
import app.lyrify.huddle.Received
import app.lyrify.huddle.Sent
import app.lyrify.huddle.SongFile
import app.lyrify.huddle.SqlHuddleLog
import app.lyrify.library.Playlist
import app.lyrify.library.SongRef
import app.lyrify.player.PlaceFile
import app.lyrify.player.PlayerCore
import app.lyrify.player.PlayerGraph
import app.lyrify.player.Queue
import app.lyrify.player.QueueFiles
import app.lyrify.player.QueueItem
import app.lyrify.player.QueueSource
import app.lyrify.player.Repeat
import app.lyrify.player.SourceKind
import app.lyrify.player.Speed
import app.lyrify.player.queuesStore
import app.lyrify.settings.SettingsJson
import app.lyrify.stats.Interaction
import app.lyrify.stats.InteractionKind
import app.lyrify.stats.LoggedPlay
import app.lyrify.stats.StatsGraph
import java.io.File
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.async
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withContext
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.booleanOrNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.Config

/**
 * For 4.6.0's own tree alone (release check 1): its real stores write a made-up phone, copied to PHONE_DIR. IDS is the
 * emulator's MediaStore, a line each of a path, a tab and an id. With EMPTY set, a phone set up and nothing more. A plain
 * Application, so nothing of KJB's starts by itself.
 */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35], application = Application::class)
class Fill460Test {
    private val app: Context = ApplicationProvider.getApplicationContext()
    private val ids = File(System.getenv("IDS")!!).readLines().associate { it.substringBefore('\t') to it.substringAfter('\t').toLong() }

    private fun SongRef.here() = SongRef(path, ids.getValue(path))

    @Test
    fun `the made-up phone, written by the stores of 4_6_0`() {
        coreWithoutCamp(app)
        val made = BackupFixtures
        val stores = AppBackupStores(app)
        val all = ids.map { (path, id) -> SongRef(path, id) }
        val done = CoroutineScope(Dispatchers.IO).async {
            if (System.getenv("EMPTY") != null) {
                written("settings", stores.updateSettings { it.copy(nav = it.nav.copy(setupDone = true, tourSeen = true)) })
                return@async
            }
            written("playlists", stores.updatePlaylists {
                made.playlists.copy(
                    playlists = made.playlists.playlists.map { it.copy(songs = it.songs.map { song -> song.here() }) } + Playlist("p3", "Everything", all, made.T0 + 2),
                    favouriteSongs = made.playlists.favouriteSongs.map { it.here() },
                )
            })
            written("queues", stores.updateQueues {
                val before = made.queues.queues.map { queue -> queue.copy(items = queue.items.map { it.copy(song = it.song.here()) }) }
                val everything = all.mapIndexed { at, song -> QueueItem(made.queues.nextUid + at, song, at) }
                made.queues.copy(
                    queues = before + Queue("q4", QueueSource(SourceKind.SONGS, "songs", "Songs"), everything, index = 699, positionMs = 12_000, name = "Everything", updatedAt = made.T0 + 3),
                    currentId = "q4",
                    recent = listOf("q3") + made.queues.recent,
                    saved = made.queues.saved + "q4",
                    nextId = made.queues.nextId + 1,
                    nextUid = made.queues.nextUid + all.size,
                )
            })
            written("repeat", stores.replaceRepeat(Repeat.ALL))
            // Kept later than the queue and so in playback.json alone: the 701st song plays.
            withContext(Dispatchers.Main) { PlayerGraph.core(app).savePlaceNow(uid = made.queues.nextUid + 700, positionMs = 15_000) }
            val older = all.take(2_000).mapIndexed { n, song -> LoggedPlay(song, made.T0 - (n + 1) * HOUR, 40_000, counted = true) }
            written("plays", stores.addPlays(made.plays.map { it.copy(song = it.song.here()) } + older, listOf(Interaction(made.T0, InteractionKind.SEARCH, 180, words = "harbour"))))
            written("book plays", stores.addBookPlays(made.bookPlays.map { it.copy(song = it.song.here()) }))
            written("song state", stores.updateSongState { made.songState.copy(ids = made.songState.ids.mapValues { (path, _) -> ids.getValue(path) }) })
            written("equalizer", stores.replaceEqualizer(made.equalizer))
            written("lyrics", stores.updateLedger { made.ledger })
            written("tones", stores.addTones(listOf(made.tone)))
            written("duplicates", stores.addDuplicates(DuplicateChoices(notDuplicates = setOf(pair(made.lantern.path, made.bell.path)), reviewed = setOf(pair(made.bell.path, made.water.path)))))
            written("covers", stores.addSettledAlbums(made.coversTags.albums, checkedOnce = true, noted = true))
            written("names", stores.addKeptApart(made.keptApart))
            written("searches", stores.addSearches(made.searches))
            // With the two of the fixtures, one finished and one half heard, a third as Start over leaves it.
            written("books", stores.updateBooks { made.books.copy(books = made.books.books + (MILL to BookEntry(MILL, "The Quiet Mill", "Ada Quill", listOf(MILL), speed = Speed(0.9f), lastPlayedAt = made.T0 + 9))) })
            written("downloads", stores.updateDownloads { made.downloads })
            written("settings", stores.updateSettings { now ->
                // Every switch the other way, so that one lost shows.
                val away = SettingsJson.decode(turned(Json.parseToJsonElement(SettingsJson.encode(now))).toString())!!
                away.copy(
                    playback = away.playback.copy(countPlayAfterPercent = 70, skipBackSeconds = 15),
                    audio = made.settings.audio,
                    backup = made.settings.backup,
                    nav = away.nav.copy(setupDone = true, tourSeen = true),
                    // On, as most phones have it; the backup check has it off.
                    huddle = away.huddle.copy(autoDownload = true),
                )
            })
            written("huddle", HuddleFiles.of(app).change { huddle })
            val cards = listOf(
                Received("m1", AUK, made.T0 - 5 * HOUR, Card(CardKind.SONG, listOf(lantern), note = "for the ferry"), opened = true),
                Sent("m2", KIT, made.T0 - 4 * HOUR, Card(CardKind.PLAYLIST, listOf(lantern, water), name = "Road trip")),
            )
            written("Huddle's history", SqlHuddleLog(StatsGraph.db(app)).keep(cards, listOf(FriendPlay(AUK, made.T0 - 3 * HOUR, water, favourite = true)), playsFrom = 0))
            // A friend's song that came with downloading on, saved: 4.6.0's own row of it, for a song of the card.
            val file = SongFile("a".repeat(43), "mp3", "F1".padEnd(22, 'x'), "huddle.invalid", size = 10_000, parts = 1, expiresAt = made.T0 + 72 * HOUR)
            val saved = IncomingFile(file.fileId, AUK, lantern, file, FileStage.SAVED, got = 1, saved = made.lantern.path, at = made.T0)
            File(app.filesDir, "huddle-files.json").writeText("{\"incoming\":[${Json { encodeDefaults = true }.encodeToString(IncomingFile.serializer(), saved)}]}")
            val photos = HuddlePhotoFiles(File(app.filesDir, "huddle-photos"))
            written("photos", photos.put(HuddlePhotos.OWN, NowCover(JPEG)) && photos.put(AUK, NowCover(JPEG)))
        }
        while (!done.isCompleted) {
            shadowOf(Looper.getMainLooper()).idle()
            Thread.sleep(5)
        }
        runBlocking { done.await() }
        noHuddle()
        app.dataDir.copyRecursively(File(System.getenv("PHONE_DIR")!!), overwrite = true)
    }

    private fun written(what: String, ok: Boolean) = assertTrue("$what not written", ok)

    private fun pair(one: String, other: String): String = listOf(ids.getValue(one), ids.getValue(other)).sorted().joinToString(",")

    private fun turned(json: JsonElement): JsonElement = when (json) {
        is JsonObject -> JsonObject(json.mapValues { turned(it.value) })
        is JsonArray -> JsonArray(json.map(::turned))
        is JsonPrimitive -> json.takeUnless { it.isString }?.booleanOrNull?.let { JsonPrimitive(!it) } ?: json
    }

    private val lantern = CardSong("Paper Lantern", "Kit Calloway", "Harbour Glass", 201_000)
    private val water = CardSong("Low Water", "Mira Solen", "Night Ferry", 240_000)

    private fun friend(id: String, name: String, rename: String? = null) =
        Friend(id, name, "out-$id", "in-$id", key('A'), key('B'), "join-$id", addedAt = BackupFixtures.T0 - 100 * HOUR, rename = rename, seen = listOf("m1"), self = "self-$id")

    /** 32 made-up bytes, base64url. */
    private fun key(letter: Char): String = letter.toString().repeat(42) + "A"

    private val huddle = HuddleState(
        name = "Wren",
        friends = listOf(friend(AUK, "Auk"), friend(KIT, "Kit", rename = "Kit from the pier").copy(sharePlays = false)),
        plays = listOf(FriendPlay(AUK, BackupFixtures.T0 - 3 * HOUR, water, favourite = true)),
        past = listOf(PastFriend("f3", "Rook", BackupFixtures.T0 - 50 * HOUR)),
        privateUntil = HuddleState.FOREVER,
        self = "self-wren",
    )

    private companion object {
        const val HOUR = 3_600_000L
        const val AUK = "f1"
        const val KIT = "f2"
        val MILL = BackupFixtures.archive.path.substringBeforeLast('/') + "/The Quiet Mill.mp3"
        val JPEG = byteArrayOf(-1, -40, -1, -39)
    }

    /**
     * The app's own player core asks the Camp about every queue it reads or writes, which makes Huddle's graph, and that
     * tries the server for a phone with friends. This one, on the same files, has no Camp to ask.
     */
    private fun coreWithoutCamp(app: Context) {
        val log: (String) -> Unit = { println("KJB: $it") }
        val store = queuesStore(app.dataStoreFile("queues.json"), app.filesDir, CoroutineScope(Dispatchers.IO + SupervisorJob()), System::currentTimeMillis, log)
        val files = QueueFiles(store, PlaceFile(File(app.filesDir, "playback.json"), log), Dispatchers.IO.limitedParallelism(1), log)
        field(PlayerGraph::class.java, "core").set(PlayerGraph, PlayerCore(files, CoroutineScope(SupervisorJob() + Dispatchers.Main.immediate), { BackupFixtures.T0 + 60_000 }, log = log))
    }

    private fun noHuddle() = assertNull("Huddle's graph was made", field(HuddleGraph::class.java, "huddle").get(HuddleGraph))

    private fun field(of: Class<*>, name: String) = of.getDeclaredField(name).apply { isAccessible = true }
}
