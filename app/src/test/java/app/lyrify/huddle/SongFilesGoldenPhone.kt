package app.lyrify.huddle

import app.lyrify.library.PlaylistsState
import app.lyrify.library.Song
import app.lyrify.library.SongRef
import app.lyrify.player.QueueBook
import app.lyrify.settings.ReceivedSongs
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.flowOf
import okio.FileSystem
import okio.Path
import okio.Path.Companion.toOkioPath
import org.junit.Assert.assertTrue
import java.io.File
import java.security.MessageDigest
import java.security.SecureRandom
import java.util.concurrent.CopyOnWriteArrayList

/** One phone of [SongFilesGoldenTest] in [root]: ids, keys, tokens, the clock and the server the same each run, so its files are too. */
internal class SongFilesGoldenPhone(val root: File, private val server: GoldenServer, private val friend: Friend) : FileFriends, FilePhone {
    val cards = ArrayList<Pair<Card, CardLyrics?>>()

    /** What friends heard at once ([post]), and the downloads queued ([receiveLater]). */
    val posts = CopyOnWriteArrayList<Message>()
    val queued = CopyOnWriteArrayList<String>()

    /** Heard in a save with the song's copy there and the book not saying so yet: KJB stopped there. */
    var afterCopy: () -> Unit = {}

    private var made = 0
    private val counting = object : SecureRandom() {
        override fun nextBytes(bytes: ByteArray) = bytes.fill((++made).toByte())
    }

    /** KJB started on this phone: a new SongFiles over the same files, reached through [fileSystem]. */
    fun files(scope: CoroutineScope, phone: FilePhone = this, fileSystem: FileSystem = FileSystem.SYSTEM) = SongFiles(
        this, server, server, phone, File(root, "received").toOkioPath(), File(root, BOOK).toOkioPath(), GoldenServer.HOST, listOf(GoldenServer.HOST),
        { NOW }, counting, scope, retryMs = listOf(1, 1, 1), fileSystem = fileSystem,
    )

    fun song(bytes: ByteArray): Song {
        val file = File(root, "Music/Paper Lantern.mp3").apply { parentFile!!.mkdirs() }.apply { writeBytes(bytes) }
        assertTrue(file.setLastModified(NOW))
        return Song(SongRef(file.path, 7), "Paper Lantern", "Kit Calloway", "Harbour Glass", null, 201_000, 1, null, null, null, "Music/HG/", null, null, bytes.size.toLong(), "audio/mpeg")
    }

    /** Every folder and file here, each file's size and SHA-256, then the book as it is; [root] left out of its paths. */
    fun snapshot(): String {
        val all = root.walkTopDown().filter { it != root }.sortedBy { it.path }.map { file ->
            val name = file.relativeTo(root).path
            if (file.isDirectory) "$name/" else if (name == BOOK) name else "$name ${file.length()} ${sha(file.readBytes())}"
        }
        return (all + "" + File(root, BOOK).readText().replace(root.path, "<root>")).joinToString("\n")
    }

    override suspend fun friends(): List<Friend> = listOf(friend)

    override suspend fun send(friendId: String, card: Card, lyrics: CardLyrics?): Boolean = cards.add(card to lyrics)

    override suspend fun post(friendId: String, wake: Boolean, make: (id: String, at: Long) -> Message): PostAnswer = PostAnswer.POSTED.also { posts += make("p", NOW) }

    override val time = ServerTime { 0 }.apply { heard(NOW) }

    override suspend fun hash(path: String, size: Long): String? = File(path).takeIf { it.length() == size }?.let { "test:" + sha(it.readBytes()) }

    override suspend fun save(part: Path, song: CardSong, ext: String, at: String?, chosen: suspend (String) -> Boolean, moved: suspend (String) -> Boolean): String? {
        val to = File(root, "saved/${song.artist} - ${song.title}.$ext")
        if (!chosen(to.path)) return null
        part.toFile().copyTo(to)
        afterCopy()
        return to.path.takeIf { moved(it) }
    }

    override fun stored(path: String): StoredSong? = StoredFile(File(path))

    override fun isFile(path: String): Boolean = File(path).isFile

    override fun arrival(part: String, size: Long, keep: Boolean, waitMs: Long, window: Int, whole: Boolean): SongArrival = Arrival(File(part), size, keep, waitMs, window, whole)

