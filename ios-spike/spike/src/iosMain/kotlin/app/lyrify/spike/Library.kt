package app.lyrify.spike

import androidx.sqlite.driver.bundled.BundledSQLiteDriver
import androidx.sqlite.execSQL
import platform.AVFoundation.*
import platform.Foundation.*
import platform.MediaPlayer.*
import platform.UIKit.*
import platform.UniformTypeIdentifiers.UTTypeAudio
import platform.darwin.NSObject
import platform.darwin.dispatch_async
import platform.darwin.dispatch_get_main_queue

/**
 * The lyrics index on the bundled SQLite (A-9, F-K5b): LyricsIndex.kt's exact statements at 59b2f230, WAL as
 * `setWriteAheadLoggingEnabled(true)` sets it, then one search. Answers the journal mode and the lines found.
 */
fun lyricsIndexCheck(path: String): Pair<String, List<String>> {
    NSFileManager.defaultManager.removeItemAtPath(path, error = null)
    val connection = BundledSQLiteDriver().open(path)
    try {
        val mode = connection.prepare("PRAGMA journal_mode=WAL").use { it.step(); it.getText(0) }
        connection.execSQL("CREATE TABLE songs (id INTEGER PRIMARY KEY, path TEXT NOT NULL UNIQUE, modified INTEGER NOT NULL, lines INTEGER NOT NULL)")
        connection.execSQL("CREATE VIRTUAL TABLE lines USING fts4(folded, text, time, notindexed=text, notindexed=time, tokenize=unicode61 \"remove_diacritics=0\")")
        connection.prepare("INSERT INTO lines (docid, folded, text, time) VALUES (?, ?, ?, ?)").use { insert ->
            listOf("wren sings at dawn" to "Wren sings at dawn", "auk dives deep" to "Auk dives deep", "يا ليل" to "يا ليل").forEachIndexed { place, (folded, text) ->
                insert.bindLong(1, (1L shl 16) + place)
                insert.bindText(2, folded)
                insert.bindText(3, text)
                insert.bindLong(4, place * 1000L)
                insert.step()
                insert.reset()
            }
        }
        val found = listOf("dawn", "ليل").flatMap { word ->
            connection.prepare("SELECT text FROM lines WHERE lines MATCH ? ORDER BY docid").use { query ->
                query.bindText(1, word)
                buildList { while (query.step()) add(query.getText(0)) }
            }
        }
        return mode to found
    } finally {
        connection.close()
    }
}

/**
 * The pickers a tester adds songs with: an album from Files (the KJB folder, copied in), or one Music app song exported
 * into the sandbox (A-14). Both hand file URLs to [onSongs], in name order for an album.
 */
class SongPicker(private val onSongs: (List<NSURL>) -> Unit) {
    private val files = object : NSObject(), UIDocumentPickerDelegateProtocol {
        override fun documentPicker(controller: UIDocumentPickerViewController, didPickDocumentsAtURLs: List<*>) {
            onSongs(didPickDocumentsAtURLs.filterIsInstance<NSURL>().sortedBy { it.lastPathComponent })
        }
    }

    private val music = object : NSObject(), MPMediaPickerControllerDelegateProtocol {
        override fun mediaPicker(mediaPicker: MPMediaPickerController, didPickMediaItems: MPMediaItemCollection) {
            mediaPicker.dismissViewControllerAnimated(true, completion = null)
            val item = didPickMediaItems.items.firstOrNull() as? MPMediaItem ?: return
            val source = item.assetURL
            Report.add("music", "picked: protected ${item.hasProtectedAsset()}, cloud ${item.cloudItem}, url ${source != null}")
            if (source != null) export(source)
        }

        override fun mediaPickerDidCancel(mediaPicker: MPMediaPickerController) {
            mediaPicker.dismissViewControllerAnimated(true, completion = null)
        }
    }

    fun pickAlbum() {
        val picker = UIDocumentPickerViewController(forOpeningContentTypes = listOf(UTTypeAudio), asCopy = true)
        picker.allowsMultipleSelection = true
        picker.delegate = files
        present(picker)
    }

    fun pickMusicItem() {
        val picker = MPMediaPickerController(mediaTypes = MPMediaTypeMusic)
        picker.delegate = music
        present(picker)
    }

    /** The song read through AVFoundation and written into the sandbox, which AVAudioFile can then open. */
    private fun export(source: NSURL) {
        val session = AVAssetExportSession(asset = AVURLAsset(uRL = source, options = null), presetName = AVAssetExportPresetAppleM4A)
        val target = NSURL.fileURLWithPath(NSTemporaryDirectory() + "music-item.m4a")
        NSFileManager.defaultManager.removeItemAtURL(target, error = null)
        session.outputURL = target
        session.outputFileType = AVFileTypeAppleM4A
        session.exportAsynchronouslyWithCompletionHandler {
            dispatch_async(dispatch_get_main_queue()) {
                val done = session.status == AVAssetExportSessionStatusCompleted
                Report.add("music", if (done) "exported into the sandbox" else "export failed: ${session.error?.localizedDescription}")
                if (done) onSongs(listOf(target))
            }
        }
    }

    /** From the foreground scene's key window: a SwiftUI app has scenes, and UIApplication.keyWindow is nil there. */
    private fun present(controller: UIViewController) {
        val window = UIApplication.sharedApplication.connectedScenes.filterIsInstance<UIWindowScene>()
            .firstOrNull { it.activationState == UISceneActivationStateForegroundActive }?.keyWindow
        var top = window?.rootViewController
        while (top?.presentedViewController != null) top = top.presentedViewController
        if (top == null) Report.add("picker", "no foreground window to show the picker from") else top.presentViewController(controller, animated = true, completion = null)
    }
}
