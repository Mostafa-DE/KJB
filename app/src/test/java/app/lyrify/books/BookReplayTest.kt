package app.lyrify.books

import app.lyrify.backup.BackupFixtures
import app.lyrify.backup.BackupSnapshot
import app.lyrify.backup.MemoryStores
import app.lyrify.backup.RestorePlan
import app.lyrify.backup.Section
import app.lyrify.backup.SongMatcher
import app.lyrify.library.Library
import app.lyrify.library.LibraryState
import app.lyrify.library.Song
import app.lyrify.library.SongRef
import app.lyrify.library.VOLUME
import app.lyrify.library.song
import app.lyrify.player.SongState
import app.lyrify.player.Speed
import app.lyrify.player.followLibrary
import app.lyrify.player.marksOf
import app.lyrify.settings.LibrarySettings
import app.lyrify.settings.Settings
import kotlinx.coroutines.runBlocking
import org.junit.Assert.fail
import org.junit.Test
import java.util.Random
import java.util.TreeMap
import java.util.TreeSet

/**
 * Seeded random sequences of what a listener and their phone do to books (play, seek, a pause at the start, speed, Mark finished, Start over,
 * Folders to skip, an SD card out, a partial or empty scan, files moved, renamed and deleted, a restore onto a new phone,
 * bookmarks, a single file's chapters), each step through the real entry points (BookState's reads and writes, settle,
 * BooksJson, the backup's restore, SongState's bookmarks), with the merge spec's invariants (tools/books-merge-spec.md)
 * checked after every step against a small model built from the user's acts only. A failure prints its seed and the
 * shortest op list that still fails the same way. KJB_BOOKS_REPLAY=n (or -Dbooks.replay=n in the test JVM) runs n
 * sequences, KJB_BOOKS_REPLAY_SEED=s starts at seed s, KJB_BOOKS_REPLAY_TRACE=1 prints books.json's entries after each
 * step of a shrunk sequence. Made-up names only.
 */
class BookReplayTest : BookMergeRows() {
    @Test
    fun `random sequences of user acts and library changes keep every books invariant`() {
        val runs = (System.getProperty("books.replay") ?: System.getenv("KJB_BOOKS_REPLAY"))?.toIntOrNull() ?: RUNS
        val first = System.getenv("KJB_BOOKS_REPLAY_SEED")?.toLongOrNull() ?: 1L
        val found = LinkedHashMap<String, Long>()
        val seeds = HashMap<String, MutableList<Long>>()
        val limits = TreeMap<String, Int>()
        var afterLabel = 0 to 0
        val started = System.nanoTime()
        for (seed in first until first + runs) {
            val replay = Replay(seed)
            val failure = replay.run(null).failure
            replay.limits.forEach { limits.merge(it, 1, Int::plus) }
            afterLabel = afterLabel.first + replay.afterLabel.first to afterLabel.second + replay.afterLabel.second
            failure ?: continue
            seeds.getOrPut(failure.sig) { ArrayList() } += seed
            found.putIfAbsent(failure.sig, seed)
        }
        val ran = "$runs sequences of $STEPS steps from seed $first in ${(System.nanoTime() - started) / 1_000_000} ms, sequences with a move left out by a written limit: $limits, after the label '$ADDS': ${afterLabel.first} I1 checks, ${afterLabel.second} I4 restores"
        println("BookReplayTest: $ran")
        if (found.isEmpty()) return
        val report = found.entries.take(MAX_SHOWN).joinToString("\n\n") { (sig, seed) -> shrunk(seed, sig, seeds.getValue(sig), runs) }
        println(report)
        fail("$ran: ${found.size} kinds of failure\n\n$report")
    }

    /** [sig] as [seed] first failed it, its op list cut down (delta debugging) while it still fails the same way. */
    private fun shrunk(seed: Long, sig: String, all: List<Long>, runs: Int): String {
        val whole = Replay(seed).run(null)
        var ops = whole.ops
        fun fails(list: List<Op>) = Replay(seed).run(list).failure?.sig == sig
        var chunks = 2
        while (ops.size >= 2) {
            val size = (ops.size + chunks - 1) / chunks
            val cut = (0 until chunks).map { c -> ops.subList(0, (c * size).coerceAtMost(ops.size)) + ops.subList(((c + 1) * size).coerceAtMost(ops.size), ops.size) }
                .firstOrNull { it.size < ops.size && fails(it) }
            if (cut != null) {
                ops = Replay(seed).run(cut).ops
                chunks = (chunks - 1).coerceAtLeast(2)
            } else if (chunks >= ops.size) {
                break
            } else {
                chunks = (chunks * 2).coerceAtMost(ops.size)
            }
        }
        val last = Replay(seed).run(ops)
        return "$sig: seed $seed, ${whole.ops.size} steps shrunk to ${ops.size} (${all.size} of $runs sequences: seeds ${all.take(MAX_SEEDS).joinToString()})\n" +
            last.lines.joinToString("\n") { "  $it" } + "\n  => ${last.failure?.detail}"
    }

