package app.lyrify.stats

import android.content.Context
import android.database.sqlite.SQLiteDatabase
import android.database.sqlite.SQLiteOpenHelper
import androidx.test.core.app.ApplicationProvider
import app.lyrify.audio.OutputKind
import app.lyrify.huddle.CampRecap
import app.lyrify.huddle.CampVisit
import app.lyrify.huddle.Card
import app.lyrify.huddle.CardKind
import app.lyrify.huddle.FriendPlay
import app.lyrify.huddle.KeptCampSong
import app.lyrify.huddle.KeptMoment
import app.lyrify.huddle.KeptReaction
import app.lyrify.huddle.Received
import app.lyrify.huddle.Sent
import app.lyrify.huddle.SongFile
import app.lyrify.huddle.SqlHuddleLog
import app.lyrify.huddle.bell
import app.lyrify.huddle.lantern
import app.lyrify.library.Library
import app.lyrify.library.SongRef
import app.lyrify.library.song
import app.lyrify.player.Queue
import app.lyrify.player.QueueBook
import app.lyrify.player.QueueItem
import app.lyrify.player.QueueSource
import app.lyrify.player.Repeat
import app.lyrify.player.SourceKind
import app.lyrify.player.Suggested
import app.lyrify.settings.Settings
import app.lyrify.settings.SettingsStore
import app.lyrify.suggestions.AUTOPLAY_SONGS
import app.lyrify.suggestions.FOR_YOU_SONGS
import app.lyrify.suggestions.Suggestions
import java.time.ZoneOffset
import kotlin.random.Random
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.flowOf
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.test.runCurrent
import kotlinx.coroutines.test.runTest
import kotlinx.datetime.LocalDate
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

/**
 * T-A8-1, pinned on the code before A8 moves plays.db's SQL to :shared: one scenario through every statement of
 * [SqlPlayLog] and [SqlHuddleLog] on Android's SQLite, the rows it leaves (each value as SQLite quotes it, so its type
 * shows) and what each read gives back. The move keeps both as they are.
 */
@OptIn(ExperimentalCoroutinesApi::class)
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35])
class PlaysDbRowsTest {
    private val db = PlaysDb(ApplicationProvider.getApplicationContext(), name = null)
    private val sql = OpenHelperSql(db)
    private val plays = SqlPlayLog(sql, Dispatchers.Unconfined)
    private val huddle = SqlHuddleLog(sql, Dispatchers.Unconfined)

    @After
    fun close() = db.close()

    @Test
    fun `the plays, the interactions and the offers keep the rows and read back as before A8`() = runBlocking {
        val song = SongRef("/music/Kit Calloway/Paper Lantern.mp3", 42)
        val bellSong = SongRef("/music/Kit Calloway/Brass Bell.mp3")
        val start = PlayStart(StartedBy.PICKED, SourceKind.PLAYLIST, true, "paper lantern|kit calloway|harbour glass|101", OutputKind.BLUETOOTH, "pl-7", Suggested.MOOD)
        val full = LoggedPlay(
            song, T0, 190_000, counted = true, start = start, zoneOffsetMinutes = 180, end = PlayEnded(PlayEnd.FINISHED, 201_000), clockMs = 195_000,
            seeks = listOf(PlaySeek(30_000, 10_000, 31_000)), replay = true, coveredMs = 170_000,
        )
        // A saved queue's own key: kept as written, read as no playlist.
        val own = LoggedPlay(bellSong, T0 + HOUR, 5_000, counted = false, start = PlayStart(StartedBy.AUTO, SourceKind.PLAYLIST, false, null, playlistId = "pl-7#q3"), zoneOffsetMinutes = -300)
        val skip = LoggedPlay(bellSong, T0 + 2 * HOUR, 400, counted = false, end = PlayEnded(PlayEnd.NEXT, 400))
        val again = LoggedPlay(song.copy(mediaStoreId = 43), T0 + 3 * HOUR, 120_000, counted = true, imported = true)
        val old = LoggedPlay(song, T0 - DAY, 60_000, counted = true)
        val gone = LoggedPlay(SongRef("/music/gone.mp3"), T0 + 4 * HOUR, 2_000, counted = false)

        plays.put(full)
        plays.put(own, OpenState(187_500, 5_000, listOf(HeardSpan(0, 5_000))))
        plays.put(own.copy(heardMs = 6_000, clockMs = 6_100, coveredMs = 6_000, zoneOffsetMinutes = 0), OpenState(187_500, 6_000, listOf(HeardSpan(0, 6_000))))
        plays.put(skip)
        plays.put(gone)
        plays.removeAll(listOf(gone))
        plays.note(Interaction(T0, InteractionKind.SEARCH, 180, Target(TargetKind.SONG, song.path), "lantern"))
        plays.note(Interaction(T0 + 1, InteractionKind.OPEN, 180, Target(TargetKind.ALBUM, "harbour glass")))
        plays.note(Interaction(T0 + 2, InteractionKind.LYRICS, null, Target(TargetKind.SONG, song.path)))
        plays.note(Interaction(T0 + 3, InteractionKind.SEARCH, 180, null, "brass"))
        plays.forget(listOf(T0 + 3))
        plays.putAll(listOf(again, old), listOf(Interaction(T0 + 1, InteractionKind.OPEN, 0, Target(TargetKind.ARTIST, "Kit Calloway")), Interaction(T0 - DAY, InteractionKind.LYRICS, 60)))
        plays.offer(MoodOffer(T0, T0 + 10, song.path, 1, 0.25, explore = true, reason = "explore", sim = "sound"))
        plays.offer(MoodOffer(T0, T0 + 10, song.path, 9, 0.75, explore = false, reason = "kept", outcome = "finished", outcomeAt = T0 + 500))
        plays.offer(MoodOffer(T0, T0 + 20, bellSong.path, 2, 0.5, explore = false, reason = "kept"))

        val answers = reads(
            "openPlays" to plays.openPlays(),
            "totals" to plays.totals(),
            "totals from T0 until T0+3h" to plays.totals(T0, T0 + 3 * HOUR),
            "all" to plays.all(),
            "since T0+1h" to plays.since(T0 + HOUR),
            "interactions" to plays.interactions(),
            "interactions from T0+1 until T0+3" to plays.interactions(T0 + 1, T0 + 3),
            "offers" to plays.offers(),
            "offers from T0+15" to plays.offers(T0 + 15, null),
        )
        assertEquals(PLAYS, rows("plays", "open_plays", "interactions", "mood_offers") + "\n" + answers)
    }

