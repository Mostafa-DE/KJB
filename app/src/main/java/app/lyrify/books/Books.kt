package app.lyrify.books

import app.lyrify.library.Library
import app.lyrify.library.LibraryState
import app.lyrify.library.Song
import app.lyrify.library.SongClue
import app.lyrify.library.SongResolver
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.withTimeoutOrNull
import java.util.Locale
import kotlin.math.ceil

// Audiobook mode (features 2026-11-15, item 13): what makes a song or a folder a book, the books grouped from the
// library's songs, their chapters, and where a listener is in one. Pure: the library builds its books with [booksOf],
// the Books tab and the player read the rest. Research: handoff/audiobook-research.md, sections 2 and 6.

/**
 * What the user said in the song and folder menus. "Mark as book" on a song ([songs], by path) makes it a book of its
 * own; on a folder ([folders], relative to its volume without the last slash, as [app.lyrify.library.Folder.path] has
 * it) it makes the folder's own files books, grouped by album. "Not a book" ([notSongs], [notFolders]) keeps them music
 * whatever the automatic signals say. A song's own mark wins over its folder's. [files] are the files each mark named
 * when it was given (its song, or its folder's songs), so it follows them when they move or are renamed ([followedMarks]).
 */
data class BookMarks(
    val songs: Set<String> = emptySet(),
    val folders: Set<String> = emptySet(),
    val notSongs: Set<String> = emptySet(),
    val notFolders: Set<String> = emptySet(),
    val files: Map<String, List<SongClue>> = emptyMap(),
)

/** A book of one file (its chapters inside it, or none), or of the files of one folder and album (a file per chapter). */
enum class BookKind { SINGLE, FOLDER }

/**
 * A book in the library. [id] never changes while its files stay: the file's path for an `.m4b` of its own, a song
 * marked as a book or a file of the Audiobooks folder itself beside others of its album, else the folder's path (the one
 * holding its disc folders) and the album ([folderBookId]), one file of them or more, so it holds as parts are hidden,
 * added or removed. [parts] are in play order ([partOrder]); a single file has one. [title] is the file's title or the
 * folder book's album (else the folder's name); [author] the album artist or artist.
 */
data class Book(val id: String, val kind: BookKind, val title: String, val author: String?, val parts: List<Song>) {
    /** The whole book's length; a part MediaStore could not measure counts 0. */
    val durationMs: Long get() = parts.sumOf { it.durationMs.coerceAtLeast(0) }

    /** Where part [index] starts in the whole book. */
    fun partStartMs(index: Int): Long = parts.take(index.coerceAtLeast(0)).sumOf { it.durationMs.coerceAtLeast(0) }

    /** The folder its files are in (the one above its disc folders), relative to the volume without the last slash: what a folder mark names. */
    val folder: String get() = folderMarks(parts.first()).last()
}

/** A chapter, in the book's own time: from [startMs] until [endMs]. [title] null when the file names none. */
data class Chapter(val startMs: Long, val endMs: Long, val title: String?)

/** The genre tags that make a song a book on their own, compared trimmed and without case. */
val BOOK_GENRES: Set<String> = setOf("audiobook", "audiobooks", "audio book", "spoken word")

/**
 * Whether [song] is a book by a signal of its own: MediaStore's IS_AUDIOBOOK, a folder named Audiobooks on the way
 * (where Android's scanner sets that flag, checked here too as phones differ), the `.m4b` extension, or a book genre.
 * Podcasts and long files only suggest "Mark as book"; they never make a book on their own.
 */
fun autoBook(song: Song): Boolean =
    song.isAudiobook ||
        inAudiobooksFolder(song.folder) ||
        song.path.endsWith(M4B, ignoreCase = true) ||
        song.genre?.trim()?.lowercase(Locale.ROOT) in BOOK_GENRES

/**
 * Whether [song], music in [library], looks like a book without being one: a podcast episode, an .m4a the song menu
 * found chapters in ([chaptered], [readsChaptersFor]), or a file of [LOOKS_LONG_MS] or more with no other song of its
 * folder and album beside it (so a folder of long mixes does not). The song menu says so under "Mark as book"; it never
 * makes a book by itself (spec 13: chapters are no book signal, and DJ mixes have them too). A song the library hides
 * (Hidden songs, opened from a playlist) suggests nothing.
 */
