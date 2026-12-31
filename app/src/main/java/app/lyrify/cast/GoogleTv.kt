package app.lyrify.cast

import android.content.Context
import android.os.Looper
import android.util.Log
import app.lyrify.LOG_TAG
import app.lyrify.huddle.done
import com.google.android.gms.cast.CastMediaControlIntent
import com.google.android.gms.cast.framework.CastContext
import com.google.android.gms.cast.framework.CastOptions
import com.google.android.gms.cast.framework.OptionsProvider
import com.google.android.gms.cast.framework.SessionProvider
import com.google.android.gms.cast.framework.media.CastMediaOptions
import com.google.android.gms.common.ConnectionResult
import com.google.android.gms.common.GoogleApiAvailability
import com.google.android.gms.tasks.Task
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.asExecutor
import kotlinx.coroutines.withTimeoutOrNull

/**
 * What Google's Cast library is started with: Google's own player on the TV, and no media session or notification of
 * Google's, as KJB has its own. A connection of an earlier run isn't taken up; one lost to the Wi-Fi or the phone's sleep
 * is brought back by Google's ReconnectionService, on by default. The library makes this by the name in AndroidManifest.xml.
 */
class GoogleTvOptions : OptionsProvider {
    override fun getCastOptions(appContext: Context): CastOptions = CastOptions.Builder()
        .setReceiverApplicationId(CastMediaControlIntent.DEFAULT_MEDIA_RECEIVER_APPLICATION_ID)
        .setCastMediaOptions(CastMediaOptions.Builder().setMediaSessionEnabled(false).setNotificationOptions(null).build())
        .setResumeSavedSession(false)
        .build()

    override fun getAdditionalSessionProviders(appContext: Context): List<SessionProvider>? = null
}

private const val START_MS = 10_000L

/**
 * Google's Cast library, started by this call and by nothing else of KJB's; after a crash while a TV played, Android may
 * start it again for its ReconnectionService. Null, and a line in the log, on a phone without Google Play services, where
 * it is never started, and where it can't start or takes longer than [START_MS]. Main thread, as all of the library is.
 */
suspend fun googleCast(
    context: Context,
    start: () -> Task<CastContext> = { CastContext.getSharedInstance(context, Dispatchers.IO.asExecutor()) },
): CastContext? {
    check(Looper.getMainLooper().isCurrentThread) { "Google's Cast library is for the main thread" }
    val services = GoogleApiAvailability.getInstance().isGooglePlayServicesAvailable(context)
    if (services != ConnectionResult.SUCCESS) return notStarted("Google Play services: $services")
    val starting = try {
        start()
    } catch (e: IllegalStateException) {
        return notStarted(e.javaClass.simpleName)
    }
    val started = withTimeoutOrNull(START_MS) { starting.done() } ?: return notStarted("no answer in $START_MS ms")
    return if (started.isSuccessful) started.result else notStarted("${started.exception?.javaClass?.simpleName}")
}

private fun notStarted(why: String): CastContext? {
    Log.w(LOG_TAG, "cast: Google's library did not start ($why)")
    return null
}
