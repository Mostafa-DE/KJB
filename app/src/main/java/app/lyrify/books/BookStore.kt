package app.lyrify.books

import android.content.Context
import android.util.Log
import androidx.datastore.core.CorruptionException
import androidx.datastore.core.DataStore
import androidx.datastore.core.DataStoreFactory
import androidx.datastore.core.Serializer
import androidx.datastore.core.handlers.ReplaceFileCorruptionHandler
import androidx.datastore.dataStoreFile
import app.lyrify.LOG_TAG
import app.lyrify.backup.SongMatcher
import app.lyrify.data.StartedOver
import app.lyrify.data.writeWithRetries
import app.lyrify.library.FindBy
import app.lyrify.library.Library
import app.lyrify.library.LibraryState
import app.lyrify.library.Song
import app.lyrify.library.SongClue
import app.lyrify.library.SongResolver
import app.lyrify.logFailures
import app.lyrify.player.Speed
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.CoroutineStart
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.drop
import kotlinx.coroutines.flow.filterNotNull
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import kotlinx.serialization.SerializationException
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.booleanOrNull
import kotlinx.serialization.json.floatOrNull
import kotlinx.serialization.json.intOrNull
import kotlinx.serialization.json.longOrNull
import java.io.File
import java.io.IOException
import java.io.InputStream
import java.io.OutputStream
import java.nio.file.Files
import java.nio.file.StandardOpenOption
import java.util.Locale
import java.util.concurrent.ConcurrentHashMap

// `books.json`: what KJB keeps per book (its place, its speed, finished, when it last played, a single file's chapters as
// read) and the user's "Mark as book" and "Not a book", apart from `song-state.json`, so a book never loses its place to
// Remember my place's settings or caps. Research: handoff/audiobook-research.md, section 6.

/**
 * One book as `books.json` keeps it. [title], [author] and [parts] (the part paths) are as the book last had them, for a
 * backup and for a book whose files moved, with each part's MediaStore id ([partIds], empty when none had one) and size
 * ([partSizes], the same, null for a size not known); 4.6.0 kept neither. The place is part [place] at its position, the part known by its path ([partPath])
 * first. [speed] is the book's own (null: 1×, a new book never takes the music's speed), set by the user at [speedSetAt]
 * (null: before it was kept, older than any), and [markedAt] when it was last marked finished or started over (the same). [chapters] are a single file's
 * as read, kept while [chaptersStamp] (the reader's version, its size and change time) holds, and [chaptersLeftOut] how
 * many more it has past [BookState.MAX_CHAPTERS].
 */
data class BookEntry(
    val id: String,
    val title: String,
    val author: String? = null,
    val parts: List<String> = emptyList(),
    val place: BookPlace = BookPlace(),
    val partPath: String? = null,
    val speed: Speed? = null,
    val lastPlayedAt: Long? = null,
    val finished: Boolean = false,
    val chapters: List<Chapter>? = null,
    val chaptersStamp: String? = null,
    val partIds: List<Long?> = emptyList(),
    val partSizes: List<Long?> = emptyList(),
    val writtenAt: Long? = null,
    val carried: Set<String> = emptySet(),
    val supersedes: Set<String> = emptySet(),
    val chaptersLeftOut: Int = 0,
    val speedSetAt: Long? = null,
    val markedAt: Long? = null,
)

/** How a read found [BookRead.place]: a piece's own place, a fallback, or an end that is shown only (Play there plays nothing). */
enum class PlaceKind { DIRECT, FALLBACK, END_SHOWN }

/** What the player saw since its last write of a place (W1): the book's own sound, the user's seek with none, or neither. */
enum class PlaceWrite { HEARD, SEEK, UNHEARD }

/** A book as it reads now: where it stands, finished, its speed, when it last played, and [started] unless Not started (R1). */
data class BookRead(val place: BookPlace, val partPath: String?, val kind: PlaceKind, val finished: Boolean, val speed: Speed, val playedAt: Long?, val started: Boolean)

/** Everything `books.json` holds: the books by [BookEntry.id] and the user's [marks]. */
data class BookState(val books: Map<String, BookEntry> = emptyMap(), val marks: BookMarks = BookMarks()) {
    /** What joins the entries to books, whatever the library, by entry id: a write that changes none of it hands it on ([keeping]). */
    private inner class Joins {
        /** The entries by each of their parts' paths. */
        val byPart: Map<String, List<String>> by lazy {
            books.values.flatMap { entry -> entry.parts.map { it to entry.id } }.groupBy({ it.first }, { it.second })
        }

        /** The entries by each of their parts' MediaStore ids. */
        val byId: Map<Long, List<String>> by lazy {
            books.values.flatMap { entry -> entry.partIds.filterNotNull().map { it to entry.id } }.groupBy({ it.first }, { it.second })
        }

        /** The entries [Reading.keyed] may take by key: a disc folder's under its 4.6.0 book's [folderBookId], a lone `.m4b` keyed by its path under its folder (D4). */
        val byKey: Map<String, List<String>> by lazy {
            books.values.mapNotNull { entry ->
                val dir = folderOf(entry.id)
                when {
                    dir != null -> dir.takeIf { DISC_FOLDER.matches(it.first.substringAfterLast('/')) }?.let { (folder, album) -> folderBookId(folder.substringBeforeLast('/'), album) }
                    entry.parts.singleOrNull() == entry.id && entry.id.endsWith(M4B, ignoreCase = true) -> entry.id.substringBeforeLast('/')
                    else -> null
                }?.let { it to entry.id }
            }.groupBy({ it.first }, { it.second })
        }

        /** Each entry's place in [books], so a read keeps their order without walking them all. */
        val order: Map<String, Int> by lazy { books.keys.withIndex().associate { (i, id) -> id to i } }
    }

    private var joins = Joins()

    /**
     * The reads in the last two libraries read, the one shown and the next ([readAll]), so a card's status, place and speed
     * and each screen's books read each book once. Never part of the state itself. Kept by identity, which is safe as every
     * write returns a new BookState and every filter change a new Library (LibraryRepository.kt:97-105).
     */
    @Volatile
    private var reads: List<LibraryReads> = emptyList()

    /** Every book of [library] read now, off the main thread, before either is shown. */
    fun readAll(library: Library): BookState = apply { library.books.forEach { entryOf(it, library) } }

    /**
     * This state, written from [was], with the reads and joins of [was] that the write left as they are: all but those of the
     * books a written entry is in, whose joins hold too. None when the write changed what joins an entry to a book. [was]
     * gives them up, or each state would keep the one before it.
     */
    private fun keeping(was: BookState): BookState = apply {
        fun joined(entry: BookEntry) = entry.copy(
            place = BookPlace(), partPath = entry.partPath.takeIf { it !in entry.parts }, speed = null, lastPlayedAt = null, finished = false,
            chapters = null, chaptersStamp = null, writtenAt = null, chaptersLeftOut = 0, speedSetAt = null, markedAt = null,
        )
        val pairs = books.values.zip(was.books.values).filter { (now, then) -> now !== then }
        if (books.size != was.books.size || pairs.any { (now, then) -> joined(now) != joined(then) }) return@apply
        val written = pairs.mapTo(HashSet()) { (now, _) -> now.id }
        joins = was.joins
        reads = was.reads.map { old ->
            LibraryReads(old.joins).also { new -> old.readings.forEach { (id, read) -> new.readings[id] = if (read.ordered.none { it.id in written }) read else Reading(read.book, old.joins.library, read) } }
        }
        was.reads = emptyList()
    }

    /** [book]'s pieces read as one entry in [library] ([readOf]). A single file's chapters only while they are that file's, as another file of its folder and album may stand in it now. */
    fun entryOf(book: Book, library: Library): BookEntry? = reading(book, library).entry

    /** How [book] reads now in [library] (tools/books-merge-spec.md, "How a book is read"). */
    fun readOf(book: Book, library: Library): BookRead = reading(book, library).read

    private fun readsOf(library: Library): LibraryReads = reads.firstOrNull { it.joins.library === library } ?: LibraryReads(LibraryJoins(library)).also { reads = (listOf(it) + reads).take(2) }

    private fun byPart(path: String): List<BookEntry> = joins.byPart[path].orEmpty().map(books::getValue)

    private fun reading(book: Book, library: Library): Reading {
        val readings = readsOf(library).readings
        return readings[book.id]?.takeIf { it.book === book } ?: Reading(book, library).also { readings[book.id] = it }
    }

    private class LibraryReads(val joins: LibraryJoins) {
        val readings = ConcurrentHashMap<String, Reading>()
    }

    /** The work every book's read in [library] shares, by entry id, handed on as [Joins] is: the entries away from it (M9), those found by their title, author and file names alone. */
    private inner class LibraryJoins(val library: Library) {
        val away: List<String> by lazy { books.values.filter { entry -> folderOf(entry.id) != null && entry.parts.isNotEmpty() && entry.parts.none(library.paths::contains) }.map { it.id } }
        val named: Set<String> by lazy {
            away.filterTo(HashSet()) { id ->
                val entry = books.getValue(id)
                val rest = entry.parts.filter { it !in entry.carried }.map { it.removePrefix(bookDirOf(entry) + "/") }
                entry.partIds.isEmpty() && entry.partSizes.isEmpty() && library.books.count { other ->
                    other.title.take(MAX_TITLE) == entry.title && other.author?.take(MAX_TITLE) == entry.author && other.parts.map { it.path }.containsAll(rest.map { "${rootOf(other)}/$it" })
                } == 1
            }
        }

        /**
         * By book id, the entries none of whose files, carried ones aside, is listed (one in Folders to skip counts only when it
         * holds the place) that join the one book any of them, carried ones aside but for the place's own, is found in on another
         * volume (M14).
         */
        val twinned: Map<String, List<String>> by lazy {
            val gone = books.values.filter { entry ->
                entry.partSizes.isNotEmpty() && entry.parts.none { it in library.paths && it !in entry.carried && (!library.hiddenBook(it) || it == (entry.partPath ?: entry.parts.getOrNull(entry.place.partIndex))) }
            }
            val below = if (gone.isEmpty()) emptyMap() else library.books.flatMap { book -> book.parts.map { (SongMatcher.relativeToRoot(it.path) to it.sizeBytes) to book.id } }.groupBy({ it.first }, { it.second })
            gone.mapNotNull { entry ->
                entry.parts.indices.filter { entry.parts[it] !in entry.carried || entry.parts[it] == (entry.partPath ?: entry.parts.getOrNull(entry.place.partIndex)) }.flatMap { i ->
                    entry.partSizes.getOrNull(i)?.takeIf { it > 0 }?.let { size -> SongMatcher.relativeToRoot(entry.parts[i])?.let { below[it to size] } }.orEmpty()
                }.distinct().singleOrNull()?.let { it to entry.id }
            }.groupBy({ it.first }, { it.second })
        }
    }

    /** The folder and album a folder book's [id] names ([folderBookId]); null for a path, or an id written before PF10. */
    private fun folderOf(id: String): Pair<String, String>? =
        folderBookAlbum(id)?.let { album -> folderBookId("", album).takeIf(id::endsWith)?.let { id.removeSuffix(it) to album } }

    /** The folder a folder entry's 4.6.0 book sat in: the parent of its folder when that is a disc folder (M9). */
    private fun bookDirOf(entry: BookEntry): String =
        checkNotNull(folderOf(entry.id)).first.let { dir -> if (DISC_FOLDER.matches(dir.substringAfterLast('/'))) dir.substringBeforeLast('/') else dir }

    /** The folder [book]'s disc folders and loose files sit in. */
    private fun rootOf(book: Book): String = folderOf(book.id)?.first ?: book.parts.first().path.substringBeforeLast('/')

