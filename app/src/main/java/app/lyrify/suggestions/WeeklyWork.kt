package app.lyrify.suggestions

import android.app.Notification
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.content.Context
import android.content.Intent
import androidx.work.CoroutineWorker
import androidx.work.ExistingPeriodicWorkPolicy
import androidx.work.PeriodicWorkRequestBuilder
import androidx.work.WorkManager
import androidx.work.WorkerParameters
import app.lyrify.Lyrify
import app.lyrify.R
import app.lyrify.library.LibraryGraph
import app.lyrify.library.LibraryState
import app.lyrify.ui.DESTINATION_WEEKLY_MIX
import app.lyrify.ui.EXTRA_DESTINATION
import app.lyrify.ui.MainActivity
import app.lyrify.ui.notificationsAllowed
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.launch
import java.time.ZonedDateTime
import java.util.concurrent.TimeUnit
import kotlinx.datetime.toJavaDayOfWeek

/**
 * "Your weekly mix is ready" (KJB 4.2), off unless the user turns it on in Settings > Suggestions: looked at every
 * [RUN_EVERY_HOURS] hours, it says once a week that this week's mix is made ([Suggestions.weeklyNews]), from [FROM_HOUR]
 * on the mix day, or later in the week when that day was missed; its tap opens the mix. One quiet notification on a
 * channel of its own, none without the permission. The mix is worked out on the phone from its own plays; nothing
 * leaves it.
 */
class WeeklyMixWorker(context: Context, params: WorkerParameters) : CoroutineWorker(context, params) {
    override suspend fun doWork(): Result {
        val app = applicationContext
        val settings = Lyrify.settings(app).settings.first().suggestions
        val now = ZonedDateTime.now()
        // A morning note: never before its hour on the mix day.
        if (!settings.weeklyMix || !settings.weeklyNotify || (now.dayOfWeek == settings.weeklyDay.toJavaDayOfWeek() && now.hour < FROM_HOUR) || !notificationsAllowed(app)) return Result.success()
        // The plays are joined with the library: while it can't be read, tried again later.
        if (LibraryGraph.repository(app).state.first { it !is LibraryState.Loading } !is LibraryState.Ready) return Result.retry()
        val manager = app.getSystemService(NotificationManager::class.java)
        // Told only once the note is shown.
        SuggestionsGraph.suggestions(app).weeklyNews { mix ->
            manager.createNotificationChannel(NotificationChannel(CHANNEL, app.getString(R.string.weekly_channel), NotificationManager.IMPORTANCE_LOW))
            manager.notify(
                ID,
                Notification.Builder(app, CHANNEL)
                    .setSmallIcon(R.drawable.ic_stat_kjb)
                    .setContentTitle(app.getString(R.string.weekly_ready))
                    .setContentText(app.resources.getQuantityString(R.plurals.weekly_ready_text, mix.picks.size, mix.picks.size))
                    // SINGLE_TOP: with KJB open already, MainActivity gets the destination in onNewIntent.
                    .setContentIntent(
                        PendingIntent.getActivity(
                            app,
                            ID,
                            Intent(app, MainActivity::class.java).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_SINGLE_TOP).putExtra(EXTRA_DESTINATION, DESTINATION_WEEKLY_MIX),
                            PendingIntent.FLAG_IMMUTABLE,
                        ),
                    )
                    .setAutoCancel(true)
                    .build(),
            )
        }
        return Result.success()
    }

    companion object {
        private const val WORK: String = "weekly-mix-news"
        private const val CHANNEL: String = "weekly_mix"

        /** Its notification, and its tap's request code: apart from the AI's (0), Covers & tags' (5) and Camp invites' (9). */
        private const val ID: Int = 10

        private const val RUN_EVERY_HOURS: Long = 3

        /** Not before this hour of the mix day: a morning note, never one at midnight. */
        private const val FROM_HOUR: Int = 8

        /**
         * Follows "Weekly mix" and "Tell me when it's ready" for the life of the process, from KJB's start: both on, the
         * run is scheduled (KEEP leaves a schedule already there as it is, as Similar artists' does); else it is cancelled.
         */
        fun follow(context: Context, scope: CoroutineScope) {
            val app = context.applicationContext
            scope.launch {
                Lyrify.settings(app).settings.map { it.suggestions.weeklyMix && it.suggestions.weeklyNotify }.distinctUntilChanged().collect { on ->
                    val work = WorkManager.getInstance(app)
                    if (on) {
                        work.enqueueUniquePeriodicWork(WORK, ExistingPeriodicWorkPolicy.KEEP, PeriodicWorkRequestBuilder<WeeklyMixWorker>(RUN_EVERY_HOURS, TimeUnit.HOURS).build())
                    } else {
                        work.cancelUniqueWork(WORK)
                    }
                }
            }
        }
    }
}
