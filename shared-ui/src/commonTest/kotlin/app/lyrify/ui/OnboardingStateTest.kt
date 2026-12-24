package app.lyrify.ui

import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNull

/** The first run's screens on each phone, the part that runs on the iPhone (setupScreens, setupPrimary, setupBack). */
class OnboardingStateTest {
    private val files = Access(notifications = false, allFiles = true)

    @Test
    fun bothPhonesScreenLists() {
        assertEquals(listOf(SetupScreen.WELCOME, SetupScreen.FILES, SetupScreen.OTHER_APPS, SetupScreen.READY), setupScreens(false, true))
        assertEquals(listOf(SetupScreen.FILES), setupScreens(true, true))
        assertEquals(listOf(SetupScreen.WELCOME, SetupScreen.READY), setupScreens(false, false))
        assertEquals(listOf(SetupScreen.WELCOME, SetupScreen.READY), setupScreens(true, false))
    }

    @Test
    fun onTheIphonesListWelcomeGoesToReady() {
        val screens = setupScreens(false, false)
        assertEquals(SetupMove.To(SetupScreen.READY), setupPrimary(screens, SetupScreen.WELCOME, files))
    }

    @Test
    fun onTheIphonesListReadyFinishesWithAndWithoutTheTour() {
        val screens = setupScreens(false, false)
        assertEquals(SetupMove.Finish(declinesTour = false), setupPrimary(screens, SetupScreen.READY, files))
        assertEquals(SetupMove.Finish(declinesTour = true), setupSecondary(screens, SetupScreen.READY))
    }

    @Test
    fun onTheIphonesListBackFromReadyIsWelcomeAndFromWelcomeIsNull() {
        val screens = setupScreens(false, false)
        assertEquals(SetupScreen.WELCOME, setupBack(screens, SetupScreen.READY))
        assertNull(setupBack(screens, SetupScreen.WELCOME))
    }
}
