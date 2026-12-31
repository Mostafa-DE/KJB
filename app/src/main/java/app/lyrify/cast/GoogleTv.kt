package app.lyrify.cast

import android.content.Context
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
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.asExecutor
import kotlinx.coroutines.withContext

/**
 * What Google's Cast library is started with: Google's own player on the TV, and no media session or notification of
 * Google's, as KJB has its own. The library makes it by the name in AndroidManifest.xml.
 */
class GoogleTvOptions : OptionsProvider {
    override fun getCastOptions(appContext: Context): CastOptions = CastOptions.Builder()
        .setReceiverApplicationId(CastMediaControlIntent.DEFAULT_MEDIA_RECEIVER_APPLICATION_ID)
        .setCastMediaOptions(CastMediaOptions.Builder().setMediaSessionEnabled(false).setNotificationOptions(null).build())
        .build()

    override fun getAdditionalSessionProviders(appContext: Context): List<SessionProvider>? = null
}

/**
 * Google's Cast library, started by the first call and by nothing else. Null on a phone without Google Play services,
 * where it is never started, and where it can't start.
 */
suspend fun googleCast(context: Context): CastContext? = withContext(Dispatchers.Main.immediate) {
    if (GoogleApiAvailability.getInstance().isGooglePlayServicesAvailable(context) != ConnectionResult.SUCCESS) return@withContext null
    val started = CastContext.getSharedInstance(context, Dispatchers.IO.asExecutor()).done()
    if (!started.isSuccessful) Log.w(LOG_TAG, "cast: Google's library did not start (${started.exception?.javaClass?.simpleName})")
    started.takeIf { it.isSuccessful }?.result
}
