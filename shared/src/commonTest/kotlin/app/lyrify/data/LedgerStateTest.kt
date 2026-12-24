package app.lyrify.data

import kotlin.test.Test
import kotlin.test.assertEquals

/** The songs whose LRCLIB lookup failed are asked again once due, on the iPhone as on Android (LedgerTest in :app). */
class LedgerStateTest {
    private val now = 1_000_000_000L

    private fun entry(path: String, status: LyricsStatus, nextAttemptAt: Long?, attempts: Int = 1) =
        LedgerEntry(path, "Lantern", durationMs = 200_000, status = status, attempts = attempts, nextAttemptAt = nextAttemptAt, updatedAt = now - 1)

    @Test
    fun onlyFailedLookupsThatAreDueAreRetried() {
        val ledger = LedgerState()
            .put(entry("/due.mp3", LyricsStatus.ERROR, now))
            .put(entry("/later.mp3", LyricsStatus.ERROR, now + 1))
            .put(entry("/never.mp3", LyricsStatus.ERROR, null))
            .put(entry("/unasked.mp3", LyricsStatus.PLAIN_ONLY, now - 1))
            .put(entry("/answered.mp3", LyricsStatus.PLAIN_ONLY, now - 1, attempts = 0))
            .put(entry("/notfound.mp3", LyricsStatus.NOT_FOUND, now - 1, attempts = 0))
        assertEquals(setOf("/due.mp3", "/unasked.mp3"), ledger.retryDue(now).map { it.path }.toSet())
    }
}
