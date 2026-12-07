package app.lyrify.huddle

import android.app.Notification
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.util.Log
import androidx.work.Constraints
import androidx.work.CoroutineWorker
import androidx.work.ExistingWorkPolicy
import androidx.work.ForegroundInfo
import androidx.work.NetworkType
import androidx.work.OneTimeWorkRequestBuilder
import androidx.work.OutOfQuotaPolicy
import androidx.work.WorkManager
import androidx.work.WorkerParameters
import app.lyrify.BuildConfig
import app.lyrify.LOG_TAG
import app.lyrify.R
import app.lyrify.ui.EXTRA_DESTINATION
import app.lyrify.ui.MainActivity
import app.lyrify.ui.huddleDestination
import app.lyrify.ui.notificationsAllowed
import com.google.android.gms.tasks.Task
import com.google.firebase.FirebaseApp
import com.google.firebase.FirebaseOptions
import com.google.firebase.messaging.FirebaseMessaging
import com.google.firebase.messaging.FirebaseMessagingService
import com.google.firebase.messaging.RemoteMessage
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Job
import kotlinx.coroutines.awaitCancellation
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.launch
import kotlinx.coroutines.suspendCancellableCoroutine
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withTimeoutOrNull
import kotlinx.serialization.SerializationException
import kotlinx.serialization.json.Json
import java.util.concurrent.atomic.AtomicInteger
import kotlin.coroutines.resume

/** One of Huddle's notification channels: its [id], its name ([title], a string) and how it alerts ([importance]). */
data class PushChannel(val id: String, val title: Int, val importance: Int)

/**
 * A notification a friend's message brings while KJB is not in front ([HuddlePush]), built from the opened, sealed
 * message only: the wake-up that made KJB read it carries nothing.
 */
sealed interface PushNotice {
    val channel: PushChannel

    /** "<name> started a Camp. Join?" with Join and Not now (item 108): the friend [friendId]'s Camp [campId], playing [song]. */
    data class CampStarted(val friendId: String, val name: String, val campId: String, val song: CardSong) : PushNotice {
        override val channel: PushChannel get() = HuddlePush.CAMP
    }

    /**
     * "<name> asks for <title> again" (spec 3.4): the friend [friendId]'s song file expired before they had it, and they
     * ask for [song] again (a RESEND); or, [copy], "<name> wants your copy of <title>" (item 140, a WANT kept for you to
     * choose), with Send and Not now (fx13). Its tap opens what you and they sent each other.
     */
    data class SongAsked(val friendId: String, val name: String, val song: CardSong, val copy: Boolean = false) : PushNotice {
        override val channel: PushChannel get() = HuddlePush.SONGS
    }

    /** "<name> sent you a song" (an album, a playlist; item 92): the card [cardId] from the friend [friendId]. */
    data class CardSent(val friendId: String, val name: String, val cardId: String, val card: Card) : PushNotice {
        override val channel: PushChannel get() = HuddlePush.SONGS
    }
}

/** Where Huddle's notifications go ([PhoneNotices]; a list in tests). */
interface PushNotices {
    fun show(notice: PushNotice)

    /** The Camp [campId]'s invite is over (the Camp ended, or Join or Not now was tapped): its notification goes. */
    fun campOver(campId: String)
}

/** Firebase's addresses as KJB's wake-ups use them ([FirebaseTokens]; a fake in tests). Never throws. */
interface PushTokens {
    /** Firebase was started in this run of KJB, so an address it gave may be known to friends. */
    val started: Boolean

    /** This phone's wake-up address, made when there is none; null without one (no setup, no Play services, no network). */
    suspend fun token(): String?

    /** Deletes this phone's address, so the next [token] is a new one; false when it could not be deleted. */
    suspend fun deleteToken(): Boolean
}