    /**
     * One read of [book], "How a book is read" steps 1 to 8 (tools/books-merge-spec.md); the vals are in step order. [was]: its
     * read before a write that changed no join, whose joins it takes ([keeping]).
     */
    private inner class Reading(val book: Book, private val library: Library?, was: Reading? = null) {
        private val parts = book.parts
        private val index: Map<String, Int> = was?.index ?: parts.withIndex().associate { (i, song) -> song.path to i }
        val listed: Set<String> = library?.paths ?: index.keys
        private val root = rootOf(book)
        private val album = folderOf(book.id)?.second
        val merged = books[book.id]

        private val keyed: Set<BookEntry> = was?.keyed?.mapTo(HashSet(), ::now)
            ?: (listOfNotNull(merged, oldFolderBookId(book.id)?.let(books::get)) + (joins.byKey[folderBookId(root, album)].orEmpty() + joins.byKey[root].orEmpty()).map(books::getValue)).filterTo(HashSet(), ::keyed)
        private val near: List<BookEntry> = was?.near?.map(::now) ?: (parts.flatMap { byPart(it.path) } + keyed).distinctBy { it.id }.sortedBy { joins.order.getValue(it.id) }
        private val byIds: List<BookEntry> = was?.byIds?.map(::now) ?: (parts.flatMap { part -> part.ref.mediaStoreId?.let(joins.byId::get).orEmpty() }.distinct().map(books::getValue) - near.toSet())

        private val twinned: List<BookEntry> = was?.twinned?.map(::now) ?: (library?.let { readsOf(it).joins.twinned[book.id] }.orEmpty().map(books::getValue) - near.toSet())

        /**
         * Gone stored files of this book's entries that its one file at the same path below another storage root is, of the
         * size noted (M14); a kept file past the stored list (M8), its size not noted, when every file noted is found so.
         */
        val twins: Map<String, Int> = was?.twins ?: run {
            val below by lazy { parts.indices.groupBy { SongMatcher.relativeToRoot(parts[it].path) } }
            fun twin(path: String, size: Long?) = SongMatcher.relativeToRoot(path)?.let { below[it] }.orEmpty().filter { size == null || parts[it].sizeBytes == size }.singleOrNull()?.let { path to it }
            // A file found by its id is that file (M2), never a twin.
            val noted = (near + twinned).flatMap { entry ->
                entry.parts.mapIndexedNotNull { i, path ->
                    entry.partSizes.getOrNull(i)?.takeIf { it > 0 && path !in listed && entry.partIds.getOrNull(i)?.let { id -> library?.resolver?.find(SongClue(path, id), setOf(FindBy.ID_HINT)) } == null }?.let { twin(path, it) }
                }
            }.toMap()
            noted + (near + twinned).mapNotNull { entry ->
                entry.partPath?.takeIf { it !in listed && it !in entry.parts && entry.parts.all { path -> path in noted || path in entry.carried } }?.let { twin(it, null) }
            }
        }

        /** Gone stored files found among the files no entry holds: by id, or by name and size onto the one such file when it is in the book folder (M2, M4); a file two would take by name and size, neither. */
        private val moved: Map<String, Int> = was?.moved ?: run {
            // A file at a stored path that noted another id there is another file now: free too; by id, one that noted none too.
            fun free(unnoted: Boolean) = parts.filter { song -> byPart(song.path).all { entry -> entry.partIds.getOrNull(entry.parts.indexOf(song.path))?.let { it != song.ref.mediaStoreId } ?: unnoted } }
            val free = free(unnoted = false)
            val gone = (near + byIds).flatMap { entry ->
                entry.parts.mapIndexedNotNull { i, path -> SongClue(path, entry.partIds.getOrNull(i), sizeBytes = entry.partSizes.getOrNull(i)).takeIf { path !in listed } }
            }.distinctBy { it.path }
            val songs = SongResolver(free)
            val byId = SongResolver(free(unnoted = true)).let { all -> gone.mapNotNull { clue -> all.find(clue, setOf(FindBy.ID_HINT))?.let { checkNotNull(clue.path) to index.getValue(it.path) } } }
            // The paths an id finds are one file, whichever entries noted it (M2): another's name and size never takes it (M4).
            val bySize = if (free.singleOrNull()?.path?.substringBeforeLast('/') != root) emptyList() else gone.filter { clue -> clue.path !in twins && byId.none { it.first == clue.path } }.mapNotNull { clue ->
                songs.find(clue, setOf(FindBy.NAME_AND_SIZE))?.let { checkNotNull(clue.path) to index.getValue(it.path) }?.takeIf { (_, to) -> to !in twins.values && byId.none { it.second == to } }
            }
            (byId + bySize.filter { (_, to) -> bySize.count { it.second == to } == 1 }).toMap()
        }
        val follows: Map<BookEntry, Map<String, Int>> = was?.follows?.mapKeys { now(it.key) } ?: follows()

        /** Rule PN (P3): a gone set part (D4) is the free part of this set with its title's stem and number and the size it noted, renamed. */
        private val renamed: Map<String, Int> = was?.renamed ?: keyed.filter { it.id == it.parts.singleOrNull() && it.id !in listed }.mapNotNull { entry ->
            parts.indices.firstOrNull {
                parts[it].path !in joins.byPart && parts[it].path.endsWith(M4B, ignoreCase = true) && numbered(parts[it].title) == numbered(entry.title) && parts[it].sizeBytes == entry.partSizes.firstOrNull()
            }?.let { entry.id to it }
        }.toMap()
        private val found: Map<String, Int> = was?.found ?: renamed + twins + moved + follows.values.flatMap { it.toList() }

        /** The entries read here: by key or a file here, by their ids alone when all their files moved from this book's folder or a disc folder in it (M6), as a moved set (M9), or by their files' twins (M14). */
        private val entries: List<BookEntry> = was?.entries?.map(::now) ?: (
            near + byIds.filter { entry ->
                // A carried path not found, or a path absent in this scan, never holds the entry back (M6, M10); a renumbered file does.
                entry.parts.filter { (it !in entry.carried && it in listed) || it in moved }.let { own -> own.isNotEmpty() && own.all { path -> path in moved && !renumbered(entry, path) && inBook(path.substringBeforeLast('/')) } }
            } + follows.keys + twinned
            ).distinct()

        /** The entries whose superseding counts here: the book's own, and those its files' move brought, under their old ids until settle gives them new ones. */
        private val heads: List<BookEntry> = listOfNotNull(merged) + (entries - near.toSet())

        /** Disc order: the book folder's loose files first, then disc folders by number, then by name. */
        private val discs: Comparator<String> = compareBy<String>({ it != root }, { discNumber(it.substringAfterLast('/')) })
            .then(compareBy<String, String>(::naturalCompare) { it.substringAfterLast('/') }).thenBy { it }

        /** Steps 3 to 6 of the order of pieces: the kept file's disc, the place further in, the kept file's path, the id. */
        private val byPlace: Comparator<BookEntry> = Comparator { a, b ->
            val x = keptOf(a)
            val y = keptOf(b)
            val further = if (x?.let(::discOf) != y?.let(::discOf)) compareValues(at(a, x), at(b, y)) else compareValues(at(b, y), at(a, x)).takeIf { it != 0 } ?: compareValues(b.place.positionMs, a.place.positionMs)
            further.takeIf { it != 0 } ?: compareValues(x, y).takeIf { it != 0 } ?: a.id.compareTo(b.id)
        }

        /** Entries whose files today overlap that no entry supersedes (copies a move joined, R13), each by its group's files. */
        private val copies: Map<BookEntry, Set<Int>> = run {
            val holding = entries.associateWith { entry -> entry.parts.mapNotNullTo(HashSet(), ::today) }
            val supersededIds = entries.flatMapTo(HashSet()) { it.supersedes }
            // Each entry no entry supersedes, by the files of every such entry its files today overlap, through any chain (R13).
            val spans = generateSequence(entries.filter { it.id !in supersededIds && holding.getValue(it).isNotEmpty() }.associateWith(holding::getValue)) { span ->
                span.mapValues { (_, files) -> span.values.filter { it.any(files::contains) }.flatMapTo(HashSet()) { it } }.takeIf { it != span }
            }.last()
            spans.filter { (entry, span) -> spans.any { (other, files) -> other !== entry && files == span } }
        }

        /**
         * The order of pieces (J37): the latest activity first, a merged entry before those it supersedes, a place before a start,
         * then [byPlace]. Entries whose files today overlap that no entry supersedes (copies a move joined, R13) stand by the latest
         * activity of any of them, the one the listener last played, marked finished or started over first (R6, R12).
         */
        val ordered: List<BookEntry> = run {
            val rank = entries.associateWith { entry -> copies[entry]?.let { span -> copies.filterValues(span::equals).keys.mapNotNull { latest(it) }.maxOrNull() } ?: latest(entry) }
            entries.sortedWith(
                compareByDescending<BookEntry> { rank[it] }
                    .thenByDescending { entry -> entry.takeIf { it in copies }?.let(::acted) }
                    .thenByDescending { latest(it) }
                    .then { a, b -> if (a.id == book.id && b.id in a.supersedes) -1 else if (b.id == book.id && a.id in b.supersedes) 1 else 0 }
                    .thenBy { atStart(it) }.then(byPlace),
            )
        }

        /** R16: in a copy group, an entry whose last act is before another's Mark finished or Start over, a mark on the whole book; to the entry of the latest such mark, an unfinished one on a tie. */
        private val overruled: Map<BookEntry, BookEntry> = copies.mapNotNull { (entry, span) ->
            copies.keys.filter { other -> copies[other] == span && (other.markedAt ?: Long.MIN_VALUE) > (acted(entry) ?: Long.MIN_VALUE) }
                .maxWithOrNull(compareBy<BookEntry> { it.markedAt ?: Long.MIN_VALUE }.thenBy { !it.finished })?.let { entry to it }
        }.toMap()

        /** Step 1: each entry's files today, in the order of pieces: a file an earlier one holds is no later one's (D5). */
        private val held: Map<BookEntry, Set<Int>> = HashSet<Int>().let { taken -> ordered.associateWith { entry -> entry.parts.mapNotNull(::today).filterTo(LinkedHashSet()) { taken.add(it) } } }

        /**
         * Step 2, rule N, in the order of pieces: for a kept file gone, the first file of its disc it has not passed: its own,
         * at its start; else a free one of its 4.6.0 book (same folder and album tag: its key's, else its files'), the kept one
         * renamed, at the same second.
         * Never for an `.m4b`, and no stand-in for a kept file now in another book (E14).
         */
        private val standIn: Map<BookEntry, Pair<BookPlace, PlaceKind>> = run {
            val taken = held.values.flatMapTo(HashSet()) { it }
            ordered.mapNotNull { entry ->
                val kept = keptOf(entry)?.takeIf { today(it) == null && !it.endsWith(M4B, ignoreCase = true) } ?: return@mapNotNull null
                val stored = entry.parts.indexOf(kept)
                val passed = entry.parts.take(stored + 1).flatMap { listOfNotNull(it, today(it)?.let(parts::get)?.path) }.toSet()
                // A kept file past the stored list (M8) has passed every file from its piece's first one here to where it sits.
                val from = if (stored >= 0) -1.0 else at(entry, kept)
                val first = if (stored >= 0) null else entry.parts.mapNotNull(::today).minOrNull()
                val key = (folderOf(entry.id)?.second ?: held.getValue(entry).firstOrNull()?.let { parts[it].album?.trim().orEmpty() })?.takeIf { kept !in listed || filtered(kept) }
                parts.indices.filter { parts[it].path.substringBeforeLast('/') == kept.substringBeforeLast('/') && parts[it].path !in passed && (it > from || first != null && it < first) }.firstNotNullOfOrNull { i ->
                    when {
                        i in held.getValue(entry) -> BookPlace(i) to PlaceKind.FALLBACK
                        i in taken || key == null || parts[i].album?.trim().orEmpty() != key || parts[i].path.endsWith(M4B, ignoreCase = true) -> null
                        else -> (BookPlace(i, entry.place.positionMs) to PlaceKind.DIRECT).also { taken += i }
                    }
                }?.let { entry to it }
            }.toMap()
        }

        /** Step 3: the pieces in order, those with a file today and those set aside (D1); a filtered entry (X1), never [merged], or a claimed duplicate (D5) is none. */
        val pieces: List<BookEntry> = ordered.filter { entry -> files(entry).isNotEmpty() || entry in keyed && entry.parts.none { today(it) != null || filtered(it) && entry != merged } }
        private val live: List<BookEntry> = pieces.filterNot { superseded(it) || it in overruled }

        /** G1: a finished piece's files today (a), those of their 4.6.0 book (b), as many book-folder files as its gone files nothing matched (c), a finished merged entry's superseded pieces' files (d), and those of a copy a Mark finished overrules, nothing played on it since (e, R16). */
        private val covered: Set<Int> by lazy {
            val done = pieces.filter { it.finished }
            val own = done.flatMapTo(HashSet(), ::files)
            fun alone(i: Int) = parts[i].path.endsWith(M4B, ignoreCase = true) || parts[i].path in marks.songs
            fun bookOf(i: Int) = parts[i].path.substringBeforeLast('/') to parts[i].album?.trim()?.takeIf(String::isNotEmpty)
            val kin = own.filterNot(::alone).mapTo(HashSet(), ::bookOf)
            // A set-aside finished entry covers nothing (G1), so its gone files stand in for none (D7).
            val lost = done.filter { files(it).isNotEmpty() }.sumOf { entry -> entry.parts.count { it !in listed && today(it) == null } }
            val ended = heads.filter { it.finished && it in pieces }.flatMap { head -> pieces.filter { it.id in head.supersedes } }.flatMap(::files)
            own + parts.indices.filter { !alone(it) && bookOf(it) in kin } + parts.indices.filter { it !in own && parts[it].path.substringBeforeLast('/') == root }.take(lost) + ended +
                overruled.filterValues { it.finished && unplayedSinceMark(it) }.keys.flatMap(::files)
        }

        /** What superseded entries have heard (Words), claimed duplicates too, never a filtered one nor one last acted on before the book's latest mark (R16): their files before the kept one wholly, the kept one up to its second. */
        private val heard: Map<Int, Long> by lazy {
            val mark = ordered.mapNotNull { it.markedAt }.maxOrNull() ?: Long.MIN_VALUE
            ordered.filter { superseded(it) && (acted(it) ?: Long.MIN_VALUE) >= mark && (files(it).isNotEmpty() || it.parts.none(::filtered)) }.flatMap { entry ->
                val kept = keptOf(entry)
                val stored = entry.parts.indexOf(kept)
                val before = when {
                    stored >= 0 || kept == null -> entry.parts.take(stored.coerceAtLeast(0)).mapNotNull(::today)
                    // Past the stored list (M8): every book file from its first one here to where the kept file sits.
                    else -> entry.parts.mapNotNull(::today).minOrNull()?.let { first -> at(entry, kept).let { to -> parts.indices.filter { it >= first && it < to } } }.orEmpty()
                }
                before.map { it to Long.MAX_VALUE } + listOfNotNull(kept?.let(::today)?.let { it to entry.place.positionMs })
            }.groupBy({ it.first }, { it.second }).mapValues { (_, heard) -> heard.max() }
        }

        /** Step 4 (G1): no live piece unfinished, and each of the first [MAX_PARTS] files covered. */
        private val finished: Boolean by lazy { live.isNotEmpty() && live.all { it.finished } && parts.indices.take(MAX_PARTS).all(covered::contains) }

        /** The place piece: the live unfinished piece played or with a place, set aside or not, played last; on a tie or none, the first. */
        val placePiece: BookEntry? by lazy { live.filter { !it.finished && (it.lastPlayedAt != null || !atStart(it)) }.maxByOrNull { it.lastPlayedAt ?: Long.MIN_VALUE } }

        // Steps 7 and 8: a set-aside piece gives no played time, nor a speed with no stamp, unless it is the place piece.
        private val voiced: List<BookEntry> by lazy { live.filter { files(it).isNotEmpty() || it == placePiece } }

        /** Of the entries not superseded with a file in the book today or set aside, the one whose speed the user set last: the book's, wherever the place comes from (R6). */
        private val speedPiece: BookEntry? by lazy { ordered.filter { it.speed != null && it.speedSetAt != null && !superseded(it) && (it.parts.any { path -> today(path) != null } || it in live) }.maxByOrNull { it.speedSetAt ?: Long.MIN_VALUE } }

        /** H1's speed as stored: of the pieces given one, or 4.6.0's (no write time; its none is 1x, O1), else an overruled copy's (R16), so a write stores none on a book never given one. */
        private val spoken: Speed? by lazy {
            val given = voiced.filter { it.speed != null || it.writtenAt == null }.ifEmpty { ordered.filter { it in overruled && it.speed != null } }
            speedPiece?.speed ?: if (given.any { latest(it) != null }) given.first().speed else given.sortedWith(byPlace).firstNotNullOfOrNull { entry -> entry.speed?.takeIf { it != Speed() } }
        }

        val read: BookRead by lazy {
            // An overruled copy's played time still counts (H2, H3); its place and Finished do not (R16).
            val fresh = live.none { it.finished || it.lastPlayedAt != null || !atStart(it) } && overruled.keys.none { it.lastPlayedAt != null }
            val (place, kind) = when {
                finished || fresh -> BookPlace() to PlaceKind.FALLBACK
                else -> placePiece?.let { piece -> ownPlace(piece)?.takeIf { files(piece).isNotEmpty() } ?: ruleB(piece) } ?: unheard()
            }
            BookRead(place, parts[place.partIndex].path.takeUnless { finished || fresh }, kind, finished, spoken ?: Speed(), (voiced + overruled.keys).mapNotNull { it.lastPlayedAt }.maxOrNull(), !fresh)
        }

        /** The read as one entry, the first live piece's with the read's state; null with no live piece. */
        val entry: BookEntry? by lazy {
            live.firstOrNull()?.let { lead ->
                val read = lead.copy(place = read.place, partPath = read.partPath, speed = spoken, lastPlayedAt = read.playedAt, finished = read.finished, speedSetAt = speedPiece?.speedSetAt, markedAt = voiced.mapNotNull { it.markedAt }.maxOrNull())
                // A single file's: the first entry's read from it, its own, or kept beside other paths while its stamp holds;
                // a live piece's first, then one a piece before it claims the file of (D5), as a chapters write has no time.
                val from = (live + ordered).firstOrNull { it.parts == listOf(parts[0].path) || parts[0].path in it.parts && it.chaptersStamp == chaptersStamp(parts[0]) }
                if (book.kind != BookKind.SINGLE || from === lead) read else read.copy(chapters = from?.chapters, chaptersStamp = from?.chaptersStamp, chaptersLeftOut = from?.chaptersLeftOut ?: 0)
            }
        }

        /** [entry] as this state has it. */
        private fun now(entry: BookEntry): BookEntry = books.getValue(entry.id)

        /** Entries this book reads by key: its own, its id before PF10 holding a file of it, a disc folder's of its album (M1), a gone set part by its title (D4). */
        private fun keyed(entry: BookEntry): Boolean {
            val dir = folderOf(entry.id)
            return when {
                entry.id == book.id -> true
                entry.id == oldFolderBookId(book.id) -> entry.parts.any(index::containsKey)
                dir != null -> dir.second == album && dir.first.substringBeforeLast('/') == root && DISC_FOLDER.matches(dir.first.substringAfterLast('/')) && !audiobooksRoot(root)
                else -> setPart(entry)
            }
        }

        /** D4: a gone `.m4b` part keyed by its path joins this P1 set by its stored title, unless another entry holds the part with its number or another set of its folder has that title. */
        private fun setPart(entry: BookEntry): Boolean {
            entry.parts.singleOrNull()?.takeIf { it == entry.id && it.endsWith(M4B, ignoreCase = true) && it !in listed && it.substringBeforeLast('/') == root } ?: return false
            val (stem, number) = numbered(entry.title) ?: return false
            fun set(of: Book) = of.parts.filter { song -> numbered(song.title)?.first == stem && song.path.endsWith(M4B, ignoreCase = true) && song.path.substringBeforeLast('/') == root }
            return set(book).let { set -> set.size > 1 && set.none { numbered(it.title)?.second == number && it.path in joins.byPart } } && (library?.books?.count { set(it).size > 1 } ?: 1) == 1
        }

        /** A title's part-free stem, its letters and digits in lower case, and its part number (P1). */
        private fun numbered(title: String) = spelled(title).let { text -> PART_NUMBER.find(text)?.let { text.removeRange(it.range).filter(Char::isLetterOrDigit).lowercase(Locale.ROOT) to it.groupValues[1].trimStart('0') } }

        /**
         * M9: the entries of one 4.6.0 book whose files all moved here together, each by its ids ([moved]), or with neither ids
         * nor sizes by its title, author and path in the book folder; none while another book could be theirs or a volume of
         * theirs is not mounted, or the book holds a file not theirs (their carried ones found by id are theirs). Carried paths aside (M10).
         */
        private fun follows(): Map<BookEntry, Map<String, Int>> {
            val reads = readsOf(library ?: return emptyMap()).joins
            val away = reads.away.map(books::getValue).filter { it !in near }
            if (away.isEmpty()) return emptyMap()
            return away.groupBy { bookDirOf(it) to folderOf(it.id)?.second }.values.mapNotNull { set ->
                set.associateWith { entry ->
                    val named = entry.id in reads.named
                    // Read by its title, author and relative paths (M9): by the book of that title and author only.
                    if (named && (book.title.take(MAX_TITLE) != entry.title || book.author?.take(MAX_TITLE) != entry.author)) return@mapNotNull null
                    fun match(path: String) = (if (named) index["$root/${path.removePrefix(bookDirOf(entry) + "/")}"]?.takeIf { parts[it].path !in joins.byPart } else moved[path].takeUnless { renumbered(entry, path) })
                        ?.takeIf { SongResolver.volumeOf(path) in reads.library.mounted }
                    // A carried path follows when found, and never holds the set back (M10).
                    entry.parts.filter { it !in entry.carried || match(it) != null }.associate { path -> path to (match(path) ?: return@mapNotNull null) }
                }
            }.fold(emptyMap<BookEntry, Map<String, Int>>()) { all, set -> all + set }.takeIf { all -> all.flatMapTo(HashSet()) { (entry, found) -> found.values + entry.carried.mapNotNull(moved::get) }.size == parts.size }.orEmpty()
        }

        /** Whether the file [entry]'s [path] was found as was renumbered, not moved (M9): another entry stored it at its path with its size of today, and [entry] noted another size. A size not known is no evidence. */
        private fun renumbered(entry: BookEntry, path: String): Boolean {
            val song = moved[path]?.let(parts::get) ?: return false
            return entry.partSizes.getOrNull(entry.parts.indexOf(path)).let { it != null && it != song.sizeBytes } && byPart(song.path).any { it.partSizes.getOrNull(it.parts.indexOf(song.path)) == song.sizeBytes }
        }

        /** Whether [dir] is the book folder or a disc folder in it (M6). */
        private fun inBook(dir: String) = dir == root || dir.substringBeforeLast('/') == root && DISC_FOLDER.matches(dir.substringAfterLast('/'))

        /** The book file [path], a stored file, is today: itself, or the file it was found as. */
        fun today(path: String): Int? = index[path] ?: found[path]

        /** In the library but in no book: hidden, in a folder skipped, or "Not a book" (J42). */
        private fun filtered(path: String) = library != null && path in listed && library.bookOf(path) == null

        fun files(entry: BookEntry): Set<Int> = held.getValue(entry) + listOfNotNull(standIn[entry]?.takeIf { it.second == PlaceKind.DIRECT }?.first?.partIndex)

        private fun superseded(entry: BookEntry) = heads.any { it !== entry && entry.id in it.supersedes }

        /** The kept file: the saved path, else that part number of its own list (K1). */
        fun keptOf(entry: BookEntry): String? = entry.partPath ?: entry.parts.getOrNull(entry.place.partIndex)

        private fun atStart(entry: BookEntry) = entry.place.positionMs == 0L && keptOf(entry) == entry.parts.firstOrNull()

        /** For rules N and B each `.m4b` part is a disc of its own; any other file's disc is its folder. */
        private fun discOf(path: String) = if (path.endsWith(M4B, ignoreCase = true)) path else path.substringBeforeLast('/')

        /**
         * Where [path], a stored file of [entry], sits in book order: at its file today, else a half step before the file it sorts
         * before: in its disc by name, or by track before the next file of [entry]'s list still here and not carried (its place there is a guess); a gone disc by disc order.
         */
        fun at(entry: BookEntry, path: String?): Double {
            path ?: return Double.MAX_VALUE
            today(path)?.let { return it.toDouble() }
            val dir = path.substringBeforeLast('/')
            // A folder no file is in today is the disc of its number, else the book folder: one renamed keeps its discs and its loose files (Words).
            val disc = parts.indices.filter { parts[it].path.substringBeforeLast('/') == dir }.ifEmpty {
                val number = discNumber(dir.substringAfterLast('/'))
                parts.indices.filter { i -> parts[i].path.substringBeforeLast('/').let { if (number == null) it == root else discNumber(it.substringAfterLast('/')) == number } }
            }
            val next = when {
                disc.isEmpty() -> parts.indexOfFirst { discs.compare(it.path.substringBeforeLast('/'), dir) > 0 }.takeIf { it >= 0 }
                !path.endsWith(M4B, ignoreCase = true) && disc.all { parts[it].track != null } && path in entry.parts -> entry.parts.drop(entry.parts.indexOf(path) + 1).firstNotNullOfOrNull { p -> today(p)?.takeIf { it in disc && p !in entry.carried } }
                else -> disc.firstOrNull { naturalCompare(path.substringAfterLast('/'), parts[it].fileName) < 0 }
            }
            return next?.let { it - 0.5 } ?: ((disc.lastOrNull() ?: parts.lastIndex) + 0.5)
        }

        /** A piece's own place on a file of this book (rows E1 to E10): its kept file, found or stood in for, or past its list its last file here at its start (K1); null when it needs rule B. */
        private fun ownPlace(entry: BookEntry): Pair<BookPlace, PlaceKind>? {
            val kept = keptOf(entry) ?: return entry.parts.asReversed().firstNotNullOfOrNull(::today)?.let { BookPlace(it) to PlaceKind.FALLBACK }
            return today(kept)?.let { BookPlace(it, entry.place.positionMs) to PlaceKind.DIRECT } ?: standIn[entry]
        }

        /**
         * Rule B (J33) from where [piece]'s kept file sits: (1) the first file after its disc no finished piece covers, no
         * skipped piece holds and no superseded one heard, or the own place of that disc's first readable piece, else of one that passed the file; (2) the next
         * readable piece's own place, else the first file no piece passed or holds; (3) its disc's end, shown only.
         */
        private fun ruleB(piece: BookEntry): Pair<BookPlace, PlaceKind> {
            val kept = keptOf(piece) ?: piece.parts.lastOrNull()
            val from = at(piece, kept)
            val disc = kept?.let(::discOf)
            val others = live.filter { it != piece && !it.finished && files(it).isNotEmpty() }.associateWith(::ownPlace)
            val skipped = others.filterValues { it == null }.keys.flatMapTo(HashSet(), ::files)
            fun passedBy(entry: BookEntry): List<Int> {
                val kept = keptOf(entry)
                val stored = entry.parts.indexOf(kept)
                // A kept file past the stored list (M8) has passed every file from its piece's first one here to where it sits.
                return if (stored >= 0 || kept == null) entry.parts.take(stored + 1).mapNotNull(::today) else entry.parts.mapNotNull(::today).minOrNull()?.let { first -> parts.indices.filter { it >= first && it < at(entry, kept) } }.orEmpty()
            }
            // A file the piece passed that moved on with its id (M2) is no next file.
            val own = passedBy(piece).toSet()
            // A copy's own place on a file the piece passed is heard audio, no resume point (45638).
            val readable = others.mapNotNull { (entry, place) -> place?.takeIf { it.first.partIndex !in own }?.let { entry to it } }.toMap()
            val next = parts.indices.firstOrNull { it > from && discOf(parts[it].path) != disc && it !in covered && it !in skipped && it !in own && heard[it] != Long.MAX_VALUE }
            if (next != null) {
                // One that passed the next file, moved on with its id (M2), goes on from its own place too.
                return readable.values.firstOrNull { (place, _) -> discOf(parts[place.partIndex].path) == discOf(parts[next].path) }
                    ?: readable.entries.firstOrNull { (other, _) -> next in passedBy(other) }?.value
                    ?: (BookPlace(next, heard[next] ?: 0) to PlaceKind.FALLBACK)
            }
            readable.values.firstOrNull()?.let { return it }
            val passed = pieces.flatMapTo(HashSet()) { entry -> passedBy(entry) + files(entry) }
            parts.indices.firstOrNull { it !in passed && it !in covered }?.let { return BookPlace(it) to PlaceKind.FALLBACK }
            val end = parts.indices.lastOrNull { discOf(parts[it].path) == disc } ?: parts.lastIndex
            return BookPlace(end, parts[end].durationMs.coerceAtLeast(0)) to PlaceKind.END_SHOWN
        }

        /** Step 6 with no place piece (R6): the first file no finished piece covers that no superseded one has heard; else the book's end when one was played, else its start. */
        private fun unheard(): Pair<BookPlace, PlaceKind> {
            parts.indices.firstOrNull { it !in covered && heard[it] != Long.MAX_VALUE }?.let { return BookPlace(it, heard[it] ?: 0) to PlaceKind.FALLBACK }
            if (live.none { it.lastPlayedAt != null }) return BookPlace() to PlaceKind.FALLBACK
            return BookPlace(parts.lastIndex, parts.last().durationMs.coerceAtLeast(0)) to PlaceKind.END_SHOWN
        }
    }