    @Test
    fun `Huddle's history and the Camp log keep the rows and read back as before A8`() = runBlocking {
        val sent = Sent("m-1", "f-wren", T0, Card(CardKind.SONG, listOf(lantern), note = "for the drive"), delivered = false)
        val got = Received("m-2", "f-wren", T0 + 1_000, Card(CardKind.ALBUM, listOf(lantern, bell), name = "Harbour Glass"))
        val read = Received("m-3", "f-auk", T0 + 2_000, Card(CardKind.SONG, listOf(bell)), opened = true, dismissed = true)
        // A Camp's song file: kept, read by its id, and left out of every list.
        val file = SongFile("audio-mp3:" + "a1".repeat(32), "mp3", "Zm9vYmFyYmF6cXV4MTIzNA", "kjb-huddle.up.railway.app", 8_400_000, 9, T0 + DAY, campId = "Q".repeat(22))
        val campFile = Received("m-4", "f-auk", T0 + 3_000, Card(CardKind.SONG, listOf(bell), file = file))
        val wrenPlay = FriendPlay("f-wren", T0 - 10, lantern, favourite = true)
        val aukPlay = FriendPlay("f-auk", T0, bell)
        val longAgo = FriendPlay("f-auk", T0 - DAY, bell)

        huddle.keep(listOf(sent, got, read, campFile), listOf(wrenPlay, aukPlay, longAgo, aukPlay), playsFrom = T0 - HOUR)
        huddle.opened("m-2", dismissed = true)
        huddle.opened(listOf("m-1", "m-3"))
        huddle.keepCamp(CampVisit("c-1", T0, hosted = true, endedAt = null, lastSeen = T0 + 60_000, togetherMs = 60_000, friends = mapOf("f-wren" to 60_000L), others = 1, inMs = 60_000))
        huddle.keepCamp(CampVisit("c-1", T0 + 5, hosted = false, endedAt = null, lastSeen = T0 + 300_000, togetherMs = 240_000, friends = mapOf("f-wren" to 240_000L), host = "f-auk", others = 2, inMs = 240_000))
        huddle.keepCamp(CampVisit("c-2", T0 + HOUR, hosted = false, endedAt = T0 + 2 * HOUR, lastSeen = T0 + 2 * HOUR, togetherMs = HOUR, friends = mapOf("f-auk" to HOUR), host = "f-auk", inMs = HOUR))
        huddle.keepReaction(KeptReaction("r-1", "c-1", T0 + 5, "🔥", sent = true, friend = null, hash = "h-1"))
        huddle.keepReaction(KeptReaction("r-2", "c-1", T0 + 6, "🎸", sent = false, friend = "f-wren", hash = null))
        huddle.keepReaction(KeptReaction("r-1", "c-1", T0 + 9, "🎸", sent = false, friend = "f-auk", hash = null))
        huddle.keepCampSong(KeptCampSong("c-1", T0, "h-1", lantern))
        huddle.keepCampSong(KeptCampSong("c-1", T0 + 201_000, "h-2", bell))
        huddle.keepCampSong(KeptCampSong("c-2", T0 + HOUR, "h-2", bell))
        huddle.keepMoment(KeptMoment("c-1", T0 + 7, CampRecap.DEDICATED, "f-wren", code = "own", note = "for you", hash = "h-1"))
        huddle.keepMoment(KeptMoment("c-1", T0 + 8, CampRecap.JOINED, "f-wren"))
        // A Camp of moments alone has no recap to fold into, so folding drops its moments.
        huddle.keepMoment(KeptMoment("c-3", T0 + 9, CampRecap.JOINED, "f-auk"))
        huddle.closeCamps()

        val answers = reads(
            "card m-4" to listOfNotNull(huddle.card("m-4")),
            "thread f-wren" to huddle.thread("f-wren", 0, 10),
            "thread f-wren from 1" to huddle.thread("f-wren", 1, 10),
            "received" to huddle.received(0, 10),
            "received f-auk" to huddle.received("f-auk", 0, 10),
            "cards" to huddle.cards(0, 10),
            "cards 1 of them" to huddle.cards(0, 1),
            "plays" to huddle.plays(null, 0, 10),
            "plays f-wren" to huddle.plays("f-wren", 0, 10),
            "plays since T0" to huddle.playsSince(T0),
            "recap c-1" to listOfNotNull(huddle.recapOf("c-1")),
            "camps since T0+1h" to listOfNotNull(huddle.campHistorySince(T0 + HOUR)),
        )
        val kept = rows("huddle_cards", "friend_plays", "camp_visits", "camp_friends", "camp_reactions", "camp_songs", "camp_moments", "camp_recaps")
        huddle.foldCamps(setOf("c-2"))
        val folded = reads("folded but c-2" to listOfNotNull(huddle.campHistorySince(0)))
        // A recap naming Wren that no longer reads: letting Wren go drops it.
        db.writableDatabase.execSQL(PlaysSchema.CAMP_RECAP, arrayOf<Any?>("c-9", T0 - DAY, T0 - DAY + HOUR, 0L, """{"friends":{"f-wren":1}"""))
        huddle.forget("f-wren")
        val left = rows("huddle_cards", "friend_plays", "camp_visits", "camp_friends", "camp_reactions", "camp_songs", "camp_moments", "camp_recaps")
        assertEquals(HUDDLE, listOf(kept, answers, folded, left).joinToString("\n"))
    }