    /** One sequence: the phone, its books and the model of what the user did, built from [seed]. */
    private inner class Replay(private val seed: Long) {
        private val rnd = Random(seed)
        private val disks = LinkedHashMap<Int, Disk>()
        private var pulled = emptySet<String>()
        private var unlisted = emptySet<Int>()
        private var unlistedAtSettle = emptySet<Int>()
        private var empty = false
        private var skip = emptyList<String>()
        private var state = BookState()
        private var songs = SongState()
        private var clock = T0
        private var nextId = 1L
        private var nextUid = 0
        private var fresh = 0
        private lateinit var library: Library
        private var byPath: Map<String, Disk> = emptyMap()
        private val seen = LinkedHashMap<String, Book>()

        /** Each file's book as the phone first grouped it: the model's books, by index into [known]. */
        private val owner = HashMap<Int, Int>()

        /** A copied file's original (R14): the same audio to the model while both sit at one path below their roots (M14), so a place heard on either copy is heard on both. */
        private val twin = HashMap<Int, Int>()

        /** Files a write of the user's was made on, so an entry of theirs holds them (R16's copies). */
        private val touched = HashSet<Int>()
        private val known = ArrayList<Known>()
        private val marks = ArrayList<Marked>()
        private var anchors = HashMap<Any, Map<Int, Pair<String, Seen>?>>()
        private var pending: Failure? = null

        /** The written limits a move of this sequence was left out of the check by. */
        val limits = TreeSet<String>()

        /** I1 checks on a heard place, and I4 restores, run after a move was labeled [ADDS]: the label skips only the move's check. */
        var afterLabel = 0 to 0
        private val lines = ArrayList<String>()

        init {
            if (rnd.nextInt(20) == 0) from460() else repeat(1 + rnd.nextInt(3)) { shape(TITLES[((seed and 0xffff).toInt() + it) % TITLES.size], if (rnd.nextInt(4) == 0) CARD else VOLUME) }
            reread()
            library.books.forEach { book ->
                known += Known()
                book.parts.forEach { owner[uid(it)] = known.lastIndex }
            }
        }

        fun run(given: List<Op>?): Outcome {
            val ops = given ?: List(STEPS) { Op(kindOf(rnd), rnd.nextLong()) }
            check(null, true)?.let { return Outcome(emptyList(), it, lines) }
            ops.forEachIndexed { n, op ->
                val stored = state
                if (empty) {
                    empty = false
                    reread()
                }
                lines += "${n + 1}. ${apply(op.kind, Random(op.seed))}"
                if (TRACE) lines += state.books.map { (key, e) -> "     $key: ${e.parts.map(::short)} place ${e.place} ${e.partPath?.let(::short)} fin ${e.finished} ids ${e.partIds} carried ${e.carried} sup ${e.supersedes}" }
                clock += 60_000
                check(op.kind, state != stored)?.let { return Outcome(ops.take(n + 1), it, lines) }
            }
            return Outcome(ops, null, lines)
        }

        // The phone

        private fun add(root: String, rel: String, title: String, album: String?, track: Int?, disc: Int?, ms: Long, size: Long? = null): Song {
            val uid = nextUid++
            val base = song(rel, title = title, album = album, track = track, disc = disc, durationMs = ms, genre = "Audiobook", addedAt = T0).copy(sizeBytes = size ?: (1_000_000L + uid * 7_919L))
            return Disk(uid, root, rel, nextId++, base).also { disks[uid] = it }.song()
        }

        /** One book of a random shape in `Audiobooks/[title]` on [root], with 4.6.0's entries for it sometimes. */
        private fun shape(title: String, root: String) {
            val dir = "Audiobooks/$title"
            val old = rnd.nextInt(5) < 2
            when (rnd.nextInt(24)) {
                in 0..2 -> old460(old, listOf((1..3 + rnd.nextInt(5)).map { add(root, "$dir/%02d.mp3".format(it), "$title $it", title, null, null, 600_000) }))
                in 3..5 -> old460(old, listOf((1..2 + rnd.nextInt(2)).map { add(root, "$dir/%02d.mp3".format(it), "$title $it", title, null, null, 600_000) }))
                in 6..9 -> {
                    val tracked = rnd.nextBoolean()
                    // Sized by track, as rips of one length per track are: a name and size repeat across discs (M4).
                    old460(old, (1..2 + rnd.nextInt(3)).map { d -> (1..2 + rnd.nextInt(4)).map { k -> add(root, "$dir/CD$d/%02d.mp3".format(k), "$title $d-$k", title, k.takeIf { tracked }, d.takeIf { tracked }, 600_000, 1_000_000L + k * 7_919L) } })
                }
                // Track tags that do not follow the file names: the disc plays in track order (Words, Book order).
                in 10..12 -> old460(
                    old,
                    (1..1 + rnd.nextInt(3)).map { d ->
                        WORDS.shuffled(rnd).take(3 + rnd.nextInt(4)).mapIndexed { k, word -> add(root, "$dir/CD$d/$word.mp3", "$title $d-${k + 1}", title, k + 1, d, 600_000) }
                    },
                )
                13, 14 -> old460(old, listOf(listOf(add(root, "$dir/$title.m4b", title, title, null, null, 3_600_000))))
                15, 16 -> old460(old, (1..2 + rnd.nextInt(2)).map { k -> listOf(add(root, "$dir/$title Part $k.m4b", "$title Part $k", title, null, null, 3_600_000)) })
                // Two books in one folder, by their album tags.
                17, 18 -> listOf("A", "B").forEach { half ->
                    old460(old, listOf((1..2 + rnd.nextInt(3)).map { add(root, "$dir/${half.lowercase()}%02d.mp3".format(it), "$title $half$it", "$title $half", null, null, 600_000) }))
                }
                // Untagged files straight in Audiobooks, each a book today, under one 4.6.0 entry (Books460's "Audiobooks").
                20, 21 -> old460(true, listOf(listOf("", " Tales", " Notes").take(2 + rnd.nextInt(2)).map { add(root, "Audiobooks/$title$it.mp3", "$title$it", null, null, null, 3_600_000) }))
                22, 23 -> old460(old, listOf((1..2).map { add(root, "$dir/%02d.mp3".format(it), "$title $it", title, null, null, 600_000) }))
                else -> (1..505 + rnd.nextInt(20)).forEach { add(root, "$dir/%03d.mp3".format(it), "$title $it", title, null, null, 60_000) }
            }
        }

        /** 4.6.0's own entries ([piece]: no ids, sizes or write time), one per disc folder or file, when [old]. */
        private fun old460(old: Boolean, groups: List<List<Song>>) {
            if (!old) return
            groups.filter { rnd.nextInt(10) < 7 }.forEach { files ->
                val finished = rnd.nextInt(4) == 0
                val at = files[rnd.nextInt(files.size)].takeIf { !finished && rnd.nextBoolean() }
                val played = (T0 - 1 - rnd.nextInt(1_000_000)).takeIf { rnd.nextInt(5) != 0 }
                val speed = listOf(null, null, 1.25f, 1.5f)[rnd.nextInt(4)]
                val id = files.singleOrNull()?.path?.takeIf { it.endsWith(M4B) } ?: folderBookId(files[0].path.substringBeforeLast('/'), files[0].album)
                val (key, entry) = piece(files, at, at?.let { rnd.nextInt(600_000).toLong() } ?: 0L, played, finished, speed, id = id)
                state = state.copy(books = state.books + (key to entry.copy(partIds = emptyList(), partSizes = emptyList())))
            }
        }

        /** The phone of [Books460]: 4.6.0's own books.json over its library. */
        private fun from460() {
            Books460.library.forEach { s ->
                val uid = nextUid++
                disks[uid] = Disk(uid, VOLUME, s.path.removePrefix(VOLUME), s.ref.mediaStoreId ?: nextId++, s)
            }
            state = checkNotNull(BooksJson.decode(Books460.json))
        }

        private fun listed(): List<Disk> = if (empty) emptyList() else disks.values.filter { !it.deleted && it.root !in pulled && it.uid !in unlisted }

        private fun rebuild() {
            val listed = listed()
            byPath = listed.associateBy { it.path }
            // On the disk is not listed: a partial scan leaves files there; a pulled card is neither mounted nor readable (M11).
            val onDisk = disks.values.filter { !it.deleted && it.root !in pulled }.mapTo(HashSet()) { it.path }
            val volumes = (listOf(VOLUME, CARD, OTHER_CARD) - pulled).mapTo(HashSet()) { it.removeSuffix("/") }
            library = Library.of(listed.map { it.song() }, Settings(library = LibrarySettings(foldersToSkip = skip)), state.marks, volumes, onDisk::contains)
        }

        /** A library read, as the app does at each: the library built, the books settled in it, the bookmarks followed. */
        private fun reread() {
            rebuild()
            val settled = state.settled(library)
            val marked = settled.marks != state.marks
            // A settle that changed the entry ids (as taking an entry home does) while these files were unlisted (M14's limit, 74793).
            if (settled.books.keys != state.books.keys) unlistedAtSettle = unlistedAtSettle + unlisted
            state = settled
            if (marked) rebuild()
            songs = songs.followLibrary(LibraryState.Ready(library), state)
            library.books.forEach { seen[it.id] = it }
        }

        private fun uid(song: Song): Int = byPath.getValue(song.path).uid

        private fun canon(uid: Int): Int = twin[uid]?.takeIf { disks.getValue(it).rel == disks.getValue(uid).rel } ?: uid

        private fun filesOf(book: Book): Map<Int, String> = book.parts.associate { uid(it) to it.path }

        /** The model's book [i] as the library has it now: the one book holding its files, and only them; null when split or absent. */
        private fun bookOf(i: Int): Book? {
            val held = library.books.filter { book -> book.parts.any { owner[uid(it)] == i } }.singleOrNull() ?: return null
            return held.takeIf { book -> book.parts.all { owner[uid(it)] == i } }
        }

        private fun logicalOf(book: Book): Int? = book.parts.map { owner[uid(it)] }.distinct().singleOrNull()

        private fun short(path: String) = path.substringAfter("Audiobooks/").let { if (it == path) path.substringAfterLast('/') else it }

        private fun where(book: Book, place: BookPlace) = "${short(book.parts[place.partIndex].path)} at ${place.positionMs / 1000}s"

        private fun <T> List<T>.pick(r: Random): T? = if (isEmpty()) null else this[r.nextInt(size)]

        private fun anyBook(r: Random): Book? = library.books.pick(r)

        private fun bookFiles(): List<Disk> = listed().filter { it.uid in owner }

        private fun placeFile(r: Random): Disk? = known.mapNotNull { it.heard?.uid }.mapNotNull { disks[it] }.filter { !it.deleted && it.root !in pulled }.pick(r)

        /** The folder a file's book sits in: its own, or the one above its disc folder (relative to its volume). */
        private fun topOf(d: Disk): String = d.rel.substringBeforeLast('/').let { dir -> if (DISC_FOLDER.matches(dir.substringAfterLast('/'))) dir.substringBeforeLast('/') else dir }

        private fun taint(d: Disk, moved: Boolean = true) {
            val k = owner[d.uid]?.let(known::get) ?: return
            k.pristine = false
            // Whether settle follows a moved file depends on its id and the rest of its set (M2, M3, M9): unknown here.
            if (moved) {
                k.finished = null
                k.speed = null
            }
        }

        // The ops

        private fun apply(kind: Kind, r: Random): String = when (kind) {
            Kind.PLAY -> play(r)
            Kind.SEEK -> {
                val book = anyBook(r)
                if (book == null) {
                    "Seek: no book"
                } else {
                    val part = if (book.parts.size > 500 && r.nextBoolean()) 500 + r.nextInt(book.parts.size - 500) else r.nextInt(book.parts.size)
                    val place = BookPlace(part, 1_000L * r.nextInt((book.parts[part].durationMs / 1000).toInt().coerceAtLeast(1)))
                    state = state.withPlace(book, place, clock, library)
                    placed(book, place)
                    "Seek ${book.title} to ${where(book, place)}"
                }
            }
            Kind.SPEED -> anyBook(r)?.let { book ->
                val speed = Speed(listOf(0.75f, 1f, 1.25f, 1.5f, 2f)[r.nextInt(5)]).normalised()
                state = state.withSpeed(book, speed, clock, library)
                acted(book, finished = null, place = false)?.let { k ->
                    k.speed = speed
                    k.speedWith = filesOf(book)
                    k.speedId = book.id
                }
                "Speed ${book.title} ${speed.speed}x"
            } ?: "Speed: no book"
            Kind.FINISH -> anyBook(r)?.let { book ->
                state = state.markFinished(book, clock, library)
                acted(book, finished = true, place = true)?.let { k ->
                    k.marked = copied(book)
                    k.markedOn = byPath.getValue(book.parts[0].path).root
                    k.markStamp = state.books.values.mapNotNull { it.markedAt }.maxOrNull()
                    k.overCopy = null
                }
                "Mark finished ${book.title}"
            } ?: "Mark finished: no book"
            Kind.START_OVER -> anyBook(r)?.let { book ->
                state = state.startOver(book, clock, library)
                acted(book, finished = false, place = true)?.let { k ->
                    k.marked = copied(book)
                    k.markedOn = byPath.getValue(book.parts[0].path).root
                    k.markStamp = state.books.values.mapNotNull { it.markedAt }.maxOrNull()
                    k.reset = k.marked
                    k.overCopy = filesOf(book).keys.takeIf { k.marked }
                    k.spoke = disks.values.filter { d -> !d.deleted && owner[d.uid] == logicalOf(book) && d.uid !in unlisted && skip.none { d.rel.startsWith("$it/") } }.mapTo(HashSet()) { it.uid }
                }
                "Start over ${book.title}"
            } ?: "Start over: no book"
            // A pause before the book moves, or chapter 1 picked (BookDriver's keep(), seeked()): a place at 0:00, on a copy of a book marked on a copy when there is one (G1 (e)).
            Kind.AT_START -> (library.books.filter { book -> logicalOf(book)?.let { known[it].marked } == true }.pick(r) ?: anyBook(r))?.let { book ->
                state = state.withPlace(book, BookPlace(), clock, library)
                placed(book, BookPlace())
                "Pause ${book.title} at its start"
            } ?: "Pause at the start: no book"
            Kind.CHAPTERS -> library.books.filter { it.kind == BookKind.SINGLE }.pick(r)?.let { book ->
                val file = book.parts.single()
                // A file's chapters are the same at each read of the same stamp.
                val stamp = chaptersStamp(file)
                val count = 1 + Math.floorMod(stamp.hashCode(), 4)
                val chapters = (0 until count).map { Chapter(file.durationMs * it / count, file.durationMs * (it + 1) / count, "Chapter ${it + 1}") }
                val leftOut = Math.floorMod(stamp.hashCode() / 4, 3)
                val before = logicalOf(book)?.let { known[it].acted } == true
                state = state.withChapters(book, stamp, chapters, library, leftOut)
                acted(book, finished = null, place = false, act = false)?.let { k -> if (before) k.chapters = KeptChapters(book.id, file.path, uid(file), BookState.capped(chapters), leftOut) }
                "Chapters read for ${short(file.path)}: $count, $leftOut left out"
            } ?: "Chapters: no single file"
            Kind.BOOKMARK -> anyBook(r)?.let { book ->
                val part = book.parts[r.nextInt(book.parts.size)]
                val (now, mark) = songs.withBookmark(part.ref, 1_000L * r.nextInt((part.durationMs / 1000).toInt().coerceAtLeast(1)), "", clock) ?: return@let "Bookmark: full"
                songs = now
                marks += Marked(mark.id, uid(part), part.path, part.ref.mediaStoreId, part.disc, part.track)
                "Bookmark ${short(part.path)} at ${mark.positionMs / 1000}s"
            } ?: "Bookmark: no book"
            Kind.STALE -> stale(r)
            Kind.HIDE -> bookFiles().pick(r)?.let { d ->
                val folder = if (r.nextBoolean()) d.rel.substringBeforeLast('/') else topOf(d)
                skip = (skip + folder).distinct()
                reread()
                "Folders to skip + $folder"
            } ?: "Hide: no file"
            Kind.UNHIDE -> skip.pick(r)?.let { folder ->
                skip = skip - folder
                reread()
                "Folders to skip - $folder"
            } ?: "Unhide: nothing skipped"
            Kind.PULL -> if (disks.values.any { !it.deleted && it.root == CARD }) {
                pulled = setOf(CARD)
                reread()
                "SD card out"
            } else {
                "SD card out: none"
            }
            Kind.RETURN -> {
                pulled = emptySet()
                reread()
                "SD card back"
            }
            Kind.PARTIAL -> disks.values.filter { !it.deleted && it.root !in pulled }.map { it.root }.distinct().pick(r)?.let { root ->
                unlisted = disks.values.filter { !it.deleted && it.root == root && r.nextBoolean() }.mapTo(HashSet()) { it.uid }
                reread()
                "Partial scan of $root: ${unlisted.joinToString { short(disks.getValue(it).path) }} not listed"
            } ?: "Partial scan: nothing"
            Kind.RESCAN -> {
                unlisted = emptySet()
                reread()
                "Full scan"
            }
            Kind.EMPTY -> {
                empty = true
                reread()
                "Empty scan"
            }
            Kind.DELETE -> delete(r)
            Kind.RENAME -> rename(r)
            Kind.MOVE -> move(r)
            Kind.RESTORE -> restore(r)
            Kind.COPY -> copy(r)
            Kind.CLOCK -> {
                // The phone's clock set back (R11); each step moves it on again.
                clock -= 60_000L * (1 + r.nextInt(10))
                "Clock back to ${clock - T0}"
            }
        }

        /** Play from where Play starts ([playPlaceOf]) for a while, as BookDriver writes it: each part played to its end, then the place; past the last part, finished. */
        private fun play(r: Random): String {
            val book = anyBook(r) ?: return "Play: no book"
            val from = state.playPlaceOf(book, library) ?: return "Play ${book.title}: an end shown only, plays nothing (X7)"
            var part = from.partIndex
            var at = from.positionMs + 1_000L * (1 + r.nextInt(900))
            while (at >= book.parts[part].durationMs && part < book.parts.lastIndex) {
                at -= book.parts[part].durationMs
                part++
                state = state.withPlace(book, BookPlace(part, 0), clock, library)
            }
            if (at >= book.parts[part].durationMs) {
                state = state.finished(book, clock, library)
                acted(book, finished = true, place = true)?.let { k ->
                    k.ended = k.overCopy?.flatMapTo(HashSet()) { listOf(it, canon(it)) }
                    k.reset = false
                }
                return "Play ${book.title} from ${where(book, from)} to its end: finished"
            }
            val place = BookPlace(part, at)
            state = state.withPlace(book, place, clock, library)
            placed(book, place)
            return "Play ${book.title} from ${where(book, from)} to ${where(book, place)}"
        }

        /** A real place written on [book]: what the listener heard by it (I1), unfinished once past the start (V3). */
        private fun placed(book: Book, place: BookPlace) {
            val k = acted(book, finished = if (place == BookPlace()) null else false, place = false) ?: return
            k.reset = false
            k.heard = Heard(uid(book.parts[place.partIndex]), place.positionMs, book.parts.take(place.partIndex).mapTo(HashSet()) { canon(uid(it)) }, byPath.values.associate { it.uid to (it.path to it.id) })
        }

        /**
         * The model after a write to [book]: [finished] when the act sets it, unless a file of the book is in Folders to
         * skip then (X9: the write never supersedes that filtered entry, which keeps the book unfinished once it is a
         * piece again or absent, X1, X4); a known finished flag the write may have rewritten from a read over other files
         * than those it was set with is no longer known. A known speed stays: the one set last is read (R6, `speedSetAt`).
         */
        private fun acted(book: Book, finished: Boolean?, place: Boolean, act: Boolean = true): Known? {
            val i = logicalOf(book) ?: return null
            val k = known[i]
            val files = filesOf(book)
            touched += files.keys
            k.ended = null
            if (k.overCopy?.containsAll(files.keys) == false) k.overCopy = null
            if (finished != null) {
                k.finished = finished.takeIf { disks.values.none { d -> !d.deleted && owner[d.uid] == i && skip.any { d.rel.startsWith("$it/") } } }
                k.finishedWith = files
                k.finishedId = book.id
                k.marked = false
                k.finishedAll = files + byPath.values.filter { it.uid in touched && owner[it.uid] == i }.associate { it.uid to it.path }
            } else if (!(book.id == k.finishedId && k.finishedWith.entries.containsAll(files.entries))) {
                k.finished = null
            }
            if (place) k.heard = null
            // A write stores today's book order, and "passed" is read by that stored list (rule N, rule B): a file stays
            // heard only while it is before the kept file both as played and as stored, when the app still knows that file
            // (M2, or M4's move up out of its disc); the paths it stores are what the app knows next.
            k.heard?.let { heard ->
                val at = book.parts.indexOfFirst { canon(uid(it)) == canon(heard.uid) }
                val then = heard.files[heard.uid]?.first
                val movedUp = then != null && then.substringAfterLast('/') == book.parts.getOrNull(at)?.fileName && then.substringBeforeLast('/').substringBeforeLast('/') == book.parts[at].path.substringBeforeLast('/')
                if (at >= 0 && (movedUp || !unknown(heard, book.parts[at]))) k.heard = heard.copy(
                    before = heard.before intersect book.parts.take(at).mapTo(HashSet()) { canon(uid(it)) },
                    files = heard.files + book.parts.associate { uid(it) to (it.path to it.ref.mediaStoreId) },
                )
                // A kept file not here sits where its stored path sorts among today's (Words: "A gone file sits where its
                // stored path would sort"; W1 carries it there).
                val gone = disks.getValue(heard.uid)
                if (at < 0 && then != null && then.startsWith(gone.root)) {
                    val sorted = Library.of(book.parts + gone.copy(rel = then.removePrefix(gone.root)).song(), Settings(), state.marks).bookOf(then)?.parts
                    if (sorted != null && sorted.size == book.parts.size + 1) {
                        k.heard = heard.copy(before = heard.before intersect sorted.takeWhile { it.path != then }.mapTo(HashSet()) { canon(uid(it)) })
                    }
                }
            }
            if (act) k.acted = true
            return k
        }

        /** A write on a book seen before, none of whose files the library holds now (BookDriver's book of a second ago). */
        private fun stale(r: Random): String {
            val book = seen.values.filter { old -> old.parts.none { it.path in library.paths } }.pick(r) ?: return "Stale write: none"
            val after = when (r.nextInt(4)) {
                0 -> state.withSpeed(book, Speed(1.5f), clock, library)
                1 -> state.markFinished(book, clock, library)
                2 -> state.startOver(book, clock, library)
                else -> state.withPlace(book, BookPlace(book.parts.lastIndex, 5_000), clock, library)
            }
            if (after != state) pending = Failure("I5 a write on a book with no file here changed books.json (X4, S2)", "book ${book.title}")
            state = after
            return "A write on ${book.title}, none of its files here"
        }

        private fun delete(r: Random): String {
            val files = bookFiles()
            val gone: List<Disk> = when (r.nextInt(10)) {
                0, 1, 2, 3 -> listOfNotNull(placeFile(r))
                4 -> listOfNotNull(marks.mapNotNull { disks[it.uid] }.filter { !it.deleted }.pick(r))
                5 -> files.pick(r)?.let { d -> disks.values.filter { !it.deleted && it.dir == d.dir } }.orEmpty()
                6 -> library.books.filter { it.parts.size in 2..6 }.pick(r)?.let { book -> book.parts.drop(1).map { byPath.getValue(it.path) } }.orEmpty()
                else -> listOfNotNull(files.pick(r))
            }.ifEmpty { listOfNotNull(files.pick(r)) }
            if (gone.isEmpty()) return "Delete: nothing"
            gone.forEach {
                disks[it.uid] = it.copy(deleted = true)
                taint(it, moved = false)
            }
            reread()
            return "Delete ${gone.joinToString { short(it.path) }}"
        }

        private fun rename(r: Random): String {
            val d = (if (r.nextInt(5) < 2) placeFile(r) else null) ?: bookFiles().pick(r) ?: return "Rename: nothing"
            val name = d.rel.substringAfterLast('/')
            val ext = name.substringAfterLast('.')
            val renamed = if (r.nextBoolean()) "${name.substringBeforeLast('.')} r${fresh++}.$ext" else "%02d r%d.%s".format(r.nextInt(12), fresh++, ext)
            val same = r.nextInt(5) < 3
            disks[d.uid] = d.copy(rel = d.rel.substringBeforeLast('/') + "/" + renamed, id = if (same) d.id else nextId++)
            unlistedAtSettle = unlistedAtSettle - d.uid
            taint(d)
            reread()
            // Settle stores a file renamed in its folder with its id at its new path (M14), so a later move with its name is found (M2).
            val path = disks.getValue(d.uid).path
            if (same && state.books.values.any { path in it.parts }) known.forEach { k -> k.heard?.takeIf { it.files[d.uid] == d.path to d.id }?.let { k.heard = it.copy(files = it.files + (d.uid to (path to d.id))) } }
            return "Rename ${short(d.path)} to $renamed, ${if (same) "same" else "new"} id"
        }

        private fun move(r: Random): String {
            val d = (if (r.nextInt(5) < 2) placeFile(r) else null) ?: bookFiles().pick(r) ?: return "Move: nothing"
            val i = owner.getValue(d.uid)
            val mine = disks.values.filter { !it.deleted && owner[it.uid] == i && it.root == d.root }
            val top = topOf(d)
            var then: Seen? = null
            var full: Seen? = null
            var limit: String? = null
            val what = when (r.nextInt(3)) {
                0 -> {
                    val to = "$top m${fresh++}"
                    val same = r.nextInt(3) != 0
                    mine.filter { it.rel.startsWith("$top/") }.forEach { disks[it.uid] = it.copy(rel = to + it.rel.removePrefix(top), id = if (same) it.id else nextId++) }
                    // With a file of the set not found, M9 does not follow: the moved folder is a new book (M6, S2).
                    known[i].heard = null
                    "Move folder $top to $to, ${if (same) "same" else "new"} ids"
                }
                1 -> {
                    val dirs = (mine.map { it.rel.substringBeforeLast('/') } + top).distinct() - d.rel.substringBeforeLast('/')
                    val dir = dirs.pick(r) ?: return "Move: one folder"
                    val name = d.rel.substringAfterLast('/')
                    val rel = "$dir/$name".takeIf { rel -> disks.values.none { it.root == d.root && it.rel == rel } } ?: "$dir/${name.substringBeforeLast('.')} m${fresh++}.${name.substringAfterLast('.')}"
                    val same = r.nextInt(10) < 7
                    disks[d.uid] = d.copy(rel = rel, id = if (same) d.id else nextId++)
                    "Move ${short(d.path)} to ${short(d.root + rel)}, ${if (same) "same" else "new"} id"
                }
                else -> {
                    val root = if (d.root == CARD) VOLUME else CARD
                    if (mine.any { m -> disks.values.any { !it.deleted && it.root == root && it.rel == m.rel } }) return "Move folder $top to $root: a copy is there"
                    bookOf(i)?.takeIf { known[i].acted && whole(i, it) }?.let { book ->
                        // An entry with no size noted for its kept file, or for any file when it stores that one no more, may not follow it there (M7): the others' read moves at least.
                        val here = book.parts.mapTo(HashSet()) { SongMatcher.relativeToRoot(it.path) }
                        val sized = state.copy(
                            books = state.books.filterValues { entry ->
                                val path = entry.partPath ?: entry.parts.getOrNull(entry.place.partIndex)
                                entry.parts.none { SongMatcher.relativeToRoot(it) in here } || entry.parts.indices.any { k -> (entry.parts[k] == path || path !in entry.parts) && entry.partSizes.getOrNull(k) != null }
                            },
                        )
                        full = seenOf(book)
                        then = seenOf(book, sized).also { limit = limit(book, it, sized, root) }
                    }
                    mine.filter { it.rel.startsWith("$top/") }.forEach { disks[it.uid] = it.copy(root = root, id = nextId++) }
                    known[i].heard = null
                    "Move folder $top to $root"
                }
            }
            mine.forEach { taint(it) }
            reread()
            // M11, M14: the kept file is found by its path below the other volume's root, so nothing of the book's read is lost.
            val now = bookOf(i)?.takeIf { whole(i, it) }?.let(::seenOf)
            // A fallback read the move only adds to (further on, a speed or a played time it lacked) loses nothing (M14); then H1 and G1 as written.
            val order = bookOf(i)?.parts?.map(::uid).orEmpty()
            fun setAt(speed: Speed) = state.books.values.filter { it.speed == speed }.maxOfOrNull { it.speedSetAt ?: Long.MIN_VALUE }
            limit = limit ?: then?.let { t ->
                when {
                    now == null -> null
                    t.kind == PlaceKind.FALLBACK && t.finished == now.finished && (t.speed == now.speed || t.speed == Speed()) && (t.playedAt == null || t.playedAt == now.playedAt) &&
                        order.indexOf(t.uid) >= 0 && compareValues(order.indexOf(t.uid), order.indexOf(now.uid)).let { it < 0 || it == 0 && t.ms <= now.ms } -> ADDS
                    t.speed != now.speed && sameRead(t, now.copy(speed = t.speed)) && (setAt(now.speed) ?: Long.MIN_VALUE) > (setAt(t.speed) ?: Long.MIN_VALUE) -> "the speed set last on a copy the move joins (H1)"
                    t.finished && !now.finished && bookOf(i)?.let { b ->
                        b.parts.any { s -> state.books.values.any { e -> e.id != b.id && !e.finished && s.path in e.carried && e.parts.any { p -> b.parts.none { it.path == p } } } }
                    } == true -> "a 4.6.0 loose entry's place carried by another book's entry (G1)"
                    else -> null
                }
            }
            limit?.takeIf { now != null }?.let { limits += it }
            then?.takeIf { limit == null && now != null && !sameRead(it, now) && !sameRead(checkNotNull(full), now) }?.let { pending = Failure("M14 a book moved to another volume reads otherwise (M11, M14)", "was ${show(it)}, now ${show(checkNotNull(now))}") }
            return what
        }

        /** The phone's books backed up and restored onto a new phone holding the same files elsewhere, then one library read (I4). */
        private fun restore(r: Random): String {
            val before = known.indices.mapNotNull { i -> bookOf(i)?.takeIf { known[i].pristine && whole(i, it) }?.let { Triple(i, it.title, seenOf(it)) } }
            val bytes = BackupFixtures.zip(BackupSnapshot(books = state), library.all)
            // Copies on two volumes keep their volumes, as one volume cannot hold both at one path.
            val way = if (listed().groupBy { it.rel }.any { it.value.size > 1 }) 1 else r.nextInt(3)
            val root = if (way == 1) null else if (disks.values.any { !it.deleted && it.root == OTHER_CARD }) VOLUME else OTHER_CARD
            val folder = if (way == 0) "" else "Spoken/"
            val copied = listed().mapTo(HashSet()) { it.uid }
            disks.replaceAll { _, d -> if (d.uid in copied) d.copy(root = root ?: d.root, rel = folder + d.rel, id = nextId++) else d.copy(deleted = true) }
            skip = skip.map { folder + it }
            pulled = emptySet()
            unlisted = emptySet()
            unlistedAtSettle = emptySet()
            rebuild()
            val phone = MemoryStores()
            runBlocking { RestorePlan(BackupFixtures.contents(bytes), library.all).apply(setOf(Section.BOOKS), phone, newId = { "restored" }, now = clock) }
            state = phone.books
            songs = SongState()
            marks.clear()
            reread()
            if (ADDS in limits) afterLabel = afterLabel.first to afterLabel.second + 1
            before.forEach { (i, title, then) ->
                val now = bookOf(i)?.let(::seenOf)
                if (pending == null && !sameRead(then, now)) {
                    pending = Failure("I4 a restore onto a new phone (${listOf("another volume", "another folder", "another volume and folder")[way]}) reads otherwise (restore rows, M9)", "book $title: old phone ${show(then)}, new phone ${now?.let(::show) ?: "no book"}")
                }
            }
            known.forEach { k ->
                k.heard = null
                k.reset = false
                k.ended = null
                k.overCopy = null
                k.finished = null
                k.speed = null
                k.chapters = null
            }
            return "Restore onto a new phone: ${root ?: "same volume"}, ${folder.ifEmpty { "same folders" }}"
        }

        /**
         * A book's files copied to the other volume, all or all but one (R14: copies whose files overlap, M14, X4): one book
         * to the model, two to the phone while both are listed, so the user's acts on either are the book's.
         */
        private fun copy(r: Random): String {
            val book = anyBook(r)?.takeIf { it.parts.size <= 30 } ?: return "Copy: no book"
            val i = logicalOf(book) ?: return "Copy ${book.title}: not one book"
            val files = book.parts.map { byPath.getValue(it.path) }
            val root = if (files[0].root == CARD) VOLUME else CARD
            val taken = if (files.size > 1 && r.nextBoolean()) files - files[r.nextInt(files.size)] else files
            if (root in pulled || taken.any { d -> disks.values.any { !it.deleted && it.root == root && it.rel == d.rel } }) return "Copy ${book.title}: not there"
            taken.forEach { d ->
                val uid = nextUid++
                disks[uid] = d.copy(uid = uid, root = root, id = nextId++)
                owner[uid] = i
                twin[uid] = canon(d.uid)
            }
            reread()
            return "Copy ${book.title} to $root${if (taken.size < files.size) ", all but ${short((files - taken.toSet()).single().path)}" else ""}"
        }

        /** Whether a file of [book] has a copy on another volume at the same path below its root (R14, M14). */
        private fun copied(book: Book): Boolean = book.parts.map { byPath.getValue(it.path) }.any { d -> disks.values.any { c -> !c.deleted && c.uid != d.uid && owner[c.uid] == owner[d.uid] && c.rel == d.rel && c.root != d.root } }

        private fun whole(i: Int, book: Book): Boolean = disks.values.filter { !it.deleted && owner[it.uid] == i }.let { all -> all.all { it.path in byPath } && filesOf(book).keys == all.mapTo(HashSet()) { it.uid } }

        /**
         * The written limits on [book], read as [then] from the entries of [from], before it moves to volume [to]; null for none. The
         * kept file renamed with a new id: the place is read on rule N's stand-in, which no write stores (E3, W1), by no id noted.
         * The kept file found by its id in another folder, or where it sorts elsewhere among its entry's files: settle leaves its
         * old path stored, or it could go back to heard files (M14). A place past the stored 500 with a stored file gone, and an
         * entry with every stored file gone (M14's known limits). A copy made before its original was renamed: not its twin, a
         * book of its own while away (M14). An entry restored with its card out notes nothing, and is read once its files are at
         * its own paths again (the restore row). A book finished by a stand-in (rule N) for a file renamed with a new id reads
         * otherwise on another volume (G1's known limit).
         */
        private fun limit(book: Book, then: Seen, from: BookState, to: String): String? {
            val here = book.parts.mapTo(HashSet()) { SongMatcher.relativeToRoot(it.path) }
            val kept = from.books.values.filter { entry -> entry.parts.any { SongMatcher.relativeToRoot(it) in here } }.associateWith { it.partPath ?: it.parts.getOrNull(it.place.partIndex) }
            val file = disks.getValue(then.uid)
            fun elsewhere(entry: BookEntry): Boolean {
                val i = entry.partIds.indexOf(file.id)
                val at = entry.parts.indices.map { k -> book.parts.indexOfFirst { it.path == entry.parts[k] || it.ref.mediaStoreId == entry.partIds.getOrNull(k) } }
                return i >= 0 && (entry.parts[i].substringBeforeLast('/') != file.path.substringBeforeLast('/') || at.take(i).any { it > at[i] } || at.drop(i + 1).any { it in 0 until at[i] })
            }
            return when {
                then.kind == PlaceKind.DIRECT && kept.none { (entry, path) -> path != null && SongMatcher.relativeToRoot(path) == file.rel || file.id in entry.partIds } -> "the kept file renamed with a new id (E3)"
                then.kind == PlaceKind.DIRECT && kept.none { (_, path) -> path != null && SongMatcher.relativeToRoot(path) == file.rel } && kept.keys.any(::elsewhere) -> "the kept file moved or renamed out of its order (M14)"
                then.kind == PlaceKind.DIRECT && book.parts.indexOfFirst { uid(it) == then.uid } >= BookState.MAX_PARTS && kept.keys.any { entry -> entry.parts.any { it !in library.paths } } -> "a place past the stored 500, a stored file renamed or deleted (M14)"
                from.entryOf(book, library)?.let { entry -> entry.parts.filterNot { it in entry.carried }.none { p -> disks.values.any { !it.deleted && it.path == p } } } == true -> "every stored file deleted or renamed (M14)"
                book.parts.any { s -> twin[uid(s)]?.let { disks.getValue(it).rel != disks.getValue(uid(s)).rel } == true } -> "a copy made before its original was renamed (M14)"
                then.finished && book.parts.any { s -> from.books.values.none { e -> s.path in e.parts || s.ref.mediaStoreId in e.partIds } } -> "Finished by a stand-in, moved to another volume (G1)"
                state.books.values.any { entry -> entry.partSizes.isEmpty() && entry.parts.all { it.startsWith(to) } && (entry.id == to + book.id.removePrefix(file.root) || entry.parts.any { SongMatcher.relativeToRoot(it) in here }) } -> "an entry restored with its card out, at its own paths again (restore)"
                else -> null
            }
        }

        private fun seenOf(book: Book, from: BookState = state): Seen = from.readOf(book, library).let { read ->
            Seen(uid(book.parts[read.place.partIndex]), read.place.positionMs, read.kind, read.finished, read.speed, read.playedAt)
        }

        private fun show(seen: Seen) = "${short(disks.getValue(seen.uid).path)} at ${seen.ms / 1000}s ${seen.kind}, finished ${seen.finished}, ${seen.speed.speed}x, played ${seen.playedAt}"

        /**
         * I4's sameness: finished, speed and started alike; when started and unfinished, and the old phone read a stored
         * place (DIRECT), the same file and second. A FALLBACK or END_SHOWN place is derived from what is absent, not
         * stored (Place kinds; rule B: "A rule-B place is display only: no write stores it by itself").
         */
        private fun sameRead(then: Seen, now: Seen?): Boolean {
            now ?: return false
            if (then.finished != now.finished || then.speed != now.speed || (then.playedAt == null) != (now.playedAt == null)) return false
            return then.finished || then.playedAt == null || then.kind != PlaceKind.DIRECT || then.uid == now.uid && then.ms == now.ms
        }

        // The invariants, after every step

        private fun check(kind: Kind?, written: Boolean): Failure? {
            pending?.let { return it }
            keptReads()?.let { return it }
            roundTrip()?.let { return it }
            known.forEachIndexed { i, k ->
                val book = bookOf(i) ?: return@forEachIndexed
                val read = state.readOf(book, library)
                if (ADDS in limits && k.heard != null) afterLabel = afterLabel.first + 1 to afterLabel.second
                (heardFloor(k, book, read) ?: resetHolds(k, book, read) ?: finishedHolds(k, book, read) ?: speedHolds(k, book, read) ?: chaptersHold(k, book))?.let { return it }
            }
            marks.toList().forEach { mark -> bookmarkHolds(mark)?.let { return it } }
            return returnsAsBefore(kind, written)
        }

        /** What a write hands on of the reads before it reads as one worked out from nothing (BookState.keeping). */
        private fun keptReads(): Failure? {
            val afresh = state.copy()
            return library.books.firstOrNull { state.readOf(it, library) != afresh.readOf(it, library) || state.entryOf(it, library) != afresh.entryOf(it, library) }?.let {
                Failure("a kept read is not the book's read now", "book ${it.title}: kept ${state.entryOf(it, library)}, now ${afresh.entryOf(it, library)}")
            }
        }

        /** I6: books.json read back is what was written; the next step goes on from the state itself, with the reads it keeps. */
        private fun roundTrip(): Failure? {
            val back = BooksJson.decode(BooksJson.encode(state))
            if (back != state) {
                val key = state.books.keys.firstOrNull { back?.books?.get(it) != state.books[it] }
                return Failure("I6 books.json round trip", "$key: ${key?.let { state.books[it] }} read back as ${key?.let { back?.books?.get(it) }}, marks ${state.marks == back?.marks}")
            }
            return null
        }

        /**
         * I1, the heard floor (M8, rule N, E10 to E21, X7, default (b)): with no Start over since, a read that plays
         * (not finished, not END_SHOWN) never lands on a file before the last real place in book order as the last write stored it, nor on that
         * file before its second. Not a jump: a DIRECT read at that very second on a file at another path than then (a
         * guess the rows allow: M4, rule N's stand-in, E3, E13), and any read on a file at another path than then that
         * M2 does not find (its id kept with its name or its folder): M3 reads it as a deletion, V5 as a new book. Not on
         * a copy on another volume while the folder of that place is in Folders to skip and a file of the book is listed
         * there: the skip keeps that copy's entry home and filtered (X1, M14: only entries none of whose files is listed
         * have twins), so the copy read is a book of its own, as if the skipped one were gone. Not on a copy on a volume that
         * is out, none of whose files has a twin listed at its path (M14, under limit 2): it is found nowhere. Not on a copy
         * while the volume of that place is out and a file of the book was renamed from its twin there (M14's known limit). Not
         * when the file of that place was renamed since, unlisted by a partial scan at the settle after that rename that took an entry home, and its
         * entry went home onto a twin on a volume now out (M14's known limit).
         */
        private fun heardFloor(k: Known, book: Book, read: BookRead): Failure? {
            val heard = k.heard ?: return null
            if (read.finished || read.kind == PlaceKind.END_SHOWN) return null
            val (home, folder) = disks.getValue(heard.uid).let { it.root to it.rel.substringBeforeLast('/') }
            if (book.parts.none { it.path.startsWith(home) } && skip.any { "$folder/".startsWith("$it/") } && disks.values.any { d -> !d.deleted && d.root == home && d.root !in pulled && d.uid !in unlisted && owner[d.uid] == logicalOf(book) && skip.any { d.rel.startsWith("$it/") } }) return null
            if (book.parts.none { it.path.startsWith(home) } && nowhere(home, logicalOf(book))) return null
            if (renamedFromTwin(home, book)) return null
            if (disks.getValue(heard.uid).let { d -> d.path != heard.files[d.uid]?.first && d.uid in unlistedAtSettle && disks.values.any { c -> c.root in pulled && twin[c.uid] == d.uid && state.books.values.any { c.path in it.parts } } }) return null
            val on = book.parts[read.place.partIndex]
            val at = canon(uid(on))
            val back = at in heard.before || at == canon(heard.uid) && read.place.positionMs < heard.ms
            val guess = read.kind == PlaceKind.DIRECT && read.place.positionMs == heard.ms && heard.files[uid(on)]?.first != on.path
            if (!back || guess || unknown(heard, on)) return null
            return Failure("I1 heard floor: a read lands on heard audio, ${read.kind}", "book ${book.title} reads ${where(book, read.place)} ${read.kind}; last place ${short(disks.getValue(heard.uid).path)} at ${heard.ms / 1000}s")
        }

        /**
         * I7 (R16): after a Start over on a copy of the book (a file of it at the same path on another volume), and no play
         * since, a read of a book whose files the Start over spoke for that plays is at the start of a file, never at a
         * second heard before the Start over. That copy played to its end by the last act, every act since the Start over on it:
         * a book holding a file it did not play, each spoken for then, is not finished (G1 (e), B1), but for a loose file of
         * the folder and album of a file it played (G1 (b)).
         */
        private fun resetHolds(k: Known, book: Book, read: BookRead): Failure? {
            if (nowhere(k.markedOn, logicalOf(book)) || renamedFromTwin(k.markedOn, book) || markLost(k)) return null
            val files = filesOf(book).keys
            fun kin(d: Disk) = d.dir to d.base.album?.trim()?.takeIf(String::isNotEmpty)
            val (played, unplayed) = files.map(disks::getValue).partition { k.ended?.contains(it.uid) == true || k.ended?.contains(canon(it.uid)) == true }
            val playedKin = played.filterNot { it.rel.endsWith(".m4b", ignoreCase = true) }.mapTo(HashSet(), ::kin)
            if (read.finished && k.ended != null && unplayed.any { it.rel.endsWith(".m4b", ignoreCase = true) || kin(it) !in playedKin } && k.spoke.containsAll(files)) return Failure("I7 a copy played to its end after a Start over finishes the book (R16)", "book ${book.title} reads finished")
            if (!k.reset || read.finished || read.kind == PlaceKind.END_SHOWN || read.place.positionMs == 0L || !k.spoke.containsAll(files)) return null
            return Failure("I7 a read after a Start over goes on at an older place (R16)", "book ${book.title} reads ${where(book, read.place)} ${read.kind}")
        }

        /**
         * I2 (G1, W9, default (b)): finished as the user's last act left it (Mark finished or the end reached; Start over or
         * a play past the start), while the book holds no file it did not hold then, each at the same path. After a Mark
         * finished or Start over on a copy (as in I7), also on the book its copies make, while it holds no file but those of that copy and
         * those a write of the user's was made on then (R16: a mark is on the whole book).
         */
        private fun finishedHolds(k: Known, book: Book, read: BookRead): Failure? {
            val finished = k.finished ?: return null
            val files = filesOf(book).entries
            val held = book.id == k.finishedId && k.finishedWith.entries.containsAll(files) || k.marked && !nowhere(k.markedOn, logicalOf(book)) && !renamedFromTwin(k.markedOn, book) && !markLost(k) && k.finishedAll.entries.containsAll(files)
            if (!held || read.finished == finished) return null
            return Failure(if (finished) "I2 Finished flips to unfinished with no act of the user" else "I2 a read sets Finished", "book ${book.title} reads finished ${read.finished}")
        }

        /**
         * Limits 12 and 13 widened (R16): the entries of the user's last mark on a copy hold no listed file (by stored path or
         * id, or on a volume that is out by its twin, M14), or one of their files is in Folders to skip (X1): the mark
         * overrules nothing, so the other copy reads as before it (seeds 13062, 13025).
         */
        private fun markLost(k: Known): Boolean = state.books.values.filter { it.markedAt == k.markStamp }.let { marking ->
            marking.isNotEmpty() && marking.all { entry ->
                val lost = entry.parts.none { path -> path in byPath || pulled.any(path::startsWith) && byPath.values.any { it.rel == SongMatcher.relativeToRoot(path) } } && entry.partIds.none { id -> id != null && byPath.values.any { it.id == id } }
                val filtered = entry.parts.any { path -> skip.any { SongMatcher.relativeToRoot(path)?.startsWith("$it/") == true } }
                lost || filtered
            }
        }

        /** Volume [home] is out and no file of book [i] there has a live, listed file at its path on another volume: a copy there is found nowhere (M14, under limit 2, seed 2480). */
        private fun nowhere(home: String, i: Int?): Boolean = home in pulled && disks.values.filter { it.root == home && owner[it.uid] == i }.none { c -> disks.values.any { d -> !d.deleted && d.root != home && d.rel == c.rel && d.uid !in unlisted } }

        /** Volume [home] is out and a file of [book] was renamed from its twin there: not its twin, so the copy there is a book of its own (M14's known limit, seeds 47860, 61220). */
        private fun renamedFromTwin(home: String, book: Book): Boolean = home in pulled && book.parts.any { s -> disks.values.any { c -> c.root == home && (twin[c.uid] == uid(s) || twin[uid(s)] == c.uid) && c.rel != disks.getValue(uid(s)).rel } }

        /** Whether [file] is not the file the app knew at the last place: another path that M2 does not find (its id kept with its name or its folder). */
        private fun unknown(heard: Heard, file: Song): Boolean {
            val then = heard.files[uid(file)] ?: return true
            return then.first != file.path && (then.second != file.ref.mediaStoreId || then.first.substringAfterLast('/') != file.fileName && then.first.substringBeforeLast('/') != file.path.substringBeforeLast('/'))
        }

        /** I3 for the speed (H1, W5): the speed the user set stays while the book holds no file it did not hold then. */
        private fun speedHolds(k: Known, book: Book, read: BookRead): Failure? {
            val speed = k.speed ?: return null
            if (book.id != k.speedId || !k.speedWith.entries.containsAll(filesOf(book).entries) || read.speed == speed) return null
            return Failure("I3 the speed set is lost (H1, W5)", "book ${book.title} reads ${read.speed.speed}x, set ${speed.speed}x")
        }

        /**
         * I3 for a single file's chapters (default (b): no stored data is lost; W1 keeps the book's state): read after a
         * write of the user's, they read back, and their count left out, while that file is the book, whatever is carried.
         * Not on another file at that path, as a copy put there: they are the file's own, read again from it when asked
         * (BookChapters.ensure, by their stamp), never another copy's entry's (M14).
         */
        private fun chaptersHold(k: Known, book: Book): Failure? {
            val kept = k.chapters ?: return null
            if (book.id != kept.bookId || book.kind != BookKind.SINGLE || book.parts.single().path != kept.path || uid(book.parts.single()) != kept.uid) return null
            val chapters = bookChapters(book, state, library)
            val leftOut = state.entryOf(book, library)?.chaptersLeftOut ?: 0
            if (chapters == kept.chapters && leftOut == kept.leftOut) return null
            return Failure("I3 a single file's chapters are lost", "book ${book.title} reads ${chapters.size} chapters, $leftOut left out; read ${kept.chapters.size}, ${kept.leftOut} left out")
        }

        /**
         * I3 for bookmarks (J40, MK3, MK4: an SD card taken out loses nothing): a bookmark is never deleted while its file
         * is on the phone as it was (at its path, with its id: shown, hidden or absent); one whose file is deleted, in a
         * disc ordered by track whose piece's stored list holds it (no carried path after it), shows at rule BM's anchor:
         * never on an earlier track of that disc.
         *
         * Except a file the scan does not list while nothing the app holds shows it was a book's: no books.json entry
         * lists it, no book mark covers it, no file of a book shares its book folder, and its volume is mounted. Its
         * bookmark goes as a song's does, for good: MK4 "Tools > Bookmarks: as in 4.6.0", J40 "Tools > Bookmarks stays as in
         * 4.6.0", and BookMergeWritesTest's `MK4 a library read keeps a gone part's bookmark on its stored path and
         * second, and drops a gone song's as before`.
         */
        private fun bookmarkHolds(mark: Marked): Failure? {
            val d = disks.getValue(mark.uid)
            if (!d.deleted && d.path == mark.path && d.id == mark.fileId) {
                if (songs.bookmarks.values.any { list -> list.any { it.id == mark.id } }) return null
                val books = library.books.flatMap { it.parts }.mapNotNull { byPath[it.path] }
                val held = d.path in byPath || d.root in pulled || state.books.values.any { d.path in it.parts } ||
                    d.path in state.marks.songs || d.rel.substringBeforeLast('/') in state.marks.folders ||
                    books.any { it.root == d.root && topOf(it) == topOf(d) }
                if (!held) {
                    marks.remove(mark)
                    return null
                }
                val why = when {
                    d.root in pulled -> "its SD card out"
                    d.uid in unlisted -> "not listed by a partial scan"
                    d.path !in byPath -> "an empty scan"
                    library.bookOf(d.path) == null -> "hidden"
                    else -> "listed"
                }
                return Failure("I3 a bookmark is lost while its file is $why (J40, MK4)", "bookmark on ${short(mark.path)}")
            }
            if (!d.deleted) return null
            val book = owner[mark.uid]?.let(::bookOf) ?: return null
            val dir = mark.path.substringBeforeLast('/')
            val disc = book.parts.filter { it.path.substringBeforeLast('/') == dir }
            if (d.path != mark.path || mark.track == null || disc.isEmpty() || disc.any { it.track == null } || state.books.values.none { mark.path in it.parts }) return null
            // It sits before the next existing file of its entry's stored list (Words), and a carried path sits where its path sorts (W1).
            if (state.books.values.any { entry -> mark.path in entry.parts && entry.parts.drop(entry.parts.indexOf(mark.path) + 1).any { it in entry.carried } }) return null
            val shown = songs.marksOf(book.parts.first().path, book, library, state).firstOrNull { it.stored?.mark?.id == mark.id } ?: return null
            val on = book.parts.first { it.path == shown.song.path }
            val end = on == book.parts.last() && shown.mark.positionMs == on.durationMs
            if (end || on.path.substringBeforeLast('/') != dir || on.disc != mark.disc || (on.track ?: 0) > mark.track) return null
            return Failure("I3 a gone file's bookmark anchors on an earlier track (MK4, BM)", "bookmark on ${short(mark.path)} (track ${mark.track}) shows at ${short(on.path)} (track ${on.track})")
        }

        /**
         * I3, J42 (X1 to X6, X11, W14, "Filtered or absent, never deleted"): with no write in between, once the filters
         * and the files listed are as they were, every book reads exactly as it did then. Hiding, unhiding, a card out and
         * back and partial, empty and full scans keep the window open; any other change starts a new one, and so does a
         * settle that changed books.json (M7: a 4.6.0 entry gets its ids once its files are back, and M2 finds by them).
         */
        private fun returnsAsBefore(kind: Kind?, written: Boolean): Failure? {
            val config = listed().mapTo(HashSet()) { Triple(it.uid, it.path, it.id) } to skip.toSet()
            val reads = known.indices.associateWith { i -> bookOf(i)?.let { it.id to seenOf(it) } }
            if (kind == null || kind !in WINDOW || written) {
                anchors = HashMap<Any, Map<Int, Pair<String, Seen>?>>().apply { put(config, reads) }
                return null
            }
            val then = anchors.getOrPut(config) { reads }
            val changed = reads.keys.firstOrNull { reads[it] != then[it] } ?: return null
            return Failure("I3 the filters and files back as they were, a book reads otherwise (J42)", "book ${changed}: then ${then[changed]?.second?.let(::show)}, now ${reads[changed]?.second?.let(::show)}")
        }
    }