    /**
     * This state as [library] reads it, at each read of the library ([BookStore.settle]). An entry 4.6.0 wrote gets its
     * files' ids and sizes while they are all where it kept them, and a mark its files ([BookMarks.files]), so either
     * follows a move later. An entry no book reads ([entryOf]) goes to the one book its files moved to: the book of only its
     * files found by id or by name and size ([SongResolver.MOVED]), and no file of another entry. One with neither, as
     * 4.6.0 wrote it, under a folder book's id is read by its title, author and relative paths at each read (M9) and never
     * moved here, as a partial scan may list a second copy before it and no scan says it is complete (LibraryState,
     * LibraryRepository.kt:40-48); one under a path, which no read follows, goes to the one book of its title, author and
     * file names, all in one folder and each name once. Never while a volume it was on is not mounted, as a copy elsewhere
     * is no move, nor while a stored file of it is still on the disk of a volume it leaves ([Library.onDisk]): a partial scan proves nothing. A book two entries would go to takes none. The pieces of a book that moved together go
     * as a set, as its read follows them (M9). Else it stays as it is. Never a place, finished, speed or write time.
     */
    fun settled(library: Library): BookState {
        fun songsOf(entry: BookEntry, by: Set<FindBy>) =
            entry.parts.mapIndexed { i, path -> library.resolver.find(SongClue(path, entry.partIds.getOrNull(i), sizeBytes = entry.partSizes.getOrNull(i)), by) }
        val noted = books.mapValues { (_, entry) ->
            val there = songsOf(entry, setOf(FindBy.PATH)).filterNotNull().takeIf { it.size == entry.parts.size && entry.partIds.isEmpty() && entry.partSizes.isEmpty() }
            there?.let { songs -> entry.copy(partIds = songs.map { it.ref.mediaStoreId }.takeIf { ids -> ids.any { it != null } }.orEmpty(), partSizes = songs.map { it.sizeBytes }) } ?: entry
        }
        // An entry and the book it goes to, its files there by its own list.
        data class Move(val entry: BookEntry, val id: String, val songs: List<Song?>)
        // A book's entries brought home as one, under the id of the one kept.
        data class Home(val ids: Set<String>, val was: String, val entry: BookEntry)
        val used = library.books.flatMapTo(HashSet()) { book -> listOf(book.id) + listOfNotNull(oldFolderBookId(book.id)) + book.parts.map { it.path } }
        // An entry another supersedes never holds a file back from it here, nor takes one renamed (M6); it follows its set (M10).
        val superseded = noted.values.flatMapTo(HashSet()) { it.supersedes }
        val orphans = noted.values.filter { entry -> entry.id !in used && entry.parts.none(used::contains) && entry.parts.all { SongResolver.volumeOf(it) in library.mounted } }
        // Read from the disk only for an entry about to move, on the volumes its [left] paths leave: a partial scan proves nothing, the disk does (Words, MOUNTED).
        fun gone(entry: BookEntry, left: Collection<String>) = left.mapTo(HashSet(), SongResolver::volumeOf).let { volumes -> entry.parts.none { SongResolver.volumeOf(it) in volumes && library.onDisk(it) } }
        // As in a read (M4): a file found by its path or id is no other's by name and size, and one two would take so is neither's.
        val now = if (orphans.isEmpty()) emptyMap() else noted.values.associateWith { entry ->
            val sure = songsOf(entry, setOf(FindBy.PATH, FindBy.ID_HINT))
            val taken = sure.toSet()
            val alike = songsOf(entry, setOf(FindBy.NAME_AND_SIZE)).zip(sure) { song, own -> song.takeIf { own == null && it !in taken } }
            val wanted = alike.groupingBy { it }.eachCount()
            sure.zip(alike) { own, song -> own ?: song.takeIf { wanted[it] == 1 } }
        }
        val claimed = now.filterKeys { it.id !in superseded }.flatMap { (entry, songs) -> songs.filterNotNull().map { it.path to entry } }.groupBy({ it.first }, { it.second })
        val moves = orphans.mapNotNull { entry ->
            val there = now.getValue(entry).filterNotNull()
            val names = entry.parts.map { it.substringAfterLast('/') }
            val book = when {
                there.isNotEmpty() -> there.map { library.bookOf(it.path) }.distinct().singleOrNull()?.takeIf { book -> there.map(Song::path).containsAll(book.parts.map(Song::path)) }
                entry.partIds.isEmpty() && entry.partSizes.isEmpty() && folderOf(entry.id) == null && entry.parts.map { it.substringBeforeLast('/') }.distinct().size == 1 && names.distinct() == names ->
                    library.books.singleOrNull { book ->
                        book.title.take(MAX_TITLE) == entry.title && book.author?.take(MAX_TITLE) == entry.author && book.parts.map(Song::fileName).sorted() == names.sorted()
                    }
                else -> null
            }
            // Nor to a book whose own entry is found by twins (M14), whatever its files' names and sizes.
            book?.takeIf { Reading(it, null).entry == null && it.parts.all { part -> claimed[part.path].orEmpty().all(entry::equals) } && readsOf(library).joins.twinned[it.id].orEmpty().all(entry.id::equals) }?.let { it to entry }
        }
        val alone = moves.groupBy({ it.first }, { it.second }).mapNotNull { (book, entries) ->
            val entry = entries.singleOrNull() ?: return@mapNotNull null
            Move(entry, book.id, now.getValue(entry).takeIf { found -> found.any { it != null } } ?: entry.parts.map { path -> book.parts.firstOrNull { it.fileName == path.substringAfterLast('/') } })
        }.filter { (entry, _, songs) -> gone(entry, entry.parts.filterIndexed { i, _ -> songs[i] != null }) }
        // Only into a book of the set's own files, each entry under its own folder there; carried paths stay as they are (M10).
        val sets = if (orphans.isEmpty()) emptyList() else library.books.flatMap { book ->
            reading(book, library).follows.takeIf { set ->
                set.keys.all { entry -> entry in orphans && entry.id !in readsOf(library).joins.named && alone.none { it.entry == entry } } && set.values.flatMapTo(HashSet()) { it.values }.size == book.parts.size && set.all { (entry, found) -> gone(entry, found.keys) }
            }.orEmpty().map { (entry, found) ->
                val (dir, album) = checkNotNull(folderOf(entry.id))
                Move(entry, folderBookId(rootOf(book) + dir.removePrefix(bookDirOf(entry)), album), entry.parts.map { path -> found[path]?.let(book.parts::get) })
            }
        }.filter { (entry, id) -> id == entry.id || id !in noted }
        // A book read by twins (M14) whose other files are gone from the disk: its latest entry, holding all the others' files, is its own.
        // Never with another that has a speed, a played time or Finished the latest has not: nothing of an entry is lost.
        val home = if (noted.values.all { library.paths.containsAll(it.parts) }) emptyList() else library.books.mapNotNull { book ->
            val reading = reading(book, library).takeIf { it.twins.isNotEmpty() } ?: return@mapNotNull null
            fun today(entry: BookEntry) = entry.parts.map { path -> reading.twins[path]?.let(book.parts::get)?.path ?: path }
            val entries = reading.ordered.filter { it === reading.merged || it.parts.any(reading.twins::containsKey) }
            val files = today(entries.first()).toSet()
            val left = entries.flatMap { it.parts }.filter(reading.twins::containsKey)
            // A file of theirs found nowhere may be one this scan did not list yet: then all stay.
            val whole = entries.all { entry -> entry.parts.all { it in entry.carried || it in library.paths || it in reading.twins } }
            fun covers(latest: BookEntry, other: BookEntry): Boolean {
                val speed = ((other.speed ?: Speed()) == Speed() || latest.speed != null) && (other.speedSetAt ?: Long.MIN_VALUE) <= (latest.speedSetAt ?: Long.MIN_VALUE)
                val played = (other.lastPlayedAt ?: Long.MIN_VALUE) <= (latest.lastPlayedAt ?: Long.MIN_VALUE)
                val marked = (other.markedAt ?: Long.MIN_VALUE) <= (latest.markedAt ?: Long.MIN_VALUE)
                return speed && played && marked && (!other.finished || latest.finished)
            }
            entries.takeIf { all ->
                whole && files.containsAll(book.parts.map { it.path }) && all.all { files.containsAll(today(it)) && covers(all.first(), it) && gone(it, left) } && left.all { SongResolver.volumeOf(it) in library.mounted } && (alone + sets).none { it.entry in all }
            }?.let { all ->
                val entry = all.first()
                val kept = today(entry).withIndex().distinctBy { it.value }
                val songs = kept.map { (_, path) -> book.parts.firstOrNull { it.path == path } }
                val chapters = all.firstOrNull { book.kind == BookKind.SINGLE && it.chapters != null && it.chaptersStamp == chaptersStamp(book.parts.single()) } ?: entry
                Home(all.mapTo(HashSet()) { it.id }, entry.id, entry.copy(
                    id = book.id,
                    parts = kept.map { it.value },
                    partIds = kept.mapIndexed { i, (at, _) -> songs[i]?.ref?.mediaStoreId ?: entry.partIds.getOrNull(at) },
                    partSizes = kept.mapIndexed { i, (at, _) -> songs[i]?.sizeBytes ?: entry.partSizes.getOrNull(at) },
                    partPath = entry.partPath?.let { path -> reading.twins[path]?.let(book.parts::get)?.path ?: path },
                    carried = entry.carried.mapTo(HashSet()) { path -> reading.twins[path]?.let(book.parts::get)?.path ?: path },
                    supersedes = all.flatMapTo(HashSet()) { it.supersedes } - all.mapTo(HashSet()) { it.id } - book.id,
                    chapters = chapters.chapters, chaptersStamp = chapters.chaptersStamp, chaptersLeftOut = chapters.chaptersLeftOut,
                ))
            }
        }
        // A file renamed in its folder is stored where it is, or a later move, which gives new ids, loses it (M14). Never one that sorts elsewhere among its entry's files now: deleted, heard ones would come after it. Never onto a path an entry stores, nor one two files would take (W15).
        val held = noted.values.flatMapTo(HashSet()) { it.parts }
        val busy = (alone + sets).mapTo(HashSet()) { it.entry.id } + home.flatMap { it.ids }
        val renamed = noted.values.filter { it.id !in busy && it.id !in superseded }.associateWith { entry ->
            entry.parts.mapIndexed { i, path ->
                library.resolver.find(SongClue(path, entry.partIds.getOrNull(i)), setOf(FindBy.ID_HINT))?.takeIf { song ->
                    path !in library.paths && path !in entry.carried && song.sizeBytes == entry.partSizes.getOrNull(i) && song.path !in held && song.path.substringBeforeLast('/') == path.substringBeforeLast('/') &&
                        library.bookOf(song.path)?.let { reading(it, library) }?.takeIf { entry in it.ordered }?.let { read ->
                            val at = read.today(path) ?: return@let false
                            entry.parts.withIndex().all { (k, other) -> k == i || (read.today(other)?.let { it != at && (it < at) == (k < i) } ?: !library.onDisk(other)) }
                        } == true && !library.onDisk(path)
                }
            }
        }.filterValues { songs -> songs.any { it != null } }
        val takers = renamed.values.flatten().groupingBy { it }.eachCount()
        val renames = renamed.map { (entry, all) ->
            val songs = all.map { song -> song.takeIf { takers[it] == 1 } }
            Move(entry, songs.singleOrNull()?.path?.takeIf { entry.id == entry.parts.single() && it !in noted } ?: entry.id, songs)
        }
        val moved = (alone + sets + renames).map { (entry, id, songs) ->
            val parts = songs.zip(entry.parts) { song, path -> song?.path ?: path }
            entry.id to entry.copy(
                id = id,
                parts = parts,
                partIds = songs.mapIndexed { i, song -> song?.ref?.mediaStoreId ?: entry.partIds.getOrNull(i) }.takeIf { ids -> ids.any { it != null } }.orEmpty(),
                partSizes = songs.mapIndexed { i, song -> song?.sizeBytes ?: entry.partSizes.getOrNull(i) }.takeIf { sizes -> sizes.any { it != null } }.orEmpty(),
                partPath = entry.partPath?.let { parts.getOrNull(entry.parts.indexOf(it)) ?: it },
                // Each stays on top of the stored 500 (W14) under its path here, or a book past them loses files when read back.
                carried = entry.carried.mapTo(HashSet()) { parts.getOrNull(entry.parts.indexOf(it)) ?: it },
            )
        }
        val named = marks.songs + marks.notSongs + marks.folders + marks.notFolders
        val files = if (named.all(marks.files::containsKey)) marks.files else marks.files + withFiles(library.all).marks.files.filterKeys { it !in marks.files }
        val settled = noted - moved.map { it.first }.toSet() - home.flatMapTo(HashSet()) { it.ids } + (moved.map { it.second } + home.map { it.entry }).map { it.id to it }
        // An entry's superseding follows the ids given here, or what it superseded counts again: an old place, a book unfinished.
        val ids = moved.associate { (id, entry) -> id to entry.id } + home.associate { (_, id, entry) -> id to entry.id }
        return BookState(settled.mapValues { (_, entry) -> if (entry.supersedes.any(ids::containsKey)) entry.copy(supersedes = entry.supersedes.mapTo(HashSet()) { ids[it] ?: it }) else entry }, marks.copy(files = files))
    }