fun looksLikeBook(song: Song, library: Library, chaptered: Boolean = false): Boolean {
    if (library.bookOf(song.path) != null || !library.shows(song)) return false
    if (song.isPodcast || chaptered) return true
    if (song.durationMs < LOOKS_LONG_MS) return false
    val key = groupKey(song)
    return library.songs.none { it.path != song.path && groupKey(it) == key }
}

/** Whether the song menu reads [song]'s chapters, to suggest Mark as book ([looksLikeBook]): an .m4a that is no book. */
fun readsChaptersFor(song: Song, library: Library): Boolean = song.path.endsWith(M4A, ignoreCase = true) && library.bookOf(song.path) == null

/**
 * Whether the file at [path] is a book's part, for the lyrics and the AI, which never touch a book: by [library] once it
 * is read, a file it hides (Hidden songs, Folders to skip, played from a playlist) by its own mark or signal
 * ([Library.hiddenBook]); before that, and for a file it does not know, by what the path alone says ([bookByPath]).
 */
fun isBookPart(path: String, library: Library?): Boolean =
    library?.bookOf(path) != null || library?.hiddenBook(path) == true || library?.song(path) == null && bookByPath(path)

/** Whether [path] alone says it is a book: an .m4b, or a file in a folder named Audiobooks. */
private fun bookByPath(path: String): Boolean = path.endsWith(M4B, ignoreCase = true) || inAudiobooksFolder(path.substringBeforeLast('/'))

/**
 * Whether the file at [path] is a book's part as far as can be told now: [isBookPart] once [library] is read; before
 * that, true when its path says so, else null: not known yet, as a book by the user's mark or its tags looks like a
 * song until then. The lyrics views read nothing for a file not known yet.
 */
fun knownBookPart(path: String, library: Library?): Boolean? = if (library != null || bookByPath(path)) isBookPart(path, library) else null

/**
 * [isBookPart] once [library] has been read, waiting at most [waitMs] for it: until then a book known only by the user's
 * mark or its tags would pass for a song and be looked up. Never read in time, or unreadable: by its path alone.
 */
suspend fun isBookPartOnceRead(path: String, library: StateFlow<LibraryState>, waitMs: Long = LIBRARY_READ_WAIT_MS): Boolean {
    val state = withTimeoutOrNull(waitMs) { library.first { it !is LibraryState.Loading } } ?: library.value
    return isBookPart(path, (state as? LibraryState.Ready)?.library)
}

/** How long the lyrics wait for the library before they judge a file by its path alone ([isBookPartOnceRead]). */
const val LIBRARY_READ_WAIT_MS: Long = 120_000

/** A lone file this long looks like a book ([looksLikeBook]). */
const val LOOKS_LONG_MS: Long = 2 * 3_600_000

/** Whether [folder] (relative to its volume) is in a folder named Audiobooks, at any depth and in any case. */
fun inAudiobooksFolder(folder: String): Boolean = folder.split('/').any { it.equals(AUDIOBOOKS, ignoreCase = true) }

/** The folder a mark names for [song]: its folder relative to the volume, without the slashes at the ends. */
fun folderKey(song: Song): String = song.folder.trim('/')

/** The folders whose marks name [song]: its own ([folderKey]), and for a disc folder ("CD1") the book's folder above it ([discParent]). */
fun folderMarks(song: Song): List<String> = listOfNotNull(folderKey(song), discParent(song))

/** What the user said of [song]: true "Mark as book", false "Not a book", null nothing. Its own mark wins over its folder's. */
fun userMark(song: Song, marks: BookMarks): Boolean? = when {
    song.path in marks.notSongs -> false
    song.path in marks.songs -> true
    folderMarks(song).any(marks.notFolders::contains) -> false
    folderMarks(song).any(marks.folders::contains) -> true
    else -> null
}

/**
 * [marks] with each mark whose file or folder moved or was renamed given to where it is now, as [SongResolver.MOVED]
 * finds its [BookMarks.files] in [all] (by [resolver]): a song's to its file; a folder's only when every file it noted is
 * found, all in one folder that holds nothing else (a disc folder's to the disc folder). A path or folder with a mark of
 * its own, or that two marks would go to, takes none, and a folder only emptied keeps its mark: a guess is no answer.
 * Never while a volume its files were on is not mounted, as a copy elsewhere is no move.
 */