    private companion object {
        const val RUNS: Int = 2_000
        val TRACE: Boolean = System.getenv("KJB_BOOKS_REPLAY_TRACE") != null
        const val STEPS: Int = 30
        const val MAX_SHOWN: Int = 12
        const val ADDS: String = "a fallback read the move only adds to (M14)"
        const val MAX_SEEDS: Int = 20
        const val T0: Long = 1_800_000_100_000L
        const val CARD: String = "/storage/AAAA-1111/"
        const val OTHER_CARD: String = "/storage/BBBB-2222/"
        val TITLES: List<String> = listOf("Lantern Road", "Harbour Steps", "Salt Archive", "Quiet Orchard", "Tin Roof", "Night Shelf", "Copper Stair", "Glass Tide", "Paper Moon")
        val WORDS: List<String> = listOf("amber", "birch", "cedar", "delta", "ember", "fjord", "grove", "heron", "inlet", "juniper")

        /** The ops after which [Replay.returnsAsBefore] keeps its window: no write, no file changed. */
        val WINDOW: Set<Kind> = setOf(Kind.HIDE, Kind.UNHIDE, Kind.PULL, Kind.RETURN, Kind.PARTIAL, Kind.RESCAN, Kind.EMPTY, Kind.BOOKMARK, Kind.STALE)

        fun kindOf(rnd: Random): Kind {
            var at = rnd.nextInt(Kind.entries.sumOf { it.weight })
            return Kind.entries.first { kind -> (at < kind.weight).also { at -= kind.weight } }
        }
    }