/**
 * Wake-ups and notifications (spec 4, lane A5). A friend's KJB sends a card, a Camp invite, a RESEND or a WANT with this
 * phone's Firebase address ([Friend.push]), and huddle-server has Google wake the phone with an empty message ([isWake]);
 * KJB then syncs once ([HuddleWakeWorker]) and shows what the sealed messages it read hold, from this part plugged into
 * Huddle ([received]).
 *
 * - Only while KJB is not in front ([inFront]); in front, Huddle's pages show it. A Camp's end takes its invite away always.
 * - A WANT only when the song files ([SongFiles], plugged before this part) kept it for you to choose ([asks]: with "Song
 *   requests from friends" on Ask me, or a copy that could not go now); one sent at once, or not here, needs nothing of you.
 * - The address ([keepAddress]): made once Huddle has a friend (Firebase is not started before), told to every friend in
 *   a profile ([Huddle.setPush]) and to each new one at the join. A friend who goes knows it, so Huddle lets it go
 *   ([HuddleState.push] null) and a new one is made ([PushTokens.deleteToken]) and told to the friends left.
 *
 * Logs name steps only, never a name, an address or an id.
 */
class HuddlePush(
    private val huddle: Huddle,
    private val tokens: PushTokens,
    private val notices: PushNotices,
    private val scope: CoroutineScope,
    private val log: (String) -> Unit = {},
    private val asks: () -> List<ResendAsk> = { emptyList() },
    private val openCamps: suspend () -> Boolean = { false },
) : HuddleFeatures {
    /** How many holds of [inFront] are open. */
    private val fronts = AtomicInteger(0)

    /** One [address] at a time: two at once (KJB starting as it comes to the front) would each make one and delete the other's. */
    private val addressing = Mutex()

    /** Held by [newToken]'s one retry: a new address that comes while it waits joins it, never starts another. */
    private val retrying = Mutex()

    /**
     * KJB is in front from this call until the job is cancelled (from the call, as the sync started with it may read
     * before the job runs): friends' cards and invites show in KJB, without a notification. Each time it comes to the
     * front the wake-up address is checked again, so one Firebase changed while KJB was away is told.
     */
    fun inFront(): Job {
        fronts.incrementAndGet()
        return scope.launch {
            address()
            awaitCancellation()
        }.also { it.invokeOnCompletion { fronts.decrementAndGet() } }
    }

    /**
     * Firebase's new address for this phone ([HuddlePushService.onNewToken]): kept and told to every friend on this part's
     * scope, so Firebase's thread, which also brings the wake-ups, never waits on the server (council c2). One huddle.json
     * could not keep is tried again as [keepAddress] tries, with the address Firebase has then, so an older one never
     * replaces a newer (council c2 round 2): by one retry at a time, the first after [RETRY_MS], and only while an address
     * is kept. With none kept, [keepAddress] is already trying, and a retry here would delete the new address
     * ([address]), so Firebase would make another and call this again (council c2 round 3). One kept that the server did
     * not take is told by [keepAddress], which the changed address starts (council c2 round 4).
     */
    fun newToken(token: String): Job = scope.launch {
        if (huddle.setPush(token) || huddle.state.first().push == null || !retrying.tryLock()) return@launch
        try {
            delay(RETRY_MS)
            untilAddressed(whileKept = true)
        } finally {
            retrying.unlock()
        }
    }

    /**
     * Keeps this phone's wake-up address made and told as Huddle's friends and address change; runs until cancelled. An
     * old address that could not be deleted, or one Firebase did not give (no network), is tried again after [RETRY_MS],
     * then twice as long each time up to [RETRY_MAX_MS]: a friend who went must not keep one that wakes this phone, and
     * friends learn the new one without KJB being opened.
     */
    suspend fun keepAddress() {
        huddle.state.map { it.friends.isNotEmpty() to it.push }.distinctUntilChanged().collect { untilAddressed() }
    }

    /**
     * [address] until it is done, after [RETRY_MS], then twice as long each time up to [RETRY_MAX_MS], or at once when the
     * friends or the address change: a friend who goes must not keep a live address for the rest of a wait.
     */
    private suspend fun untilAddressed(whileKept: Boolean = false) {
        var wait = RETRY_MS
        while (true) {
            // Read before the try, so a change while it tells the address ends the wait at once (one it made does too, once).
            // A friend who goes while it waits on Firebase can get the old address written back, the key then unchanged.
            val key = huddle.state.first().let { it.friends.isNotEmpty() to it.push }
            if (address(whileKept)) return
            withTimeoutOrNull(wait) { huddle.state.first { (it.friends.isNotEmpty() to it.push) != key } }
            wait = (wait * 2).coerceAtMost(RETRY_MAX_MS)
        }
    }

    /**
     * Without an address ([HuddleState.push] null: none yet, or a friend who went knew it) Firebase's goes and a new one is
     * made, once Firebase runs; then, with friends, the address Firebase has now is told ([Huddle.setPush], nothing when
     * it is the one told) and the outbox posted, so a profile the server did not take is sent with [keepAddress]'s waits
     * (council c2 round 4). False when the old address could not be deleted, or, with friends, Firebase gave none, it could
     * not be written or the server did not answer. [whileKept] ([newToken]'s retry): done once none is kept, as [keepAddress] makes one then and a
     * second try beside it would delete one more (Grok review, c2fix round 3).
     */
    private suspend fun address(whileKept: Boolean = false): Boolean = addressing.withLock {
        val state = huddle.state.first()
        if (whileKept && state.push == null) return@withLock true
        if (state.push == null && (state.friends.isNotEmpty() || tokens.started) && !tokens.deleteToken()) {
            log("huddle push: the old wake-up address could not be deleted, tried again later")
            return@withLock false
        }
        if (state.friends.isEmpty()) return@withLock true
        val token = tokens.token() ?: run {
            log("huddle push: no wake-up address (no_answer), tried again later")
            return@withLock false
        }
        if (!huddle.setPush(token)) {
            log("huddle push: wake-up address not kept (not_written), tried again later")
            return@withLock false
        }
        // Told once the profile went: setPush of the address kept tells nobody, so one the server did not take is sent here,
        // and one a friend's full mailbox refused stays in the outbox, tried again with these waits (c2 r5).
        (huddle.flush() && huddle.state.first().outbox.none { it.kind == Kind.PROFILE }).also { told -> if (!told) log("huddle push: wake-up address not told (no_answer or refused), tried again later") }
    }

    override suspend fun received(friend: Friend, message: Message) {
        if (message is Message.CampSignal && message.type == CampSignalType.END) {
            message.campId?.let(notices::campOver)
            return
        }
        if (fronts.get() > 0) return
        when {
            // A Camp's song file is the Camp's to fetch (Camp.kt), not a song sent to you.
            message is Message.Share && message.card.file?.campId == null -> notices.show(PushNotice.CardSent(friend.id, friend.shownName, message.id, message.card))
            // An open Camp's invite (to every friend, cm1) only with "Friends' open Camps" on; it shows in KJB anyway. None
            // from a host on a KJB before 4.4, whose Camp this phone cannot join (ss1): its card says "Needs KJB 4.4".
            message is Message.CampSignal && message.type == CampSignalType.INVITE -> if (friend.level >= Messages.CAMP_LEVEL && (message.join == CampJoin.INVITE || openCamps())) {
                notices.show(PushNotice.CampStarted(friend.id, friend.shownName, message.campId ?: return, message.song ?: return))
            }
            message is Message.CampSignal && message.type == CampSignalType.RESEND -> notices.show(PushNotice.SongAsked(friend.id, friend.shownName, message.song ?: return))
            // A need it (u6) names its file: it answers a card on request, never an ask (council).
            message is Message.CampSignal && message.type == CampSignalType.WANT && message.fileId == null -> {
                val song = message.song ?: return
                if (asks().any { it.friendId == friend.id && it.fileId == null && it.song == song }) notices.show(PushNotice.SongAsked(friend.id, friend.shownName, song, copy = true))
            }
        }
    }

    companion object {
        val CAMP = PushChannel("huddle_camp", R.string.huddle_camp_channel, NotificationManager.IMPORTANCE_HIGH)
        val SONGS = PushChannel("huddle_songs", R.string.huddle_songs_channel, NotificationManager.IMPORTANCE_DEFAULT)

        /** Song files' progress (lane A2's SongFileWorker), and a wake-up's sync on Android 11. */
        val TRANSFERS = PushChannel("huddle_transfers", R.string.huddle_transfers_channel, NotificationManager.IMPORTANCE_LOW)
        val CHANNELS: List<PushChannel> = listOf(CAMP, SONGS, TRANSFERS)

        /** The first wait before an old address is deleted again ([keepAddress]), and the longest. */
        const val RETRY_MS: Long = 60_000
        private const val RETRY_MAX_MS: Long = 60 * 60_000

        /** huddle-server's wake-up, the whole of it (huddle-server/src/lib/push.ts): anything else is not KJB's. */
        private val WAKE = mapOf("w" to "1")

        /** The Camp's id on an invite's Join (MainActivity joins it and opens the player) and Not now ([CampNotNowReceiver]). */
        const val EXTRA_CAMP: String = "app.lyrify.huddle.camp"

        /** Whether a push's [data] is KJB's wake-up, which carries nothing: what came is read from Huddle's server, sealed. */
        fun isWake(data: Map<String, String>): Boolean = data == WAKE
    }
}