    @Test
    fun `a transaction that throws keeps none of its writes and throws on`() {
        val thrown = runCatching {
            sql.transaction {
                sql.execute(PlaysSchema.NOTE, PlaysSchema.noteArgs(Interaction(T0, InteractionKind.SEARCH, 180)))
                error("stopped")
            }
        }.exceptionOrNull()
        assertEquals("stopped", thrown?.message)
        assertEquals("interactions:", rows("interactions"))
    }

    /** The file [name] as 4.7.0's own helper opens it: version 14, a newer file left as it is. */
    private fun <T> as470(name: String = "plays-470.db", work: (SQLiteDatabase) -> T): T = object : SQLiteOpenHelper(ApplicationProvider.getApplicationContext(), name, null, 14) {
        override fun onCreate(db: SQLiteDatabase) = PlaysSchema.upgrade(0, 14).forEach(db::execSQL)
        override fun onUpgrade(db: SQLiteDatabase, oldVersion: Int, newVersion: Int) = error("from $oldVersion")
        override fun onDowngrade(db: SQLiteDatabase, oldVersion: Int, newVersion: Int) = Unit
    }.apply { setWriteAheadLoggingEnabled(true) }.use { work(it.writableDatabase) }

    /** The same file as this KJB opens it. */
    private suspend fun <T> updated(name: String = "plays-470.db", work: suspend (SqlPlayLog) -> T): T =
        PlaysDb(ApplicationProvider.getApplicationContext(), name).use { work(SqlPlayLog(OpenHelperSql(it), Dispatchers.Unconfined)) }

    @Test
    fun `a play 4_7_0 kept open goes on after the update with all it covered, before it too`() = runTest {
        val song = SongRef("/music/Kit Calloway/Paper Lantern.mp3")
        as470("plays-470-open.db") { db ->
            db.execSQL("INSERT INTO plays (path, started_at, heard_ms, counted, started_by, clock_ms) VALUES ('${song.path}', $T0, 100000, 0, 'picked', 100000)")
            // Its first minute, 40 seconds of that twice.
            db.execSQL("INSERT INTO open_plays (path, started_at, duration_ms, position_ms, spans) VALUES ('${song.path}', $T0, 200000, 60000, '0-60000')")
        }
        updated("plays-470-open.db") { log ->
            assertEquals(listOf(null), log.openPlays().map { it.play.coveredMs })
            val counter = PlayCounter(log, MutableStateFlow(90), backgroundScope)
            counter.onEvent(PlayEvent.Started(1, song, T0 + HOUR, 200_000, null))
            for (ms in 0..50_000L step 5_000) counter.onEvent(PlayEvent.Position(1, song, T0 + HOUR + ms, 60_000 + ms, playing = true))
            counter.onEvent(PlayEvent.Ended(1, song, T0 + HOUR + 50_000, 110_000, PlayEnd.NEXT))
            runCurrent()
            assertEquals(listOf(Triple(T0, 150_000L, 110_000L)), log.all()?.map { Triple(it.startedAt, it.heardMs, it.coveredMs) })
        }
    }

    @Test
    fun `a 4_7_0 file gains what each play covered, and keeps it through 4_7_0 put back over it and the next update`() = runBlocking {
        fun SQLiteDatabase.play(path: String, at: Long) =
            execSQL("INSERT INTO plays (path, started_at, heard_ms, counted, started_by, ended_how, ended_at_ms, clock_ms) VALUES ('$path', $at, 190000, 1, 'picked', 'finished', 201000, 195000)")
        fun kept(path: String, at: Long) =
            LoggedPlay(SongRef(path), at, 190_000, counted = true, start = PlayStart(StartedBy.PICKED, null, false, null), end = PlayEnded(PlayEnd.FINISHED, 201_000), clockMs = 195_000)
        val old = kept("/music/Kit Calloway/Paper Lantern.mp3", T0)
        val new = LoggedPlay(SongRef("/music/Kit Calloway/Brass Bell.mp3"), T0 + HOUR, 90_000, counted = true, clockMs = 90_000, coveredMs = 60_000)
        val between = kept("/music/Kit Calloway/Tin Whistle.mp3", T0 + 2 * HOUR)

        as470 { it.play(old.song.path, old.startedAt) }
        updated { log ->
            assertEquals(listOf(old), log.all())
            log.put(new)
            assertEquals(listOf(new), log.written(1, 0))
        }
        as470 { db ->
            db.play(between.song.path, between.startedAt)
            db.execSQL("UPDATE plays SET heard_ms = 95000 WHERE path = '${new.song.path}'")
        }
        updated { log ->
            assertEquals(listOf(old, new.copy(heardMs = 95_000), between), log.all())
            assertEquals("4.7.0's writes are numbered", 4L, log.writes())
            log.put(between.copy(coveredMs = 70_000))
            assertEquals(listOf(between.copy(coveredMs = 70_000)), log.written(4, 0))
        }
    }

