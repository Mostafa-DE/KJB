package app.lyrify.reading

import android.app.Notification
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.content.Context
import android.content.Intent
import android.content.pm.ServiceInfo
import android.os.Build
import android.util.Log
import androidx.work.BackoffPolicy
import androidx.work.Constraints
import androidx.work.CoroutineWorker
import androidx.work.ExistingWorkPolicy
import androidx.work.ForegroundInfo
import androidx.work.OneTimeWorkRequestBuilder
import androidx.work.WorkManager
import androidx.work.WorkerParameters
import androidx.work.workDataOf
import app.lyrify.LOG_TAG
import app.lyrify.R
import app.lyrify.models.inForeground
import app.lyrify.sound.SoundAnalysis
import app.lyrify.ui.EXTRA_DESTINATION
import app.lyrify.ui.MainActivity
import app.lyrify.ui.readerDestination
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.suspendCancellableCoroutine
import kotlinx.coroutines.withContext
import java.io.File
import java.util.UUID
import java.util.concurrent.TimeUnit
import kotlin.coroutines.resume

/**
 * 5.4's background reading of the book the reader left part read: it binds [ReadingService] through [ReadingClient]
 * in the foreground ("Reading <title>: page 40 of 312" with Stop, opening the book), with the OCR models once they are
 * here, and waits, retried later, while the sound analysis runs, so two runtimes never load together. One book at a
 * time ([WORK]): the reader cancels it when it opens a book, as pages the open reader asks for come first. A text hash
 * it gets (3.2) goes to the shelf, whose pass may then attach the same text (13.4).
 */
class ReadingWorker(context: Context, params: WorkerParameters) : CoroutineWorker(context, params) {
    override suspend fun doWork(): Result {
        if (SoundAnalysis.running.isLocked) return Result.retry()
        val app = applicationContext
        val file = File(inputData.getString(FILE) ?: return Result.failure())
        val key = inputData.getString(KEY) ?: return Result.failure()
        val title = inputData.getString(TITLE).orEmpty()
        val record = inputData.getString(RECORD).orEmpty()
        val count = inputData.getInt(PAGES, 0)
        val out = ReadingService.textFile(app.filesDir, key)
        val models = OcrModels.folder(app.filesDir).takeIf { withContext(Dispatchers.IO) { OcrModels.ready(it, OcrModels.release) } }
        var done = withContext(Dispatchers.IO) { ReadingService.cached(out).size }
        var found: TextHash? = null
        inForeground({ setForeground(foregroundInfo(app, id, title, record, done, count)) }) { e ->
            Log.w(LOG_TAG, "reading: not in the foreground (${e.javaClass.simpleName})")
        }
        val failed = withContext(Dispatchers.Main) {
            val client = ReadingClient(app)
            try {
                suspendCancellableCoroutine { ended ->
                    client.read(file, out, 0, true, object : ReadingClient.Reader {
                        override fun contents(entries: List<Contents>) = Unit

                        override fun page(text: PageText) {
                            done++
                            setForegroundAsync(foregroundInfo(app, id, title, record, done, count))
                        }

                        override fun hashed(layer: String, hash: String, letters: Long) {
                            found = TextHash(key, layer, hash, letters)
                        }

                        override fun ended(failed: PdfText.Refusal?) = ended.resume(failed)
                    }, models)
                }
            } finally {
                client.close()
            }
        }
        found?.let { hash -> ShelfGraph.change(app) { stored, _ -> stored.copy(textHashes = stored.textHashes + hash) } }
        return if (failed == PdfText.Refusal.RETRY) Result.retry() else Result.success()
    }

    companion object {
        /** The one book read in the background. */
        const val WORK = "reading"
        private const val FILE = "file"
        private const val KEY = "key"
        private const val TITLE = "title"
        private const val RECORD = "record"
        private const val PAGES = "pages"
        private const val CHANNEL = "reading"
        private const val NOTIFICATION_ID = 11
        private const val RETRY_MINUTES = 15L

        /** Reads [file] (the part keyed [key], [pages] pages, of record [record] titled [title]) in the background, replacing the book read before. */
        fun start(context: Context, file: File, key: String, record: String, title: String, pages: Int) {
            val request = OneTimeWorkRequestBuilder<ReadingWorker>()
                .setInputData(workDataOf(FILE to file.path, KEY to key, RECORD to record, TITLE to title, PAGES to pages))
                .setConstraints(Constraints.Builder().setRequiresBatteryNotLow(true).setRequiresStorageNotLow(true).build())
                .setBackoffCriteria(BackoffPolicy.EXPONENTIAL, RETRY_MINUTES, TimeUnit.MINUTES)
                .build()
            WorkManager.getInstance(context).enqueueUniqueWork(WORK, ExistingWorkPolicy.REPLACE, request)
        }

        /** "Reading <title>: page 40 of 312" with Stop, opening the book; mediaProcessing on Android 15 and later, dataSync before (5.4). */
        private fun foregroundInfo(context: Context, work: UUID, title: String, record: String, done: Int, count: Int): ForegroundInfo {
            val manager = context.getSystemService(NotificationManager::class.java)
            manager.createNotificationChannel(NotificationChannel(CHANNEL, context.getString(R.string.reader_channel), NotificationManager.IMPORTANCE_LOW))
            val open = PendingIntent.getActivity(
                context,
                0,
                // SINGLE_TOP: with KJB open already, MainActivity gets the destination in onNewIntent (as the player's does).
                Intent(context, MainActivity::class.java).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_SINGLE_TOP).putExtra(EXTRA_DESTINATION, readerDestination(record)),
                PendingIntent.FLAG_IMMUTABLE,
            )
            val stop = WorkManager.getInstance(context).createCancelPendingIntent(work)
            val notification = Notification.Builder(context, CHANNEL)
                .setSmallIcon(R.drawable.ic_stat_kjb)
                .setContentTitle(context.getString(R.string.reader_reading, title, done.coerceAtMost(count), count))
                .setProgress(count, done.coerceAtMost(count), count == 0)
                .setContentIntent(open)
                .addAction(Notification.Action.Builder(null, context.getString(R.string.reader_stop), stop).build())
                .setOngoing(true)
                .setOnlyAlertOnce(true)
                .build()
            val type = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.VANILLA_ICE_CREAM) ServiceInfo.FOREGROUND_SERVICE_TYPE_MEDIA_PROCESSING else ServiceInfo.FOREGROUND_SERVICE_TYPE_DATA_SYNC
            return ForegroundInfo(NOTIFICATION_ID, notification, type)
        }
    }
}