    /**
     * Where [path], a file gone from [book], sits in its book order (Words): by the stored list of the piece that holds it,
     * else by name in its folder when that is one of the book's; null when neither. Rule BM and MK4 anchor on it.
     */
    fun sitsAt(book: Book, path: String, library: Library): Double? = with(reading(book, library)) {
        val entry = ordered.firstOrNull { path in it.parts } ?: BookEntry(book.id, "").takeIf { book.parts.any { it.path.substringBeforeLast('/') == path.substringBeforeLast('/') } }
        entry?.let { at(it, path) }
    }

    /** Where [book] stands ([readOf]). */
    fun placeOf(book: Book, library: Library): BookPlace = readOf(book, library).place

    /** [book]'s own speed ([readOf]); 1× for a book without one. */
    fun speedOf(book: Book, library: Library): Speed = readOf(book, library).speed

    /**
     * [book] at [place] [now], as [write] saw it: heard, kept as last played, and finished no more once past the start
     * (G12); else no play, the played time kept (W1).
     */
    fun withPlace(book: Book, place: BookPlace, now: Long, library: Library, write: PlaceWrite = PlaceWrite.HEARD): BookState {
        val index = place.partIndex.coerceIn(0, book.parts.lastIndex)
        val at = BookPlace(index, place.positionMs.coerceAtLeast(0))
        val start = index == 0 && at.positionMs < BOOK_START_MS
        return change(book, now, library) { entry, stamp ->
            when {
                // W1: nothing heard keeps the place, Finished and played time of a book read Finished (G11), and of one
                // Started over with nothing played since, unless the user's own seek moves it.
                write != PlaceWrite.HEARD && (entry.finished || write == PlaceWrite.UNHEARD && unplayedSinceMark(entry)) -> entry
                // G1 (e): the book's start after a Mark finished with nothing played since is no play either.
                start && entry.finished && unplayedSinceMark(entry) -> entry
                write != PlaceWrite.HEARD -> entry.copy(place = at, partPath = book.parts[index].path)
                else -> entry.copy(place = at, partPath = book.parts[index].path, lastPlayedAt = stamp, finished = entry.finished && at == BookPlace())
            }
        }
    }

