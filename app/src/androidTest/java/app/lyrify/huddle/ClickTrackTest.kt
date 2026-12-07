package app.lyrify.huddle

import android.media.AudioAttributes
import android.media.AudioFormat
import android.media.AudioTimestamp
import android.media.AudioTrack
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import app.lyrify.BuildConfig
import app.lyrify.USER_AGENT
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertNotNull
import org.junit.Test
import org.junit.runner.RunWith
import java.io.File
import kotlin.concurrent.thread
import kotlin.math.PI
import kotlin.math.sin

/**
 * The heard-time check's Android half (lyrify-bench handoff/ios/design.md 4.1, build-plan.md 3 "Heard time"), on the
 * ios/spike branch only: the iPhone spike's click track (a 5 ms 1 kHz burst every half second, 48 kHz stereo) started
 * at the next whole 30 s of the server's clock, as the spike's "Click track on server time" starts it. The server's
 * clock comes from today's HuddleClient and CampClock. Every second it writes the place in the track heard and the
 * server time it was heard at, from AudioTrack's presentation timestamp, to ClickTrack.txt in this app's files folder.
 */
@RunWith(AndroidJUnit4::class)
class ClickTrackTest {
    @Test
    fun playsTheClickTrackOnServerTime() = runBlocking {
        val server = HuddleClient(BuildConfig.HUDDLE_HOST, USER_AGENT)
        val clock = CampClock()
        repeat(CLOCK_SAMPLES) { server.serverClock()?.let(clock::add) }
        val offset = clock.offsetMs
        assertNotNull("no server clock from ${BuildConfig.HUDDLE_HOST}", offset)
        val serverNow = System.nanoTime() / NANOS_PER_MS + offset!!
        val start = ((serverNow + LEAD_MS) / START_STEP_MS + 1) * START_STEP_MS

        val samples = ShortArray(RATE * SECONDS * 2) { at ->
            val frame = at / 2
            if (frame % (RATE / 2) < RATE / 200) (0.5 * Short.MAX_VALUE * sin(2 * PI * HERTZ * frame / RATE)).toInt().toShort() else 0.toShort()
        }
        val track = AudioTrack.Builder()
            .setAudioAttributes(AudioAttributes.Builder().setUsage(AudioAttributes.USAGE_MEDIA).setContentType(AudioAttributes.CONTENT_TYPE_MUSIC).build())
            .setAudioFormat(AudioFormat.Builder().setEncoding(AudioFormat.ENCODING_PCM_16BIT).setSampleRate(RATE).setChannelMask(AudioFormat.CHANNEL_OUT_STEREO).build())
            .setTransferMode(AudioTrack.MODE_STREAM)
            .build()
        val lines = mutableListOf("click track scheduled at server $start ms, clock round trip ${clock.rttMs} ms, ${BuildConfig.HUDDLE_HOST}")
        try {
            // Filled before play, so the first click goes out at the start, not after the first write.
            val filled = track.write(samples, 0, samples.size, AudioTrack.WRITE_NON_BLOCKING).coerceAtLeast(0)
            Thread.sleep(maxOf(0L, start - offset - System.nanoTime() / NANOS_PER_MS))
            track.play()
            val writer = thread { track.write(samples, filled, samples.size - filled, AudioTrack.WRITE_BLOCKING) }
            val stamp = AudioTimestamp()
            repeat(SECONDS) {
                Thread.sleep(1_000)
                if (track.getTimestamp(stamp)) {
                    lines += "${stamp.framePosition * 1_000 / RATE} ms at server ${stamp.nanoTime / NANOS_PER_MS + offset} ms"
                }
            }
            writer.join()
        } finally {
            track.release()
        }
        val context = InstrumentationRegistry.getInstrumentation().targetContext
        File(context.getExternalFilesDir(null), "ClickTrack.txt").writeText(lines.joinToString("\n"))
    }

    private companion object {
        const val RATE = 48_000
        const val SECONDS = 60
        const val HERTZ = 1_000.0
        const val CLOCK_SAMPLES = 5
        const val NANOS_PER_MS = 1_000_000L
        const val LEAD_MS = 3_000L
        const val START_STEP_MS = 30_000L
    }
}