fun followedMarks(marks: BookMarks, all: List<Song>, resolver: SongResolver): BookMarks {
    if (marks.files.isEmpty()) return marks
    val mounted = all.mapTo(HashSet()) { SongResolver.volumeOf(it.path) }
    val files = marks.files.filterValues { clues -> clues.all { clue -> clue.path?.let { SongResolver.volumeOf(it) } in mounted } }
    val paths = all.mapTo(HashSet()) { it.path }
    val inFolder = all.flatMap { song -> folderMarks(song).map { it to song.path } }.groupBy({ it.first }, { it.second })
    val named = marks.songs + marks.notSongs + marks.folders + marks.notFolders
    val songs = (marks.songs + marks.notSongs).filterNot(paths::contains)
        .associateWith { mark -> files[mark]?.singleOrNull()?.let { resolver.find(it, SongResolver.MOVED) }?.path }
    val dirs = (marks.folders + marks.notFolders).filterNot(inFolder::containsKey).associateWith { mark ->
        val noted = files[mark] ?: return@associateWith null
        val found = noted.map { clue -> resolver.find(clue, SongResolver.MOVED) ?: return@associateWith null }
        // Noted in the marked folder itself, or in a disc folder under it: the same one under the folder it is in now.
        val to = found.zip(noted) { song, clue -> if (clue.path?.substringBeforeLast('/')?.endsWith("/$mark") == true) folderKey(song) else folderMarks(song).last() }
        to.distinct().singleOrNull()?.takeIf { folder -> inFolder[folder].orEmpty().toSet() == found.mapTo(HashSet()) { it.path } }
    }
    val taken = (songs.values + dirs.values).filterNotNull().groupingBy { it }.eachCount()
    fun moved(kept: Set<String>, to: Map<String, String?>) = kept + kept.mapNotNull(to::get).filter { it !in named && taken[it] == 1 }
    return marks.copy(songs = moved(marks.songs, songs), notSongs = moved(marks.notSongs, songs), folders = moved(marks.folders, dirs), notFolders = moved(marks.notFolders, dirs))
}

/**
 * The id of the folder book of the files in folder [dir] (an absolute path) with album [album]: the two apart by a NUL,
 * which no path holds, so the id is never a file's path, nor another folder's book's.
 */
fun folderBookId(dir: String, album: String?): String = "$dir$FOLDER_BOOK${album.orEmpty()}"

/**
 * The id [folderBookId] gave the same book before PF10, the folder and the album apart by "/|", which a file's path or
 * another folder's book could have too: what `books.json`, queues and backups written then name it by. Null for an id
 * that is no folder book's.
 */
fun oldFolderBookId(id: String): String? = id.takeIf { FOLDER_BOOK in it }?.replaceFirst(FOLDER_BOOK, OLD_FOLDER_BOOK)

/** The album folder book [id] names ([folderBookId], or [oldFolderBookId] as a backup made before PF10 has it); null for a path. */
fun folderBookAlbum(id: String): String? = when {
    FOLDER_BOOK in id -> id.substringAfter(FOLDER_BOOK)
    OLD_FOLDER_BOOK in id -> id.substringAfter(OLD_FOLDER_BOOK)
    else -> null
}

/**
 * The books among [songs] (the library's, already filtered), by [marks] and the automatic signals, by title. A song
 * marked "Mark as book" is a book of its own, and so is an `.m4b` but one of two or more numbered parts of one title and
 * album in one folder other than the Audiobooks folder itself ([PART_NUMBER]): a book of that title, else of the album;
 * its id names the title and the album, so it is never an album book's of that title.
 * The rest are grouped by folder ([bookDir]: their absolute folder, the one above for disc folders) and album tag, a file without one joining the book of its folder when
 * every other file there, two or more, has that one album: a group is a folder book when its folder is marked or every
 * one of its files has an automatic signal ([autoBook]), so one track tagged Spoken Word never takes its album out of the
 * music. In the Audiobooks folder itself each untagged file is a book of its own, and none takes an album. A lone file
 * is a book when it has a signal of its own or its folder is marked. "Not a book" on a song or its folder keeps it out. Never two books with one id: a file
 * listed twice is one book, as two books would share one place.
 */
