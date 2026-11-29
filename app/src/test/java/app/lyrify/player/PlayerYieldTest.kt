package app.lyrify.player

import androidx.media3.common.Player
import app.lyrify.audio.FadeRig
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.test.StandardTestDispatcher
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * KJB's player letting go of its songs for a tag write in place, over the crossfade engine and fake players: which
 * songs it has open, and that it always comes back to the same song, place and play. Made-up names only.
 */
@OptIn(ExperimentalCoroutinesApi::class)
class PlayerYieldTest {
    @Test
    fun `KJB's player has the song playing, the one before and the next one open, lets go of both for a write and comes back where it was`() = runTest {
        for (crossfade in listOf(0, 6)) {
            val rig = FadeRig(this, crossfade)
            val yielding = PlayerYield(StandardTestDispatcher(testScheduler))
            yielding.attach(rig.engine) { uid -> rig.songOf(uid).path }
            rig.run(20_000)
            val playing = rig.engine.loaded[rig.engine.index]
            val place = rig.engine.positionMs

            // The song before it too (round to the last), which Crossfade may still be fading out.
            assertEquals("crossfade $crossfade", setOf(rig.songs[3].path, rig.songs[0].path, rig.songs[1].path), yielding.holding())

            yielding.letGo()
            // Crossfade's second player, waiting with the next song, is let go on the engine's next turn.
            rig.run(100)
            assertTrue("crossfade $crossfade", rig.live.all { it.playbackState == Player.STATE_IDLE })
            rig.run(2_000)
            assertTrue("crossfade $crossfade: nothing opened again while it waits", rig.live.all { it.playbackState == Player.STATE_IDLE })

            yielding.comeBack()
            rig.run(1_000)
            assertEquals("crossfade $crossfade", playing, rig.engine.loaded[rig.engine.index])
            assertTrue("crossfade $crossfade: ${rig.engine.positionMs} from $place", rig.engine.positionMs in place..place + 1_000)
            assertTrue("crossfade $crossfade", rig.engine.isPlaying)

            // A second call changes nothing; nor does one after the user moved the player meanwhile.
            yielding.comeBack()
            yielding.letGo()
            rig.engine.seek(2, 0)
            rig.run(1_000)
            yielding.comeBack()
            rig.run(1_000)
            assertEquals("crossfade $crossfade", rig.uids[2], rig.engine.loaded[rig.engine.index])
        }
    }

    @Test
    fun `a paused player comes back paused, at its place`() = runTest {
        val rig = FadeRig(this, crossfadeSeconds = 0)
        val yielding = PlayerYield(StandardTestDispatcher(testScheduler))
        yielding.attach(rig.engine) { uid -> rig.songOf(uid).path }
        rig.run(10_000)
        rig.engine.setPlayWhenReady(false)
        rig.run(100)
        val place = rig.engine.positionMs

        yielding.letGo()
        yielding.comeBack()
        rig.run(1_000)

        assertEquals(place, rig.engine.positionMs)
        assertEquals(false, rig.engine.playWhenReady)
        assertEquals(Player.STATE_READY, rig.engine.playbackState)
    }
}
