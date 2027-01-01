package app.lyrify.stats

import androidx.sqlite.SQLiteConnection
import androidx.sqlite.SQLiteDriver
import androidx.sqlite.SQLiteStatement
import androidx.sqlite.execSQL
import app.lyrify.audio.OutputKind
import app.lyrify.huddle.CampPhase
import app.lyrify.huddle.CampRecap
import app.lyrify.huddle.CampView
import app.lyrify.huddle.CampVisit
import app.lyrify.huddle.Card
import app.lyrify.huddle.CardKind
import app.lyrify.huddle.CardSong
import app.lyrify.huddle.FriendPlay
import app.lyrify.huddle.HuddleState
import app.lyrify.huddle.KeptCampSong
import app.lyrify.huddle.KeptMoment
import app.lyrify.huddle.KeptReaction
import app.lyrify.huddle.Received
import app.lyrify.huddle.Sent
import app.lyrify.huddle.SongFile
import app.lyrify.huddle.SqlHuddleLog
import app.lyrify.huddle.watchCamp
import app.lyrify.library.SongRef
import app.lyrify.player.SourceKind
import app.lyrify.player.Suggested
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Deferred
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.async
import kotlinx.coroutines.cancel
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.emptyFlow
import kotlinx.coroutines.runBlocking
import okio.FileHandle
import okio.FileSystem
import okio.ForwardingFileSystem
import okio.IOException
import okio.Path
import okio.Source
import kotlinx.datetime.LocalDate
import kotlin.random.Random
import kotlin.test.AfterTest
import kotlin.test.Test
import kotlin.test.assertContentEquals
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertNull
import kotlin.test.assertTrue
import kotlin.time.Duration.Companion.milliseconds
import kotlin.time.TimeSource

/** The bundled SQLite the iPhone runs, on each platform these tests run on. */
internal expect fun testSqlDriver(): SQLiteDriver

/** The lyrics index's table statements, as LyricsIndex.kt (app) makes its index: T-I2-2 runs them on the bundled SQLite. */
internal val LYRICS_INDEX: List<String> = listOf(
    "CREATE TABLE songs (id INTEGER PRIMARY KEY, path TEXT NOT NULL UNIQUE, modified INTEGER NOT NULL, lines INTEGER NOT NULL)",
    "CREATE VIRTUAL TABLE lines USING fts4(folded, text, time, notindexed=text, notindexed=time, tokenize=unicode61 \"remove_diacritics=0\")",
)

/**
 * T-A8-1: plays.db's SQL through the [Sql] port on [DriverSql], the iPhone's: :app's PlaysDbRowsTest, copied (:app's
 * tests cannot see these): the same scenario through every statement of [SqlPlayLog] and [SqlHuddleLog] leaves the rows,
 * and reads back, as Android's SQLite did before A8. Then the port's own promises (the Sql KDoc), and T-I2-2.
 */
class SqlRowsTest {
    private val driver = testSqlDriver()
    private val folder = (FileSystem.SYSTEM_TEMPORARY_DIRECTORY / "kjb-sql-${Random.nextLong().toULong()}").also { FileSystem.SYSTEM.createDirectories(it) }
    private val sql = DriverSql(driver, ":memory:")
    private val plays = SqlPlayLog(sql, Dispatchers.Unconfined)
    private val huddle = SqlHuddleLog(sql, Dispatchers.Unconfined)

    @AfterTest
    fun deleteFolder() = FileSystem.SYSTEM.deleteRecursively(folder)

