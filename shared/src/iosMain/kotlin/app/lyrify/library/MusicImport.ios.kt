@file:OptIn(BetaInteropApi::class, ExperimentalForeignApi::class, ExperimentalObjCRefinement::class)

package app.lyrify.library

import app.lyrify.phoneLog
import app.lyrify.player.AppTasks
import app.lyrify.player.BackgroundTasks
import kotlinx.atomicfu.atomic
import kotlinx.cinterop.BetaInteropApi
import kotlinx.cinterop.ByteVar
import kotlinx.cinterop.CFunction
import kotlinx.cinterop.COpaquePointer
import kotlinx.cinterop.CPointer
import kotlinx.cinterop.ExperimentalForeignApi
import kotlinx.cinterop.ObjCObjectVar
import kotlinx.cinterop.addressOf
import kotlinx.cinterop.alloc
import kotlinx.cinterop.allocArray
import kotlinx.cinterop.cstr
import kotlinx.cinterop.invoke
import kotlinx.cinterop.memScoped
import kotlinx.cinterop.ptr
import kotlinx.cinterop.readBytes
import kotlinx.cinterop.reinterpret
import kotlinx.cinterop.toKString
import kotlinx.cinterop.usePinned
import kotlinx.cinterop.value
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.IO
import kotlinx.coroutines.Job
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.launch
import kotlinx.coroutines.suspendCancellableCoroutine
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeoutOrNull
import okio.FileSystem
import okio.IOException
import okio.Path
import platform.AVFoundation.AVAssetExportPresetAppleM4A
import platform.AVFoundation.AVAssetExportPresetPassthrough
import platform.AVFoundation.AVAssetExportSession
import platform.AVFoundation.AVAssetExportSessionStatusCompleted
import platform.AVFoundation.AVAssetTrack
import platform.AVFoundation.AVAsynchronousKeyValueLoadingProtocol
import platform.AVFoundation.AVErrorDiskFull
import platform.AVFoundation.AVErrorOperationInterrupted
import platform.AVFoundation.AVErrorUnknown
import platform.AVFoundation.AVFileTypeAppleM4A
import platform.AVFoundation.AVFoundationErrorDomain
import platform.AVFoundation.AVKeyValueStatusLoaded
import platform.AVFoundation.AVMediaTypeAudio
import platform.AVFoundation.AVMetadataIdentifieriTunesMetadataAlbum
import platform.AVFoundation.AVMetadataIdentifieriTunesMetadataAlbumArtist
import platform.AVFoundation.AVMetadataIdentifieriTunesMetadataArtist
import platform.AVFoundation.AVMetadataIdentifieriTunesMetadataCoverArt
import platform.AVFoundation.AVMetadataIdentifieriTunesMetadataDiscNumber
import platform.AVFoundation.AVMetadataIdentifieriTunesMetadataLyrics
import platform.AVFoundation.AVMetadataIdentifieriTunesMetadataReleaseDate
import platform.AVFoundation.AVMetadataIdentifieriTunesMetadataSongName
import platform.AVFoundation.AVMetadataIdentifieriTunesMetadataTrackNumber
import platform.AVFoundation.AVMetadataIdentifieriTunesMetadataUserGenre
import platform.AVFoundation.AVMetadataItem
import platform.AVFoundation.AVMutableMetadataItem
import platform.AVFoundation.AVURLAsset
import platform.AVFoundation.cancelLoading
import platform.AVFoundation.formatDescriptions
import platform.AVFoundation.key
import platform.AVFoundation.keySpace
import platform.AVFoundation.lyrics
import platform.AVFoundation.metadata
import platform.AVFoundation.stringValue
import platform.AVFoundation.supportedFileTypes
import platform.AVFoundation.tracksWithMediaType
import platform.CoreAudioTypes.kAudioFormatLinearPCM
import platform.CoreFoundation.CFRelease
import platform.CoreFoundation.CFRetain
import platform.CoreFoundation.CFStringRef
import platform.CoreMedia.CMFormatDescriptionGetMediaSubType
import platform.CoreMedia.kCMMetadataBaseDataType_JPEG
import platform.CoreMedia.kCMMetadataBaseDataType_PNG
import platform.CoreMedia.kCMMetadataBaseDataType_RawData
import platform.Foundation.CFBridgingRelease
import platform.Foundation.CFBridgingRetain
import platform.Foundation.NSCocoaErrorDomain
import platform.Foundation.NSData
import platform.Foundation.NSDate
import platform.Foundation.NSError
import platform.Foundation.NSFileAccessIntent
import platform.Foundation.NSFileCoordinator
import platform.Foundation.NSFileCoordinatorReadingWithoutChanges
import platform.Foundation.NSFileCreationDate
import platform.Foundation.NSFileManager
import platform.Foundation.NSFileType
import platform.Foundation.NSFileTypeDirectory
import platform.Foundation.NSFileTypeRegular
import platform.Foundation.NSFileWriteOutOfSpaceError
import platform.Foundation.NSNumber
import platform.Foundation.NSOperationQueue
import platform.Foundation.NSPOSIXErrorDomain
import platform.Foundation.NSString
import platform.Foundation.NSURL
import platform.Foundation.NSURLIsDirectoryKey
import platform.Foundation.NSUnderlyingErrorKey
import platform.Foundation.URLByResolvingSymlinksInPath
import platform.Foundation.create
import platform.Foundation.lastPathComponent
import platform.MediaPlayer.MPMediaItem
import platform.MediaPlayer.MPMediaLibrary
import platform.MediaPlayer.MPMediaLibraryAuthorizationStatusAuthorized
import platform.MediaPlayer.MPMediaLibraryAuthorizationStatusRestricted
import platform.MediaPlayer.MPMediaQuery
import platform.UIKit.UIBackgroundTaskInvalid
import platform.UniformTypeIdentifiers.UTType
import platform.UniformTypeIdentifiers.UTTypeImage
import platform.UniformTypeIdentifiers.UTTypeSourceCode
import platform.UniformTypeIdentifiers.UTTypeText
import platform.UniformTypeIdentifiers.conformsToType
import platform.darwin.NSObject
import platform.posix.ENOSPC
import platform.posix.RTLD_DEFAULT
import platform.posix.dlsym
import platform.posix.errno
import platform.posix.strerror
import kotlin.coroutines.resume
import kotlin.experimental.ExperimentalObjCRefinement
import kotlin.native.HiddenFromObjC