    private enum class Kind(val weight: Int) {
        PLAY(14), SEEK(8), SPEED(5), FINISH(4), START_OVER(2), CHAPTERS(9), BOOKMARK(6), STALE(2),
        HIDE(5), UNHIDE(4), PULL(3), RETURN(3), PARTIAL(8), RESCAN(4), EMPTY(2), DELETE(9), RENAME(5), MOVE(4), RESTORE(3), COPY(4), CLOCK(3), AT_START(4),
    }

    /** One step, its targets drawn from [seed] against the phone as it is then, so a shorter list still replays. */
    private data class Op(val kind: Kind, val seed: Long)

    private data class Outcome(val ops: List<Op>, val failure: Failure?, val lines: List<String>)

    private data class Failure(val sig: String, val detail: String)

    /** A file on the phone, known to the model by [uid] whatever its path or MediaStore id. */
    private data class Disk(val uid: Int, val root: String, val rel: String, val id: Long?, val base: Song, val deleted: Boolean = false) {
        val path: String get() = root + rel
        val dir: String get() = path.substringBeforeLast('/')

        fun song(): Song = base.copy(ref = SongRef(path, id), folder = rel.substringBeforeLast('/', "") + "/")
    }

    /** What the listener heard by their last real place (I1): its file and second, the files before it in book order then, and each file's path and id then. */
    private data class Heard(val uid: Int, val ms: Long, val before: Set<Int>, val files: Map<Int, Pair<String, Long?>>)

