package app.lyrify.stats

import app.lyrify.library.Library
import app.lyrify.library.Song
import app.lyrify.library.SongRef
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.serialization.SerializationException
import kotlinx.serialization.Serializable
import kotlinx.serialization.json.Json
import java.io.File
import java.io.IOException
import java.nio.file.Files
import java.nio.file.StandardCopyOption
import java.time.DayOfWeek
import java.time.ZoneId
import java.time.temporal.TemporalAdjusters

/** A row of Insights' From your plays: [song], and what the plays say of it. */
data class FromPlays(val song: Song, val fact: Fact)

/** A song shown stays away for this many weeks after its own. */
private const val REST_WEEKS = 12L

/**
 * Which songs From your plays shows: at most one with a [Fact.Times] and one with a [Fact.After], looked for once a week
 * (from Monday) and kept in [file] with those shown before (none in tests: memory only), an unreadable one looked for anew.
 * What their rows say is counted at every ask by [factsOf], the lists' own rule: one no longer true is left out, and nothing
 * takes its place that week. Songs [never] to be suggested have no row either. It changes no suggestion.
 */
class FromPlaysLooks(
    private val file: File?,
    private val factsOf: suspend (plays: List<LoggedPlay>, library: Library, zone: ZoneId, now: Long, of: Set<String>) -> Map<String, List<Fact>> = ::facts,
    private val never: suspend () -> List<SongRef> = { emptyList() },
    private val log: (String) -> Unit = {},
) {
    private val lock = Mutex()
    private var kept: Looks? = null

    /**
     * This week's rows at [now] in [zone], by [plays] (the whole log), without the songs [leftOut] of Insights and those
     * [never] to be suggested; null when they could not be counted.
     */
    suspend fun rows(plays: List<LoggedPlay>, library: Library, leftOut: suspend () -> List<SongRef>, zone: ZoneId, now: Long): List<FromPlays>? = lock.withLock {
        // Neither a song left out nor one said after it.
        suspend fun said(of: Set<String>): List<FromPlays>? {
            val (found, out) = try {
                factsOf(plays, library, zone, now, of) to leftOut() + never()
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                log("from your plays: not counted (${e.javaClass.simpleName})")
                return null
            }
            val rows = found.flatMap { (path, facts) -> library.song(path)?.let { song -> facts.map { FromPlays(song, it) } }.orEmpty() }
            return leftIn(leftIn(rows, out, library) { it.song.ref }, out, library) { row -> (row.fact as? Fact.After)?.let { SongRef(it.song) } }
        }
        val pathOf = { song: KeptSong -> library.resolver.find(SongRef(song.path, song.id))?.path }
        val week = dayOf(now, zone).date.with(TemporalAdjusters.previousOrSame(DayOfWeek.MONDAY))
        val before = kept ?: load()
        // Flown west over a Monday's midnight, the phone is back in the week before: the look stands.
        val looks = before?.takeIf { it.week in week.toString()..week.plusWeeks(1).toString() }
        if (looks == null) {
            val resting = before?.shown.orEmpty().filter { it.week in week.minusWeeks(REST_WEEKS).toString()..week.toString() }
            val away = resting.mapNotNullTo(HashSet()) { pathOf(it.song) }
            val rows = chosen(said(library.songs.map { it.path }.filterTo(HashSet()) { it !in away }) ?: return@withLock null)
            kept = Looks(week.toString(), resting + rows.map { Shown(week.toString(), KeptSong(it.song.ref.path, it.song.ref.mediaStoreId), it.fact is Fact.After) }).also(::save)
            return@withLock rows
        }
        kept = looks
        val shown = looks.shown.filter { it.week == looks.week }
        if (shown.isEmpty()) return@withLock emptyList()
        val still = said(shown.mapNotNullTo(HashSet()) { pathOf(it.song) }) ?: return@withLock null
        shown.mapNotNull { its -> still.firstOrNull { it.song.path == pathOf(its.song) && (it.fact is Fact.After) == its.after } }
    }

    /**
     * Of all that is [said], the song played most, and the one picked after the same song on the most days; of two alike the
     * one played, or so picked, last. A song with both has its number alone, as in the lists.
     */
    private fun chosen(said: List<FromPlays>): List<FromPlays> {
        val first = said.distinctBy { it.song.path }
        val times = first.mapNotNull { row -> (row.fact as? Fact.Times)?.let { row to it } }.maxWithOrNull(compareBy({ it.second.times }, { it.second.lastAt }, { it.first.song.path }))
        val after = first.mapNotNull { row -> (row.fact as? Fact.After)?.let { row to it } }.maxWithOrNull(compareBy({ it.second.days }, { it.second.lastAt }, { it.first.song.path }))
        return listOfNotNull(times?.first, after?.first)
    }

    private fun load(): Looks? {
        val stored = file?.takeIf { it.isFile } ?: return null
        return try {
            json.decodeFromString(Looks.serializer(), stored.readText())
        } catch (e: IOException) {
            log("from your plays: not read (${e.javaClass.simpleName})")
            null
        } catch (e: SerializationException) {
            log("from your plays: unreadable (${e.javaClass.simpleName})")
            null
        }
    }

    /** Written aside, then moved over [file]; a failure keeps [looks] in memory for this run. */
    private fun save(looks: Looks) {
        if (file == null) return
        val aside = File(file.path + TMP)
        try {
            file.parentFile?.mkdirs()
            aside.writeText(json.encodeToString(Looks.serializer(), looks))
            Files.move(aside.toPath(), file.toPath(), StandardCopyOption.REPLACE_EXISTING, StandardCopyOption.ATOMIC_MOVE)
        } catch (e: IOException) {
            aside.delete()
            log("from your plays: not written (${e.javaClass.simpleName})")
        }
    }

    /** The last look, in the week of the Monday [week], and what was [shown] in it and in the [REST_WEEKS] before. */
    @Serializable
    private data class Looks(val week: String, val shown: List<Shown>)

    /** [song] shown in the week of the Monday [week]: with how often it was played, or that it was picked [after] another. */
    @Serializable
    private data class Shown(val week: String, val song: KeptSong, val after: Boolean)

    /** [id]: the song's id hint, by which it is found once its file moved. */
    @Serializable
    private data class KeptSong(val path: String, val id: Long? = null)

    private companion object {
        const val TMP: String = ".tmp"
        val json = Json { ignoreUnknownKeys = true }
    }
}
