package app.lyrify.downloads

import app.lyrify.books.Book
import app.lyrify.books.inAudiobooksFolder
import app.lyrify.dl.api.AudioQuality
import app.lyrify.dl.api.DlEnd
import app.lyrify.dl.api.DlFailure
import app.lyrify.dl.api.DlFile
import app.lyrify.dl.api.DlKind
import app.lyrify.dl.api.DlMeta
import app.lyrify.dl.api.DlSearchResult
import app.lyrify.dupes.AudioFile
import app.lyrify.huddle.CARD_ANSWERS
import app.lyrify.huddle.CardAnswer
import app.lyrify.huddle.CardSong
import app.lyrify.library.Library
import app.lyrify.library.song
import app.lyrify.settings.Settings
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder

/** The Downloads model in KJB: shared text to links, the folders, the store, the tags KJB writes, and the duplicate check. */
class DownloadsModelTest {
    @get:Rule
    val temp = TemporaryFolder()

    // Shared text

    @Test
    fun `a shared link is found inside the words around it`() {
        assertEquals(listOf("https://youtu.be/abc123?si=x9"), ShareLinks.parse("Listen to this! https://youtu.be/abc123?si=x9"))
        assertEquals(listOf("https://video.example.com/watch?v=abc"), ShareLinks.parse("(https://video.example.com/watch?v=abc)."))
        assertEquals(listOf("https://video.example.com/v/1"), ShareLinks.parse("\"https://video.example.com/v/1\", shared via an app"))
        assertEquals(listOf("http://short.example/x"), ShareLinks.parse("HTTP://short.example/x isn't it great?").map { it.lowercase() })
        assertEquals(listOf("https://video.example.com/v/2"), ShareLinks.parse("Paper Lantern\nhttps://video.example.com/v/2…"))
    }

    @Test
    fun `several links come in order, each once`() {
        assertEquals(
            listOf("https://video.example.com/a", "https://video.example.com/b"),
            ShareLinks.parse("first https://video.example.com/a then https://video.example.com/b and https://video.example.com/a again"),
        )
    }

    @Test
    fun `text without a usable link gives none`() {
        listOf(null, "", "   ", "no link here", "https://", "http:// spaced.example", "ftp://files.example.com/x", "javascript:alert(1)", "www.example.com/v")
            .forEach { assertEquals("$it", emptyList<String>(), ShareLinks.parse(it)) }
        assertEquals(emptyList<String>(), ShareLinks.parse("https://user:pw@video.example.com/v"))
    }

    @Test
    fun `only a share is read, and only its first few kilobytes`() {
        assertEquals(listOf("https://video.example.com/a"), ShareLinks.fromShare("android.intent.action.SEND", "see https://video.example.com/a", null))
        assertEquals(listOf("https://video.example.com/b"), ShareLinks.fromShare("android.intent.action.SEND", null, "https://video.example.com/b"))
        assertEquals(emptyList<String>(), ShareLinks.fromShare("android.intent.action.VIEW", "https://video.example.com/a", null))
        assertEquals(emptyList<String>(), ShareLinks.fromShare(null, "https://video.example.com/a", null))
        val late = "x".repeat(ShareLinks.MAX_SHARED_CHARS) + " https://video.example.com/late"
        assertEquals(emptyList<String>(), ShareLinks.fromShare("android.intent.action.SEND", late, null))
    }

    // Folders

    @Test
    fun `a saved file takes only an extension KJB knows, else its kind's`() {
        assertEquals("mp3", DownloadFolders.extension("Paper Lantern.MP3", DlKind.AUDIO))
        assertEquals("opus", DownloadFolders.extension("Paper Lantern.opus", DlKind.AUDIO))
        assertEquals("m4a", DownloadFolders.extension("Paper Lantern.m4a", DlKind.AUDIO))
        assertEquals("webm", DownloadFolders.extension("Clip.webm", DlKind.VIDEO))
        assertEquals("mkv", DownloadFolders.extension("Clip.mkv", DlKind.VIDEO))
        assertEquals("mp3", DownloadFolders.extension("Paper Lantern.exe", DlKind.AUDIO))
        assertEquals("mp4", DownloadFolders.extension("Clip", DlKind.VIDEO))
        assertEquals("mp3", DownloadFolders.extension("a.mp3/../../b", DlKind.AUDIO))
    }