    private data class KeptChapters(val bookId: String, val path: String, val uid: Int, val chapters: List<Chapter>, val leftOut: Int)

    private data class Marked(val id: Long, val uid: Int, val path: String, val fileId: Long?, val disc: Int?, val track: Int?)

    /** A read as the invariants compare it: its file by uid, second, kind, finished, speed and played time. */
    private data class Seen(val uid: Int, val ms: Long, val kind: PlaceKind, val finished: Boolean, val speed: Speed, val playedAt: Long?)

    /** What the model knows of one book, from the user's own acts only. */
    private class Known {
        var heard: Heard? = null
        var finished: Boolean? = null
        var finishedWith: Map<Int, String> = emptyMap()
        var finishedId: String? = null

        /** [finished] set by Mark finished or Start over, a mark on the whole book (R16), and the files it then spoke for. */
        var marked = false
        var finishedAll: Map<Int, String> = emptyMap()
        var markedOn = VOLUME
        var markStamp: Long? = null

        /** A Start over since the last play (I7). */
        var reset = false

        /** The files of the copy a Start over was on, while every act since was on that copy (I7). */
        var overCopy: Set<Int>? = null

        /** The files of that copy, and those they are of ([canon]), played to its end by the last act (I7). */
        var ended: Set<Int>? = null

        /** The files of the book at that Start over, on a volume out or not, but those a partial scan left out or in Folders to skip (I7). */
        var spoke: Set<Int> = emptySet()
        var speed: Speed? = null
        var speedWith: Map<Int, String> = emptyMap()
        var speedId: String? = null
        var chapters: KeptChapters? = null

        /** A write of the user's since the start, so the merged entry leads the book (W1). */
        var acted = false

        /** No file of it renamed, moved or deleted: a restore must read it as the old phone did (I4). */
        var pristine = true
    }
}
