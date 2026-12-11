package app.lyrify.stats

import app.lyrify.audio.OutputKind
import app.lyrify.huddle.CampRecap
import app.lyrify.huddle.CampVisit
import app.lyrify.huddle.Card
import app.lyrify.huddle.CardKind
import app.lyrify.huddle.CardSong
import app.lyrify.huddle.FriendPlay
import app.lyrify.huddle.KeptCampSong
import app.lyrify.huddle.KeptMoment
import app.lyrify.huddle.KeptReaction
import app.lyrify.huddle.Received
import app.lyrify.huddle.Sent
import app.lyrify.huddle.SongFile
import app.lyrify.huddle.SqlHuddleLog
import app.lyrify.library.SongRef
import app.lyrify.player.SourceKind
import app.lyrify.player.Suggested
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.runBlocking
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Test
import org.sqlite.JDBC
import java.sql.Connection
import java.sql.ResultSet
import java.util.Properties

/**
 * T-A8-1: plays.db's SQL through the [Sql] port on sqlite-jdbc, the laptop's SQLite (the iPhone's driver does not run
 * here). :app's PlaysDbRowsTest, copied (:app's tests cannot see these): the same scenario through every statement of
 * [SqlPlayLog] and [SqlHuddleLog] leaves the rows, and reads back, as Android's SQLite did before A8.
 */