fun booksOf(songs: List<Song>, marks: BookMarks): List<Book> {
    val m4bParts = songs
        .filter { it.path.endsWith(M4B, ignoreCase = true) && albumOf(it) != null && !audiobooksRoot(it.path.substringBeforeLast('/')) }
        .mapNotNull { song -> spelled(song.title).let { title -> PART_NUMBER.find(title)?.let { part -> Triple(song, title.removeRange(part.range), part.groupValues[1].trimStart('0')) } } }
        .groupBy { (song, rest) -> Triple(song.path.substringBeforeLast('/'), albumOf(song), rest.filter(Char::isLetterOrDigit).lowercase(Locale.ROOT)) }
        .values.filter { parts -> parts.size > 1 && parts.distinctBy { it.third }.size == parts.size }
        .flatMap { parts -> parts.minOf { (_, rest) -> rest.trim { !it.isLetterOrDigit() } }.let { title -> parts.map { it.first.path to title } } }.toMap()
    val books = ArrayList<Book>()
    val grouped = ArrayList<Song>()
    songs.forEach { song ->
        when {
            song.path in marks.notSongs || folderMarks(song).any(marks.notFolders::contains) && song.path !in marks.songs -> Unit
            song.path in marks.songs || song.path.endsWith(M4B, ignoreCase = true) && song.path !in m4bParts -> books += single(song)
            else -> grouped += song
        }
    }
    fun isBook(group: List<Song>) = group.any { song -> folderMarks(song).any(marks.folders::contains) } || group.all(::autoBook)
    grouped.groupBy(::bookDir).forEach { (dir, inDir) ->
        val root = audiobooksRoot(dir)
        val (tagged, untagged) = inDir.partition { albumOf(it) != null }
        val fill = tagged.map(::albumOf).distinct().singleOrNull()?.takeIf { !root && untagged.size == 1 && tagged.size > 1 && isBook(tagged) }
        inDir.groupBy { (albumOf(it) ?: fill) to m4bParts[it.path]?.takeIf(String::isNotEmpty) }.forEach { (key, group) ->
            val (album, title) = key
            if (!isBook(group.filter { albumOf(it) == album })) return@forEach
            when {
                // Before the lone-file rule: alone in a partial scan, a loose file must not take the id all of them share (J1).
                root && album == null -> group.forEach { books += single(it) }
                // One file left of its folder and album is still that book: the same id, its chapters in the file.
                group.size == 1 -> books += group.single().let { lone -> if (lone.path.endsWith(M4B, ignoreCase = true)) single(lone) else single(lone).copy(id = folderBookId(dir, album)) }
                else -> books += Book(folderBookId(dir, title?.let { "$it$FOLDER_BOOK$album" } ?: album), BookKind.FOLDER, title ?: album ?: dir.substringAfterLast('/'), authorOf(group), partOrder(group))
            }
        }
    }
    return books.distinctBy { it.id }.sortedWith(compareBy<Book, String>(::naturalCompare) { it.title }.thenBy { it.id })
}

/** What the files of one folder book share: their folder ([bookDir]) and their album tag (or none). */
private fun groupKey(song: Song): Pair<String, String?> = bookDir(song) to albumOf(song)

private fun albumOf(song: Song): String? = song.album?.trim()?.takeIf(String::isNotEmpty)

/** The absolute folder a book of [song] is grouped in: its own, or the one above for a disc folder ([discParent]), so a book's discs are one book. */
private fun bookDir(song: Song): String = song.path.substringBeforeLast('/').let { dir -> if (discParent(song) != null) dir.substringBeforeLast('/') else dir }

/**
 * The folder above [song]'s disc folder ([DISC_FOLDER], "CD1"), relative to the volume: its book's. Null in any other
 * folder, and for discs straight in the Audiobooks folder or at the top of the volume, which hold many books.
 */
private fun discParent(song: Song): String? =
    folderKey(song).substringBeforeLast('/', "").takeIf { parent -> discNumber(song) != null && parent.isNotEmpty() && !audiobooksRoot(parent) }

/** Whether [dir] is a folder named Audiobooks itself, not one in it. */
internal fun audiobooksRoot(dir: String): Boolean = dir.substringAfterLast('/').equals(AUDIOBOOKS, ignoreCase = true)

/** The number of the disc folder [song] is in ([DISC_FOLDER]), in any digits; null in any other folder. */
private fun discNumber(song: Song): Int? = discNumber(folderKey(song).substringAfterLast('/'))