    @Test
    fun `a download folder is a plain path in a top folder its kind may use`() {
        assertTrue(DownloadFolders.valid("Music/KJB Downloads", DlKind.AUDIO))
        assertTrue(DownloadFolders.valid("Music/VidGrab", DlKind.AUDIO))
        assertTrue(DownloadFolders.valid("Download/KJB Downloads", DlKind.AUDIO))
        assertTrue(DownloadFolders.valid("Movies/KJB Downloads", DlKind.VIDEO))
        listOf("", "/Music/x", "Music/../Android", "Music/./x", "Movies/x", "Android/data/x", "Music//x", "Music/a:b", "Music/" + "x".repeat(70), "Music/a/b/c/d/e")
            .forEach { assertFalse(it, DownloadFolders.valid(it, DlKind.AUDIO)) }
        assertFalse(DownloadFolders.valid("Music/KJB Downloads", DlKind.VIDEO))
    }

    @Test
    fun `songs are never saved where books are found by their folder alone, so a download is never a book by it`() {
        listOf("Audiobooks/KJB Downloads", "Music/Audiobooks", "Download/audiobooks/New", "Podcasts/AUDIOBOOKS")
            .forEach { assertFalse(it, DownloadFolders.valid(it, DlKind.AUDIO)) }
        assertTrue(DownloadFolders.valid("Podcasts/KJB Downloads", DlKind.AUDIO))
        // A folder stored before this rule reads as the usual one.
        assertEquals(DownloadFolders.AUDIO, DownloadsJson.decode("""{"settings":{"audioFolder":"Audiobooks/Saved"}}""")?.settings?.audioFolder)
        // A song saved in the usual folder is music.
        val saved = song("${DownloadFolders.AUDIO}/Paper Lantern.mp3")
        assertFalse(inAudiobooksFolder(saved.folder))
        assertEquals(emptyList<Book>(), Library.of(listOf(saved), Settings()).books)
    }

    @Test
    fun `a build that changes only its test folder saves every download there`() {
        val settings = DownloadSettings()
        assertEquals("/storage/emulated/0/Music/KJB Downloads", DownloadFolders.absolute(settings, DlKind.AUDIO, "/storage/emulated/0", testFolderOnly = false))
        assertEquals("/storage/emulated/0/Movies/KJB Downloads", DownloadFolders.absolute(settings, DlKind.VIDEO, "/storage/emulated/0", testFolderOnly = false))
        assertEquals("/storage/emulated/0/Music/KJB test/Music/KJB Downloads", DownloadFolders.absolute(settings, DlKind.AUDIO, "/storage/emulated/0", testFolderOnly = true))
        assertEquals("/storage/emulated/0/Music/KJB test/Movies/KJB Downloads", DownloadFolders.absolute(settings, DlKind.VIDEO, "/storage/emulated/0", testFolderOnly = true))
    }

    @Test
    fun `a file's name is the add-on's, made safe and free in its folder`() {
        assertEquals("The Quiet Hours - Paper Lantern.mp3", DownloadFolders.safeName("The Quiet Hours - Paper Lantern.mp3", "mp3"))
        assertEquals("AC_DC - Live_ Paper.mp3", DownloadFolders.safeName("AC/DC - Live: Paper.mp3", "mp3"))
        assertEquals("_.hidden.mp4", DownloadFolders.safeName("../.hidden.mp4", "mp4"))
        assertEquals("download.m4a", DownloadFolders.safeName("   .m4a", "m4a"))
        // Counted as the disk counts a name, in UTF-8 bytes, with room for " (99)" and a hidden ".part" (c5); never half a character.
        assertEquals("\uD83C\uDFB5".repeat(50) + ".mp3", DownloadFolders.safeName("\uD83C\uDFB5".repeat(100) + ".mp3", "mp3"))
        val long = DownloadFolders.safeName("\u7D19".repeat(200) + ".opus", "opus")
        assertTrue(".${long.substringBeforeLast('.')} (99).opus.part".toByteArray().size <= 255)
        val folder = temp.newFolder("Music", "KJB Downloads")
        folder.resolve("Paper Lantern.mp3").writeText("x")
        folder.resolve("Paper Lantern (2).mp3").writeText("x")
        assertEquals("Paper Lantern (3).mp3", DownloadFolders.free(folder, "Paper Lantern.mp3").name)
        assertEquals("Glass Tide.mp3", DownloadFolders.free(folder, "Glass Tide.mp3").name)
    }