// On the phone: Firebase, the notifications, the wake-up's sync.

/**
 * Firebase from BuildConfig, filled from local.properties (`kjb.firebase.*`, app/build.gradle.kts): no google-services
 * plugin, no FirebaseInitProvider (AndroidManifest.xml). Started on first use only, so only once Huddle has a friend (or
 * a wake-up comes). False on a build without the setup: no wake-ups, KJB syncs when it opens as before.
 */
private fun startFirebase(context: Context): Boolean {
    if (FirebaseApp.getApps(context).isNotEmpty()) return true
    val values = listOf(BuildConfig.FIREBASE_APP_ID, BuildConfig.FIREBASE_PROJECT_ID, BuildConfig.FIREBASE_API_KEY, BuildConfig.FIREBASE_SENDER_ID)
    if (values.any { it.isEmpty() }) return false
    return try {
        FirebaseApp.initializeApp(
            context.applicationContext,
            FirebaseOptions.Builder()
                .setApplicationId(BuildConfig.FIREBASE_APP_ID)
                .setProjectId(BuildConfig.FIREBASE_PROJECT_ID)
                .setApiKey(BuildConfig.FIREBASE_API_KEY)
                .setGcmSenderId(BuildConfig.FIREBASE_SENDER_ID)
                .build(),
        )
        true
    } catch (e: IllegalStateException) {
        // Started meanwhile on another thread.
        FirebaseApp.getApps(context).isNotEmpty().also { if (!it) Log.w(LOG_TAG, "huddle push: Firebase did not start (${e.javaClass.simpleName})") }
    }
}