/** A song of the Music app. [id] is the Music app's own. Its [audio] is null for a protected song or one not on this iPhone, which can't be added (S-6). */
@HiddenFromObjC
class MusicAppSong(val id: ULong, val title: String?, val artist: String?, val lengthMs: Long, val audio: NSURL?)

/** Music being added, or how that ended until the person has seen it ([MusicImport.seen]). */
@HiddenFromObjC
sealed interface Adding {
    /** [done] songs [of] all; [of] is 0 while iOS brings their files here. */
    data class Running(val done: Int, val of: Int) : Adding

    data class Ended(val imported: Imported, val stopped: Boolean) : Adding
}

/**
 * Copies music from the Files app and the Music app into [library]'s folder (design 6.4), one import at a time and in the
 * library's own scope, so it goes on whatever screen is open. Nothing outside the folder is changed. With KJB left it goes
 * on for as long as iOS lets it ([moreTime], asked for at the start and with each song), then waits for KJB to be in front again. [fetch] asks
 * iOS for a file, whatever it is: one still in iCloud or with another app is brought here first.
 */
@HiddenFromObjC
class MusicImport internal constructor(private val library: IosLibraryGraph, private val fetch: suspend (NSURL) -> Unit = ::download, private val moreTime: () -> () -> Unit = { backgroundTime() }) {
    private val manager = NSFileManager.defaultManager
    private val state = MutableStateFlow<Adding?>(null)
    private var job: Job? = null

    val adding: StateFlow<Adding?> = state.asStateFlow()

    /** Adds the files and folders a document picker gave. Called while it gives them, and may read them from then until the import has ended. */
    fun addFiles(urls: List<NSURL>) {
        val opened = urls.filter { it.startAccessingSecurityScopedResource() }
        start({ opened.forEach { it.stopAccessingSecurityScopedResource() } }) { files(urls, it) }
    }

    /** Adds [songs] of the Music app. */
    fun addSongs(songs: List<MusicAppSong>) = start { songs(songs, it) }