    @Test
    fun `a file 4_7_0 opened in between keeps what was offered and looked at, and takes more`() = runBlocking {
        val context = ApplicationProvider.getApplicationContext<Context>()
        val name = "between.db"
        val look = Look(LocalDate(2026, 12, 28), "for_you", setOf("/a"))
        val song = { path: String, at: Long -> LoggedPlay(SongRef(path), at, 60_000, counted = true, start = PlayStart(StartedBy.SUGGESTED, SourceKind.PLAYLIST, false, null, queue = "q1")) }
        PlaysDb(context, name).use { db ->
            val log = SqlPlayLog(OpenHelperSql(db), Dispatchers.Unconfined)
            assertTrue(log.offered("q1", listOf(OfferBatch(T0, Suggested.AUTOPLAY, "mix", listOf(Offer("/a", "familiar", true), Offer("/b", "discover", false)))), emptyList()))
            assertTrue(log.looked(look))
        }
        // 4.7.0's own helper: version 14, a newer file kept as it is.
        object : SQLiteOpenHelper(context, name, null, 14) {
            override fun onCreate(db: SQLiteDatabase) = error("a new file")
            override fun onUpgrade(db: SQLiteDatabase, oldVersion: Int, newVersion: Int) = error("an older file")
            override fun onDowngrade(db: SQLiteDatabase, oldVersion: Int, newVersion: Int) = Unit
        }.use { old ->
            old.writableDatabase.execSQL(PlaysSchema.PUT, PlaysSchema.putArgs(song("/a", T0 + 5)))
            assertEquals(14, old.readableDatabase.version)
        }
        PlaysDb(context, name).use { db ->
            val log = SqlPlayLog(OpenHelperSql(db), Dispatchers.Unconfined)
            assertEquals(listOf(look), log.looks(look.day))
            assertEquals(PlaysSchema.VERSION, db.readableDatabase.version)
            log.put(song("/b", T0 + 10))
            assertEquals(listOf("/a", "/b"), log.all()!!.map { it.song.path })
            val offers = db.readableDatabase.rawQuery("SELECT s.path || ' ' || coalesce(outcome, 'none') || ' ' || coalesce(played_at, 0) FROM offers AS o LEFT JOIN offer_songs AS s ON s.batch = o.batch AND s.n = o.n ORDER BY s.path", null)
            assertEquals(listOf("/a none 0", "/b played ${T0 + 10}"), offers.use { rows -> buildList { while (rows.moveToNext()) add(rows.getString(0)) } })
        }
    }

    @Test
    fun `the suggestions start on the history 4_7_0 left, note what they gave in it and leave its plays as they were`() = runBlocking {
        val songs = List(60) { song("Music/Wren ${it % 12}/Tide $it.mp3", artist = "Wren ${it % 12}", album = "Harbour ${it % 12}", id = it + 1L) }
        val library = Library.of(songs, Settings())
        val now = T0 + 30 * DAY
        as470("plays-470-heard.db") { db ->
            songs.take(30).forEachIndexed { at, song ->
                db.execSQL("INSERT INTO plays (path, started_at, heard_ms, counted, started_by, ended_how, ended_at_ms) VALUES ('${song.path}', ${now - (at % 20 + 2) * DAY}, 200000, 1, 'picked', 'finished', 200000)")
            }
        }
        val settings = object : SettingsStore {
            override val settings = flowOf(Settings())
            override suspend fun update(change: (Settings) -> Settings) = true
        }
        updated("plays-470-heard.db") { log ->
            val before = log.all()
            val suggestions = Suggestions(log, { library }, { emptyMap() }, settings, forYouFile = null, clock = { now }, compute = Dispatchers.Unconfined, random = Random(7), zone = { ZoneOffset.UTC })
            val forYou = suggestions.forYou()
            assertEquals(FOR_YOU_SONGS, forYou.size)
            assertEquals("those just heard are left out", emptySet<String>(), forYou.map { it.song.path }.intersect(before!!.map { it.song.path }.toSet()))
            suggestions.looked(weekly = false, forYou.picks)
            val book = QueueBook(listOf(Queue("q1", QueueSource(SourceKind.SONGS, "songs", "Songs"), listOf(QueueItem(1, songs[0].ref)))), currentId = "q1", nextUid = 2)
            val feeds = suggestions.feed(book.current!!, Repeat.OFF, autoplay = true)
            val fed = feeds.fold(book) { to, feed -> to.suggest(feed.queueId, feed.songs, feed.by) }
            assertEquals(List(AUTOPLAY_SONGS) { Suggested.AUTOPLAY }, fed.current!!.items.drop(1).map { it.suggested })
            assertTrue(suggestions.offered(feeds, book.current!!, fed.current!!))
            val look = Look(LocalDate(2027, 2, 14), "for_you", forYou.map { it.song.path }.toSet())
            assertEquals(listOf(look), log.looks(look.day))
            assertEquals(30, before.size)
            assertEquals(before, log.all())
        }
    }

    /** Each read, named, with what it gave, one line each. */
    private fun reads(vararg reads: Pair<String, List<Any>?>): String = reads.joinToString("\n") { (what, read) -> "$what:" + read.orEmpty().joinToString("") { "\n  $it" } }

    /** Each table's rows, each value as SQLite's quote() gives it (text in quotes, a number bare, NULL), in their text's order. */
    private fun rows(vararg tables: String): String = tables.joinToString("\n") { table ->
        val columns = db.readableDatabase.rawQuery("PRAGMA table_info($table)", null).use { rows -> buildList { while (rows.moveToNext()) add(rows.getString(1)) } }
        val sql = "SELECT row FROM (SELECT ${columns.joinToString(" || ',' || ") { "quote($it)" }} AS row FROM $table) ORDER BY row"
        "$table:" + db.readableDatabase.rawQuery(sql, null).use { rows -> buildList { while (rows.moveToNext()) add("\n  " + rows.getString(0)) } }.joinToString("")
    }