    // The store

    private val item = DownloadItem(
        key = "d1a2b3",
        url = "https://video.example.com/watch?v=abc",
        kind = DlKind.AUDIO,
        audio = AudioQuality.MP3_320,
        height = null,
        originalLanguage = true,
        title = "Paper Lantern",
        artist = "The Quiet Hours",
        thumbnail = null,
        durationSec = 214,
        addedAt = 1_800_000_000_000,
        state = DownloadState.Queued,
    )

    @Test
    fun `downloads and settings read back as written, a running one as queued again`() {
        val memory = DownloadsMemory(
            settings = DownloadSettings(audioQuality = AudioQuality.ORIGINAL, audioFolder = "Music/VidGrab", warnDuplicates = false),
            items = listOf(
                item,
                item.copy(key = "d2", state = DownloadState.Running),
                item.copy(key = "d3", state = DownloadState.Failed(DownloadFailure.OFFLINE)),
                item.copy(key = "d4", state = DownloadState.Done("/storage/emulated/0/Music/KJB Downloads/Paper Lantern.mp3", 1_800_000_100_000, copyOf = "/storage/emulated/0/Music/old.mp3")),
            ),
        )

        val read = checkNotNull(DownloadsJson.decode(DownloadsJson.encode(memory)))

        assertEquals(memory.settings, read.settings)
        assertEquals(listOf(DownloadState.Queued, DownloadState.Queued, memory.items[2].state, memory.items[3].state), read.items.map { it.state })
    }

    @Test
    fun `an unreadable item is dropped, an unreadable field reads as its default, and junk is not read`() {
        val text = """{"version":1,"settings":{"audioQuality":"FLAC","audioFolder":"../etc","videoFolder":"Movies/Mine"},"items":[{"key":"x"},""" +
            DownloadsJson.encodeItem(item) + "]}"

        val read = checkNotNull(DownloadsJson.decode(text))

        assertEquals(AudioQuality.MP3_320, read.settings.audioQuality)
        assertEquals(DownloadSettings().audioFolder, read.settings.audioFolder)
        assertEquals("Movies/Mine", read.settings.videoFolder)
        assertEquals(listOf(item), read.items)
        assertNull(DownloadsJson.decode("not json"))
    }

    @Test
    fun `a playlist's song reads back with its playlist, and one stored before playlists has none`() {
        val song = item.copy(key = "d5", playlist = DownloadPlaylist("p1", "Harbour Nights"))

        assertEquals(listOf(song), DownloadsJson.decode(DownloadsJson.encode(DownloadsMemory(items = listOf(song))))?.items)
        // KJB 3.1's own item, written before a download could be a playlist's song.
        val stored = """{"key":"d1a2b3","url":"https://video.example.com/watch?v=abc","kind":"AUDIO","audio":"MP3_320","height":null,""" +
            """"originalLanguage":true,"title":"Paper Lantern","artist":"The Quiet Hours","thumbnail":null,"durationSec":214,"addedAt":1800000000000,"state":{"type":"queued"}}"""
        assertEquals(listOf(item), DownloadsJson.decode("""{"version":1,"items":[$stored]}""")?.items)
    }

    // A playlist, saved song by song

    private val songs = listOf(
        DlSearchResult("https://www.youtube.com/watch?v=abc123def45", "Paper Lantern", "Paper Harbour", 214, "https://img.example.com/a.jpg"),
        DlSearchResult("https://www.youtube.com/watch?v=ghi789jkl01", "Glass Tide", "Paper Harbour", 163),
    )