    /** [book] played to its end [now]: finished, its place back at the start. */
    fun finished(book: Book, now: Long, library: Library): BookState =
        change(book, now, library) { entry, stamp -> entry.copy(place = BookPlace(), partPath = null, lastPlayedAt = stamp, finished = true) }

    /** "Start over" [now]: at the start, not finished. */
    fun startOver(book: Book, now: Long, library: Library): BookState = change(book, now, library) { entry, stamp -> entry.copy(place = BookPlace(), partPath = null, finished = false, markedAt = stamp) }

    /** "Mark finished" on the card [now]: finished, at the start. */
    fun markFinished(book: Book, now: Long, library: Library): BookState = change(book, now, library) { entry, stamp -> entry.copy(place = BookPlace(), partPath = null, finished = true, markedAt = stamp) }

    fun withSpeed(book: Book, speed: Speed, now: Long, library: Library): BookState = change(book, now, library) { entry, stamp -> entry.copy(speed = speed.normalised(), speedSetAt = stamp) }

    /** The chapters read from the single file at [path] while it is [stamp] ([chaptersStamp]), no act of the user, so no write time: those past [MAX_CHAPTERS] only counted, with the [leftOut] its reader never read; a count past [MAX_CHAPTERS_LEFT_OUT] none. */
    fun withChapters(book: Book, stamp: String, chapters: List<Chapter>, library: Library, leftOut: Int = 0): BookState {
        fun BookEntry.read() = copy(chapters = capped(chapters), chaptersStamp = stamp, chaptersLeftOut = (leftOut + (chapters.size - MAX_CHAPTERS).coerceAtLeast(0)).takeIf { it in 0..MAX_CHAPTERS_LEFT_OUT } ?: 0)
        // No act of the listener's: on the book's own entry, when a read takes them from it, it changes no path, mark or id that joins or places it (18961).
        // A write that does not keep them gives the reads back, for change to hand on.
        val kept = reads
        return books[book.id]?.let { copy(books = books + (book.id to it.read())).keeping(this) }?.takeIf { it.entryOf(book, library)?.chaptersStamp == stamp }
            ?: apply { reads = kept }.change(book, null, library) { entry, _ -> entry.read() }
    }