    private companion object {
        const val T0: Long = 1_800_000_000_000L
        const val HOUR: Long = 3_600_000L
        const val DAY: Long = 24 * HOUR

        val PLAYS: String = """
            |plays:
            |  '/music/Kit Calloway/Brass Bell.mp3',1800003600000,NULL,6000,0,'auto','playlist',0,-300,NULL,NULL,NULL,0,6100,NULL,'pl-7#q3',NULL,0,NULL,3,6000
            |  '/music/Kit Calloway/Brass Bell.mp3',1800007200000,NULL,400,0,NULL,NULL,NULL,NULL,NULL,'next',400,0,NULL,NULL,NULL,NULL,0,NULL,4,NULL
            |  '/music/Kit Calloway/Paper Lantern.mp3',1799913600000,42,60000,1,NULL,NULL,NULL,NULL,NULL,NULL,NULL,0,NULL,NULL,NULL,NULL,0,NULL,7,NULL
            |  '/music/Kit Calloway/Paper Lantern.mp3',1800000000000,42,190000,1,'picked','playlist',1,180,'paper lantern|kit calloway|harbour glass|101','finished',201000,0,195000,'bluetooth','pl-7','30000>10000@31000',1,'mood',1,170000
            |  '/music/Kit Calloway/Paper Lantern.mp3',1800010800000,43,120000,1,NULL,NULL,NULL,NULL,NULL,NULL,NULL,1,NULL,NULL,NULL,NULL,0,NULL,6,NULL
            |open_plays:
            |  '/music/Kit Calloway/Brass Bell.mp3',1800003600000,187500,6000,'0-6000'
            |interactions:
            |  1799913600000,'lyrics',60,NULL,NULL,NULL
            |  1800000000000,'search',180,'lantern','song','/music/Kit Calloway/Paper Lantern.mp3'
            |  1800000000001,'open',180,NULL,'album','harbour glass'
            |  1800000000002,'lyrics',NULL,NULL,'song','/music/Kit Calloway/Paper Lantern.mp3'
            |  1800000000003,'search',180,NULL,NULL,NULL
            |mood_offers:
            |  1800000000000,1800000000010,'/music/Kit Calloway/Paper Lantern.mp3',1,0.25,1,'explore','finished',1800000000500,'sound'
            |  1800000000000,1800000000020,'/music/Kit Calloway/Brass Bell.mp3',2,0.5,0,'kept',NULL,NULL,NULL
            |openPlays:
            |  StoredPlay(play=LoggedPlay(song=SongRef(path=/music/Kit Calloway/Brass Bell.mp3, mediaStoreId=null), startedAt=1800003600000, heardMs=6000, counted=false, start=null, zoneOffsetMinutes=null, end=null, imported=false, clockMs=6100, seeks=[], replay=false, coveredMs=6000), state=OpenState(durationMs=187500, positionMs=6000, spans=[HeardSpan(startMs=0, endMs=6000)]))
            |totals:
            |  SongPlays(song=SongRef(path=/music/Kit Calloway/Brass Bell.mp3, mediaStoreId=null), count=0, lastPlayedAt=null, heardMs=6000)
            |  SongPlays(song=SongRef(path=/music/Kit Calloway/Paper Lantern.mp3, mediaStoreId=43), count=3, lastPlayedAt=1800010800000, heardMs=370000)
            |totals from T0 until T0+3h:
            |  SongPlays(song=SongRef(path=/music/Kit Calloway/Brass Bell.mp3, mediaStoreId=null), count=0, lastPlayedAt=null, heardMs=6000)
            |  SongPlays(song=SongRef(path=/music/Kit Calloway/Paper Lantern.mp3, mediaStoreId=43), count=1, lastPlayedAt=1800000000000, heardMs=190000)
            |all:
            |  LoggedPlay(song=SongRef(path=/music/Kit Calloway/Paper Lantern.mp3, mediaStoreId=42), startedAt=1799913600000, heardMs=60000, counted=true, start=null, zoneOffsetMinutes=null, end=null, imported=false, clockMs=null, seeks=[], replay=false, coveredMs=null)
            |  LoggedPlay(song=SongRef(path=/music/Kit Calloway/Paper Lantern.mp3, mediaStoreId=42), startedAt=1800000000000, heardMs=190000, counted=true, start=PlayStart(by=PICKED, source=PLAYLIST, shuffled=true, songKey=paper lantern|kit calloway|harbour glass|101, output=BLUETOOTH, playlistId=pl-7, suggested=MOOD, queue=null), zoneOffsetMinutes=180, end=PlayEnded(how=FINISHED, atMs=201000), imported=false, clockMs=195000, seeks=[PlaySeek(fromMs=30000, toMs=10000, afterMs=31000)], replay=true, coveredMs=170000)
            |  LoggedPlay(song=SongRef(path=/music/Kit Calloway/Brass Bell.mp3, mediaStoreId=null), startedAt=1800003600000, heardMs=6000, counted=false, start=PlayStart(by=AUTO, source=PLAYLIST, shuffled=false, songKey=null, output=null, playlistId=null, suggested=null, queue=null), zoneOffsetMinutes=-300, end=null, imported=false, clockMs=6100, seeks=[], replay=false, coveredMs=6000)
            |  LoggedPlay(song=SongRef(path=/music/Kit Calloway/Brass Bell.mp3, mediaStoreId=null), startedAt=1800007200000, heardMs=400, counted=false, start=null, zoneOffsetMinutes=null, end=PlayEnded(how=NEXT, atMs=400), imported=false, clockMs=null, seeks=[], replay=false, coveredMs=null)
            |  LoggedPlay(song=SongRef(path=/music/Kit Calloway/Paper Lantern.mp3, mediaStoreId=43), startedAt=1800010800000, heardMs=120000, counted=true, start=null, zoneOffsetMinutes=null, end=null, imported=true, clockMs=null, seeks=[], replay=false, coveredMs=null)
            |since T0+1h:
            |  LoggedPlay(song=SongRef(path=/music/Kit Calloway/Brass Bell.mp3, mediaStoreId=null), startedAt=1800003600000, heardMs=6000, counted=false, start=PlayStart(by=AUTO, source=PLAYLIST, shuffled=false, songKey=null, output=null, playlistId=null, suggested=null, queue=null), zoneOffsetMinutes=-300, end=null, imported=false, clockMs=6100, seeks=[], replay=false, coveredMs=6000)
            |  LoggedPlay(song=SongRef(path=/music/Kit Calloway/Brass Bell.mp3, mediaStoreId=null), startedAt=1800007200000, heardMs=400, counted=false, start=null, zoneOffsetMinutes=null, end=PlayEnded(how=NEXT, atMs=400), imported=false, clockMs=null, seeks=[], replay=false, coveredMs=null)
            |  LoggedPlay(song=SongRef(path=/music/Kit Calloway/Paper Lantern.mp3, mediaStoreId=43), startedAt=1800010800000, heardMs=120000, counted=true, start=null, zoneOffsetMinutes=null, end=null, imported=true, clockMs=null, seeks=[], replay=false, coveredMs=null)
            |interactions:
            |  Interaction(at=1799913600000, kind=LYRICS, zoneOffsetMinutes=60, target=null, words=null)
            |  Interaction(at=1800000000000, kind=SEARCH, zoneOffsetMinutes=180, target=Target(kind=SONG, key=/music/Kit Calloway/Paper Lantern.mp3), words=lantern)
            |  Interaction(at=1800000000001, kind=OPEN, zoneOffsetMinutes=180, target=Target(kind=ALBUM, key=harbour glass), words=null)
            |  Interaction(at=1800000000002, kind=LYRICS, zoneOffsetMinutes=null, target=Target(kind=SONG, key=/music/Kit Calloway/Paper Lantern.mp3), words=null)
            |  Interaction(at=1800000000003, kind=SEARCH, zoneOffsetMinutes=180, target=null, words=null)
            |interactions from T0+1 until T0+3:
            |  Interaction(at=1800000000001, kind=OPEN, zoneOffsetMinutes=180, target=Target(kind=ALBUM, key=harbour glass), words=null)
            |  Interaction(at=1800000000002, kind=LYRICS, zoneOffsetMinutes=null, target=Target(kind=SONG, key=/music/Kit Calloway/Paper Lantern.mp3), words=null)
            |offers:
            |  MoodOffer(session=1800000000000, at=1800000000010, song=/music/Kit Calloway/Paper Lantern.mp3, slot=1, chance=0.25, explore=true, reason=explore, outcome=finished, outcomeAt=1800000000500, sim=sound)
            |  MoodOffer(session=1800000000000, at=1800000000020, song=/music/Kit Calloway/Brass Bell.mp3, slot=2, chance=0.5, explore=false, reason=kept, outcome=null, outcomeAt=null, sim=null)
            |offers from T0+15:
            |  MoodOffer(session=1800000000000, at=1800000000020, song=/music/Kit Calloway/Brass Bell.mp3, slot=2, chance=0.5, explore=false, reason=kept, outcome=null, outcomeAt=null, sim=null)
        """.trimMargin()

        val HUDDLE: String = """
            |huddle_cards:
            |  'm-1','f-wren',1,1800000000000,'{"k":"song","m":"for the drive","s":[{"t":"Paper Lantern","a":"Kit Calloway","l":"Harbour Glass","d":201000}]}',0,0,0,1
            |  'm-2','f-wren',0,1800000001000,'{"k":"album","n":"Harbour Glass","s":[{"t":"Paper Lantern","a":"Kit Calloway","l":"Harbour Glass","d":201000},{"t":"Brass Bell","a":"Kit Calloway","l":"Harbour Glass","d":187500}]}',1,1,1,1
            |  'm-3','f-auk',0,1800000002000,'{"k":"song","s":[{"t":"Brass Bell","a":"Kit Calloway","l":"Harbour Glass","d":187500}]}',1,1,1,1
            |  'm-4','f-auk',0,1800000003000,'{"k":"song","s":[{"t":"Brass Bell","a":"Kit Calloway","l":"Harbour Glass","d":187500}],"f":{"h":"audio-mp3:a1a1a1a1a1a1a1a1a1a1a1a1a1a1a1a1a1a1a1a1a1a1a1a1a1a1a1a1a1a1a1a1","x":"mp3","g":"Zm9vYmFyYmF6cXV4MTIzNA","o":"kjb-huddle.up.railway.app","z":8400000,"b":9,"e":1800086400000,"c":"QQQQQQQQQQQQQQQQQQQQQQ"}}',0,0,1,1
            |friend_plays:
            |  'f-auk',1800000000000,'Brass Bell','Kit Calloway','Harbour Glass',187500,0
            |  'f-wren',1799999999990,'Paper Lantern','Kit Calloway','Harbour Glass',201000,1
            |camp_visits:
            |  'c-1',1800000000000,1,1800000300000,1800000300000,300000,NULL,2,300000
            |  'c-2',1800003600000,0,1800007200000,1800007200000,3600000,'f-auk',0,3600000
            |camp_friends:
            |  'c-1','f-wren',300000
            |  'c-2','f-auk',3600000
            |camp_reactions:
            |  'r-1','c-1',1800000000005,'🔥',1,NULL,'h-1'
            |  'r-2','c-1',1800000000006,'🎸',0,'f-wren',NULL
            |camp_songs:
            |  'c-1',1800000000000,'h-1','Paper Lantern','Kit Calloway','Harbour Glass',201000
            |  'c-1',1800000201000,'h-2','Brass Bell','Kit Calloway','Harbour Glass',187500
            |  'c-2',1800003600000,'h-2','Brass Bell','Kit Calloway','Harbour Glass',187500
            |camp_moments:
            |  'c-1',1800000000007,'dedicated','f-wren','own','for you','h-1'
            |  'c-1',1800000000008,'joined','f-wren',NULL,NULL,NULL
            |  'c-3',1800000000009,'joined','f-auk',NULL,NULL,NULL
            |camp_recaps:
            |card m-4:
            |  Received(id=m-4, friend=f-auk, at=1800000003000, card=Card(kind=SONG, songs=[CardSong(title=Brass Bell, artist=Kit Calloway, album=Harbour Glass, durationMs=187500)], name=null, note=null, file=SongFile(hash=audio-mp3:a1a1a1a1a1a1a1a1a1a1a1a1a1a1a1a1a1a1a1a1a1a1a1a1a1a1a1a1a1a1a1a1, ext=mp3, fileId=Zm9vYmFyYmF6cXV4MTIzNA, host=kjb-huddle.up.railway.app, size=8400000, parts=9, expiresAt=1800086400000, key=null, token=null, campId=QQQQQQQQQQQQQQQQQQQQQQ, onRequest=false)), opened=false, dismissed=false, played=true)
            |thread f-wren:
            |  Received(id=m-2, friend=f-wren, at=1800000001000, card=Card(kind=ALBUM, songs=[CardSong(title=Paper Lantern, artist=Kit Calloway, album=Harbour Glass, durationMs=201000), CardSong(title=Brass Bell, artist=Kit Calloway, album=Harbour Glass, durationMs=187500)], name=Harbour Glass, note=null, file=null), opened=true, dismissed=true, played=true)
            |  Sent(id=m-1, friend=f-wren, at=1800000000000, card=Card(kind=SONG, songs=[CardSong(title=Paper Lantern, artist=Kit Calloway, album=Harbour Glass, durationMs=201000)], name=null, note=for the drive, file=null), delivered=false)
            |thread f-wren from 1:
            |  Sent(id=m-1, friend=f-wren, at=1800000000000, card=Card(kind=SONG, songs=[CardSong(title=Paper Lantern, artist=Kit Calloway, album=Harbour Glass, durationMs=201000)], name=null, note=for the drive, file=null), delivered=false)
            |received:
            |  Received(id=m-3, friend=f-auk, at=1800000002000, card=Card(kind=SONG, songs=[CardSong(title=Brass Bell, artist=Kit Calloway, album=Harbour Glass, durationMs=187500)], name=null, note=null, file=null), opened=true, dismissed=true, played=true)
            |  Received(id=m-2, friend=f-wren, at=1800000001000, card=Card(kind=ALBUM, songs=[CardSong(title=Paper Lantern, artist=Kit Calloway, album=Harbour Glass, durationMs=201000), CardSong(title=Brass Bell, artist=Kit Calloway, album=Harbour Glass, durationMs=187500)], name=Harbour Glass, note=null, file=null), opened=true, dismissed=true, played=true)
            |received f-auk:
            |  Received(id=m-3, friend=f-auk, at=1800000002000, card=Card(kind=SONG, songs=[CardSong(title=Brass Bell, artist=Kit Calloway, album=Harbour Glass, durationMs=187500)], name=null, note=null, file=null), opened=true, dismissed=true, played=true)
            |cards:
            |  Received(id=m-3, friend=f-auk, at=1800000002000, card=Card(kind=SONG, songs=[CardSong(title=Brass Bell, artist=Kit Calloway, album=Harbour Glass, durationMs=187500)], name=null, note=null, file=null), opened=true, dismissed=true, played=true)
            |  Received(id=m-2, friend=f-wren, at=1800000001000, card=Card(kind=ALBUM, songs=[CardSong(title=Paper Lantern, artist=Kit Calloway, album=Harbour Glass, durationMs=201000), CardSong(title=Brass Bell, artist=Kit Calloway, album=Harbour Glass, durationMs=187500)], name=Harbour Glass, note=null, file=null), opened=true, dismissed=true, played=true)
            |  Sent(id=m-1, friend=f-wren, at=1800000000000, card=Card(kind=SONG, songs=[CardSong(title=Paper Lantern, artist=Kit Calloway, album=Harbour Glass, durationMs=201000)], name=null, note=for the drive, file=null), delivered=false)
            |cards 1 of them:
            |  Received(id=m-3, friend=f-auk, at=1800000002000, card=Card(kind=SONG, songs=[CardSong(title=Brass Bell, artist=Kit Calloway, album=Harbour Glass, durationMs=187500)], name=null, note=null, file=null), opened=true, dismissed=true, played=true)
            |plays:
            |  FriendPlay(friend=f-auk, at=1800000000000, song=CardSong(title=Brass Bell, artist=Kit Calloway, album=Harbour Glass, durationMs=187500), favourite=false)
            |  FriendPlay(friend=f-wren, at=1799999999990, song=CardSong(title=Paper Lantern, artist=Kit Calloway, album=Harbour Glass, durationMs=201000), favourite=true)
            |plays f-wren:
            |  FriendPlay(friend=f-wren, at=1799999999990, song=CardSong(title=Paper Lantern, artist=Kit Calloway, album=Harbour Glass, durationMs=201000), favourite=true)
            |plays since T0:
            |  FriendPlay(friend=f-auk, at=1800000000000, song=CardSong(title=Brass Bell, artist=Kit Calloway, album=Harbour Glass, durationMs=187500), favourite=false)
            |recap c-1:
            |  CampRecap(campId=c-1, startedAt=1800000000000, endedAt=1800000300000, hosted=true, host=null, togetherMs=300000, inMs=300000, friends={f-wren=300000}, others=2, sent={🔥=1}, received={🎸=1}, loved={h-1=1}, songs=[RecapSong(hash=h-1, song=CardSong(title=Paper Lantern, artist=Kit Calloway, album=Harbour Glass, durationMs=201000), at=1800000000000, heardMs=201000), RecapSong(hash=h-2, song=CardSong(title=Brass Bell, artist=Kit Calloway, album=Harbour Glass, durationMs=187500), at=1800000201000, heardMs=99000)], dedications=[RecapDedication(from=f-wren, to=own, hash=h-1, note=for you, thanked=false)], otherDedications=0, goodbyes=[], joins=1, breaks=0, lost=0, celebrations=0, newHost=null, closing=null)
            |camps since T0+1h:
            |  CampHistory(visits=[CampVisit(campId=c-2, startedAt=1800003600000, hosted=false, endedAt=1800007200000, lastSeen=1800007200000, togetherMs=3600000, friends={f-auk=3600000}, host=f-auk, others=0, inMs=3600000)], reactions=[], songs=[KeptCampSong(campId=c-2, at=1800003600000, hash=h-2, song=CardSong(title=Brass Bell, artist=Kit Calloway, album=Harbour Glass, durationMs=187500))], moments=[], recaps=[])
            |folded but c-2:
            |  CampHistory(visits=[CampVisit(campId=c-2, startedAt=1800003600000, hosted=false, endedAt=1800007200000, lastSeen=1800007200000, togetherMs=3600000, friends={f-auk=3600000}, host=f-auk, others=0, inMs=3600000)], reactions=[], songs=[KeptCampSong(campId=c-2, at=1800003600000, hash=h-2, song=CardSong(title=Brass Bell, artist=Kit Calloway, album=Harbour Glass, durationMs=187500))], moments=[], recaps=[CampRecap(campId=c-1, startedAt=1800000000000, endedAt=1800000300000, hosted=true, host=null, togetherMs=300000, inMs=300000, friends={f-wren=300000}, others=2, sent={🔥=1}, received={🎸=1}, loved={h-1=1}, songs=[RecapSong(hash=h-1, song=CardSong(title=Paper Lantern, artist=Kit Calloway, album=Harbour Glass, durationMs=201000), at=1800000000000, heardMs=201000), RecapSong(hash=h-2, song=CardSong(title=Brass Bell, artist=Kit Calloway, album=Harbour Glass, durationMs=187500), at=1800000201000, heardMs=99000)], dedications=[RecapDedication(from=f-wren, to=own, hash=h-1, note=for you, thanked=false)], otherDedications=0, goodbyes=[], joins=1, breaks=0, lost=0, celebrations=0, newHost=null, closing=null)])
            |huddle_cards:
            |  'm-3','f-auk',0,1800000002000,'{"k":"song","s":[{"t":"Brass Bell","a":"Kit Calloway","l":"Harbour Glass","d":187500}]}',1,1,1,1
            |  'm-4','f-auk',0,1800000003000,'{"k":"song","s":[{"t":"Brass Bell","a":"Kit Calloway","l":"Harbour Glass","d":187500}],"f":{"h":"audio-mp3:a1a1a1a1a1a1a1a1a1a1a1a1a1a1a1a1a1a1a1a1a1a1a1a1a1a1a1a1a1a1a1a1","x":"mp3","g":"Zm9vYmFyYmF6cXV4MTIzNA","o":"kjb-huddle.up.railway.app","z":8400000,"b":9,"e":1800086400000,"c":"QQQQQQQQQQQQQQQQQQQQQQ"}}',0,0,1,1
            |friend_plays:
            |  'f-auk',1800000000000,'Brass Bell','Kit Calloway','Harbour Glass',187500,0
            |camp_visits:
            |  'c-2',1800003600000,0,1800007200000,1800007200000,3600000,'f-auk',0,3600000
            |camp_friends:
            |  'c-2','f-auk',3600000
            |camp_reactions:
            |camp_songs:
            |  'c-2',1800003600000,'h-2','Brass Bell','Kit Calloway','Harbour Glass',187500
            |camp_moments:
            |camp_recaps:
            |  'c-1',1800000000000,1800000300000,1,'{"campId":"c-1","startedAt":1800000000000,"endedAt":1800000300000,"hosted":true,"host":null,"togetherMs":300000,"inMs":300000,"friends":{},"others":3,"sent":{"🔥":1},"received":{"🎸":1},"loved":{"h-1":1},"songs":[{"hash":"h-1","song":{"title":"Paper Lantern","artist":"Kit Calloway","album":"Harbour Glass","durationMs":201000},"at":1800000000000,"heardMs":201000},{"hash":"h-2","song":{"title":"Brass Bell","artist":"Kit Calloway","album":"Harbour Glass","durationMs":187500},"at":1800000201000,"heardMs":99000}],"dedications":[],"otherDedications":1,"goodbyes":[],"joins":1,"breaks":0,"lost":0,"celebrations":0,"newHost":null,"closing":null}'
        """.trimMargin()
    }
}
