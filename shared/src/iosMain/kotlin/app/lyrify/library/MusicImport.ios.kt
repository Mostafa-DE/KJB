@file:OptIn(ExperimentalForeignApi::class)

package app.lyrify.library

import kotlinx.cinterop.ExperimentalForeignApi
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.IO
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.suspendCancellableCoroutine
import kotlinx.coroutines.withContext
import okio.FileSystem
import okio.IOException
import okio.Path
import platform.AVFoundation.AVAssetExportPresetAppleM4A
import platform.AVFoundation.AVAssetExportPresetPassthrough
import platform.AVFoundation.AVAssetExportSession
import platform.AVFoundation.AVAssetExportSessionStatusCompleted
import platform.AVFoundation.AVErrorUnknown
import platform.AVFoundation.AVFileTypeAppleM4A
import platform.AVFoundation.AVFoundationErrorDomain
import platform.AVFoundation.AVURLAsset
import platform.AVFoundation.supportedFileTypes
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
import platform.Foundation.NSNumber
import platform.Foundation.NSOperationQueue
import platform.Foundation.NSURL
import platform.Foundation.NSURLIsDirectoryKey
import platform.Foundation.URLByResolvingSymlinksInPath
import platform.Foundation.lastPathComponent
import platform.MediaPlayer.MPMediaItem
import platform.MediaPlayer.MPMediaLibrary
import platform.MediaPlayer.MPMediaLibraryAuthorizationStatusAuthorized
import platform.MediaPlayer.MPMediaQuery
import platform.UniformTypeIdentifiers.UTType
import platform.UniformTypeIdentifiers.UTTypeImage
import platform.UniformTypeIdentifiers.UTTypeSourceCode
import platform.UniformTypeIdentifiers.UTTypeText
import platform.UniformTypeIdentifiers.conformsToType
import kotlin.coroutines.resume

/** A song of the Music app. */
internal class MusicAppSong(val item: MPMediaItem) {
    /** Where its audio is; null for a protected song or one not on this iPhone, which can't be added (S-6). */
    val audio: NSURL? = item.assetURL.takeUnless { item.isCloudItem() || item.hasProtectedAsset() }
}

/** Copies music from the Files app and the Music app into [library]'s folder (design 6.4). Nothing outside it is changed. */
internal class MusicImport(private val library: IosLibraryGraph) {
    private val manager = NSFileManager.defaultManager

    /** Adds the files and folders a document picker gave. What is already in KJB's folder stays as it is. */
    suspend fun files(urls: List<NSURL>): Imported {
        val opened = urls.filter { it.startAccessingSecurityScopedResource() }
        try {
            val unread = mutableListOf<String>()
            val picked = withContext(Dispatchers.IO) {
                urls.flatMap { url ->
                    try {
                        download(url)
                        list(checkNotNull(url.URLByResolvingSymlinksInPath?.path), emptyList(), unread)
                    } catch (e: IOException) {
                        unread += url.lastPathComponent.orEmpty() // told of by name in [Imported.failed]
                        emptyList()
                    }
                }
            }
            return add(picked).let { it.copy(failed = unread + it.failed) }
        } finally {
            opened.forEach { it.stopAccessingSecurityScopedResource() }
        }
    }

    /** The Music app's songs by name, after asking for permission the first time; null without it. */
    suspend fun musicApp(): List<MusicAppSong>? {
        val allowed = suspendCancellableCoroutine { done -> MPMediaLibrary.requestAuthorization { done.resume(it == MPMediaLibraryAuthorizationStatusAuthorized) } }
        if (!allowed) return null
        return withContext(Dispatchers.IO) { MPMediaQuery.songsQuery().items.orEmpty().filterIsInstance<MPMediaItem>().map(::MusicAppSong) }
    }

    /** Adds [songs] of the Music app, named "Artist - Title" as received songs are. */
    suspend fun songs(songs: List<MusicAppSong>): Imported = add(songs.map { song ->
        Picked(song.item.persistentID.toString(), "${listOfNotNull(song.item.artist, song.item.title).joinToString(" - ")}.m4a") { path ->
            export(AVURLAsset(uRL = song.audio ?: throw IOException("protected or not on this iPhone"), options = null), path)
        }
    })

    private suspend fun add(picked: List<Picked>): Imported = try {
        library.source.importFiles(picked)
    } finally {
        library.repository.refresh()
    }

    /** Asks iOS for [url], whatever it is: one still in iCloud or with another app is brought here first. */
    private suspend fun download(url: NSURL) {
        val error = suspendCancellableCoroutine { done ->
            val coordinator = NSFileCoordinator()
            done.invokeOnCancellation { coordinator.cancel() }
            coordinator.coordinateAccessWithIntents(listOf(NSFileAccessIntent.readingIntentWithURL(url, NSFileCoordinatorReadingWithoutChanges)), NSOperationQueue()) { done.resume(it) }
        }
        if (error != null) throw IOException(error.localizedDescription)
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
        download(NSURL.fileURLWithPath("$parent/$name"))
        copy("$parent/$name", to)
    }

    private fun copy(from: String, to: Path) {
        if (manager.attributesOfItemAtPath(from, null)?.get(NSFileType) != NSFileTypeRegular) throw IOException("no file") // a folder from iCloud named as a song is
        if (!manager.copyItemAtPath(from, to.toString(), null)) throw IOException("not copied")
        // A copy keeps the file's own date; the library's "added" is today.
        manager.setAttributes(mapOf<Any?, Any?>(NSFileCreationDate to NSDate()), to.toString(), null)
    }

    companion object {
        /**
         * Writes [asset] to [to] as an M4A: its own audio when an M4A can hold it (AAC, Apple Lossless), else encoded again,
         * also when iOS said it could pass the audio on and then failed. The session gets no metadata of its own: iOS then
         * translates the song's tags into an M4A's, and leaves out an MP3's given to it as they are. [run] runs an export and
         * gives its error.
         */
        suspend fun export(asset: AVURLAsset, to: Path, run: suspend (AVAssetExportSession) -> NSError? = { exported(it) }) {
            var error: NSError? = null
            for (preset in listOf(AVAssetExportPresetPassthrough, AVAssetExportPresetAppleM4A)) {
                // Stopped just as the first way failed: nobody would end the second.
                currentCoroutineContext().ensureActive()
                val session = AVAssetExportSession.exportSessionWithAsset(asset, preset)?.takeIf { AVFileTypeAppleM4A in it.supportedFileTypes } ?: continue
                session.outputURL = NSURL.fileURLWithPath(to.toString())
                session.outputFileType = AVFileTypeAppleM4A
                error = run(session) ?: return
                FileSystem.SYSTEM.delete(to) // iOS writes over no file, not even its own half
            }
            throw IOException("export: ${error?.localizedDescription ?: "none to M4A"}")
        }

        private suspend fun exported(session: AVAssetExportSession): NSError? {
            suspendCancellableCoroutine { done ->
                done.invokeOnCancellation { session.cancelExport() }
                session.exportAsynchronouslyWithCompletionHandler { done.resume(Unit) }
            }
            return if (session.status == AVAssetExportSessionStatusCompleted) null else session.error ?: NSError.errorWithDomain(AVFoundationErrorDomain, AVErrorUnknown, null)
        }
    }
}