    @Test
    fun `a playlist's songs are queued as downloads of their own, its first song first`() {
        val playlist = DownloadPlaylist("p1", "Harbour Nights")
        val before = DownloadsMemory(DownloadSettings(audioQuality = AudioQuality.MP3_V0, originalLanguage = false), listOf(item))
        var made = 0
        // Added after the one already waiting, as the sheet adds them.
        val now = item.addedAt + 60_000

        val after = before.queue(songs, DlKind.AUDIO, height = null, audio = null, playlist = playlist, now = now) { "k${++made}" }

        // Each its own: its own key, link, names, cover and length, Settings' quality and language, its playlist named; on
        // the list newest first, the playlist in its own order.
        assertEquals(
            listOf(
                DownloadItem("k1", songs[0].url, DlKind.AUDIO, AudioQuality.MP3_V0, null, false, "Paper Lantern", "Paper Harbour", "https://img.example.com/a.jpg", 214, now, DownloadState.Queued, playlist),
                DownloadItem("k2", songs[1].url, DlKind.AUDIO, AudioQuality.MP3_V0, null, false, "Glass Tide", "Paper Harbour", null, 163, now, DownloadState.Queued, playlist),
                item,
            ),
            after.items,
        )
        // The queue runs the one waiting before first, then the playlist in its order.
        val run = generateSequence(after) { memory -> memory.next()?.let { next -> memory.copy(items = memory.items - next) } }.mapNotNull { it.next()?.key }.toList()
        assertEquals(listOf(item.key, "k1", "k2"), run)
    }

    @Test
    fun `the queue runs the download added first, also one queued again by Retry, and nothing once none waits`() {
        val older = item.copy(key = "old", addedAt = 1, state = DownloadState.Failed(DownloadFailure.OFFLINE))
        val newer = item.copy(key = "new", addedAt = 5)

        assertEquals("new", DownloadsMemory(items = listOf(newer, older)).next()?.key)
        assertEquals("old", DownloadsMemory(items = listOf(newer, older.copy(state = DownloadState.Queued))).next()?.key)
        assertNull(DownloadsMemory(items = listOf(newer.copy(state = DownloadState.Running), older)).next())
    }

    @Test
    fun `the sheet's own quality, or a video's height, goes to every song, and one song is a download of no playlist`() {
        val memory = DownloadsMemory(DownloadSettings(audioQuality = AudioQuality.MP3_V0))

        assertEquals(listOf(AudioQuality.MP3_192, AudioQuality.MP3_192), memory.queue(songs, DlKind.AUDIO, null, AudioQuality.MP3_192, null, 7) { "k" }.items.map { it.audio })
        assertEquals(listOf(720, 720), memory.queue(songs, DlKind.VIDEO, 720, null, null, 7) { "k" }.items.map { it.height })
        val one = memory.queue(songs.take(1), DlKind.AUDIO, null, null, null, 7) { "k1" }.items.single()
        assertNull(one.playlist)
        assertEquals("Paper Lantern" to "Paper Harbour", one.title to one.artist)
    }

    @Test
    fun `a download saved for a friend's song keeps that song and reads back with it, and a new one is for none`() {
        val card = CardSong("Paper Lantern", "Glass Rooms", "Harbour Glass", 201_000)
        // Changed on purpose (fx13): Huddle's Search on YouTube is gone, so a new download is never a friend's song's; one
        // saved for it before still reads back with it, so their card plays it.
        val one = DownloadsMemory().queue(songs.take(1), DlKind.AUDIO, null, null, null, 7) { "k1" }.items.single()
        assertNull(one.card)
        val saved = one.copy(card = card)
        assertEquals(listOf(saved), DownloadsJson.decode(DownloadsJson.encode(DownloadsMemory(items = listOf(saved))))?.items)
    }

    @Test
    fun `an answer to Is this the song is kept, the newest for a song and a copy, apart from the list, and reads back (item 142)`() {
        val card = CardSong("Paper Lantern", "Glass Rooms", "Harbour Glass", 201_000)

        val memory = DownloadsMemory().answered(card, "Music/a.mp3", yes = false).answered(card, "Music/b.mp3", yes = true).answered(card, "Music/a.mp3", yes = true)

        assertEquals(listOf(CardAnswer(card, "Music/a.mp3", yes = true), CardAnswer(card, "Music/b.mp3", yes = true)), memory.answers)
        assertEquals(memory, DownloadsJson.decode(DownloadsJson.encode(memory)))
        // The list's cap and Cancel leave them; their own keeps the newest.
        assertEquals(memory.answers, memory.capped().answers)
        val many = (1..CARD_ANSWERS + 5).fold(DownloadsMemory()) { kept, at -> kept.answered(card, "Music/$at.mp3", yes = false) }
        assertEquals((CARD_ANSWERS + 5 downTo 6).map { "Music/$it.mp3" }, many.capped().answers.map { it.path })
        // A downloads.json from before KJB 4.2 has none.
        assertEquals(emptyList<CardAnswer>(), DownloadsJson.decode("""{"version":1,"settings":{},"items":[]}""")?.answers)
    }