    override fun room(size: Long): Boolean = true

    override fun canSave(): Boolean = true

    override fun receiveLater(fileId: String, wifiOnly: Boolean, follow: Boolean) {
        queued += fileId
    }

    override fun sendLater(fileId: String) = Unit

    override suspend fun wifiOnly(): Boolean = false

    override suspend fun askFirst(): Boolean = true

    override suspend fun receivedSongs(): ReceivedSongs = ReceivedSongs.ALWAYS_KEEP

    override fun queues(): Flow<QueueBook?> = flowOf(QueueBook())

    override fun playlists(): Flow<PlaylistsState?> = flowOf(PlaylistsState())

    /** Answers a change that changes nothing, as the lists' store does, and no other: no list here has a friend's song. */
    override suspend fun updatePlaylists(change: (PlaylistsState) -> PlaylistsState): Boolean {
        val changed = change(PlaylistsState())
        check(changed == PlaylistsState()) { "no list here has a friend's song: $changed" }
        return true
    }

    override suspend fun scan(path: String) = Unit

    override suspend fun songs(): List<Song> = emptyList()

    override suspend fun sameAudio(paths: List<String>, hash: String): String? = null

    override suspend fun song(ref: SongRef): Song? = null

    override suspend fun lyricsOf(path: String, durationMs: Long): CardLyrics? = null

    override suspend fun lyrics(path: String, song: CardSong, lyrics: CardLyrics?) = Unit

    companion object {
        const val BOOK = "huddle-files.json"
        const val NOW = 1_700_000_000_000L

        fun sha(bytes: ByteArray): String = MessageDigest.getInstance("SHA-256").digest(bytes).joinToString("") { "%02x".format(it) }
    }
}

/** Huddle's server and its bucket for [SongFilesGoldenPhone]s: ids counted, no answer past [putsLeft] and [getsLeft], nor to an ack while not [acks]. */
internal class GoldenServer : FileServer, Bucket {
    val objects = sortedMapOf<String, ByteArray>()
    var putsLeft = Int.MAX_VALUE
    var getsLeft = Int.MAX_VALUE
    var acks = true

    /** Heard as each part arrives, by its number. */
    var onPut: (Int) -> Unit = {}
    private val sizes = LinkedHashMap<String, Long>()

    private fun parts(file: String): List<Int> = (0..((sizes.getValue(file) - 1) / Messages.FILE_PART_BYTES).toInt()).toList()

    private fun links(file: String, parts: List<Int>) = parts.map { "$file/$it" }

    override suspend fun createFile(owner: String, size: Long, recipients: List<FileRecipient>): FileMade {
        val file = "F${sizes.size + 1}".padEnd(22, 'x')
        sizes[file] = size
        return FileMade.Made(file, parts(file).size, END, links(file, parts(file)))
    }

    override suspend fun grantFile(owner: String, file: String, recipient: FileRecipient): FileGrant = FileGrant.GRANTED

    override suspend fun doneFile(owner: String, file: String): FileDone {
        val missing = parts(file).filter { "$file/$it" !in objects }
        return if (missing.isEmpty()) FileDone.Complete else FileDone.Missing(missing, links(file, missing))
    }

    override suspend fun downloadFile(file: String, token: String): FileLinks = FileLinks.Ready(sizes.getValue(file), parts(file).size, END, true, links(file, parts(file)))

    override suspend fun ackFile(file: String, token: String): Boolean = acks

    override suspend fun deleteFile(owner: String, file: String): Boolean = true

    override suspend fun put(url: String, body: ByteArray): Int? {
        onPut(url.substringAfter('/').toInt())
        if (putsLeft-- <= 0) return null
        objects[url] = body
        return 200
    }

    override suspend fun get(url: String, from: Long, to: Long): Got? {
        if (getsLeft-- <= 0) return null
        val part = objects.getValue(url)
        return Got(206, part.copyOfRange(from.toInt(), minOf(part.size.toLong(), to + 1).toInt()))
    }

    companion object {
        const val HOST = "kjb-huddle.up.railway.app"
        const val END = SongFilesGoldenPhone.NOW + 3 * 24 * 60 * 60_000L
    }
}