    /** "Mark as book" ([on]) or "Not a book" on the songs at [paths]: their own marks. */
    fun markSongs(paths: Collection<String>, on: Boolean): BookState = copy(
        marks = if (on) {
            marks.copy(songs = marks.songs + paths, notSongs = marks.notSongs - paths.toSet())
        } else {
            marks.copy(songs = marks.songs - paths.toSet(), notSongs = marks.notSongs + paths)
        },
    )

    /**
     * "Mark as book" ([on]) or "Not a book" on [folder] ([folderKey]): the folder's mark, and the marks of its own songs
     * ([ownPaths]) the other way dropped, so the folder's answer holds for each of them.
     */
    fun markFolder(folder: String, ownPaths: Collection<String>, on: Boolean): BookState {
        val own = ownPaths.toSet()
        return copy(
            marks = if (on) {
                marks.copy(folders = marks.folders + folder, notFolders = marks.notFolders - folder, notSongs = marks.notSongs - own)
            } else {
                marks.copy(folders = marks.folders - folder, notFolders = marks.notFolders + folder, songs = marks.songs - own)
            },
        )
    }

    /** "Not a book" on [book]: its file, or its folder for a folder book. */
    fun notABook(book: Book): BookState = when (book.kind) {
        BookKind.SINGLE -> markSongs(book.parts.map { it.path }, on = false)
        BookKind.FOLDER -> markFolder(book.folder, book.parts.map { it.path }, on = false)
    }

    /** The song menu's book row on [song]: "Not a book" on its [book] when it is a part of one, else "Mark as book". */
    fun toggled(song: Song, book: Book?): BookState = if (book != null) notABook(book) else markSongs(listOf(song.path), on = true)

    /** The folder menu's book row on [folder] and its own songs ([ownPaths]): "Not a book" when it [holdsBook], else "Mark as book". */
    fun toggledFolder(folder: String, ownPaths: Collection<String>, holdsBook: Boolean): BookState = markFolder(folder, ownPaths, on = !holdsBook)

    /**
     * The files of [songs] noted under the marks that name them (their own, or their folder's, [folderMarks]), so those
     * marks follow them when they move or are renamed ([followedMarks]); the notes of marks gone are dropped.
     */
    fun withFiles(songs: Collection<Song>): BookState {
        val named = marks.songs + marks.notSongs + marks.folders + marks.notFolders
        val noted = songs.flatMap { song -> (folderMarks(song) + song.path).filter(named::contains).map { it to SongClue(song.path, song.ref.mediaStoreId, sizeBytes = song.sizeBytes) } }
            .groupBy({ it.first }, { it.second }).mapValues { it.value.take(MAX_PARTS) }
        return copy(marks = marks.copy(files = (marks.files + noted).filterKeys(named::contains)))
    }

    /**
     * W1 (tools/books-merge-spec.md, "Writes"): [book] read as it is now ([readOf]) and [change]d, as one merged entry under
     * its id, written [now] (null: no act of the user, its write time kept). It lists the book's first [MAX_PARTS] files
     * and, carried at their place in book order, the paths of the entry it replaces and of its place that it does not hold
     * today, absent or filtered (X11). Gone: the
     * entries whose files it lists all, and claimed duplicates; the others of this book it supersedes. An entry under its
     * id that another book reads too is copied under that book's id first (W2, W7). Nothing changes for a book the library
     * holds none of the files of: it has no book to write (X4, S2).
     */
    private fun change(book: Book, now: Long?, library: Library, change: (BookEntry, Long?) -> BookEntry): BookState = if (book.parts.none { it.path in library.paths }) this else with(reading(book, library)) {
        // R11: a write's time never goes back past any stored time, so its stamps keep the order of its writes when the clock is set back,
        // also against a copy on another volume that is another book until its files are gone.
        val stamp = now?.let { time -> maxOf(time, (books.values.flatMap { listOfNotNull(latest(it), it.speedSetAt) }.maxOrNull() ?: Long.MIN_VALUE) + 1) }
        // A write that sets no place keeps the place piece's own, never a fallback nor a rule N stand-in (W5).
        val stored = placePiece?.takeIf { !read.finished && keptOf(it)?.let { kept -> read.kind != PlaceKind.DIRECT || today(kept) == null } == true }
        val (place, path) = when {
            stored != null -> BookPlace(read.place.partIndex, stored.place.positionMs) to keptOf(stored)
            read.kind == PlaceKind.END_SHOWN -> BookPlace() to null
            else -> read.place to read.partPath
        }
        val written = change(
            (entry ?: BookEntry(book.id, "")).copy(
                id = book.id, title = book.title.take(MAX_TITLE), author = book.author?.take(MAX_TITLE), place = place, partPath = path, writtenAt = stamp ?: entry?.writtenAt,
            ),
            stamp,
        )
        // A path read by its twin (M14) is kept as one absent is: only settle, off the main thread, asks the disk whether it is gone.
        fun here(path: String) = today(path)?.takeIf { path !in twins }
        // A path another book's merged entry holds is that book's, as one a book holds today (W2, E14): never carried here.
        val carried = (merged?.parts.orEmpty() + listOfNotNull(written.partPath)).filterTo(HashSet()) { path ->
            here(path) == null && library.bookOf(path) == null && books.values.none { it.writtenAt != null && path in it.parts && it !in ordered }
        }
        val clues = (
            // A write of the user's leaves rule N's stand-in free for the next read (W1, W5); a chapters write lists it, as they are its chapters.
            book.parts.take(MAX_PARTS).mapIndexedNotNull { i, song ->
                (SongClue(song.path, song.ref.mediaStoreId, sizeBytes = song.sizeBytes) to i.toDouble()).takeUnless { now != null && stored != null && read.kind == PlaceKind.DIRECT && i == read.place.partIndex && written.partPath == keptOf(stored) }
            } +
                listOfNotNull(merged, stored).flatMap { from ->
                    from.parts.mapIndexedNotNull { i, path -> (SongClue(path, from.partIds.getOrNull(i), sizeBytes = from.partSizes.getOrNull(i)) to at(from, path)).takeIf { path in carried } }
                }
            ).distinctBy { it.first.path }.sortedBy { it.second }.map { it.first }
        val parts = clues.map { checkNotNull(it.path) }
        val removed = ordered.filter { other ->
            other.id != book.id && other.parts.isNotEmpty() && (
                other.parts.all { (here(it) ?: MAX_PARTS) < MAX_PARTS } ||
                    // A claimed duplicate is 4.6.0's (D5); another book's merged entry whose other files are absent is kept (J42).
                    other.writtenAt == null && files(other).isEmpty() && other.parts.any { here(it) != null } && other.parts.all { here(it) != null || it !in listed }
                )
        }.mapTo(HashSet()) { it.id }
        val copies = if (merged == null) {
            emptyMap()
        } else {
            merged.parts.mapNotNull(library::bookOf).filter { it.id != book.id && it.id !in books }.associate { it.id to merged.copy(id = it.id, writtenAt = null, supersedes = emptySet()) }
        }
        val supersedes = merged?.supersedes.orEmpty() + stamp?.let { time -> pieces.filter { it.id != book.id && (latest(it) ?: time) <= time }.map { it.id } }.orEmpty() - removed - copies.keys
        val ids = clues.map { it.mediaStoreId }.takeIf { ids -> ids.any { it != null } }.orEmpty()
        val sizes = clues.map { it.sizeBytes }.takeIf { sizes -> sizes.any { it != null } }.orEmpty()
        val keptAt = written.place.copy(partIndex = parts.indexOf(written.partPath).takeIf { it >= 0 } ?: written.place.partIndex)
        // The chapters of a single file this id holds stay while that file is carried, as a read checks their stamp (principle 1).
        val chapters = merged?.takeIf { book.kind == BookKind.SINGLE && written.chapters == null && it.chapters != null && parts.any(carried::contains) }
            // As do a file's chapters still its own on an entry this write replaces or removes (default (b)).
            ?: ordered.firstOrNull { other ->
                written.chapters == null && (other === merged || other.id in removed) && book.parts.any { it.path in other.parts && other.chaptersStamp == chaptersStamp(it) }
            }
            ?: written
        copy(
            books = keepNewest(
                // A write under this id takes it out of every other entry's set, so no two supersede each other (W15).
                (books - removed).mapValues { (_, other) -> if (book.id in other.supersedes) other.copy(supersedes = other.supersedes - book.id) else other } + copies + (
                    book.id to written.copy(
                        parts = parts, partIds = ids, partSizes = sizes, place = keptAt, carried = carried, supersedes = supersedes,
                        chapters = chapters.chapters, chaptersStamp = chapters.chaptersStamp, chaptersLeftOut = chapters.chaptersLeftOut,
                    )
                ),
            ),
        ).keeping(this@BookState)
    }

    companion object {
        const val MAX_BOOKS: Int = 200
        const val MAX_CHAPTERS: Int = 2_000

        /** Chapters past [MAX_CHAPTERS] a book may say it leaves out: a count past this comes from a broken table, not a book. */
        const val MAX_CHAPTERS_LEFT_OUT: Int = 100_000

        const val MAX_PARTS: Int = 500
        const val MAX_TITLE: Int = 200

        /** The book's start: its first part's first second, where Play from a Finished book lands, so a pause there is no play. */
        const val BOOK_START_MS: Long = 1_000

        /** Each list of marks ("Mark as book" and "Not a book", on songs and on folders), as a backup is read. */
        const val MAX_MARKS: Int = 2_000

        /**
         * At most [MAX_BOOKS], those with the oldest activity ([latest], none first) going first. Beside them, not counted, every
         * entry a merged one supersedes (G1 (d), W12) and every one only marked finished, which no play would bring back: counted,
         * 200 of those left no room for the book being played (W16).
         */
        internal fun keepNewest(books: Map<String, BookEntry>): Map<String, BookEntry> {
            if (books.size <= MAX_BOOKS) return books
            val superseded = books.values.flatMapTo(HashSet()) { it.supersedes }
            val counted = books.values.filterNot { it.id in superseded || it.finished && it.lastPlayedAt == null }
            val gone = counted.sortedBy { latest(it) ?: Long.MIN_VALUE }.take((counted.size - MAX_BOOKS).coerceAtLeast(0))
            return books - gone.mapTo(HashSet()) { it.id }
        }

        /** An entry's latest activity: played, or a write of the user's. */
        private fun latest(entry: BookEntry): Long? = listOfNotNull(entry.lastPlayedAt, entry.writtenAt).maxOrNull()

        /** The listener's last act on an entry's place: a play, a Mark finished or a Start over (R12). */
        internal fun acted(entry: BookEntry): Long? = listOfNotNull(entry.lastPlayedAt, entry.markedAt).maxOrNull()

        /** Nothing played on [entry] since its latest mark (Mark finished or Start over). */
        internal fun unplayedSinceMark(entry: BookEntry): Boolean = (entry.lastPlayedAt ?: Long.MIN_VALUE) < (entry.markedAt ?: Long.MIN_VALUE)

        /** In time order ([chapterAt] searches them so), at most [MAX_CHAPTERS], each title at most [MAX_TITLE] long. */
        internal fun capped(chapters: List<Chapter>): List<Chapter> = chapters.sortedBy { it.startMs }.take(MAX_CHAPTERS).map { it.copy(title = it.title?.take(MAX_TITLE)) }
    }
}