    @Test
    fun `the plays and the interactions and the offers keep the rows and read back as before A8`() = runBlocking {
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
        sql.execute(PlaysSchema.CAMP_RECAP, arrayOf<Any?>("c-9", T0 - DAY, T0 - DAY + HOUR, 0L, """{"friends":{"f-wren":1}"""))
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

    @Test
    fun `a ROLLBACK that throws too is kept with the transaction's own failure which throws on`() {
        val failing = DriverSql(
            object : SQLiteDriver {
                override fun open(fileName: String): SQLiteConnection = driver.open(fileName).let { real ->
                    object : SQLiteConnection by real {
                        override fun prepare(sql: String): SQLiteStatement = if (sql == "ROLLBACK") error("no rollback") else real.prepare(sql)
                    }
                }
            },
            ":memory:",
        )
        val thrown = runCatching { failing.transaction { error("stopped") } }.exceptionOrNull()
        assertEquals("stopped", thrown?.message)
        assertEquals(listOf("no rollback"), thrown?.suppressedExceptions?.map { it.message })
    }

    @Test
    fun `a column reads by its exact name or its place as a number of either kind or as text of any value but NULL`() {
        sql.execute("CREATE TABLE kinds (whole INTEGER, part REAL, words TEXT, none TEXT)")
        sql.execute("INSERT INTO kinds VALUES (?, ?, ?, ?)", arrayOf<Any?>(7, 2.75, "seven", null))
        sql.execute("INSERT INTO kinds VALUES (?, ?, ?, ?)", arrayOf<Any?>(8L, -1.5, "8", null))
        val read = buildList {
            sql.query("SELECT whole, part, words, none, whole AS part FROM kinds WHERE words != ? ORDER BY whole", arrayOf("nine")) { row ->
                add(listOf(row.number("whole"), row.number("Whole"), row.text("whole"), row.number(1), row.text(1), row.number("words"), row.text("words"), row.text("none"), row.number("none"), row.text("missing"), row.number("part")))
            }
        }
        assertEquals(listOf(listOf(7L, null, "7", 2L, "2.75", null, "seven", null, null, null, 7L), listOf(8L, null, "8", -1L, "-1.5", null, "8", null, null, null, 8L)), read)
    }

    @Test
    fun `a transaction reads what it wrote while another thread's read waits for it and sees only what was committed`() = runBlocking {
        val started = CompletableDeferred<Unit>()
        var other: Deferred<Int>? = null
        val thrown = runCatching {
            sql.transaction {
                sql.execute(PlaysSchema.NOTE, PlaysSchema.noteArgs(Interaction(T0, InteractionKind.SEARCH, 180)))
                // An inner transaction is part of this one.
                sql.transaction { sql.execute(PlaysSchema.NOTE, PlaysSchema.noteArgs(Interaction(T0 + 1, InteractionKind.OPEN, 180))) }
                assertEquals(2, count())
                other = CoroutineScope(Dispatchers.Default).async {
                    started.complete(Unit)
                    count()
                }
                // The other thread is in its read, or waits for it, while this one goes on a while.
                val until = TimeSource.Monotonic.markNow() + 300.milliseconds
                while (!started.isCompleted || until.hasNotPassedNow()) continue
                error("stopped")
            }
        }.exceptionOrNull()
        assertEquals("stopped", thrown?.message)
        assertEquals(0, other!!.await())
        assertEquals(0, count())
    }

    @Test
    fun `an inner transaction that throws rolls the outer one back even when the outer work goes on`() {
        val done = sql.transaction {
            sql.execute(PlaysSchema.NOTE, PlaysSchema.noteArgs(Interaction(T0, InteractionKind.SEARCH, 180)))
            runCatching { sql.transaction { sql.execute(PlaysSchema.NOTE, PlaysSchema.noteArgs(Interaction(T0 + 1, InteractionKind.OPEN, 180))); error("inner") } }
            "outer done"
        }
        assertEquals("outer done", done)
        assertEquals(0, count())
        sql.transaction { sql.execute(PlaysSchema.NOTE, PlaysSchema.noteArgs(Interaction(T0 + 2, InteractionKind.OPEN, 180))) }
        assertEquals(1, count())
    }

    // What Autoplay and Smart shuffle offered, and the lists looked at

    private val offered = OfferBatch(T0, Suggested.AUTOPLAY, "mix", listOf(Offer("/a", "familiar", close = true), Offer("/b", "rediscover", close = false), Offer("/c", "discover", close = true)))

    private fun played(path: String, at: Long, queue: String?) =
        LoggedPlay(SongRef(path), at, 60_000, counted = true, start = PlayStart(StartedBy.SUGGESTED, SourceKind.PLAYLIST, false, null, suggested = Suggested.AUTOPLAY, queue = queue))

    /** Each offer, batch by batch: its batch, song, kind, close or not, outcome, and the start of the play it names if the log has that very play. */
    private fun offersIn(sql: Sql): List<String> = buildList {
        sql.query("SELECT o.batch AS batch, s.path AS path, kind, close, outcome, played_at, p.started_at AS found FROM offers AS o LEFT JOIN offer_songs AS s ON s.batch = o.batch AND s.n = o.n LEFT JOIN plays AS p ON p.path = s.path AND p.started_at = o.played_at ORDER BY o.batch, o.n", emptyArray()) { row ->
            if (row.text("path") != null) assertEquals(row.number("played_at"), row.number("found"))
            add(listOf(row.number("batch"), row.text("path"), row.text("kind"), row.number("close"), row.text("outcome"), row.number("found")?.minus(T0)).joinToString(" "))
        }
    }

    @Test
    fun `an offered song is marked by its first play in that queue alone and one that made way is replaced`() = runBlocking {
        assertTrue(plays.offered("q1", listOf(offered), replaced = emptyList()))
        assertTrue(plays.offered("q2", listOf(offered.copy(at = T0 + 1, surface = Suggested.SMART_SHUFFLE, setting = "discover", offers = offered.offers.take(1))), replaced = emptyList()))
        // Kept while it goes on, then as it closes: one play.
        plays.put(played("/b", T0 + 10, "q1"), OpenState(200_000, 60_000, emptyList()))
        plays.put(played("/b", T0 + 10, "q1").copy(end = PlayEnded(PlayEnd.NEXT, 60_000)))
        plays.put(played("/b", T0 + 20, "q1"))
        plays.put(played("/c", T0 + 30, "q2"))
        plays.put(played("/c", T0 + 40, null))
        assertEquals(listOf("1 /a familiar 1 null null", "1 /b rediscover 0 played 10", "1 /c discover 1 null null", "2 /a familiar 1 null null"), offersIn(sql))

        // Picked again: /a and /c make way, and /c comes back with the new ones.
        plays.offered("q1", listOf(offered.copy(at = T0 + 50, offers = listOf(Offer("/c", "discover", close = false), Offer("/d", "familiar", close = true)))), replaced = listOf("/a", "/b", "/c"))
        plays.put(played("/c", T0 + 60, "q1"))
        plays.put(played("/a", T0 + 70, "q1"))
        assertEquals(
            listOf("1 /a familiar 1 replaced null", "1 /b rediscover 0 played 10", "1 /c discover 1 replaced null", "2 /a familiar 1 null null", "3 /c discover 0 played 60", "3 /d familiar 1 null null"),
            offersIn(sql),
        )
        val batches = buildList { sql.query("SELECT * FROM offer_batches ORDER BY id", emptyArray()) { row -> add(listOf("at", "surface", "queue", "setting", "floor").map(row::text)) } }
        assertEquals(
            listOf(listOf("$T0", "autoplay", "q1", "mix", null), listOf("${T0 + 1}", "smart_shuffle", "q2", "discover", null), listOf("${T0 + 50}", "autoplay", "q1", "mix", null)),
            batches,
        )

        // Offered twice in one queue and played twice, the older offer never reached: the first play is the newer's, the second nobody's.
        repeat(2) { plays.offered("q3", listOf(offered.copy(at = T0 + 80 + it, offers = listOf(Offer("/e", "familiar", close = true)))), replaced = emptyList()) }
        repeat(2) { plays.put(played("/e", T0 + 90 + it, "q3")) }
        assertEquals(listOf("4 /e familiar 1 null null", "5 /e familiar 1 played 90"), offersIn(sql).takeLast(2))
    }

    @Test
    fun `a play is kept though its offer cannot be marked and a look or an offer not written is only lost`() = runBlocking {
        val logged = ArrayList<String>()
        val log = SqlPlayLog(sql, Dispatchers.Unconfined) { logged += it }
        listOf("offer_songs", "looks").forEach { sql.execute("DROP TABLE $it") }
        assertTrue(log.put(played("/b", T0 + 10, "q1")))
        assertEquals(listOf("/b"), log.all()!!.map { it.song.path })
        assertFalse(log.offered("q1", listOf(offered), emptyList()))
        var batches = 0
        sql.query("SELECT id FROM offer_batches", emptyArray()) { batches++ }
        assertEquals(0, batches, "no batch without its songs")
        assertFalse(log.looked(Look(LocalDate(2026, 12, 28), "for_you", setOf("/a"))))
        assertNull(log.looks(LocalDate(2026, 12, 1)))
        assertEquals(4, logged.size)
        assertTrue(logged.none { "/" in it || "q1" in it }, "no song and no queue in the log: $logged")
    }

    @Test
    fun `the songs shown are kept once a day and list and a later look adds only those not shown yet`() = runBlocking {
        val day = LocalDate(2026, 12, 28)
        val card = Look(day, "for_you", setOf("/music/Kit \"K\" Calloway/Brass, Bell.mp3", "/b"))
        assertTrue(plays.looked(card))
        assertTrue(plays.looked(card))
        assertEquals(listOf(card), plays.looks(day))
        val page = card.copy(songs = card.songs + "/c")
        assertTrue(plays.looked(page))
        val others = listOf(Look(day, "weekly_mix", setOf("/a")), Look(LocalDate(2026, 12, 29), "for_you", setOf("/c")))
        others.forEach { plays.looked(it) }
        assertEquals(listOf(page) + others, plays.looks(day))
        assertEquals(others.drop(1), plays.looks(LocalDate(2026, 12, 29)))
        var rows = 0
        sql.query("SELECT path FROM looks", emptyArray()) { rows++ }
        assertEquals(5, rows)
    }

    @Test
    fun `offers are kept a year and their songs 90 days as looks are and older ones go as new ones come`() = runBlocking {
        val ninety = 90 * DAY
        val year = 365 * DAY
        fun batches(): List<Long> = buildList { sql.query("SELECT id FROM offer_batches ORDER BY id", emptyArray()) { add(it.number(0)!!) } }
        listOf(year + 1, year, ninety + 1, ninety).forEach { ago -> plays.offered("q$ago", listOf(offered.copy(at = T0 - ago, offers = offered.offers.take(2))), emptyList()) }
        // Nothing writes these yet, but they go with the songs.
        (1..4).forEach { sql.execute("INSERT INTO offer_leaders (batch, n, path) VALUES ($it, 0, '/c')") }
        // Played in the queue of the one 90 days and a moment old, while it still has its songs.
        plays.put(played("/b", T0 - ninety, "q${ninety + 1}"))
        listOf(29, 30).forEach { plays.looked(Look(LocalDate(2026, 9, it), "for_you", setOf("/a"))) }
        assertEquals(2, plays.looks(LocalDate(2025, 1, 1))!!.size)

        plays.offered("q", listOf(offered.copy(offers = offered.offers.take(1))), emptyList())
        plays.looked(Look(LocalDate(2026, 12, 29), "for_you", setOf("/a")))
        assertEquals(
            listOf("2 null familiar 1 null null", "2 null rediscover 0 null null", "3 null familiar 1 null null", "3 null rediscover 0 played null", "4 /a familiar 1 null null", "4 /b rediscover 0 null null", "5 /a familiar 1 null null"),
            offersIn(sql),
        )
        assertEquals(listOf(LocalDate(2026, 9, 30), LocalDate(2026, 12, 29)), plays.looks(LocalDate(2025, 1, 1))!!.map { it.day })

        assertEquals(listOf(4L), buildList { sql.query("SELECT batch FROM offer_leaders", emptyArray()) { add(it.number(0)!!) } })

        assertEquals(listOf(2L, 3L, 4L, 5L), batches())

        // Two years with none offered: every one from before goes, their songs too.
        plays.offered("q", listOf(offered.copy(at = T0 + 2 * year)), emptyList())
        assertEquals(1, batches().size)
        var songs = 0
        sql.query("SELECT path FROM offer_songs", emptyArray()) { songs++ }
        assertEquals(3 to 3, offersIn(sql).size to songs)
    }

    @Test
    fun `a file a KJB from before opened in between keeps its offers and looks and takes more`() = runBlocking {
        val file = folder / "plays.db"
        val look = Look(LocalDate(2026, 12, 28), "for_you", setOf("/a"))
        DriverSql(driver, file.toString()).let { sql ->
            SqlPlayLog(sql, Dispatchers.Unconfined).run { offered("q1", listOf(offered), emptyList()); looked(look) }
            // As a KJB of version 14 leaves it: the stamp lowered, its own play written.
            sql.execute(PlaysSchema.PUT, PlaysSchema.putArgs(played("/a", T0 + 5, null)))
            sql.execute("PRAGMA user_version = 14")
            sql.close()
        }
        val sql = DriverSql(driver, file.toString())
        val log = SqlPlayLog(sql, Dispatchers.Unconfined)
        assertEquals(listOf(look), log.looks(look.day))
        assertEquals(PlaysSchema.VERSION.toString(), pragmas(sql)[1])
        log.put(played("/b", T0 + 10, "q1"))
        assertEquals(listOf("1 /a familiar 1 null null", "1 /b rediscover 0 played 10", "1 /c discover 1 null null"), offersIn(sql))
        sql.close()
    }

    @Test
    fun `plays_db is opened in WAL mode at the schema's version once and a newer file is kept as it is`() {
        val file = folder / "plays.db"
        DriverSql(driver, file.toString()).execute(PlaysSchema.NOTE, PlaysSchema.noteArgs(Interaction(T0, InteractionKind.SEARCH, 180)))
        val again = DriverSql(driver, file.toString())
        assertEquals(1, buildList { again.query("SELECT at FROM interactions", emptyArray()) { add(it.number(0)) } }.size)
        assertEquals(listOf("wal", PlaysSchema.VERSION.toString(), "2500", "524288", "100"), pragmas(again))
        again.execute("PRAGMA user_version = ${PlaysSchema.VERSION + 1}")
        again.execute("ALTER TABLE interactions ADD COLUMN later TEXT")
        val newer = DriverSql(driver, file.toString())
        assertEquals(listOf("wal", PlaysSchema.VERSION.toString(), "2500", "524288", "100"), pragmas(newer))
        assertEquals(1, buildList { newer.query("SELECT later FROM interactions", emptyArray()) { add(it.text(0)) } }.size)
    }

    @Test
    fun `closed plays db lets its WAL go and the next call opens it again`() {
        // U2h-a council r2: the iPhone's Huddle graph closes it, so a test's next graph over the folder opens it alone.
        val file = folder / "plays.db"
        val wal = folder / "plays.db-wal"
        val kept = DriverSql(driver, file.toString())
        kept.execute(PlaysSchema.NOTE, PlaysSchema.noteArgs(Interaction(T0, InteractionKind.SEARCH, 180)))
        assertTrue(FileSystem.SYSTEM.exists(wal), "open, its WAL is there")

        kept.close()

        assertFalse(FileSystem.SYSTEM.exists(wal), "closed, SQLite took the WAL back into the file")
        assertEquals(1, buildList { kept.query("SELECT at FROM interactions", emptyArray()) { add(it.number(0)) } }.size)
    }

    // An unreadable plays.db (design row I2, I2c-a): kept aside as Android's PlaysDb keeps one (app stats/PlayLog.kt keepAside).

    @Test
    fun `an unreadable plays db is kept aside with its journal files and a new one opens`() {
        val file = folder / PlaysSchema.NAME
        write(file, JUNK)
        write(folder / "plays.db-wal", byteArrayOf(1, 2))
        write(folder / "plays.db-shm", byteArrayOf(3))
        val notes = (folder / "support").also(FileSystem.SYSTEM::createDirectories)
        val logged = ArrayList<String>()
        val kept = DriverSql(driver, file.toString(), FileSystem.SYSTEM, { NOW }, noteDir = notes, log = { logged += it })

        val thrown = runCatching { kept.execute(PlaysSchema.NOTE, PlaysSchema.noteArgs(Interaction(T0, InteractionKind.SEARCH, 180))) }.exceptionOrNull()
        assertEquals(null, thrown?.toString())
        assertEquals(
            listOf("plays-unreadable-$NOW.db", "plays-unreadable-$NOW.db-shm", "plays-unreadable-$NOW.db-wal", "plays.db", "plays.db-shm", "plays.db-wal", "support"),
            names(folder),
        )
        assertContentEquals(JUNK, read(folder / "plays-unreadable-$NOW.db"))
        assertContentEquals(byteArrayOf(1, 2), read(folder / "plays-unreadable-$NOW.db-wal"))
        assertContentEquals(byteArrayOf(3), read(folder / "plays-unreadable-$NOW.db-shm"))
        assertEquals(listOf("plays.db-started-over"), names(notes))
        assertEquals(listOf("wal", PlaysSchema.VERSION.toString(), "2500", "524288", "100"), pragmas(kept))
        assertEquals(1, buildList { kept.query("SELECT at FROM interactions", emptyArray()) { add(it.number(0)) } }.size)
        assertEquals(listOf("plays: plays.db unreadable, kept aside"), logged)
    }

    @Test
    fun `a taken name moves to the next millisecond`() {
        write(folder / "plays-unreadable-$NOW.db", byteArrayOf(9))
        write(folder / "plays-unreadable-${NOW + 1}.db-wal", byteArrayOf(8))
        val file = folder / PlaysSchema.NAME
        write(file, JUNK)
        val kept = DriverSql(driver, file.toString(), FileSystem.SYSTEM, { NOW }, noteDir = folder)

        val thrown = runCatching { kept.execute(PlaysSchema.NOTE, PlaysSchema.noteArgs(Interaction(T0, InteractionKind.SEARCH, 180))) }.exceptionOrNull()
        assertEquals(null, thrown?.toString())
        assertEquals(
            listOf("plays-unreadable-$NOW.db", "plays-unreadable-${NOW + 1}.db-wal", "plays-unreadable-${NOW + 2}.db", "plays.db", "plays.db-shm", "plays.db-started-over", "plays.db-wal"),
            names(folder),
        )
        assertContentEquals(byteArrayOf(9), read(folder / "plays-unreadable-$NOW.db"))
        assertContentEquals(byteArrayOf(8), read(folder / "plays-unreadable-${NOW + 1}.db-wal"))
        assertContentEquals(JUNK, read(folder / "plays-unreadable-${NOW + 2}.db"))
        assertEquals(1, buildList { kept.query("SELECT at FROM interactions", emptyArray()) { add(it.number(0)) } }.size)
    }

    @Test
    fun `the note comes before the move and a note that cannot be made leaves the file where it is`() {
        val file = folder / PlaysSchema.NAME
        write(file, JUNK)
        var noteFails = true
        val steps = ArrayList<String>()
        val files = object : ForwardingFileSystem(FileSystem.SYSTEM) {
            override fun openReadWrite(file: Path, mustCreate: Boolean, mustExist: Boolean): FileHandle {
                if (file.name.endsWith("-started-over")) {
                    if (noteFails) throw IOException("no room")
                    steps += "note ${file.name}"
                }
                return super.openReadWrite(file, mustCreate, mustExist)
            }

            override fun atomicMove(source: Path, target: Path) {
                steps += "move ${source.name} to ${target.name}"
                super.atomicMove(source, target)
            }
        }
        val logged = ArrayList<String>()
        val kept = DriverSql(driver, file.toString(), files, { NOW }, folder, { logged += it })
        val write = { runCatching { kept.execute(PlaysSchema.NOTE, PlaysSchema.noteArgs(Interaction(T0, InteractionKind.SEARCH, 180))) }.exceptionOrNull() }

        val thrown = write()
        assertEquals(listOf("plays: plays.db unreadable, could not be kept aside"), logged)
        assertTrue(thrown != null, "the write fails as it did before")
        assertContentEquals(JUNK, read(file))
        assertEquals(emptyList<String>(), names(folder).filter { it.startsWith("plays-unreadable-") || it.endsWith("-started-over") })
        assertEquals(emptyList<String>(), steps)

        noteFails = false
        assertEquals(null, write()?.toString())
        assertEquals(listOf("note plays.db-started-over", "move plays.db to plays-unreadable-$NOW.db"), steps.take(2))
        assertContentEquals(JUNK, read(folder / "plays-unreadable-$NOW.db"))
    }

    @Test
    fun `a file that opens is never kept aside nor one that cannot be opened at all`() {
        val file = folder / PlaysSchema.NAME
        DriverSql(driver, file.toString()).apply {
            execute(PlaysSchema.NOTE, PlaysSchema.noteArgs(Interaction(T0, InteractionKind.SEARCH, 180)))
            execute("PRAGMA user_version = ${PlaysSchema.VERSION + 1}")
        }
        val logged = ArrayList<String>()
        val newer = DriverSql(driver, file.toString(), FileSystem.SYSTEM, { NOW }, noteDir = folder, log = { logged += it })
        newer.execute(PlaysSchema.NOTE, PlaysSchema.noteArgs(Interaction(T0 + 1, InteractionKind.OPEN, 180)))
        assertEquals(2, buildList { newer.query("SELECT at FROM interactions", emptyArray()) { add(it.number(0)) } }.size)

        // An empty file, as a crash right after SQLite made it leaves it, is a new database to SQLite.
        val emptyDir = (folder / "empty").also(FileSystem.SYSTEM::createDirectories)
        write(emptyDir / PlaysSchema.NAME, ByteArray(0))
        DriverSql(driver, (emptyDir / PlaysSchema.NAME).toString(), FileSystem.SYSTEM, { NOW }, noteDir = emptyDir, log = { logged += it })
            .execute(PlaysSchema.NOTE, PlaysSchema.noteArgs(Interaction(T0, InteractionKind.SEARCH, 180)))
        assertEquals(listOf("plays.db", "plays.db-shm", "plays.db-wal"), names(emptyDir))

        val nowhere = DriverSql(driver, (folder / "no folder" / PlaysSchema.NAME).toString(), FileSystem.SYSTEM, { NOW }, noteDir = folder, log = { logged += it })
        assertTrue(runCatching { nowhere.execute(PlaysSchema.NOTE, PlaysSchema.noteArgs(Interaction(T0, InteractionKind.SEARCH, 180))) }.isFailure)
        assertEquals(listOf("empty", "plays.db", "plays.db-shm", "plays.db-wal"), names(folder))
        assertEquals(emptyList<String>(), logged)
    }

    @Test
    fun `a file of version 14 gains what each play covered and keeps it through a downgrade and the next update`() = runBlocking {
        val file = (folder / PlaysSchema.NAME).toString()
        val lanternPlay = LoggedPlay(SongRef("/music/Kit Calloway/Paper Lantern.mp3"), T0, 190_000, counted = true)
        val bellPlay = LoggedPlay(SongRef("/music/Kit Calloway/Brass Bell.mp3"), T0 + HOUR, 90_000, counted = true, coveredMs = 60_000)
        driver.open(file).apply {
            PlaysSchema.upgrade(0, 14).forEach(::execSQL)
            execSQL("INSERT INTO plays (path, started_at, heard_ms, counted) VALUES ('${lanternPlay.song.path}', $T0, 190000, 1)")
            execSQL("PRAGMA user_version = 14")
            close()
        }
        val updated = SqlPlayLog(DriverSql(driver, file), Dispatchers.Unconfined)
        assertEquals(listOf(lanternPlay), updated.all())
        updated.put(bellPlay)
        assertEquals(listOf(bellPlay), updated.written(1, 0))
        // The version before keeps the file as it is and only lowers its stamp.
        driver.open(file).apply {
            execSQL("PRAGMA user_version = 14")
            close()
        }
        val again = SqlPlayLog(DriverSql(driver, file), Dispatchers.Unconfined)
        assertEquals(listOf(lanternPlay, bellPlay), again.all())
        again.put(lanternPlay.copy(coveredMs = 170_000))
        assertEquals(listOf(170_000L), again.written(2, 0)?.map { it.coveredMs })
    }

    @Test
    fun `a good plays db that fails for another reason stays where it is untouched and the call throws`() {
        val file = folder / PlaysSchema.NAME
        val holder = driver.open(file.toString())
        holder.execSQL("CREATE TABLE kept (song TEXT)")
        holder.execSQL("INSERT INTO kept VALUES ('Paper Lantern')")
        holder.execSQL("BEGIN EXCLUSIVE")
        holder.execSQL("INSERT INTO kept VALUES ('Brass Bell')")
        val bytes = read(file)
        val notes = (folder / "support").also(FileSystem.SYSTEM::createDirectories)
        val logged = ArrayList<String>()
        val kept = DriverSql(driver, file.toString(), FileSystem.SYSTEM, { NOW }, notes, { logged += it })
        val note = { runCatching { kept.execute(PlaysSchema.NOTE, PlaysSchema.noteArgs(Interaction(T0, InteractionKind.SEARCH, 180))) }.exceptionOrNull() }

        // SQLITE_BUSY at the open: another connection holds the file.
        val busy = note()
        assertEquals(emptyList<String>(), logged)
        assertEquals(listOf("plays.db", "plays.db-journal", "support"), names(folder))
        assertContentEquals(bytes, read(file))
        assertTrue(busy != null, "the write fails")
        holder.execSQL("ROLLBACK")
        holder.close()

        assertEquals(null, note()?.toString())
        val opened = read(file)
        // SQLITE_ERROR from a statement after a good open.
        assertTrue(runCatching { kept.execute("INSERT INTO nowhere VALUES (1)") }.isFailure)
        assertContentEquals(opened, read(file))
        assertEquals(emptyList<String>(), logged)
        assertEquals(listOf("plays.db", "plays.db-shm", "plays.db-wal", "support"), names(folder))
        assertEquals(emptyList<String>(), names(notes))
        assertEquals(listOf("Paper Lantern"), buildList<String?> { kept.query("SELECT song FROM kept", emptyArray()) { add(it.text(0)) } })
    }

    @Test
    fun `a plays db locked at launch is left as it is and a later play and a Camp's recap reach it without a restart`() = runBlocking {
        val file = folder / PlaysSchema.NAME
        val before = FriendPlay("f-wren", T0 - HOUR, lantern)
        DriverSql(driver, file.toString()).run {
            assertTrue(SqlHuddleLog(this, Dispatchers.Unconfined).keep(plays = listOf(before), playsFrom = 0))
            close()
        }
        val bytes = read(file)
        var locked = true
        // As the iPhone has it before its first unlock after a restart: there, its bytes and SQLite's open refused.
        val refusing = object : SQLiteDriver {
            override fun open(fileName: String): SQLiteConnection = if (locked) error("Error code: 14, message: unable to open database file") else driver.open(fileName)
        }
        val files = object : ForwardingFileSystem(FileSystem.SYSTEM) {
            override fun source(file: Path): Source = if (locked) throw IOException("Operation not permitted") else super.source(file)
        }
        val logged = ArrayList<String>()
        val opened = DriverSql(refusing, file.toString(), files, { NOW }, noteDir = folder, log = { logged += it })
        val log = SqlHuddleLog(opened, Dispatchers.Unconfined)
        val views = MutableStateFlow(CampView())
        var now = T0
        val watch = CoroutineScope(Dispatchers.Unconfined)
        watchCamp(views, emptyFlow(), MutableStateFlow(HuddleState(name = "Kit", self = "s-kit")), log, watch, resumeGapMs = null, gapCheck = {}) { now }
        views.value = CampView(CampPhase.HOSTING, "c-1")
        assertNull(log.plays(null, 0, 10))
        assertFalse(log.keep(plays = listOf(FriendPlay("f-auk", T0, bell)), playsFrom = 0))
        assertEquals(listOf("plays.db"), names(folder))
        assertContentEquals(bytes, read(file))

        locked = false
        now += 60_000
        views.value = CampView(CampPhase.ENDED, "c-1")
        assertEquals(CampRecap("c-1", T0, T0 + 60_000, hosted = true, inMs = 60_000), log.recapOf("c-1"))
        val after = FriendPlay("f-auk", T0 + HOUR, bell)
        assertTrue(log.keep(plays = listOf(after), playsFrom = 0))
        assertEquals(listOf(after, before), log.plays(null, 0, 10))
        assertEquals(listOf("plays.db", "plays.db-shm", "plays.db-wal"), names(folder))
        assertEquals(emptyList<String>(), logged)
        watch.cancel()
        opened.close()
    }

    @Test
    fun `a file that is no database and cannot be kept aside is never opened`() {
        val file = folder / PlaysSchema.NAME
        write(file, JUNK)
        write(folder / "plays.db-wal", byteArrayOf(1, 2))
        val files = object : ForwardingFileSystem(FileSystem.SYSTEM) {
            override fun openReadWrite(file: Path, mustCreate: Boolean, mustExist: Boolean): FileHandle {
                if (file.name.endsWith("-started-over")) throw IOException("no room")
                return super.openReadWrite(file, mustCreate, mustExist)
            }
        }
        val kept = DriverSql(driver, file.toString(), files, { NOW }, folder)

        val thrown = runCatching { kept.execute(PlaysSchema.NOTE, PlaysSchema.noteArgs(Interaction(T0, InteractionKind.SEARCH, 180))) }.exceptionOrNull()
        assertEquals("$file is no database and could not be kept aside", thrown?.message)
        assertEquals(listOf("plays.db", "plays.db-wal"), names(folder))
        assertContentEquals(JUNK, read(file))
        assertContentEquals(byteArrayOf(1, 2), read(folder / "plays.db-wal"))
    }

    @Test
    fun `a journal that cannot be moved keeps the file and its journals where they are and the call throws`() {
        val file = folder / PlaysSchema.NAME
        write(file, JUNK)
        write(folder / "plays.db-wal", byteArrayOf(1, 2))
        val notes = (folder / "support").also(FileSystem.SYSTEM::createDirectories)
        val files = object : ForwardingFileSystem(FileSystem.SYSTEM) {
            override fun atomicMove(source: Path, target: Path) {
                if (source.name.endsWith("-wal")) throw IOException("busy")
                super.atomicMove(source, target)
            }
        }
        val logged = ArrayList<String>()
        val kept = DriverSql(driver, file.toString(), files, { NOW }, notes, { logged += it })

        val thrown = runCatching { kept.execute(PlaysSchema.NOTE, PlaysSchema.noteArgs(Interaction(T0, InteractionKind.SEARCH, 180))) }.exceptionOrNull()
        assertEquals(listOf("plays: plays.db unreadable, could not be kept aside"), logged)
        assertTrue(thrown != null, "the write fails")
        assertEquals(listOf("plays.db", "plays.db-wal", "support"), names(folder))
        assertContentEquals(JUNK, read(file))
        assertContentEquals(byteArrayOf(1, 2), read(folder / "plays.db-wal"))
    }

    @Test
    fun `a later move that fails puts the journals already moved back beside the file and the call throws`() {
        val file = folder / PlaysSchema.NAME
        write(file, JUNK)
        write(folder / "plays.db-wal", byteArrayOf(1, 2))
        write(folder / "plays.db-shm", byteArrayOf(3))
        val notes = (folder / "support").also(FileSystem.SYSTEM::createDirectories)
        val files = object : ForwardingFileSystem(FileSystem.SYSTEM) {
            override fun atomicMove(source: Path, target: Path) {
                if (source.name.endsWith("-shm")) throw IOException("busy")
                super.atomicMove(source, target)
            }
        }
        val logged = ArrayList<String>()
        val kept = DriverSql(driver, file.toString(), files, { NOW }, notes, { logged += it })

        val thrown = runCatching { kept.execute(PlaysSchema.NOTE, PlaysSchema.noteArgs(Interaction(T0, InteractionKind.SEARCH, 180))) }.exceptionOrNull()
        assertEquals(listOf("plays: plays.db unreadable, could not be kept aside"), logged)
        assertTrue(thrown != null, "the write fails")
        assertEquals(listOf("plays.db", "plays.db-shm", "plays.db-wal", "support"), names(folder))
        assertContentEquals(JUNK, read(file))
        assertContentEquals(byteArrayOf(1, 2), read(folder / "plays.db-wal"))
    }

    @Test
    fun `a main file that cannot move puts both journals back beside it`() {
        val file = folder / PlaysSchema.NAME
        write(file, JUNK)
        write(folder / "plays.db-wal", byteArrayOf(1, 2))
        write(folder / "plays.db-shm", byteArrayOf(3))
        val notes = (folder / "support").also(FileSystem.SYSTEM::createDirectories)
        val files = object : ForwardingFileSystem(FileSystem.SYSTEM) {
            override fun atomicMove(source: Path, target: Path) {
                if (source.name == PlaysSchema.NAME) throw IOException("busy")
                super.atomicMove(source, target)
            }
        }
        val logged = ArrayList<String>()
        val kept = DriverSql(driver, file.toString(), files, { NOW }, notes, { logged += it })

        assertTrue(runCatching { kept.execute(PlaysSchema.NOTE, PlaysSchema.noteArgs(Interaction(T0, InteractionKind.SEARCH, 180))) }.isFailure, "the write fails")
        assertEquals(listOf("plays: plays.db unreadable, could not be kept aside"), logged)
        assertEquals(listOf("plays.db", "plays.db-shm", "plays.db-wal", "support"), names(folder))
        assertContentEquals(byteArrayOf(1, 2), read(folder / "plays.db-wal"))
        assertContentEquals(byteArrayOf(3), read(folder / "plays.db-shm"))
    }

    @Test
    fun `a journal that cannot move back is logged and stays under the name it was kept as`() {
        val file = folder / PlaysSchema.NAME
        write(file, JUNK)
        write(folder / "plays.db-wal", byteArrayOf(1, 2))
        write(folder / "plays.db-shm", byteArrayOf(3))
        val notes = (folder / "support").also(FileSystem.SYSTEM::createDirectories)
        val files = object : ForwardingFileSystem(FileSystem.SYSTEM) {
            override fun atomicMove(source: Path, target: Path) {
                if (source.name.endsWith("-shm") || source.name == "plays-unreadable-$NOW.db-wal") throw IOException("busy")
                super.atomicMove(source, target)
            }
        }
        val logged = ArrayList<String>()
        val kept = DriverSql(driver, file.toString(), files, { NOW }, notes, { logged += it })

        assertTrue(runCatching { kept.execute(PlaysSchema.NOTE, PlaysSchema.noteArgs(Interaction(T0, InteractionKind.SEARCH, 180))) }.isFailure, "the write fails")
        assertEquals(listOf("plays: a journal could not be moved back", "plays: plays.db unreadable, could not be kept aside"), logged)
        assertContentEquals(byteArrayOf(1, 2), read(folder / "plays-unreadable-$NOW.db-wal"))
        assertContentEquals(JUNK, read(file))
    }

    @Test
    fun `a crash between the moves loses no file and the next launch keeps the rest aside`() {
        val file = folder / PlaysSchema.NAME
        write(file, JUNK)
        write(folder / "plays.db-wal", byteArrayOf(1, 2))
        val notes = (folder / "support").also(FileSystem.SYSTEM::createDirectories)
        var moves = 0
        val crashing = object : ForwardingFileSystem(FileSystem.SYSTEM) {
            override fun atomicMove(source: Path, target: Path) {
                check(++moves < 2) { "the app is killed" }
                super.atomicMove(source, target)
            }
        }
        val note = { sql: Sql -> runCatching { sql.execute(PlaysSchema.NOTE, PlaysSchema.noteArgs(Interaction(T0, InteractionKind.SEARCH, 180))) }.exceptionOrNull() }
        assertEquals("the app is killed", note(DriverSql(driver, file.toString(), crashing, { NOW }, notes))?.message)
        val relaunched = DriverSql(driver, file.toString(), FileSystem.SYSTEM, { NOW }, notes)

        assertEquals(null, note(relaunched)?.toString())
        assertEquals(
            listOf("plays-unreadable-$NOW.db-wal", "plays-unreadable-${NOW + 1}.db", "plays.db", "plays.db-shm", "plays.db-wal", "support"),
            names(folder),
        )
        assertContentEquals(byteArrayOf(1, 2), read(folder / "plays-unreadable-$NOW.db-wal"))
        assertContentEquals(JUNK, read(folder / "plays-unreadable-${NOW + 1}.db"))
        assertEquals(1, buildList { relaunched.query("SELECT at FROM interactions", emptyArray()) { add(it.number(0)) } }.size)
    }

    @Test
    fun `a plays db whose first page SQLite reads through its WAL or a hot journal opens and is not kept aside`() {
        val found = listOf("wal", "journal").associateWith { journal ->
            val made = (folder / "made-$journal").also(FileSystem.SYSTEM::createDirectories)
            val torn = (folder / "torn-$journal").also(FileSystem.SYSTEM::createDirectories)
            val writer = driver.open((made / PlaysSchema.NAME).toString())
            writer.execSQL("CREATE TABLE kept (song TEXT)")
            writer.execSQL("INSERT INTO kept VALUES ('Paper Lantern')")
            if (journal == "wal") {
                writer.execSQL("PRAGMA journal_mode=WAL")
                writer.execSQL("PRAGMA wal_autocheckpoint=0")
            } else {
                // Without sync SQLite writes the journal's header at once, so a crash mid-write leaves it hot.
                writer.execSQL("PRAGMA synchronous=OFF")
                writer.execSQL("BEGIN")
            }
            writer.execSQL("CREATE TABLE later (song TEXT)")
            writer.execSQL("INSERT INTO kept VALUES ('Brass Bell')")
            listOf("", "-$journal").forEach { end -> write(torn / "plays.db$end", read(made / "plays.db$end")) }
            writer.close()
            // A crash in the middle of writing the first page.
            write(torn / PlaysSchema.NAME, read(torn / PlaysSchema.NAME).also { bytes -> for (at in 0 until 16) bytes[at] = 0x55 })
            val logged = ArrayList<String>()
            val kept = DriverSql(driver, (torn / PlaysSchema.NAME).toString(), FileSystem.SYSTEM, { NOW }, torn, { logged += it })

            val songs = runCatching { buildList { kept.query("SELECT song FROM kept", emptyArray()) { add(it.text(0)) } } }
            "$logged ${names(torn).filter { it.startsWith("plays-unreadable-") || it.endsWith("-started-over") }} ${songs.getOrElse { it.toString() }}"
        }
        assertEquals(mapOf("wal" to "[] [] [Paper Lantern, Brass Bell]", "journal" to "[] [] [Paper Lantern]"), found)
    }

    /** T-I2-2: the lyrics index's statements (app LyricsIndex.kt, checked there by LyricsIndexStatementsTest) on this SQLite, in WAL mode. */
    @Test
    fun `the lyrics index's FTS4 table is made and matched on this SQLite in WAL mode`() {
        val connection = driver.open((folder / "lyrics.db").toString())
        try {
            val mode = connection.prepare("PRAGMA journal_mode=WAL").use { it.step(); it.getText(0) }
            LYRICS_INDEX.forEach(connection::execSQL)
            connection.execSQL("INSERT INTO songs VALUES (1, '/music/Kit Calloway/Paper Lantern.lrc', 1, 2)")
            connection.execSQL("INSERT INTO lines (docid, folded, text, time) VALUES (65536, 'paper lantern in the rain', 'Paper Lantern in the Rain', 1000), (65537, 'lâmpada de papel', 'Lâmpada de papel', 2000)")
            val found = listOf("lantern", "lâmpada", "lampada").map { word ->
                connection.prepare("SELECT docid, text FROM lines WHERE lines MATCH ?").use { statement ->
                    statement.bindText(1, word)
                    buildList { while (statement.step()) add("${statement.getLong(0)} ${statement.getText(1)}") }
                }
            }
            assertEquals("wal", mode)
            // remove_diacritics=0: a word with its accent is not the word without it.
            assertEquals(listOf(listOf("65536 Paper Lantern in the Rain"), listOf("65537 Lâmpada de papel"), emptyList()), found)
        } finally {
            connection.close()
        }
    }

    private fun write(file: Path, bytes: ByteArray) = FileSystem.SYSTEM.write(file) { write(bytes) }

    private fun read(file: Path): ByteArray = FileSystem.SYSTEM.read(file) { readByteArray() }

    private fun names(dir: Path): List<String> = FileSystem.SYSTEM.list(dir).map { it.name }.sorted()

    private fun count(): Int = buildList { sql.query("SELECT at FROM interactions", emptyArray()) { add(it.number(0)) } }.size

    private fun pragmas(sql: Sql): List<String?> = listOf("journal_mode", "user_version", "busy_timeout", "journal_size_limit", "wal_autocheckpoint").map { pragma -> buildList { sql.query("PRAGMA $pragma", emptyArray()) { add(it.text(0)) } }.single() }

    /** Each read, named, with what it gave, one line each. */
    private fun reads(vararg reads: Pair<String, List<Any>?>): String = reads.joinToString("\n") { (what, read) -> "$what:" + read.orEmpty().joinToString("") { "\n  $it" } }

    /** Each table's rows, each value as SQLite's quote() gives it (text in quotes, a number bare, NULL), in their text's order. */
    private fun rows(vararg tables: String): String = tables.joinToString("\n") { table ->
        val select = "SELECT row FROM (SELECT ${columns(table).joinToString(" || ',' || ") { "quote($it)" }} AS row FROM $table) ORDER BY row"
        "$table:" + buildList { sql.query(select, emptyArray()) { add("\n  " + it.text(0)) } }.joinToString("")
    }

    /** [table]'s columns, in their order; none when it is not there. */
    private fun columns(table: String): List<String> = buildList { sql.query("PRAGMA table_info($table)", emptyArray()) { add(checkNotNull(it.text("name"))) } }

    private companion object {
        const val T0: Long = 1_800_000_000_000L
        const val HOUR: Long = 3_600_000L
        const val DAY: Long = 24 * HOUR
        const val NOW: Long = 1_762_800_000_000L
        val JUNK = ByteArray(8_192) { (it * 31 + 7).toByte() }
        val lantern = CardSong("Paper Lantern", "Kit Calloway", "Harbour Glass", 201_000)
        val bell = CardSong("Brass Bell", "Kit Calloway", "Harbour Glass", 187_500)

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