/** This task once it completed, well or not. */
private suspend fun <T> Task<T>.done(): Task<T> = suspendCancellableCoroutine { done -> addOnCompleteListener { done.resume(it) } }

/**
 * Firebase Cloud Messaging's registration token as the wake-up address: the server sends to it (spec 4). The newer
 * installation-id registration (firebase-messaging 25.1) is not used: its ids do not fit the address the server and
 * friends' KJB accept (Cards.kt, `^[A-Za-z0-9_:-]{100,4096}$`).
 */
@Suppress("DEPRECATION")
internal class FirebaseTokens(private val context: Context) : PushTokens {
    override val started: Boolean get() = FirebaseApp.getApps(context).isNotEmpty()

    override suspend fun token(): String? = if (startFirebase(context)) FirebaseMessaging.getInstance().token.done().takeIf { it.isSuccessful }?.result else null

    override suspend fun deleteToken(): Boolean = startFirebase(context) && FirebaseMessaging.getInstance().deleteToken().done().isSuccessful
}

/**
 * Huddle's notifications on the phone: the three channels ([HuddlePush.CHANNELS], made together so Settings lists them
 * all), a friend's card (opens what you and they sent each other, grouped by friend) and a Camp invite (Join, Not now;
 * gone after [INVITE_SHOWN_MS], as the Library card). Private on the lock screen; nothing without the permission.
 */