/**
 * The stored form of [BookState]: a schema version, the books, and the marks. Read leniently, as `song-state.json` is:
 * unknown keys are ignored, and each book and each chapter is read on its own, so one this version cannot read is left
 * out and counted. Only text that is not a JSON object at all is not books.
 */
object BooksJson {
    const val SCHEMA_VERSION: Int = 1

    private val json = Json { ignoreUnknownKeys = true }

    fun encode(state: BookState): String = json.encodeToString(
        JsonObject.serializer(),
        JsonObject(
            mapOf(
                SCHEMA_VERSION_KEY to JsonPrimitive(SCHEMA_VERSION),
                BOOKS_KEY to JsonArray(state.books.values.map(::entry)),
                MARKS_KEY to JsonObject(
                    buildMap {
                        put(SONGS_KEY, strings(state.marks.songs))
                        put(FOLDERS_KEY, strings(state.marks.folders))
                        put(NOT_SONGS_KEY, strings(state.marks.notSongs))
                        put(NOT_FOLDERS_KEY, strings(state.marks.notFolders))
                        if (state.marks.files.isNotEmpty()) put(FILES_KEY, JsonObject(state.marks.files.mapValues { (_, files) -> JsonArray(files.map(::file)) }))
                    },
                ),
            ),
        ),
    )

    /**
     * The state in [text]; null when it is not a JSON object, or is from a newer schema ([fromNewer]). [onDropped] hears
     * how many entries were left out; each list of marks is capped at [BookState.MAX_MARKS].
     */
    fun decode(text: String, onDropped: (Int) -> Unit = {}): BookState? {
        val root = root(text) ?: return null
        if (newer(root)) return null
        var dropped = 0
        val books = linkedMapOf<String, BookEntry>()
        (root[BOOKS_KEY] as? JsonArray).orEmpty().forEach { element ->
            val entry = entry(element) { dropped++ }
            if (entry == null || entry.id in books) dropped++ else books[entry.id] = entry
        }
        val marks = root[MARKS_KEY] as? JsonObject
        fun set(key: String): Set<String> {
            val read = (marks?.get(key) as? JsonArray).orEmpty().mapNotNullTo(LinkedHashSet()) { it.text()?.takeIf(String::isNotEmpty) ?: null.also { dropped++ } }
            dropped += (read.size - BookState.MAX_MARKS).coerceAtLeast(0)
            return read.take(BookState.MAX_MARKS).toCollection(LinkedHashSet())
        }
        val files = (marks?.get(FILES_KEY) as? JsonObject).orEmpty().entries.take(BookState.MAX_MARKS)
            .associate { (mark, noted) -> mark to (noted as? JsonArray).orEmpty().mapNotNull(::file).take(BookState.MAX_PARTS) }
        val state = BookState(BookState.keepNewest(books), BookMarks(set(SONGS_KEY), set(FOLDERS_KEY), set(NOT_SONGS_KEY), set(NOT_FOLDERS_KEY), files))
        if (dropped > 0) onDropped(dropped)
        return state
    }

    /** Whether [text] holds books of a schema newer than this KJB reads: a newer KJB's, never read or written over. */
    fun fromNewer(text: String): Boolean = root(text)?.let(::newer) == true

    private fun root(text: String): JsonObject? = try {
        json.parseToJsonElement(text) as? JsonObject
    } catch (_: SerializationException) {
        null
    }

    private fun newer(root: JsonObject): Boolean = (root[SCHEMA_VERSION_KEY]?.number()?.intOrNull ?: SCHEMA_VERSION) > SCHEMA_VERSION

    /** One book in its stored form: as backup/ writes it too. */
    fun entry(entry: BookEntry): JsonObject = JsonObject(
        buildMap {
            put(ID_KEY, JsonPrimitive(entry.id))
            put(TITLE_KEY, JsonPrimitive(entry.title))
            entry.author?.let { put(AUTHOR_KEY, JsonPrimitive(it)) }
            put(PARTS_KEY, strings(entry.parts))
            if (entry.partIds.isNotEmpty()) put(PART_IDS_KEY, JsonArray(entry.partIds.map { JsonPrimitive(it) }))
            if (entry.partSizes.isNotEmpty()) put(PART_SIZES_KEY, JsonArray(entry.partSizes.map { JsonPrimitive(it) }))
            put(PART_INDEX_KEY, JsonPrimitive(entry.place.partIndex))
            put(POSITION_KEY, JsonPrimitive(entry.place.positionMs))
            entry.partPath?.let { put(PART_PATH_KEY, JsonPrimitive(it)) }
            entry.speed?.let { put(SPEED_KEY, JsonObject(mapOf(SPEED_KEY to JsonPrimitive(it.speed), KEEP_PITCH_KEY to JsonPrimitive(it.keepPitch), SEMITONES_KEY to JsonPrimitive(it.semitones)))) }
            entry.lastPlayedAt?.let { put(LAST_PLAYED_KEY, JsonPrimitive(it)) }
            put(FINISHED_KEY, JsonPrimitive(entry.finished))
            entry.chapters?.let { chapters -> put(CHAPTERS_KEY, JsonArray(chapters.map(::chapter))) }
            entry.chaptersStamp?.let { put(CHAPTERS_STAMP_KEY, JsonPrimitive(it)) }
            entry.writtenAt?.let { put(WRITTEN_AT_KEY, JsonPrimitive(it)) }
            entry.speedSetAt?.let { put(SPEED_SET_AT_KEY, JsonPrimitive(it)) }
            entry.markedAt?.let { put(MARKED_AT_KEY, JsonPrimitive(it)) }
            if (entry.carried.isNotEmpty()) put(CARRIED_KEY, strings(entry.carried))
            if (entry.supersedes.isNotEmpty()) put(SUPERSEDES_KEY, strings(entry.supersedes))
            entry.chaptersLeftOut.takeIf { it > 0 }?.let { put(CHAPTERS_LEFT_OUT_KEY, JsonPrimitive(it)) }
        },
    )

    /** One stored book, read leniently; null without an id and a title. [onDropped] hears each chapter left out. */
    fun entry(element: JsonElement, onDropped: () -> Unit = {}): BookEntry? {
        val stored = element as? JsonObject ?: return null
        val id = stored[ID_KEY]?.text()?.takeIf(String::isNotEmpty) ?: return null
        val title = stored[TITLE_KEY]?.text() ?: return null
        val chapters = (stored[CHAPTERS_KEY] as? JsonArray)?.mapNotNull { chapter(it) ?: null.also { onDropped() } }
        fun texts(key: String) = (stored[key] as? JsonArray).orEmpty().mapNotNull { it.text()?.takeIf(String::isNotEmpty) }
        val carried = texts(CARRIED_KEY).toSet()
        val all = texts(PARTS_KEY)
        // Carried paths ride on top of the first MAX_PARTS (W14).
        val own = all.indices.filter { all[it] !in carried }.take(BookState.MAX_PARTS).toSet()
        val kept = all.indices.filter { it in own || all[it] in carried }
        val parts = kept.map(all::get)
        // One id or size per part, or none: a list that does not line up with the parts names no part.
        val ids = (stored[PART_IDS_KEY] as? JsonArray).orEmpty().map { it.number()?.longOrNull }.takeIf { it.size == all.size }?.let { ids -> kept.map(ids::get) }.orEmpty()
        val sizes = (stored[PART_SIZES_KEY] as? JsonArray).orEmpty().map { it.number()?.longOrNull }.takeIf { it.size == all.size }?.let { sizes -> kept.map(sizes::get) }.orEmpty()
        return BookEntry(
            id = id,
            title = title.take(BookState.MAX_TITLE),
            author = stored[AUTHOR_KEY]?.text()?.take(BookState.MAX_TITLE),
            parts = parts,
            place = BookPlace(stored[PART_INDEX_KEY]?.number()?.intOrNull?.coerceAtLeast(0) ?: 0, stored[POSITION_KEY]?.number()?.longOrNull?.coerceAtLeast(0) ?: 0),
            partPath = stored[PART_PATH_KEY]?.text()?.takeIf(String::isNotEmpty),
            speed = (stored[SPEED_KEY] as? JsonObject)?.let(::speed),
            lastPlayedAt = stored[LAST_PLAYED_KEY]?.number()?.longOrNull?.takeIf { it > 0 },
            finished = stored[FINISHED_KEY]?.number()?.booleanOrNull ?: false,
            chapters = chapters?.let(BookState::capped),
            chaptersStamp = stored[CHAPTERS_STAMP_KEY]?.text(),
            partIds = ids,
            partSizes = sizes,
            writtenAt = stored[WRITTEN_AT_KEY]?.number()?.longOrNull,
            carried = carried,
            supersedes = texts(SUPERSEDES_KEY).toSet(),
            chaptersLeftOut = stored[CHAPTERS_LEFT_OUT_KEY]?.number()?.intOrNull?.coerceAtLeast(0) ?: 0,
            speedSetAt = stored[SPEED_SET_AT_KEY]?.number()?.longOrNull,
            markedAt = stored[MARKED_AT_KEY]?.number()?.longOrNull,
        )
    }

    private fun file(clue: SongClue): JsonObject = JsonObject(
        buildMap {
            put(PATH_KEY, JsonPrimitive(clue.path))
            clue.mediaStoreId?.let { put(ID_KEY, JsonPrimitive(it)) }
            clue.sizeBytes?.let { put(SIZE_KEY, JsonPrimitive(it)) }
        },
    )

    private fun file(element: JsonElement): SongClue? {
        val stored = element as? JsonObject ?: return null
        val path = stored[PATH_KEY]?.text()?.takeIf(String::isNotEmpty) ?: return null
        return SongClue(path, stored[ID_KEY]?.number()?.longOrNull, sizeBytes = stored[SIZE_KEY]?.number()?.longOrNull)
    }

    private fun chapter(chapter: Chapter): JsonObject = JsonObject(
        buildMap {
            put(START_KEY, JsonPrimitive(chapter.startMs))
            put(END_KEY, JsonPrimitive(chapter.endMs))
            chapter.title?.let { put(TITLE_KEY, JsonPrimitive(it)) }
        },
    )

    private fun chapter(element: JsonElement): Chapter? {
        val stored = element as? JsonObject ?: return null
        val start = stored[START_KEY]?.number()?.longOrNull?.takeIf { it >= 0 } ?: return null
        val end = stored[END_KEY]?.number()?.longOrNull?.takeIf { it >= start } ?: return null
        return Chapter(start, end, stored[TITLE_KEY]?.text())
    }