/** The number of a disc folder named [name] ([DISC_FOLDER]), in any digits; null for any other name. */
internal fun discNumber(name: String): Int? =
    DISC_FOLDER.matchEntire(name)?.groupValues?.get(1)?.take(9)?.fold(0) { number, digit -> number * 10 + digit.digitToInt() }

/** A disc's folder by its name: "CD1", "CD 2", "Disc 1", "Disk 02", "Part 1", in any case and any digits ("CD ١"). */
val DISC_FOLDER = Regex("""(?:cd|disc|disk|part)[\s._-]*(\p{Nd}+)""", RegexOption.IGNORE_CASE)

/** A part's number in its title, after Part, Pt, CD, Disc, Disk or Chapter ([spelled] first: "Part Two" is "Part 2"). */
internal val PART_NUMBER = Regex("""\b(?:part|pt|cd|disc|disk|chapter)[\s._-]*(\d+)\b""", RegexOption.IGNORE_CASE)

/** A book of [song] alone. */
private fun single(song: Song): Book = Book(song.path, BookKind.SINGLE, song.title, authorOf(listOf(song)), listOf(song))

/** The album artist, else the artist, of the first part that has one. */
private fun authorOf(parts: List<Song>): String? =
    parts.firstNotNullOfOrNull { it.albumArtist?.trim()?.takeIf(String::isNotEmpty) } ?: parts.firstNotNullOfOrNull { it.artist?.trim()?.takeIf(String::isNotEmpty) }

/**
 * The order of a folder book's [parts]: by disc folder ([discNumber]), then the parts with a track number by disc and
 * track, then those without one; at last by file name with each run of digits by its value, so `2.mp3` comes before
 * `10.mp3`.
 */
fun partOrder(parts: List<Song>): List<Song> = parts.sortedWith(
    compareBy<Song>({ discNumber(it) }, { it.track == null }, { if (it.track == null) 0 else it.disc ?: 1 }, { it.track })
        .then(compareBy<Song, String>(::naturalCompare) { it.fileName }).thenBy { it.path },
)

/** [a] and [b] with each run of digits compared by its value, a number spelled after Part, Chapter, Book or Disc as its digits ([spelled]), the rest without case. */
fun naturalCompare(a: String, b: String): Int {
    val x = spelled(a)
    val y = spelled(b)
    var i = 0
    var j = 0
    while (i < x.length && j < y.length) {
        val digits = x[i].isDigit()
        if (digits != y[j].isDigit()) return x[i].lowercaseChar().compareTo(y[j].lowercaseChar())
        var endA = i
        while (endA < x.length && x[endA].isDigit() == digits) endA++
        var endB = j
        while (endB < y.length && y[endB].isDigit() == digits) endB++
        val runA = x.substring(i, endA)
        val runB = y.substring(j, endB)
        val order = if (digits) {
            val valueA = runA.trimStart('0')
            val valueB = runB.trimStart('0')
            // The longer number is the bigger; of equal length, digit by digit; of one value, fewer leading zeros first.
            valueA.length.compareTo(valueB.length).takeIf { it != 0 } ?: valueA.compareTo(valueB).takeIf { it != 0 } ?: runA.length.compareTo(runB.length)
        } else {
            runA.compareTo(runB, ignoreCase = true)
        }
        if (order != 0) return order
        i = endA
        j = endB
    }
    return (x.length - i).compareTo(y.length - j).takeIf { it != 0 } ?: x.compareTo(y).takeIf { it != 0 } ?: a.compareTo(b)
}

/** [text] with each number spelled after Part, Chapter, Book or Disc ([SPELLED]) in digits: "Part IV" and "Part Four" read "Part 4". */
internal fun spelled(text: String): String = SPELLED.replace(text) { match ->
    val (word, gap, number) = match.destructured
    val value = NUMBER_WORDS.indexOf(number.lowercase(Locale.ROOT)) + 1
    word + gap + if (value > 0) value else number.uppercase(Locale.ROOT).map(ROMAN::getValue).let { roman -> roman.indices.sumOf { if (roman.getOrElse(it + 1) { 0 } > roman[it]) -roman[it] else roman[it] } }
}

private val NUMBER_WORDS: List<String> = listOf(
    "one", "two", "three", "four", "five", "six", "seven", "eight", "nine", "ten",
    "eleven", "twelve", "thirteen", "fourteen", "fifteen", "sixteen", "seventeen", "eighteen", "nineteen", "twenty",
)

