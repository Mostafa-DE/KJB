package app.lyrify.huddle

import android.database.sqlite.SQLiteCursor
import android.database.sqlite.SQLiteDatabase
import android.database.sqlite.SQLiteOpenHelper
import androidx.test.core.app.ApplicationProvider
import app.lyrify.stats.OpenHelperSql
import app.lyrify.stats.PlaysSchema
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.runBlocking
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

/** [SqlHuddleLog] on plays.db's own SQLite, for what the JDBC stand-in ([JdbcHuddleLog]) cannot show: its transactions. */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35])
class SqlHuddleLogTest {
    /** Each query's: whether it ran inside a transaction. */
    private val inTransaction = mutableListOf<Boolean>()
    private val db = object : SQLiteOpenHelper(
        ApplicationProvider.getApplicationContext(),
        null,
        SQLiteDatabase.CursorFactory { db, driver, table, query -> SQLiteCursor(driver, table, query).also { inTransaction += db.inTransaction() } },
        PlaysSchema.VERSION,
    ) {
        override fun onCreate(db: SQLiteDatabase) = PlaysSchema.upgrade(0, PlaysSchema.VERSION).forEach(db::execSQL)

        override fun onUpgrade(db: SQLiteDatabase, oldVersion: Int, newVersion: Int) = Unit
    }
    private val log = SqlHuddleLog(OpenHelperSql(db), Dispatchers.Unconfined)

    @After
    fun close() = db.close()

    @Test
    fun `Insights reads the recaps and the Camps not folded yet in one transaction, and nothing when a part cannot be read`() = runBlocking {
        val recap = CampRecap("c-1", T0, T0 + 60_000, hosted = true, togetherMs = 60_000)
        db.writableDatabase.execSQL(PlaysSchema.CAMP_RECAP, campRecapArgs(recap))
        val live = CampVisit("c-2", T0 + HOUR, hosted = false, endedAt = null, lastSeen = T0 + HOUR)
        assertTrue(log.keepCamp(live))
        inTransaction.clear()

        assertEquals(CampHistory(visits = listOf(live), recaps = listOf(recap)), log.campHistorySince(0))
        // Visits, reactions, songs and recaps: a sweep can never run between them.
        assertEquals(listOf(true, true, true, true), inTransaction)

        db.writableDatabase.execSQL("DROP TABLE camp_recaps")
        assertNull(log.campHistorySince(0))
    }

    @Test
    fun `a Camp's recap reads its rows in one transaction, and reads the same once they are folded`() = runBlocking {
        val visit = CampVisit("c-1", T0, hosted = true, endedAt = T0 + 600_000, lastSeen = T0 + 600_000, togetherMs = 600_000, friends = mapOf("wren" to 600_000L), inMs = 600_000)
        assertTrue(log.keepCamp(visit))
        assertTrue(log.keepReaction(KeptReaction("r-1", "c-1", T0 + 5, "🔥", sent = true, friend = null, hash = null)))
        assertTrue(log.keepCampSong(KeptCampSong("c-1", T0, "h-1", CardSong("Lantern", "Auk", null, 200_000))))
        inTransaction.clear()

        val recap = log.recapOf("c-1")
        // Visit, reactions, songs, moments and recap: a sweep can never run between them.
        assertEquals(listOf(true, true, true, true, true), inTransaction)
        assertEquals(mapOf("wren" to 600_000L), recap?.friends)
        assertEquals(mapOf("🔥" to 1), recap?.sent)
        assertEquals(listOf("h-1"), recap?.songs?.map { it.hash })

        assertTrue(log.foldCamps(emptySet()))
        assertEquals(recap, log.recapOf("c-1"))
    }

    private companion object {
        const val T0: Long = 1_800_000_000_000L
        const val HOUR: Long = 3_600_000L
    }
}