    /** A speed, each field its default when it cannot be used. */
    private fun speed(stored: JsonObject): Speed {
        val d = Speed()
        return Speed(
            speed = stored[SPEED_KEY]?.number()?.floatOrNull?.takeIf { it.isFinite() } ?: d.speed,
            keepPitch = stored[KEEP_PITCH_KEY]?.number()?.booleanOrNull ?: d.keepPitch,
            semitones = stored[SEMITONES_KEY]?.number()?.intOrNull ?: d.semitones,
        ).normalised()
    }

    private fun strings(values: Collection<String>): JsonArray = JsonArray(values.map(::JsonPrimitive))

    private fun JsonElement.text(): String? = (this as? JsonPrimitive)?.takeIf { it.isString }?.content

    /** A primitive that is not a string: a number or a boolean as written. */
    private fun JsonElement.number(): JsonPrimitive? = (this as? JsonPrimitive)?.takeUnless { it.isString }

    private fun JsonArray?.orEmpty(): List<JsonElement> = this ?: emptyList()

    private const val SCHEMA_VERSION_KEY: String = "schemaVersion"
    private const val BOOKS_KEY: String = "books"
    private const val MARKS_KEY: String = "marks"
    private const val SONGS_KEY: String = "songs"
    private const val FOLDERS_KEY: String = "folders"
    private const val NOT_SONGS_KEY: String = "notSongs"
    private const val NOT_FOLDERS_KEY: String = "notFolders"
    private const val FILES_KEY: String = "files"
    private const val PATH_KEY: String = "path"
    private const val SIZE_KEY: String = "size"
    private const val PART_IDS_KEY: String = "partIds"
    private const val PART_SIZES_KEY: String = "partSizes"
    private const val ID_KEY: String = "id"
    private const val TITLE_KEY: String = "title"
    private const val AUTHOR_KEY: String = "author"
    private const val PARTS_KEY: String = "parts"
    private const val PART_INDEX_KEY: String = "partIndex"
    private const val POSITION_KEY: String = "positionMs"
    private const val PART_PATH_KEY: String = "partPath"
    private const val SPEED_KEY: String = "speed"
    private const val KEEP_PITCH_KEY: String = "keepPitch"
    private const val SEMITONES_KEY: String = "semitones"
    private const val LAST_PLAYED_KEY: String = "lastPlayedAt"
    private const val FINISHED_KEY: String = "finished"
    private const val CHAPTERS_KEY: String = "chapters"
    private const val CHAPTERS_STAMP_KEY: String = "chaptersStamp"
    private const val WRITTEN_AT_KEY: String = "writtenAt"
    private const val CARRIED_KEY: String = "carried"
    private const val SUPERSEDES_KEY: String = "supersedes"
    private const val CHAPTERS_LEFT_OUT_KEY: String = "chaptersLeftOut"
    private const val SPEED_SET_AT_KEY: String = "speedSetAt"
    private const val MARKED_AT_KEY: String = "markedAt"
    private const val START_KEY: String = "startMs"
    private const val END_KEY: String = "endMs"
}

/** Where the books are kept: `books.json` in the app ([BookFiles]), memory in tests. */
interface BookStorage {
    suspend fun load(): BookState

    /** False when it was not written. */
    suspend fun save(state: BookState): Boolean
}

/**
 * [BookStorage] on its DataStore, written on change. A read that fails (the disk, or books from a newer KJB) throws, so
 * [BookStore] keeps nothing it read and writes nothing over the file; a file that is not books at all is kept aside
 * first and starts over ([BookStateSerializer]).
 */
class BookFiles internal constructor(
    private val store: DataStore<BookState>,
    private val io: CoroutineDispatcher,
    private val log: (String) -> Unit,
) : BookStorage {
    override suspend fun load(): BookState = withContext(io) { store.data.first() }

    override suspend fun save(state: BookState): Boolean =
        writeWithRetries(onFailure = { log("books not written: ${it.javaClass.simpleName}") }) { store.updateData { state } }
}

internal class BookStateSerializer(private val backupDir: File, private val clock: () -> Long, private val log: (String) -> Unit) : Serializer<BookState> {
    override val defaultValue: BookState = BookState()

    override suspend fun readFrom(input: InputStream): BookState {
        val bytes = input.readBytes()
        val text = bytes.decodeToString()
        // Not corrupt: left as it is for the newer KJB, never started over (an IOException, not a CorruptionException).
        if (BooksJson.fromNewer(text)) throw IOException("books from a newer schema")
        return BooksJson.decode(text) { log("books: $it entries this version cannot read left out") }
            ?: throw CorruptionException("Unreadable books, kept as ${keep(bytes)}")
    }

    override suspend fun writeTo(t: BookState, output: OutputStream) {
        output.write(BooksJson.encode(t).encodeToByteArray())
    }

    /** The newest unreadable file only, kept in [backupDir] before the store starts over. */
    private fun keep(bytes: ByteArray): String {
        StartedOver(backupDir, NOTE).mark()
        val copies = backupDir.listFiles().orEmpty().filter { it.name.startsWith(BACKUP_PREFIX) && it.name.endsWith(BACKUP_SUFFIX) }
        copies.firstOrNull { it.length() == bytes.size.toLong() && it.readBytes().contentEquals(bytes) }?.let { return it.name }
        val copy = File(backupDir, "$BACKUP_PREFIX${clock()}$BACKUP_SUFFIX")
        Files.write(copy.toPath(), bytes, StandardOpenOption.CREATE_NEW, StandardOpenOption.WRITE, StandardOpenOption.SYNC)
        log("books unreadable: kept as ${copy.name} (${bytes.size} bytes), starting over")
        copies.forEach { old ->
            try {
                Files.deleteIfExists(old.toPath())
            } catch (e: IOException) {
                log("books: old copy ${old.name} not removed: ${e.javaClass.simpleName}")
            }
        }
        return copy.name
    }

    companion object {
        /** Its [StartedOver] note's name. */
        const val NOTE: String = "books"
        private const val BACKUP_PREFIX: String = "books-corrupt-"
        private const val BACKUP_SUFFIX: String = ".json"
    }
}

/** The books' DataStore at [file]: one per file and process. */
internal fun booksStore(file: File, backupDir: File, scope: CoroutineScope, clock: () -> Long, log: (String) -> Unit): DataStore<BookState> =
    DataStoreFactory.create(
        serializer = BookStateSerializer(backupDir, clock, log),
        corruptionHandler = ReplaceFileCorruptionHandler { BookState() },
        scope = scope,
        produceFile = { file },
    )

/**
 * The books of the whole app, one per process ([BooksGraph.store]): the [state] kept in `books.json`, read once
 * ([ready]); every change is stored. The screens and the player's service change it. Main thread.
 */
class BookStore(private val storage: BookStorage, private val scope: CoroutineScope, private val log: (String) -> Unit = {}) {
    private val _state = MutableStateFlow(BookState())
    val state: StateFlow<BookState> = _state.asStateFlow()

    private val _ready = MutableStateFlow(false)
    val ready: StateFlow<Boolean> = _ready.asStateFlow()

    /**
     * Whether `books.json` was read: false when it could not be, and then nothing is written over it, so a backup leaves
     * the books out and a restore of them fails.
     */
    var readable: Boolean = false
        private set

    /** The user's marks, from the moment `books.json` is read: the library groups by them ([app.lyrify.library.LibraryRepository]). */
    val marks: Flow<BookMarks> = combine(_ready, _state) { ready, state -> state.marks.takeIf { ready } }.filterNotNull().distinctUntilChanged()

    /** One write at a time, each of the state as it is then: an older one never lands after a newer one. */
    private val writing = Mutex()

    init {
        scope.launch {
            val read = try {
                storage.load()
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                // Read as no books, so the library still loads; the file is left as it is, nothing written over it.
                log("books not read: ${e.javaClass.simpleName}")
                null
            }
            read?.let { _state.value = it }
            readable = read != null
            // Listening before the changes that waited for the read come in.
            if (read != null) launch(start = CoroutineStart.UNDISPATCHED) { _state.drop(1).collect { writing.withLock { storage.save(_state.value) } } }
            _ready.value = true
        }
    }

    /**
     * The state written now, not after the change as usual: a restore waits for it, and only once it is in the file does
     * the store's started-over note go (backup/). False when it was not written.
     */
    suspend fun writeNow(): Boolean = writing.withLock { storage.save(_state.value) }

    /**
     * [change] for a restore, worked out on [work] (off the main thread: a merge walks every book) from the state as it is,
     * and put in unless the state changed meanwhile, when it is worked out again; after [tries] such changes, here.
     * Written at once ([writeNow]), unless it changes nothing. False when `books.json` could not be read (nothing is
     * written over it), or when it was not written: then it is taken back, so a later write never stores what the restore
     * reported not restored.
     */
    suspend fun changeNow(tries: Int, work: CoroutineDispatcher = Dispatchers.Default, change: (BookState) -> BookState): Boolean {
        _ready.first { it }
        if (!readable) return false
        var attempt = 0
        while (true) {
            val before = _state.value
            val after = if (++attempt > tries) change(before) else withContext(work) { change(before) }
            if (_state.value !== before) continue
            if (after == before) return true
            _state.value = after
            if (writeNow()) return true
            if (_state.value === after) _state.value = before
            return false
        }
    }

    /**
     * At each read of [library] ([LibraryState.Ready]), the state settled in it ([BookState.settled]), worked out on [work]
     * as a restore is ([changeNow]): it walks every book, and reads each in the state put in ([BookState.readAll]).
     */
    fun settle(library: Flow<LibraryState>, work: CoroutineDispatcher = Dispatchers.Default) {
        scope.launch { library.collect { state -> (state as? LibraryState.Ready)?.let { ready -> changeNow(SETTLE_TRIES, work) { was -> was.settled(ready.library).let { if (it == was) was else it }.readAll(ready.library) } } } }
    }

    /** [change] applied to the state; before it is read, once it is. */
    fun change(change: (BookState) -> BookState) {
        if (_ready.value) {
            _state.value = change(_state.value)
        } else {
            scope.launch {
                _ready.first { it }
                _state.value = change(_state.value)
            }
        }
    }

    private companion object {
        const val SETTLE_TRIES: Int = 3
    }
}

/** The books' objects, built by hand, one of each per process. */
object BooksGraph {
    private var store: BookStore? = null
    private var chapters: BookChapters? = null

    /** `books.json` in app-private `files/datastore/`, a copy of an unreadable one in `files`. */
    @Synchronized
    fun store(context: Context): BookStore = store ?: run {
        val app = context.applicationContext
        val log: (String) -> Unit = { Log.w(LOG_TAG, it) }
        val files = booksStore(app.dataStoreFile("books.json"), app.filesDir, CoroutineScope(Dispatchers.IO + SupervisorJob()), System::currentTimeMillis, log)
        BookStore(BookFiles(files, Dispatchers.IO, log), CoroutineScope(SupervisorJob() + Dispatchers.Main.immediate + logFailures), log)
    }.also { store = it }

    /** The single files' chapters, read by Media3 and kept in `books.json`. */
    @Synchronized
    fun chapters(context: Context): BookChapters = chapters ?: run {
        val app = context.applicationContext
        val log: (String) -> Unit = { Log.w(LOG_TAG, it) }
        BookChapters(store(app), Media3Chapters(app, log), CoroutineScope(SupervisorJob() + Dispatchers.Main.immediate + logFailures), log)
    }.also { chapters = it }
}