private val ROMAN: Map<Char, Int> = mapOf('I' to 1, 'V' to 5, 'X' to 10, 'L' to 50)

/** A Roman numeral I to XL as a whole word, or a word one to twenty, after Part, Chapter, Book or Disc: never a word of its own ("I Am", "Mix", "Part L"). */
private val SPELLED = Regex(
    """\b(part|chapter|book|disc)([\s._-]+)((?=[ivxl]+\b)(?:xl|x{0,3})(?:ix|iv|v?i{0,3})(?!\w)|${NUMBER_WORDS.joinToString("|")})\b""",
    RegexOption.IGNORE_CASE,
)

/** A folder book's chapter title for its part [song]: its title tag, or its file name without the number in front and the extension; null when that leaves nothing. */
fun partTitle(song: Song): String? {
    val name = song.fileName.substringBeforeLast('.')
    if (song.title != name) return song.title.trim().takeIf(String::isNotEmpty)
    return name.replace(LEADING_NUMBER, "").trim().takeIf(String::isNotEmpty)
}

/** A file name's number in front and what follows it: "01 ", "01 - ", "1. ", "01_". */
private val LEADING_NUMBER = Regex("""^\d+[\s._-]*""")

/** A folder book's chapters: one per part, each as long as its file. */
fun partChapters(book: Book): List<Chapter> {
    var start = 0L
    return book.parts.map { part ->
        val end = start + part.durationMs.coerceAtLeast(0)
        Chapter(start, end, partTitle(part)).also { start = end }
    }
}

/** Where a listener is in a book: part [partIndex] (0 for a single file), [positionMs] into it. */
data class BookPlace(val partIndex: Int = 0, val positionMs: Long = 0)

/** [place] in [book]'s own time: the parts before it, then the position in its part; within the book. */
fun bookMs(book: Book, place: BookPlace): Long {
    val index = place.partIndex.coerceIn(0, book.parts.lastIndex)
    val length = book.parts[index].durationMs.coerceAtLeast(0)
    return book.partStartMs(index) + place.positionMs.coerceIn(0, length)
}

/** The chapter playing at [ms] of the book: the last one starting at or before it; -1 before the first or without chapters. */
fun chapterAt(chapters: List<Chapter>, ms: Long): Int {
    var low = 0
    var high = chapters.lastIndex
    var found = -1
    while (low <= high) {
        val mid = (low + high) ushr 1
        if (chapters[mid].startMs <= ms) {
            found = mid
            low = mid + 1
        } else {
            high = mid - 1
        }
    }
    return found
}

/** The time left from [ms] to the end of a book [durationMs] long at [speed]: what the card's "2 h 10 m left" says. */
fun leftMs(durationMs: Long, ms: Long, speed: Float): Long = ((durationMs - ms).coerceAtLeast(0) / speed.coerceAtLeast(MIN_SPEED)).toLong()

/** [ms] in whole hours and minutes for "2 h 10 m": rounded up to the next minute, so a book with seconds left still says 1 m. */
fun hoursAndMinutes(ms: Long): Pair<Int, Int> {
    val minutes = ceil(ms.coerceAtLeast(0) / MINUTE_MS.toDouble()).toLong()
    return (minutes / 60).toInt() to (minutes % 60).toInt()
}

/** What a book's card says under its author. */
sealed interface BookStatus {
    /** Never played: the whole length. */
    data class NotStarted(val totalMs: Long) : BookStatus

    /** Played: chapter [chapter] (1 up) of [chapters] when it has chapters, else null, and the time [leftMs] at its speed. */
    data class Listening(val chapter: Int?, val chapters: Int, val leftMs: Long, val progress: Float) : BookStatus

    data object Finished : BookStatus
}

/** What sets a folder book's folder and album apart in its id ([folderBookId]), and what did before PF10 ([oldFolderBookId]). */
private const val FOLDER_BOOK: String = "\u0000"
private const val OLD_FOLDER_BOOK: String = "/|"
internal const val M4B: String = ".m4b"
private const val M4A: String = ".m4a"
private const val AUDIOBOOKS: String = "Audiobooks"
private const val MINUTE_MS: Long = 60_000
private const val MIN_SPEED: Float = 0.1f