internal class PhoneNotices(private val context: Context) : PushNotices {
    private val manager = context.getSystemService(NotificationManager::class.java)

    override fun show(notice: PushNotice) {
        if (!notificationsAllowed(context)) return
        channels(context)
        when (notice) {
            is PushNotice.CampStarted -> manager.notify(
                campId(notice.campId),
                Notification.Builder(context, notice.channel.id)
                    .setSmallIcon(R.drawable.ic_stat_kjb)
                    .setContentTitle(context.getString(R.string.huddle_camp_started, notice.name))
                    .setContentText(notice.song.title)
                    .setCategory(Notification.CATEGORY_SOCIAL)
                    .setVisibility(Notification.VISIBILITY_PRIVATE)
                    // KJB as it opens, its Camp card on Library; no extra, so one PendingIntent serves every invite.
                    .setContentIntent(PendingIntent.getActivity(context, OPEN_CAMPS, Intent(context, MainActivity::class.java).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_SINGLE_TOP), PendingIntent.FLAG_IMMUTABLE))
                    .addAction(
                        Notification.Action.Builder(
                            null,
                            context.getString(R.string.huddle_join),
                            PendingIntent.getActivity(
                                context,
                                campId(notice.campId),
                                Intent(context, MainActivity::class.java).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_SINGLE_TOP).putExtra(HuddlePush.EXTRA_CAMP, notice.campId),
                                PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT,
                            ),
                        ).build(),
                    )
                    .addAction(
                        Notification.Action.Builder(
                            null,
                            context.getString(R.string.huddle_not_now),
                            PendingIntent.getBroadcast(
                                context,
                                campId(notice.campId),
                                Intent(context, CampNotNowReceiver::class.java).putExtra(HuddlePush.EXTRA_CAMP, notice.campId),
                                PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT,
                            ),
                        ).build(),
                    )
                    .setAutoCancel(true)
                    .setTimeoutAfter(INVITE_SHOWN_MS)
                    .build(),
            )
            is PushNotice.CardSent -> {
                val subject = notice.card.name ?: notice.card.songs.firstOrNull()?.title
                fromFriend(
                    notice.friendId,
                    notice.name,
                    "card:${notice.cardId}",
                    context.getString(
                        when (notice.card.kind) {
                            CardKind.SONG -> R.string.huddle_sent_song
                            CardKind.ALBUM -> R.string.huddle_sent_album
                            CardKind.PLAYLIST -> R.string.huddle_sent_playlist
                        },
                        notice.name,
                    ),
                    subject,
                    listOfNotNull(subject, notice.card.note).joinToString("\n"),
                )
            }
            // Its Send is lane A2's (SongFiles.asks), on the Huddle page the tap opens; an ask for your copy has Send and Not now
            // here too (fx13, SongAskReceiver).
            is PushNotice.SongAsked -> fromFriend(
                notice.friendId,
                notice.name,
                "asked:${notice.friendId}:${notice.song.title}",
                context.getString(if (notice.copy) R.string.huddle_file_wants else R.string.huddle_file_asks, notice.name, notice.song.title),
                notice.song.artist,
                null,
                if (!notice.copy) emptyList() else listOf(true, false).map { send ->
                    Notification.Action.Builder(
                        null,
                        context.getString(if (send) R.string.huddle_file_send_again else R.string.huddle_file_not_now),
                        PendingIntent.getBroadcast(
                            context,
                            "asked:${notice.friendId}:${notice.song.title}:$send".hashCode(),
                            Intent(context, SongAskReceiver::class.java)
                                .putExtra(SongAskReceiver.EXTRA_FRIEND, notice.friendId)
                                .putExtra(SongAskReceiver.EXTRA_SONG, Json.encodeToString(CardSong.serializer(), notice.song))
                                .putExtra(SongAskReceiver.EXTRA_SEND, send),
                            PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT,
                        ),
                    ).build()
                },
            )
        }
    }

    /**
     * A notification on the songs channel from the friend [friendId] ([name]), one per [key]: [title], [text] and, opened,
     * [long], with [actions]. Its tap opens what you and they sent each other; one group per friend, under a summary of
     * theirs (Android shows a group only with one).
     */
    private fun fromFriend(friendId: String, name: String, key: String, title: String, text: String?, long: String?, actions: List<Notification.Action> = emptyList()) {
        val group = "huddle_songs:$friendId"
        val open = PendingIntent.getActivity(
            context,
            group.hashCode(),
            // SINGLE_TOP: with KJB open already, MainActivity gets the destination in onNewIntent.
            Intent(context, MainActivity::class.java).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_SINGLE_TOP).putExtra(EXTRA_DESTINATION, huddleDestination(friendId)),
            PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT,
        )
        manager.notify(
            key.hashCode(),
            Notification.Builder(context, HuddlePush.SONGS.id)
                .setSmallIcon(R.drawable.ic_stat_kjb)
                .setContentTitle(title)
                .setContentText(text)
                .apply { if (long != null) setStyle(Notification.BigTextStyle().bigText(long)) }
                .setCategory(Notification.CATEGORY_SOCIAL)
                .setVisibility(Notification.VISIBILITY_PRIVATE)
                .setGroup(group)
                .setContentIntent(open)
                .setAutoCancel(true)
                .apply { actions.forEach(::addAction) }
                .build(),
        )
        manager.notify(
            group.hashCode(),
            Notification.Builder(context, HuddlePush.SONGS.id)
                .setSmallIcon(R.drawable.ic_stat_kjb)
                .setContentTitle(name)
                .setVisibility(Notification.VISIBILITY_PRIVATE)
                .setGroup(group)
                .setGroupSummary(true)
                .setGroupAlertBehavior(Notification.GROUP_ALERT_CHILDREN)
                .setContentIntent(open)
                .setAutoCancel(true)
                .build(),
        )
    }

    override fun campOver(campId: String) = manager.cancel(campId(campId))

    /** The friend [friendId]'s ask for your copy of [song] answered from its notification ([SongAskReceiver]): it goes. */
    fun answered(friendId: String, song: CardSong) = manager.cancel("asked:$friendId:${song.title}".hashCode())

    private fun campId(campId: String): Int = "camp:$campId".hashCode()

    companion object {
        /** A Camp invite shows 6 hours at most, as its card on Library (spec 5). */
        private const val INVITE_SHOWN_MS: Long = 6 * 60 * 60 * 1000L

        /**
         * An invite's tap, KJB as it opens: not 0, the AI's notifications' code. PendingIntents that differ in their extras
         * only are one, so with 0 an invite would open the AI page, or the AI's notification KJB as it opens.
         */
        private const val OPEN_CAMPS = 9

        /** Huddle's three channels, made or kept as they are (the user's own changes stay). */
        fun channels(context: Context) {
            context.getSystemService(NotificationManager::class.java).createNotificationChannels(
                HuddlePush.CHANNELS.map { NotificationChannel(it.id, context.getString(it.title), it.importance) },
            )
        }
    }
}