    /** Ends the import; the songs already in stay. */
    fun stop() {
        job?.cancel()
    }

    /** The person has seen how the last import ended. */
    fun seen() {
        state.value.let { if (it is Adding.Ended) state.compareAndSet(it, null) }
    }

    /** [close] runs once [import] has ended, or at once if another is running. */
    internal fun start(close: () -> Unit = {}, import: suspend (onSong: (Int, Int, Imported) -> Unit) -> Imported) {
        if (state.value is Adding.Running) return close()
        state.value = Adding.Running(0, 0)
        var soFar = Imported(emptyList(), emptyList(), emptyList(), emptyList())
        var endTime = moreTime()
        job = library.scope.launch {
            soFar = import { done, of, added ->
                soFar = added
                state.value = Adding.Running(done, of)
                val last = endTime
                endTime = moreTime()
                last()
            }
        }.also { running ->
            running.invokeOnCompletion { cause ->
                endTime()
                close()
                state.value = Adding.Ended(soFar, stopped = cause is CancellationException)
            }
        }
    }

    /** What is already in KJB's folder stays as it is. */
    internal suspend fun files(urls: List<NSURL>, onSong: (Int, Int, Imported) -> Unit = { _, _, _ -> }): Imported {
        val unread = mutableListOf<String>()
        var full = false
        var uncounted = false
        val picked = withContext(Dispatchers.IO) {
            urls.flatMap { url ->
                try {
                    // The first with no room ends the import, as in importFiles: what was picked after it isn't asked for.
                    if (full) throw NoRoomException()
                    fetch(url)
                    list(checkNotNull(url.URLByResolvingSymlinksInPath?.path), emptyList(), unread)
                } catch (_: NoRoomException) {
                    full = true
                    // A folder's songs can be counted only once iOS has brought it here.
                    if ((url.promisedItemResourceValuesForKeys(listOf(NSURLIsDirectoryKey), null)?.get(NSURLIsDirectoryKey) as? NSNumber)?.boolValue != false) {
                        uncounted = true
                        emptyList()
                    } else {
                        val path = checkNotNull(url.URLByResolvingSymlinksInPath?.path)
                        listOf(Picked(path.substringBeforeLast('/'), path.substringAfterLast('/')) { throw NoRoomException() })
                    }
                } catch (e: IOException) {
                    unread += url.lastPathComponent.orEmpty() // told of by name in [Imported.failed]
                    emptyList()
                }
            }
        }
        fun whole(added: Imported) = added.copy(failed = unread + added.failed, noRoom = added.noRoom.takeUnless { uncounted })
        return whole(add(picked) { done, of, soFar -> onSong(done, of, whole(soFar)) })
    }

    /** The Music app's songs by name, after asking for permission the first time; null without it. */
    suspend fun musicApp(): List<MusicAppSong>? {
        val allowed = suspendCancellableCoroutine { done -> MPMediaLibrary.requestAuthorization { done.resume(it == MPMediaLibraryAuthorizationStatusAuthorized) } }
        if (!allowed) return null
        return withContext(Dispatchers.IO) { MPMediaQuery.songsQuery().items.orEmpty().filterIsInstance<MPMediaItem>()
            .map { item -> MusicAppSong(item.persistentID, item.title, item.artist, (item.playbackDuration * 1_000).toLong(), item.assetURL.takeUnless { item.isCloudItem() || item.hasProtectedAsset() }) } }
    }

    /** Whether the person can't give that permission themselves: Screen Time or a company holds the switch. */
    fun restricted(): Boolean = MPMediaLibrary.authorizationStatus() == MPMediaLibraryAuthorizationStatusRestricted

    /**
     * Named "Artist - Title" as received songs are. Told from others by its id and its length: iOS keeps the id only while the
     * song's sync stays on, and a file put in another's place in the Music app keeps the old one's. Nor does it count once
     * the file here has another size. A song that comes in twice is better than one wrongly taken for another.
     */
    private suspend fun songs(songs: List<MusicAppSong>, onSong: (Int, Int, Imported) -> Unit): Imported = add(songs.map { song ->
        Picked(song.id.toString(), "${listOfNotNull(song.artist, song.title).joinToString(" - ")}.m4a", origin = "${song.id} ${song.lengthMs}") { path ->
            export(AVURLAsset(uRL = song.audio ?: throw IOException("protected or not on this iPhone"), options = null), path, song.title, song.artist)
        }
    }, onSong)

