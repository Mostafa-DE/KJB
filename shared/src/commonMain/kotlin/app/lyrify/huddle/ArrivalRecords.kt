package app.lyrify.huddle

import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.update
import okio.FileSystem
import okio.Path
import kotlin.concurrent.Volatile

/**
 * Which records of a song file of [size] bytes are here, and which is fetched next: what both phones' [SongArrival] decide
 * by, each under a lock of its own ([moved] and [mostHeld] alone are read without). [keep]: they are on the disk, those of
 * [kept] (the map a run before left, [writeMap]) already; else a [window] of them from where the player reads is held here,
 * in memory. [whole]: a file already here.
 */
class ArrivalRecords(private val size: Long, private val keep: Boolean, private val window: Int, whole: Boolean, kept: ByteArray?) {
    val records: Int = FileSeal.records(size)

    /** On disk ([keep]), or fetched once (a window): the records this file has had. */
    private val here = BooleanArray(records) { whole || (kept != null && kept.size == records && kept[it].toInt() == 1) }

    /** A window's records in memory. */
    private val held = HashMap<Int, ByteArray>()

    /** Records the player waits for, the first first. */
    private val wanted = ArrayDeque<Int>()

    /** The record the player reads. */
    private var cursor = 0

    /** Readers open now ([SongArrival.hold]). */
    var readers: Int = 0

    /** The player moved or waits: the fetch looks again ([next]). */
    val moved: MutableStateFlow<Long> = MutableStateFlow(0L)

    /** The most records a window held at once. */
    @Volatile
    var mostHeld: Int = 0
        private set

    /** Records here: on disk, or fetched once. */
    val count: Int get() = here.count { it }

    val complete: Boolean get() = here.all { it }

    fun has(record: Int): Boolean = if (keep) here[record] else record in held

    /** Whether a window has room for [record]: from where the player reads, [window] on. A file kept has room for all. */
    private fun fits(record: Int): Boolean = keep || record in cursor until cursor + window

    /** Record [record] came, [plain]: on the disk by now, else held here. */
    fun came(record: Int, plain: ByteArray) {
        if (!keep) {
            held[record] = plain
            // Behind the player, or past the window: gone again.
            held.keys.removeAll { it < cursor || it >= cursor + window }
            mostHeld = maxOf(mostHeld, held.size)
        }
        here[record] = true
        wanted.remove(record)
    }

    /** Writes down in [map] which records are on the disk, once [syncPart] put them on storage ([keepRecords]). */
    fun writeMap(files: FileSystem, map: Path, syncPart: () -> Unit) = keepRecords(files, map, here, syncPart)

    /**
     * The last record of one fetch from [first] (one GET): [first] alone when the player waits for it, else on over the
     * records not here (with room in a window) to the end of its part; while a player reads it, [READ_RUN] records at most,
     * so a record it comes to wait for never waits behind a whole part's GET (camp-sync-audit.md 1).
     */
    fun runEnd(first: Int): Int {
        if (first in wanted) return first
        val partEnd = minOf(records, (first / FileSeal.PART_RECORDS + 1) * FileSeal.PART_RECORDS) - 1
        val end = if (readers > 0) minOf(partEnd, first + READ_RUN - 1) else partEnd
        var last = first
        while (last < end && !has(last + 1) && fits(last + 1)) last++
        return last
    }

    /**
     * Whether [records] are here, and the first: a Camp song not playing yet plays from them without waiting (C). Till then
     * the fetch takes the first record (its header) and then those, as long as no player reads it (one that does leads).
     */
    fun readyAt(records: IntRange): Boolean {
        if (readers == 0) readsAt(records.first)
        if (!has(0)) want(0)
        return has(0) && records.all(::has)
    }

    /** The record to fetch next: one the player waits for, then from where it reads on (and, for a file kept, the rest). */
    fun next(): Int? {
        wanted.firstOrNull { !has(it) }?.let { return it }
        return if (keep) {
            (cursor until records).firstOrNull { !here[it] } ?: (0 until cursor).firstOrNull { !here[it] }
        } else {
            (cursor until minOf(records, cursor + window)).firstOrNull { it !in held }
        }
    }

    /** The player reads record [record], or will first: the fetch goes on from there. */
    fun readsAt(record: Int) {
        if (cursor == record) return
        cursor = record
        moved.update { it + 1 }
    }

    /** The player waits for record [record]: fetched before any other. */
    fun want(record: Int) {
        if (record in wanted) return
        wanted.addFirst(record)
        moved.update { it + 1 }
    }

    /** How many of [length] bytes from [position], in record [record], one read gives: never past that record's end. */
    fun span(record: Int, position: Long, length: Int): Int = minOf(length, FileSeal.length(size, record) - inRecord(position))

    /** [count] bytes from [position], in a window's record [record], into [into] at [offset]. */
    fun copy(record: Int, position: Long, into: ByteArray, offset: Int, count: Int) {
        val from = inRecord(position)
        held.getValue(record).copyInto(into, offset, from, from + count)
    }

    /** Lets go of a window's records. */
    fun letGo() = held.clear()

    private fun inRecord(position: Long): Int = (position % FileSeal.RECORD_BYTES).toInt()

    private companion object {
        /** The most records one fetch takes while a player reads the file: 256 KiB. */
        const val READ_RUN = 4
    }
}