/** A Camp invite's Not now: the invite is put away ([Camp.notNow]) and its notification goes. */
class CampNotNowReceiver : BroadcastReceiver() {
    override fun onReceive(context: Context, intent: Intent) {
        val campId = intent.getStringExtra(HuddlePush.EXTRA_CAMP) ?: return
        HuddleGraph.camp(context).notNow(campId)
        PhoneNotices(context).campOver(campId)
    }
}

/**
 * A friend's ask for your copy of a song, its notification's Send or Not now (fx13): answered as the Huddle page's
 * ([SongFiles.reply], on the song files' own scope while the broadcast is held open); the notification goes once it is,
 * and stays to be tried again when it could not go.
 */
class SongAskReceiver : BroadcastReceiver() {
    override fun onReceive(context: Context, intent: Intent) {
        val friendId = intent.getStringExtra(EXTRA_FRIEND) ?: return
        val song = try {
            Json.decodeFromString(CardSong.serializer(), intent.getStringExtra(EXTRA_SONG) ?: return)
        } catch (_: SerializationException) {
            return
        }
        val pending = goAsync()
        HuddleGraph.files(context).reply(friendId, song, intent.getBooleanExtra(EXTRA_SEND, false)) { answered -> if (answered) PhoneNotices(context).answered(friendId, song) }
            .invokeOnCompletion { pending.finish() }
    }