    @Test
    fun `a playlist counts its songs saved, not saved and still to come, and its rest is only those still to come`() {
        val playlist = DownloadPlaylist("p1", "Harbour Nights")
        val items = listOf(
            item.copy(key = "a", state = DownloadState.Done("/x/a.mp3", 1), playlist = playlist),
            item.copy(key = "b", state = DownloadState.Failed(DownloadFailure.NOT_FOUND), playlist = playlist),
            item.copy(key = "c", state = DownloadState.Running, playlist = playlist),
            item.copy(key = "d", state = DownloadState.Queued, playlist = playlist),
            // Another save of the same playlist is another playlist, and a song alone is none.
            item.copy(key = "e", state = DownloadState.Queued, playlist = DownloadPlaylist("p2", "Harbour Nights")),
            item.copy(key = "f", state = DownloadState.Queued),
        )

        val count = playlist.count(items)

        assertEquals(DownloadPlaylist.Count(saved = 1, failed = 1, total = 4), count)
        assertEquals(2, count.active)
        assertEquals(listOf("c", "d"), playlist.rest(items))
    }

    @Test
    fun `Cancel stops only what is still to come, and the rest of a playlist with it, also from a song that just ended`() {
        val playlist = DownloadPlaylist("p1", "Harbour Nights")
        val memory = DownloadsMemory(
            items = listOf(
                item.copy(key = "a", state = DownloadState.Done("/x/a.mp3", 1), playlist = playlist),
                item.copy(key = "b", state = DownloadState.Failed(DownloadFailure.NOT_FOUND), playlist = playlist),
                item.copy(key = "c", state = DownloadState.Running, playlist = playlist),
                item.copy(key = "d", state = DownloadState.Queued, playlist = playlist),
                item.copy(key = "e", state = DownloadState.Queued, playlist = DownloadPlaylist("p2", "Harbour Nights")),
                item.copy(key = "f", state = DownloadState.Queued),
            ),
        )

        // A song's own Cancel.
        assertEquals(setOf("c"), memory.cancelling("c", rest = false))
        assertEquals(setOf("f"), memory.cancelling("f", rest = true))
        // The playlist's Cancel, and the notification's, which may still name the song that just ended.
        assertEquals(setOf("c", "d"), memory.cancelling("d", rest = true))
        assertEquals(setOf("c", "d"), memory.cancelling("a", rest = true))
        // A song that ended stays on the list, saved or not, and one already gone is nothing.
        assertEquals(emptySet<String>(), memory.cancelling("a", rest = false))
        assertEquals(emptySet<String>(), memory.cancelling("b", rest = false))
        assertEquals(emptySet<String>(), memory.cancelling("gone", rest = true))
    }

    @Test
    fun `the store keeps every download under way and the newest 200 of the rest`() {
        val done = (1..250).map { item.copy(key = "h$it", addedAt = it.toLong(), state = DownloadState.Done("/x/$it.mp3", it.toLong())) }
        val live = listOf(item.copy(key = "q1", addedAt = 0))

        val kept = DownloadsMemory(items = live + done).capped()

        assertEquals(201, kept.items.size)
        assertTrue(kept.items.any { it.key == "q1" })
        assertTrue(kept.items.none { it.key == "h50" })
        assertTrue(kept.items.any { it.key == "h51" })
    }

    @Test
    fun `the store file survives a save and a reload, and a missing file is an empty store`() {
        val store = DownloadsStore(temp.root.resolve("downloads.json"))
        assertEquals(DownloadsMemory(), store.load())

        assertTrue(store.save(DownloadsMemory(items = listOf(item))))

        assertEquals(listOf(item), DownloadsStore(temp.root.resolve("downloads.json")).load().items)
    }

    @Test
    fun `failures from the add-on read as KJB's own, a site that changed by whether the downloader was updated`() {
        assertEquals(DownloadFailure.SITE_CHANGED, DownloadFailure.of(DlEnd.Failed(DlFailure.SITE_CHANGED, updated = true)))
        assertEquals(DownloadFailure.SITE_CHANGED_NEWEST, DownloadFailure.of(DlEnd.Failed(DlFailure.SITE_CHANGED, updated = false)))
        assertEquals(DownloadFailure.BLOCKED, DownloadFailure.of(DlEnd.Failed(DlFailure.BLOCKED)))
        assertEquals(DownloadFailure.BLOCKED, DownloadFailure.of(DlEnd.Failed(DlFailure.BLOCKED, updated = true)))
        assertEquals(DownloadFailure.AGE_RESTRICTED, DownloadFailure.of(DlEnd.Failed(DlFailure.AGE_RESTRICTED)))
        assertEquals(DownloadFailure.UNKNOWN, DownloadFailure.of(DlEnd.Failed(DlFailure.REFUSED)))
        assertEquals(DownloadFailure.NO_ROOM, DownloadFailure.of(DlEnd.Failed(DlFailure.NO_ROOM, updated = true)))
    }

