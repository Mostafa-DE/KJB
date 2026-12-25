package app.lyrify.player

import app.lyrify.audio.OutputKey
import app.lyrify.audio.OutputKind
import platform.AVFAudio.AVAudioSession
import platform.AVFAudio.AVAudioSessionCategoryPlayback
import platform.AVFAudio.AVAudioSessionPortAirPlay
import platform.AVFAudio.AVAudioSessionPortBluetoothA2DP
import platform.AVFAudio.AVAudioSessionPortBluetoothHFP
import platform.AVFAudio.AVAudioSessionPortBluetoothLE
import platform.AVFAudio.AVAudioSessionPortBuiltInReceiver
import platform.AVFAudio.AVAudioSessionPortBuiltInSpeaker
import platform.AVFAudio.AVAudioSessionPortCarAudio
import platform.AVFAudio.AVAudioSessionPortHeadphones
import platform.AVFAudio.AVAudioSessionPortLineOut
import platform.AVFAudio.AVAudioSessionPortUSBAudio
import platform.UIKit.UIBackgroundTaskInvalid
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertTrue

/** [IosPhone] over the simulator's own session and a fake of UIApplication's tasks. On CI only. */
class PhoneGlueIosTest {
    private val asked = mutableListOf<String>()
    private var given = 7uL
    private var leftSeconds = 28.0
    private var nowMs = 1_000_000L
    private var expire: () -> Unit = {}
    private val phone = IosPhone(
        { asked += "told" },
        object : BackgroundTasks {
            override fun begin(expired: () -> Unit): ULong = given.also {
                asked += "begin"
                expire = expired
            }

            override fun end(task: ULong) {
                asked += "end $task"
            }

            override val leftSeconds: Double get() = this@PhoneGlueIosTest.leftSeconds
        },
        { nowMs },
    )

    @Test
    fun `a background task ends once and one iOS refuses never`() {
        phone.beginTask()
        phone.endTask()
        phone.endTask()
        assertEquals(listOf("begin", "end 7"), asked)

        asked.clear()
        given = UIBackgroundTaskInvalid
        phone.beginTask()
        assertEquals(0L, phone.taskLeftMs)
        phone.endTask()
        assertEquals(listOf("begin"), asked)
    }

    @Test
    fun `a background task iOS ends early is told and then ended`() {
        phone.beginTask()
        expire()
        phone.endTask()
        assertEquals(listOf("begin", "told", "end 7"), asked)
    }

    @Test
    fun `the time left is never more than one task's however much iOS tells`() {
        phone.beginTask()
        assertEquals(28_000L, phone.taskLeftMs)
        // As in front, where iOS tells no end.
        leftSeconds = Double.MAX_VALUE
        assertEquals(IosPhone.TASK_MS, phone.taskLeftMs)
        nowMs += 20_000
        assertEquals(IosPhone.TASK_MS - 20_000, phone.taskLeftMs)
    }

    @Test
    fun `the session is one for playing music`() {
        assertTrue(phone.activate(), "refused")
        assertEquals(AVAudioSessionCategoryPlayback, AVAudioSession.sharedInstance().category)
        phone.deactivate()
    }

    @Test
    fun `an output is told by its kind and Bluetooth by its name too`() {
        val told = listOf(
            AVAudioSessionPortBuiltInSpeaker, AVAudioSessionPortBuiltInReceiver, null, AVAudioSessionPortHeadphones, AVAudioSessionPortLineOut,
            AVAudioSessionPortUSBAudio, AVAudioSessionPortCarAudio, AVAudioSessionPortAirPlay,
        ).map { outputOf(it, "Harbour Glass") }
        val kinds = listOf(
            OutputKind.SPEAKER, OutputKind.SPEAKER, OutputKind.SPEAKER, OutputKind.WIRED, OutputKind.WIRED,
            OutputKind.USB, OutputKind.CAR, OutputKind.OTHER,
        )
        assertEquals(kinds.map { OutputKey(it) }, told)
        for (type in listOf(AVAudioSessionPortBluetoothA2DP, AVAudioSessionPortBluetoothHFP, AVAudioSessionPortBluetoothLE)) {
            assertEquals(OutputKey(OutputKind.BLUETOOTH, "Harbour Glass"), outputOf(type, " Harbour Glass "))
            assertEquals(OutputKey(OutputKind.BLUETOOTH), outputOf(type, " "))
        }
    }
}