class SqlRowsTest {
    // The driver itself, not DriverManager, as :app's JdbcPlayLog (StatsFakes.kt) opens it.
    private val db: Connection = JDBC().connect("jdbc:sqlite::memory:", Properties())
    private val sql = JdbcSql(db).apply { PlaysSchema.upgrade(0, PlaysSchema.VERSION, ::columns).forEach { execute(it) } }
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
            seeks = listOf(PlaySeek(30_000, 10_000, 31_000)), replay = true,
        )
        // A saved queue's own key: kept as written, read as no playlist.
        val own = LoggedPlay(bellSong, T0 + HOUR, 5_000, counted = false, start = PlayStart(StartedBy.AUTO, SourceKind.PLAYLIST, false, null, playlistId = "pl-7#q3"), zoneOffsetMinutes = -300)
        val skip = LoggedPlay(bellSong, T0 + 2 * HOUR, 400, counted = false, end = PlayEnded(PlayEnd.NEXT, 400))
        val again = LoggedPlay(song.copy(mediaStoreId = 43), T0 + 3 * HOUR, 120_000, counted = true, imported = true)
        val old = LoggedPlay(song, T0 - DAY, 60_000, counted = true)
        val gone = LoggedPlay(SongRef("/music/gone.mp3"), T0 + 4 * HOUR, 2_000, counted = false)

        plays.put(full)
        plays.put(own, OpenState(187_500, 5_000, listOf(HeardSpan(0, 5_000))))
        plays.put(own.copy(heardMs = 6_000, clockMs = 6_100, zoneOffsetMinutes = 0), OpenState(187_500, 6_000, listOf(HeardSpan(0, 6_000))))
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

    /** Each read, named, with what it gave, one line each. */
    private fun reads(vararg reads: Pair<String, List<Any>?>): String = reads.joinToString("\n") { (what, read) -> "$what:" + read.orEmpty().joinToString("") { "\n  $it" } }

    /** Each table's rows, each value as SQLite's quote() gives it (text in quotes, a number bare, NULL), in their text's order. */
    private fun rows(vararg tables: String): String = tables.joinToString("\n") { table ->
        val select = "SELECT row FROM (SELECT ${sql.columns(table).joinToString(" || ',' || ") { "quote($it)" }} AS row FROM $table) ORDER BY row"
        "$table:" + buildList { sql.query(select, emptyArray()) { add("\n  " + it.text(0)) } }.joinToString("")
    }

    /**
     * [Sql] over a JDBC [connection], as :app's JdbcPlayLog binds and reads (StatsFakes.kt): a value bound by its kind, a
     * row read as Android's Cursor reads it (a column the query lacks, or a value of another kind, is none).
     */
    private class JdbcSql(private val connection: Connection) : Sql {
        /** [table]'s columns, in their order; none when it is not there. */
        fun columns(table: String): Set<String> = buildSet { query("PRAGMA table_info($table)", emptyArray()) { add(checkNotNull(it.text("name"))) } }

        override fun query(sql: String, args: Array<out String>, each: (PlayRow) -> Unit) {
            connection.prepareStatement(sql).use { statement ->
                args.forEachIndexed { at, value -> statement.setString(at + 1, value) }
                statement.executeQuery().use { rows ->
                    val row = ResultRow(rows)
                    while (rows.next()) each(row)
                }
            }
        }

        override fun execute(sql: String, args: Array<out Any?>) {
            connection.prepareStatement(sql).use { statement ->
                args.forEachIndexed { at, value -> statement.setObject(at + 1, value) }
                statement.executeUpdate()
            }
        }

        override fun <T> transaction(work: () -> T): T {
            connection.autoCommit = false
            try {
                return work().also { connection.commit() }
            } catch (e: Throwable) {
                connection.rollback()
                throw e
            } finally {
                connection.autoCommit = true
            }
        }
    }

    private class ResultRow(private val rows: ResultSet) : PlayRow {
        override fun text(column: String): String? = index(column)?.let(rows::getString)

        override fun number(column: String): Long? = index(column)?.let(::at)

        override fun text(index: Int): String? = rows.getString(index + 1)

        override fun number(index: Int): Long? = at(index + 1)

        private fun at(index: Int): Long? = when (val value = rows.getObject(index)) {
            is Long -> value
            is Int -> value.toLong()
            is Double -> value.toLong()
            else -> null
        }

        private fun index(column: String): Int? = (1..rows.metaData.columnCount).firstOrNull { rows.metaData.getColumnName(it) == column }
    }

    private companion object {
        const val T0: Long = 1_800_000_000_000L
        const val HOUR: Long = 3_600_000L
        const val DAY: Long = 24 * HOUR
        val lantern = CardSong("Paper Lantern", "Kit Calloway", "Harbour Glass", 201_000)
        val bell = CardSong("Brass Bell", "Kit Calloway", "Harbour Glass", 187_500)

        val PLAYS: String = """
            |plays:
            |  '/music/Kit Calloway/Brass Bell.mp3',1800003600000,NULL,6000,0,'auto','playlist',0,-300,NULL,NULL,NULL,0,6100,NULL,'pl-7#q3',NULL,0,NULL
            |  '/music/Kit Calloway/Brass Bell.mp3',1800007200000,NULL,400,0,NULL,NULL,NULL,NULL,NULL,'next',400,0,NULL,NULL,NULL,NULL,0,NULL
            |  '/music/Kit Calloway/Paper Lantern.mp3',1799913600000,42,60000,1,NULL,NULL,NULL,NULL,NULL,NULL,NULL,0,NULL,NULL,NULL,NULL,0,NULL
            |  '/music/Kit Calloway/Paper Lantern.mp3',1800000000000,42,190000,1,'picked','playlist',1,180,'paper lantern|kit calloway|harbour glass|101','finished',201000,0,195000,'bluetooth','pl-7','30000>10000@31000',1,'mood'
            |  '/music/Kit Calloway/Paper Lantern.mp3',1800010800000,43,120000,1,NULL,NULL,NULL,NULL,NULL,NULL,NULL,1,NULL,NULL,NULL,NULL,0,NULL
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
            |  StoredPlay(play=LoggedPlay(song=SongRef(path=/music/Kit Calloway/Brass Bell.mp3, mediaStoreId=null), startedAt=1800003600000, heardMs=6000, counted=false, start=null, zoneOffsetMinutes=null, end=null, imported=false, clockMs=6100, seeks=[], replay=false), state=OpenState(durationMs=187500, positionMs=6000, spans=[HeardSpan(startMs=0, endMs=6000)]))
            |totals:
            |  SongPlays(song=SongRef(path=/music/Kit Calloway/Brass Bell.mp3, mediaStoreId=null), count=0, lastPlayedAt=null, heardMs=6000)
            |  SongPlays(song=SongRef(path=/music/Kit Calloway/Paper Lantern.mp3, mediaStoreId=43), count=3, lastPlayedAt=1800010800000, heardMs=370000)
            |totals from T0 until T0+3h:
            |  SongPlays(song=SongRef(path=/music/Kit Calloway/Brass Bell.mp3, mediaStoreId=null), count=0, lastPlayedAt=null, heardMs=6000)
            |  SongPlays(song=SongRef(path=/music/Kit Calloway/Paper Lantern.mp3, mediaStoreId=43), count=1, lastPlayedAt=1800000000000, heardMs=190000)
            |all:
            |  LoggedPlay(song=SongRef(path=/music/Kit Calloway/Paper Lantern.mp3, mediaStoreId=42), startedAt=1799913600000, heardMs=60000, counted=true, start=null, zoneOffsetMinutes=null, end=null, imported=false, clockMs=null, seeks=[], replay=false)
            |  LoggedPlay(song=SongRef(path=/music/Kit Calloway/Paper Lantern.mp3, mediaStoreId=42), startedAt=1800000000000, heardMs=190000, counted=true, start=PlayStart(by=PICKED, source=PLAYLIST, shuffled=true, songKey=paper lantern|kit calloway|harbour glass|101, output=BLUETOOTH, playlistId=pl-7, suggested=MOOD), zoneOffsetMinutes=180, end=PlayEnded(how=FINISHED, atMs=201000), imported=false, clockMs=195000, seeks=[PlaySeek(fromMs=30000, toMs=10000, afterMs=31000)], replay=true)
            |  LoggedPlay(song=SongRef(path=/music/Kit Calloway/Brass Bell.mp3, mediaStoreId=null), startedAt=1800003600000, heardMs=6000, counted=false, start=PlayStart(by=AUTO, source=PLAYLIST, shuffled=false, songKey=null, output=null, playlistId=null, suggested=null), zoneOffsetMinutes=-300, end=null, imported=false, clockMs=6100, seeks=[], replay=false)
            |  LoggedPlay(song=SongRef(path=/music/Kit Calloway/Brass Bell.mp3, mediaStoreId=null), startedAt=1800007200000, heardMs=400, counted=false, start=null, zoneOffsetMinutes=null, end=PlayEnded(how=NEXT, atMs=400), imported=false, clockMs=null, seeks=[], replay=false)
            |  LoggedPlay(song=SongRef(path=/music/Kit Calloway/Paper Lantern.mp3, mediaStoreId=43), startedAt=1800010800000, heardMs=120000, counted=true, start=null, zoneOffsetMinutes=null, end=null, imported=true, clockMs=null, seeks=[], replay=false)
            |since T0+1h:
            |  LoggedPlay(song=SongRef(path=/music/Kit Calloway/Brass Bell.mp3, mediaStoreId=null), startedAt=1800003600000, heardMs=6000, counted=false, start=PlayStart(by=AUTO, source=PLAYLIST, shuffled=false, songKey=null, output=null, playlistId=null, suggested=null), zoneOffsetMinutes=-300, end=null, imported=false, clockMs=6100, seeks=[], replay=false)
            |  LoggedPlay(song=SongRef(path=/music/Kit Calloway/Brass Bell.mp3, mediaStoreId=null), startedAt=1800007200000, heardMs=400, counted=false, start=null, zoneOffsetMinutes=null, end=PlayEnded(how=NEXT, atMs=400), imported=false, clockMs=null, seeks=[], replay=false)
            |  LoggedPlay(song=SongRef(path=/music/Kit Calloway/Paper Lantern.mp3, mediaStoreId=43), startedAt=1800010800000, heardMs=120000, counted=true, start=null, zoneOffsetMinutes=null, end=null, imported=true, clockMs=null, seeks=[], replay=false)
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
            |  'm-1','f-wren',1,1800000000000,'{"k":"song","m":"for the drive","s":[{"t":"Paper Lantern","a":"Kit Calloway","l":"Harbour Glass","d":201000}]}',0,0,0
            |  'm-2','f-wren',0,1800000001000,'{"k":"album","n":"Harbour Glass","s":[{"t":"Paper Lantern","a":"Kit Calloway","l":"Harbour Glass","d":201000},{"t":"Brass Bell","a":"Kit Calloway","l":"Harbour Glass","d":187500}]}',1,1,1
            |  'm-3','f-auk',0,1800000002000,'{"k":"song","s":[{"t":"Brass Bell","a":"Kit Calloway","l":"Harbour Glass","d":187500}]}',1,1,1
            |  'm-4','f-auk',0,1800000003000,'{"k":"song","s":[{"t":"Brass Bell","a":"Kit Calloway","l":"Harbour Glass","d":187500}],"f":{"h":"audio-mp3:a1a1a1a1a1a1a1a1a1a1a1a1a1a1a1a1a1a1a1a1a1a1a1a1a1a1a1a1a1a1a1a1","x":"mp3","g":"Zm9vYmFyYmF6cXV4MTIzNA","o":"kjb-huddle.up.railway.app","z":8400000,"b":9,"e":1800086400000,"c":"QQQQQQQQQQQQQQQQQQQQQQ"}}',0,0,1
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
            |  Received(id=m-4, friend=f-auk, at=1800000003000, card=Card(kind=SONG, songs=[CardSong(title=Brass Bell, artist=Kit Calloway, album=Harbour Glass, durationMs=187500)], name=null, note=null, file=SongFile(hash=audio-mp3:a1a1a1a1a1a1a1a1a1a1a1a1a1a1a1a1a1a1a1a1a1a1a1a1a1a1a1a1a1a1a1a1, ext=mp3, fileId=Zm9vYmFyYmF6cXV4MTIzNA, host=kjb-huddle.up.railway.app, size=8400000, parts=9, expiresAt=1800086400000, key=null, token=null, campId=QQQQQQQQQQQQQQQQQQQQQQ, onRequest=false)), opened=false, dismissed=false)
            |thread f-wren:
            |  Received(id=m-2, friend=f-wren, at=1800000001000, card=Card(kind=ALBUM, songs=[CardSong(title=Paper Lantern, artist=Kit Calloway, album=Harbour Glass, durationMs=201000), CardSong(title=Brass Bell, artist=Kit Calloway, album=Harbour Glass, durationMs=187500)], name=Harbour Glass, note=null, file=null), opened=true, dismissed=true)
            |  Sent(id=m-1, friend=f-wren, at=1800000000000, card=Card(kind=SONG, songs=[CardSong(title=Paper Lantern, artist=Kit Calloway, album=Harbour Glass, durationMs=201000)], name=null, note=for the drive, file=null), delivered=false)
            |thread f-wren from 1:
            |  Sent(id=m-1, friend=f-wren, at=1800000000000, card=Card(kind=SONG, songs=[CardSong(title=Paper Lantern, artist=Kit Calloway, album=Harbour Glass, durationMs=201000)], name=null, note=for the drive, file=null), delivered=false)
            |received:
            |  Received(id=m-3, friend=f-auk, at=1800000002000, card=Card(kind=SONG, songs=[CardSong(title=Brass Bell, artist=Kit Calloway, album=Harbour Glass, durationMs=187500)], name=null, note=null, file=null), opened=true, dismissed=true)
            |  Received(id=m-2, friend=f-wren, at=1800000001000, card=Card(kind=ALBUM, songs=[CardSong(title=Paper Lantern, artist=Kit Calloway, album=Harbour Glass, durationMs=201000), CardSong(title=Brass Bell, artist=Kit Calloway, album=Harbour Glass, durationMs=187500)], name=Harbour Glass, note=null, file=null), opened=true, dismissed=true)
            |received f-auk:
            |  Received(id=m-3, friend=f-auk, at=1800000002000, card=Card(kind=SONG, songs=[CardSong(title=Brass Bell, artist=Kit Calloway, album=Harbour Glass, durationMs=187500)], name=null, note=null, file=null), opened=true, dismissed=true)
            |cards:
            |  Received(id=m-3, friend=f-auk, at=1800000002000, card=Card(kind=SONG, songs=[CardSong(title=Brass Bell, artist=Kit Calloway, album=Harbour Glass, durationMs=187500)], name=null, note=null, file=null), opened=true, dismissed=true)
            |  Received(id=m-2, friend=f-wren, at=1800000001000, card=Card(kind=ALBUM, songs=[CardSong(title=Paper Lantern, artist=Kit Calloway, album=Harbour Glass, durationMs=201000), CardSong(title=Brass Bell, artist=Kit Calloway, album=Harbour Glass, durationMs=187500)], name=Harbour Glass, note=null, file=null), opened=true, dismissed=true)
            |  Sent(id=m-1, friend=f-wren, at=1800000000000, card=Card(kind=SONG, songs=[CardSong(title=Paper Lantern, artist=Kit Calloway, album=Harbour Glass, durationMs=201000)], name=null, note=for the drive, file=null), delivered=false)
            |cards 1 of them:
            |  Received(id=m-3, friend=f-auk, at=1800000002000, card=Card(kind=SONG, songs=[CardSong(title=Brass Bell, artist=Kit Calloway, album=Harbour Glass, durationMs=187500)], name=null, note=null, file=null), opened=true, dismissed=true)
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
            |  'm-3','f-auk',0,1800000002000,'{"k":"song","s":[{"t":"Brass Bell","a":"Kit Calloway","l":"Harbour Glass","d":187500}]}',1,1,1
            |  'm-4','f-auk',0,1800000003000,'{"k":"song","s":[{"t":"Brass Bell","a":"Kit Calloway","l":"Harbour Glass","d":187500}],"f":{"h":"audio-mp3:a1a1a1a1a1a1a1a1a1a1a1a1a1a1a1a1a1a1a1a1a1a1a1a1a1a1a1a1a1a1a1a1","x":"mp3","g":"Zm9vYmFyYmF6cXV4MTIzNA","o":"kjb-huddle.up.railway.app","z":8400000,"b":9,"e":1800086400000,"c":"QQQQQQQQQQQQQQQQQQQQQQ"}}',0,0,1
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