    private suspend fun add(picked: List<Picked>, onSong: (Int, Int, Imported) -> Unit): Imported = try {
        library.source.importFiles(picked, onSong)
    } finally {
        library.repository.refresh()
    }

    /**
     * The file at [path], or every file in the folder there, to be kept in [folders]. Hidden ones and links are left out, and
     * the name of what can't be read goes to [unread].
     */
    private suspend fun list(path: String, folders: List<String>, unread: MutableList<String>): List<Picked> {
        currentCoroutineContext().ensureActive()
        val own = checkNotNull(NSURL.fileURLWithPath(library.folder.toString()).URLByResolvingSymlinksInPath?.path)
        if ("$path/".startsWith("$own/")) return emptyList()
        val name = path.substringAfterLast('/')
        return when (manager.attributesOfItemAtPath(path, null)?.get(NSFileType)) {
            NSFileTypeRegular -> listOf(file(path.substringBeforeLast('/'), name, folders))
            NSFileTypeDirectory -> manager.contentsOfDirectoryAtPath(path, null)?.map { it as String }?.sorted()?.flatMap { child ->
                when {
                    // A file still in iCloud may be listed so; iOS brings it here when it's asked for by its own name.
                    child.startsWith('.') && child.endsWith(".icloud") -> {
                        val file = file(path, child.removeSurrounding(".", ".icloud"), folders + name)
                        val said = NSURL.fileURLWithPath("$path/${file.name}").promisedItemResourceValuesForKeys(listOf(NSURLIsDirectoryKey), null)?.get(NSURLIsDirectoryKey) as? NSNumber
                        val type = UTType.typeWithFilenameExtension(file.type)
                        // R.E.M has source code's type, and may be a folder.
                        val text = type != null && type.conformsToType(UTTypeText) && !type.conformsToType(UTTypeSourceCode)
                        val named = file.type in FolderSource.READ || text || type?.conformsToType(UTTypeImage) == true
                        when {
                            file.name.startsWith('.') -> emptyList()
                            // A folder, as iOS says or its name lets it be: its songs can't be seen from here.
                            said?.boolValue ?: !named -> emptyList<Picked>().also { unread += file.name }
                            else -> listOf(file)
                        }
                    }
                    child.startsWith('.') -> emptyList()
                    else -> list("$path/$child", folders + name, unread)
                }
            } ?: emptyList<Picked>().also { unread += name }
            null -> emptyList<Picked>().also { unread += name }
            else -> emptyList()
        }
    }

    /**
     * Asks iOS for the file right before the copy, which would hold its thread, deaf to Stop, while the file came from iCloud:
     * one in a folder may be listed by its own name, and iCloud may take back one that was here when the import began.
     */
    private fun file(parent: String, name: String, folders: List<String>) = Picked(parent, name, folders) { to ->
        fetch(NSURL.fileURLWithPath("$parent/$name"))
        copy("$parent/$name", to)
    }

    private fun copy(from: String, to: Path) {
        if (manager.attributesOfItemAtPath(from, null)?.get(NSFileType) != NSFileTypeRegular) throw IOException("no file") // a folder from iCloud named as a song is
        memScoped {
            val error = alloc<ObjCObjectVar<NSError?>>()
            if (!manager.copyItemAtPath(from, to.toString(), error.ptr)) throw failure("not copied", error.value)
        }
        // A copy keeps the file's own date; the library's "added" is today.
        manager.setAttributes(mapOf<Any?, Any?>(NSFileCreationDate to NSDate()), to.toString(), null)
    }