/** What [book]'s card says ([BookStatus]) as [library] reads it: finished, never played, or where it is with the time left at its speed. */
fun bookStatus(book: Book, state: BookState, library: Library): BookStatus {
    val read = state.readOf(book, library)
    if (read.finished) return BookStatus.Finished
    if (!read.started) return BookStatus.NotStarted(book.durationMs)
    val chapters = bookChapters(book, state, library)
    val at = bookMs(book, state.placeOf(book, library))
    val total = book.durationMs
    val chapter = chapterAt(chapters, at).takeIf { it >= 0 }?.plus(1)
    return BookStatus.Listening(chapter, chapters.size, leftMs(total, at, state.speedOf(book, library).speed), if (total > 0) at.toFloat() / total else 0f)
}

/**
 * The Books tab's Continue row: the book played last that is not finished; of books played at the same time, one whose
 * place plays before one at an end shown only, then one with a place in it before one at its start (R8), then the first;
 * null when there is none.
 */
fun continueBook(books: List<Book>, state: BookState, library: Library): Book? =
    books.map { it to state.readOf(it, library) }.filter { (_, read) -> read.playedAt != null && !read.finished }
        .maxWithOrNull(compareBy<Pair<Book, BookRead>>({ it.second.playedAt }, { it.second.kind != PlaceKind.END_SHOWN }, { it.second.place != BookPlace() }))?.first

/** The Books tab's order: the books played, the latest first, then the others as [books] has them (by title). */
fun booksInOrder(books: List<Book>, state: BookState, library: Library): List<Book> = books.sortedByDescending { state.entryOf(it, library)?.lastPlayedAt ?: Long.MIN_VALUE }

/**
 * The book playing, as the player shows it: its part [partIndex] playing, its [chapters] (a folder book's are its
 * parts), the [chapter] playing (-1 without chapters), and where it is in the whole book ([bookMs]).
 */
data class BookNow(val book: Book, val partIndex: Int, val chapters: List<Chapter>, val chapter: Int, val bookMs: Long)

/** The book playing in part [partIndex] at [positionMs] of it, with the chapters [state] keeps, read in [library]. */
fun bookNow(book: Book, partIndex: Int, positionMs: Long, state: BookState, library: Library): BookNow {
    val chapters = bookChapters(book, state, library)
    val at = bookMs(book, BookPlace(partIndex, positionMs))
    return BookNow(book, partIndex, chapters, chapterAt(chapters, at), at)
}

/** Where the progress bar marks the chapters of a single file [durationMs] long: each chapter's start but the first, as shares. */
fun chapterTicks(now: BookNow, durationMs: Long): List<Float> =
    if (now.book.kind != BookKind.SINGLE || durationMs <= 0) emptyList() else now.chapters.drop(1).map { (it.startMs.toFloat() / durationMs).coerceIn(0f, 1f) }

/** Where chapter [index] starts: a place in a single file, or a folder book's part from its start. */
fun chapterPlace(now: BookNow, index: Int): BookPlace = when (now.book.kind) {
    BookKind.SINGLE -> BookPlace(0, now.chapters.getOrNull(index)?.startMs ?: 0)
    BookKind.FOLDER -> BookPlace(index.coerceIn(0, now.book.parts.lastIndex), 0)
}

/** "Previous chapter": the start of the chapter playing, or within [CHAPTER_BACK_MS] of it the one before; null without chapters. */
fun previousChapter(now: BookNow): Int? {
    if (now.chapters.isEmpty()) return null
    val playing = now.chapter.coerceAtLeast(0)
    val into = now.bookMs - now.chapters[playing].startMs
    return if (into > CHAPTER_BACK_MS || playing == 0) playing else playing - 1
}

/** "Next chapter": the chapter after the one playing; null at the last or without chapters. */
fun nextChapter(now: BookNow): Int? = (now.chapter + 1).takeIf { now.chapters.isNotEmpty() && it < now.chapters.size }

/** Previous goes to the chapter before only this close to the start of the one playing, as a player's Previous does. */
const val CHAPTER_BACK_MS: Long = 3_000

/** [now] at [positionMs] of the part playing: where it is at a tap, not when the chapter last changed. */
fun bookNowAt(now: BookNow, positionMs: Long): BookNow {
    val at = now.book.partStartMs(now.partIndex) + positionMs
    return now.copy(bookMs = at, chapter = chapterAt(now.chapters, at))
}