    @Test
    fun `a playlist's own link an older KJB's download still holds, private or gone, reads as nothing found`() {
        assertEquals(DownloadFailure.NOT_FOUND, DownloadFailure.of(DlEnd.Failed(DlFailure.PRIVATE_PLAYLIST)))
    }

    @Test
    fun `a download that failed before KJB told a site that changed by the update still reads with the updated words`() {
        val stored = DownloadsJson.encodeItem(item.copy(state = DownloadState.Failed(DownloadFailure.SITE_CHANGED)))

        assertEquals(DownloadState.Failed(DownloadFailure.SITE_CHANGED), DownloadsJson.decode("""{"version":1,"items":[$stored]}""")?.items?.single()?.state)
    }

    // The tags KJB writes

    @Test
    fun `KJB writes yt-dlp's tags, the sheet's names where yt-dlp made none, and a year only when it is one`() {
        val file = DlFile("x.mp3", 10, meta = DlMeta(title = "Paper Lantern", artist = "The Quiet Hours", album = "Paper Lantern", albumArtist = "The Quiet Hours", year = "2019", genre = "Folk"))

        assertEquals(
            mapOf(
                "TITLE" to listOf("Paper Lantern"),
                "ARTIST" to listOf("The Quiet Hours"),
                "ALBUM" to listOf("Paper Lantern"),
                "ALBUMARTIST" to listOf("The Quiet Hours"),
                "DATE" to listOf("2019"),
                "GENRE" to listOf("Folk"),
            ),
            DownloadTags.fields(item.copy(title = "Other", artist = "Someone"), file),
        )
        assertEquals(
            mapOf("TITLE" to listOf("Glass Tide"), "ARTIST" to listOf("Neon Orchard")),
            DownloadTags.fields(item.copy(title = "Glass Tide", artist = "Neon Orchard"), file.copy(meta = DlMeta(year = "20190314"))),
        )
    }

    // Duplicates

    private fun song(id: Long, title: String, artist: String?, seconds: Int) =
        AudioFile(id, "/storage/emulated/0/Music/$id.mp3", "Music/", "$id.mp3", title, artist, null, seconds * 1000L, 5_000_000)

    @Test
    fun `a song already on the phone is found by KJB's Duplicates rules, length within two seconds`() {
        val library = listOf(song(1, "Paper Lantern", "The Quiet Hours", 214), song(2, "Glass Tide", "Neon Orchard", 180))

        assertEquals(1L, DuplicateCheck.copyOf(DuplicateCheck.Candidate("Paper Lantern", "The Quiet Hours", 215_000), library)?.id)
        assertEquals(1L, DuplicateCheck.copyOf(DuplicateCheck.Candidate("Paper Lantern (Official Video)", "The Quiet Hours", 213_500), library)?.id)
        assertNull(DuplicateCheck.copyOf(DuplicateCheck.Candidate("Paper Lantern", "The Quiet Hours", 300_000), library))
        assertNull(DuplicateCheck.copyOf(DuplicateCheck.Candidate("Paper Lantern (Live)", "The Quiet Hours", 214_000), library))
        // Quick info has no length yet: nothing to compare.
        assertNull(DuplicateCheck.copyOf(DuplicateCheck.Candidate("Paper Lantern", "The Quiet Hours", 0), library))
    }

    @Test
    fun `a saved download is not its own copy`() {
        val saved = song(9, "Paper Lantern", "The Quiet Hours", 214)

        assertNull(DuplicateCheck.copyOf(saved, listOf(saved, song(2, "Glass Tide", "Neon Orchard", 180))))
        assertEquals(1L, DuplicateCheck.copyOf(saved, listOf(saved, song(1, "Paper Lantern", "The Quiet Hours", 213)))?.id)
    }
}