    internal companion object {
        private suspend fun download(url: NSURL) {
            val error = suspendCancellableCoroutine { done ->
                val coordinator = NSFileCoordinator()
                done.invokeOnCancellation { coordinator.cancel() }
                coordinator.coordinateAccessWithIntents(listOf(NSFileAccessIntent.readingIntentWithURL(url, NSFileCoordinatorReadingWithoutChanges)), NSOperationQueue()) { done.resume(it) }
            }
            if (error != null) throw failure("not brought here", error)
        }

        /**
         * Writes [asset] to [to] as an M4A: its own audio when iOS passes it on (AAC, Apple Lossless, a WAV's or an AIFF's as it is), else encoded
         * again, also when iOS said it could pass the audio on and then failed. An M4A passed on keeps its tags; plain
         * samples ([linearPcm]) and what is encoded get them from [tags], with [title] and [artist] where the file has none, but
         * samples go without them rather than be encoded. [reader] is what reads the tags and [open] what makes a session, others
         * only in tests. [run] runs an export and gives its error. One that iOS cut off, as it may once KJB is left, runs once
         * more; that and a full phone are no reason for another way.
         */
        suspend fun export(asset: AVURLAsset, to: Path, title: String? = null, artist: String? = null, reader: (AVURLAsset) -> AvTagReader = { opened -> AvTagReader { opened } }, open: (AVURLAsset, String) -> AVAssetExportSession? = { from, preset -> AVAssetExportSession.exportSessionWithAsset(from, preset) }, run: suspend (AVAssetExportSession) -> NSError? = { exported(it) }) {
            fun cut(error: NSError): Boolean = error.domain == AVFoundationErrorDomain && error.code == AVErrorOperationInterrupted
            val own by lazy { tags(asset, to, title, artist, reader) }
            // Opened once more: a look at a song that hangs is cancelled, and [asset] is still to be exported.
            val pcm = linearPcm(AVURLAsset(uRL = asset.URL, options = null))
            var error: NSError? = null
            // Each preset, and whether it is given the tags.
            val ways = listOfNotNull(AVAssetExportPresetPassthrough to pcm, (AVAssetExportPresetPassthrough to false).takeIf { pcm }, AVAssetExportPresetAppleM4A to true)
            for ((preset, tagged) in ways) {
                // Stopped before this way, maybe just as the one before it failed: no tags to wait for.
                currentCoroutineContext().ensureActive()
                fun session(): AVAssetExportSession? = open(asset, preset)?.takeIf { AVFileTypeAppleM4A in it.supportedFileTypes }?.apply {
                    outputURL = NSURL.fileURLWithPath(to.toString())
                    outputFileType = AVFileTypeAppleM4A
                    if (tagged) metadata = own
                }
                val session = session() ?: continue
                // Stopped while the tags were read: nobody would end this one.
                currentCoroutineContext().ensureActive()
                error = run(session) ?: return
                FileSystem.SYSTEM.delete(to) // iOS writes over no file, not even its own half
                if (cut(error)) {
                    val again = session() ?: break
                    currentCoroutineContext().ensureActive()
                    error = run(again) ?: return
                    FileSystem.SYSTEM.delete(to)
                }
                if (cut(error) || error.noRoom()) break
                if (tagged && preset == AVAssetExportPresetPassthrough) phoneLog("import: a song's samples couldn't be passed on with its tags: ${error.domain} ${error.code}")
            }
            throw failure("export", error)
        }

        /** Whether [asset]'s audio is plain samples, as a WAV's and an AIFF's: iOS passes those on without the file's tags. False when it doesn't tell in time. [asset] is of no use afterwards. */
        internal suspend fun linearPcm(asset: AVURLAsset): Boolean {
            suspend fun loaded(key: String, from: AVAsynchronousKeyValueLoadingProtocol): Boolean {
                withTimeoutOrNull(FolderSource.SONG_MS) { suspendCancellableCoroutine { done -> from.loadValuesAsynchronouslyForKeys(listOf(key)) { done.resume(Unit) } } }
                // Also after the time, as AvTagReader does.
                return (from.statusOfValueForKey(key, null) == AVKeyValueStatusLoaded).also { if (!it) phoneLog("import: a song's $key didn't load, so whether iOS would leave its tags out isn't known") }
            }
            try {
                val track = if (loaded("tracks", asset)) asset.tracksWithMediaType(AVMediaTypeAudio).firstOrNull() as? AVAssetTrack else null
                return track != null && loaded("formatDescriptions", track) && track.formatDescriptions.any { description ->
                    val format = CFBridgingRetain(description)
                    (CMFormatDescriptionGetMediaSubType(format?.reinterpret()) == kAudioFormatLinearPCM).also { CFRelease(format) }
                }
            } finally {
                asset.cancelLoading()
            }
        }

        /**
         * What KJB lists and shows of [asset]'s tags, and its plain lyrics, by iTunes' names: iOS drops every other when it encodes a song or passes a WAV or an AIFF on.
         * What isn't there is left out, and so are synced lyrics (SYLT) and ReplayGain. Tags that don't load in time, or at all,
         * leave [title] and [artist].
         */
        private fun tags(asset: AVURLAsset, to: Path, title: String?, artist: String?, open: (AVURLAsset) -> AvTagReader): List<AVMetadataItem> {
            fun item(identifier: String?, value: NSObject, type: CFStringRef? = null) = AVMutableMetadataItem().apply {
                setIdentifier(identifier)
                setValue(value)
                if (type != null) setDataType(CFBridgingRelease(CFRetain(type)) as String)
            }
            fun text(identifier: String?, value: String?) = value?.takeIf(String::isNotBlank)?.let { item(identifier, NSString.create(string = it)) }
            fun data(bytes: ByteArray): NSData = bytes.usePinned { NSData.create(bytes = it.addressOf(0), length = bytes.size.toULong()) }
            /** A track or disc as an M4A has it: [size] bytes, the number in the third and fourth, and how many there are, which KJB doesn't read, left 0. */
            fun number(identifier: String?, value: Int?, size: Int) = value?.let { number ->
                item(identifier, data(ByteArray(size).also { it[2] = (number shr 8).toByte(); it[3] = number.toByte() }), kCMMetadataBaseDataType_RawData)
            }
            // Opened once more: the reader cancels an asset whose tags hang, and [asset] is still to be exported.
            val opened = AVURLAsset(uRL = asset.URL, options = null)
            val reader = open(opened)
            // Nothing is at [to] yet: the reader takes a path only to look for a FLAC's picture, and the Music app has no FLAC.
            val untagged = Song(SongRef(""), title.orEmpty(), artist = null, album = null, albumArtist = null, durationMs = 0, track = null, disc = null, year = null, genre = null, folder = "", addedAt = null, modifiedAt = null, sizeBytes = 0, mimeType = null)
            val read = reader.read(to, untagged, FolderSource.SONG_MS) as? TagsRead.Read
            if (read == null) phoneLog("import: a song's tags didn't load, so it has the Music app's title and artist alone")
            val song = read?.song ?: untagged
            // An M4A's cover is one of these two; a wrong type could fail the export.
            val cover = read?.let { reader.artwork(to) }?.let { bytes ->
                when {
                    bytes.size > 1 && bytes[0] == 0x89.toByte() -> kCMMetadataBaseDataType_PNG
                    bytes.size > 1 && bytes[0] == 0xFF.toByte() && bytes[1] == 0xD8.toByte() -> kCMMetadataBaseDataType_JPEG
                    else -> null
                }?.let { item(AVMetadataIdentifieriTunesMetadataCoverArt, data(bytes), it) }
            }
            // An asset's lyrics leave out a WAV's: USLT, or ULT in an older tag.
            val lyrics = read?.let {
                opened.lyrics?.ifBlank { null } ?: opened.metadata.firstNotNullOfOrNull { item -> (item as? AVMetadataItem)?.takeIf { reader.name(it.identifier, it.keySpace(), it.key())?.uppercase() in setOf("ID3/USLT", "ID3/ULT") }?.stringValue()?.ifBlank { null } }
            }
            return listOfNotNull(
                text(AVMetadataIdentifieriTunesMetadataSongName, song.title),
                text(AVMetadataIdentifieriTunesMetadataArtist, song.artist ?: artist),
                text(AVMetadataIdentifieriTunesMetadataAlbum, song.album),
                text(AVMetadataIdentifieriTunesMetadataAlbumArtist, song.albumArtist),
                text(AVMetadataIdentifieriTunesMetadataUserGenre, song.genre),
                text(AVMetadataIdentifieriTunesMetadataReleaseDate, song.year?.toString()),
                number(AVMetadataIdentifieriTunesMetadataTrackNumber, song.track, size = 8),
                number(AVMetadataIdentifieriTunesMetadataDiscNumber, song.disc, size = 6),
                cover,
                text(AVMetadataIdentifieriTunesMetadataLyrics, lyrics),
            )
        }

        internal suspend fun exported(session: AVAssetExportSession): NSError? {
            suspendCancellableCoroutine { done ->
                done.invokeOnCancellation { session.cancelExport() }
                session.exportAsynchronouslyWithCompletionHandler { done.resume(Unit) }
            }
            return if (session.status == AVAssetExportSessionStatusCompleted) null else session.error ?: NSError.errorWithDomain(AVFoundationErrorDomain, AVErrorUnknown, null)
        }

        private fun failure(what: String, error: NSError?): IOException = if (error?.noRoom() == true) NoRoomException() else IOException("$what: ${error?.chain()?.joinToString(" under ") { "${it.domain} ${it.code} ${it.localizedDescription}" }}")
    }
}