    companion object {
        const val EXTRA_FRIEND: String = "app.lyrify.huddle.friend"
        const val EXTRA_SONG: String = "app.lyrify.huddle.song"
        const val EXTRA_SEND: String = "app.lyrify.huddle.send"
    }
}

/**
 * Google's side of the wake-ups: a new address goes to every friend ([Huddle.setPush]); KJB's empty wake-up
 * ([HuddlePush.isWake]) starts one sync ([HuddleWakeWorker]), anything else is dropped unread. Firebase is started here
 * when Android starts KJB for a message, as there is no FirebaseInitProvider.
 */
class HuddlePushService : FirebaseMessagingService() {
    override fun onCreate() {
        super.onCreate()
        startFirebase(this)
    }

    // Deprecated by Firebase with the token itself; KJB keeps registration tokens (FirebaseTokens).
    @Suppress("OVERRIDE_DEPRECATION")
    override fun onNewToken(token: String) {
        // Firebase's worker thread, which also brings the wake-ups: the address is kept and told on Huddle's own scope.
        HuddleGraph.push(applicationContext).newToken(token)
    }

    override fun onMessageReceived(message: RemoteMessage) {
        if (HuddlePush.isWake(message.data)) HuddleWakeWorker.enqueue(applicationContext) else Log.w(LOG_TAG, "huddle push: a push that is not KJB's wake-up, dropped")
    }
}

/**
 * A wake-up's sync (spec 4): expedited, on any network, one [Huddle.sync]; Huddle hands what it read to [HuddlePush] and
 * the other parts (song files, the Camp), which show it and start downloads. Wake-ups while one waits or runs queue
 * behind it, so none is lost to a sync that read before its message came. Tried again twice when the server does not
 * answer; KJB opened reads it anyway. Never a failure: WorkManager would cancel the wake-ups queued behind it.
 */
class HuddleWakeWorker(context: Context, params: WorkerParameters) : CoroutineWorker(context, params) {
    override suspend fun doWork(): Result =
        if (!HuddleGraph.huddle(applicationContext).sync() && runAttemptCount < RETRIES) Result.retry() else Result.success()

    /** Android 11 runs expedited work as a foreground service: a quiet line on the transfers channel while it syncs. */
    override suspend fun getForegroundInfo(): ForegroundInfo {
        PhoneNotices.channels(applicationContext)
        return ForegroundInfo(
            NOTIFICATION_ID,
            Notification.Builder(applicationContext, HuddlePush.TRANSFERS.id)
                .setSmallIcon(R.drawable.ic_stat_kjb)
                .setContentTitle(applicationContext.getString(R.string.huddle_push_checking))
                .setOngoing(true)
                .build(),
        )
    }

    companion object {
        /** Beside the downloads' (4) and song files' (lane A2: 6 and 7). */
        private const val NOTIFICATION_ID = 8
        private const val RETRIES = 2

        fun enqueue(context: Context) {
            WorkManager.getInstance(context).enqueueUniqueWork(
                "huddle-wake",
                ExistingWorkPolicy.APPEND_OR_REPLACE,
                OneTimeWorkRequestBuilder<HuddleWakeWorker>()
                    .setConstraints(Constraints.Builder().setRequiredNetworkType(NetworkType.CONNECTED).build())
                    .setExpedited(OutOfQuotaPolicy.RUN_AS_NON_EXPEDITED_WORK_REQUEST)
                    .build(),
            )
        }
    }
}