/** What [keepOrigin] kept with the file at [path]. */
internal fun originOf(path: Path): String? = memScoped {
    val read = getAttribute ?: return@memScoped null
    val bytes = allocArray<ByteVar>(ORIGIN_BYTES)
    val length = read(path.toString().cstr.ptr, ORIGIN.cstr.ptr, bytes, ORIGIN_BYTES.toULong(), 0u, 0)
    if (length > 0) bytes.readBytes(length.toInt()).decodeToString() else null
}

/** Keeps [origin] with the file at [path] as an extended attribute, which a move, a new name and a copy take along. */
internal fun keepOrigin(path: Path, origin: String): Unit = memScoped {
    val write = setAttribute ?: return@memScoped
    val failed = write(path.toString().cstr.ptr, ORIGIN.cstr.ptr, origin.cstr.ptr, origin.length.toULong(), 0u, 0) != 0
    // Its next import looks at its audio, as for a song without one.
    if (failed) phoneLog("import: where a song came from isn't kept with it: ${strerror(errno)?.toKString()}")
}

private val getAttribute by lazy { attribute<(CPointer<ByteVar>?, CPointer<ByteVar>?, COpaquePointer?, ULong, UInt, Int) -> Long>("getxattr") }
private val setAttribute by lazy { attribute<(CPointer<ByteVar>?, CPointer<ByteVar>?, COpaquePointer?, ULong, UInt, Int) -> Int>("setxattr") }

/** sys/xattr.h's function [name], which Kotlin's own libraries leave out. Without it every song is known by its audio. */
private fun <T : Function<*>> attribute(name: String): CPointer<CFunction<T>>? =
    dlsym(RTLD_DEFAULT, name)?.reinterpret<CFunction<T>>().also { if (it == null) phoneLog("import: this iOS has no $name") }

private const val ORIGIN = "app.lyrify.origin"

/** Three numbers of 20 digits at most and the spaces between, or a SHA-256 ([FolderSource.lyricsMark]). */
private const val ORIGIN_BYTES = 64

/** This error, then each one under it: the first often says no more than "Operation Stopped". */
private fun NSError.chain(): Sequence<NSError> = generateSequence(this) { it.userInfo[NSUnderlyingErrorKey] as? NSError }

/** Whether the phone is full, as this error or one under it says. */
internal fun NSError.noRoom(): Boolean = chain().any {
    when (it.domain) {
        NSCocoaErrorDomain -> it.code == NSFileWriteOutOfSpaceError
        AVFoundationErrorDomain -> it.code == AVErrorDiskFull
        NSPOSIXErrorDomain -> it.code == ENOSPC.toLong()
        else -> false
    }
}

/** Asks iOS to let KJB run on for a while once it is left; what comes back ends that. */
internal fun backgroundTime(tasks: BackgroundTasks = AppTasks("add music")): () -> Unit {
    val task = atomic(UIBackgroundTaskInvalid)
    val over = atomic(false)
    fun end() {
        over.value = true
        val open = task.getAndSet(UIBackgroundTaskInvalid)
        if (open != UIBackgroundTaskInvalid) tasks.end(open)
    }
    task.value = tasks.begin(::end)
    // iOS may have ended it before it was kept here.
    if (over.value) end()
    return ::end
}
