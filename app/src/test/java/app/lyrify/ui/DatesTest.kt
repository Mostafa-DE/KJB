package app.lyrify.ui

import androidx.activity.ComponentActivity
import androidx.compose.ui.test.junit4.v2.createAndroidComposeRule
import java.time.LocalDate
import java.time.LocalDateTime
import java.time.ZoneId
import org.junit.Assert.assertEquals
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

/** The app's dates as its screens show them today, kept as they are when the helpers move to the shared screens (U2d-g). */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35])
class DatesTest {
    @get:Rule
    val compose = createAndroidComposeRule<ComponentActivity>()

    @Test
    fun songInfosDateIsTheDayWithItsMonthShortAndItsYear() {
        fun at(year: Int, month: Int, day: Int, hour: Int, minute: Int = 0) = LocalDateTime.of(year, month, day, hour, minute).atZone(ZoneId.systemDefault()).toInstant().toEpochMilli()
        var said = emptyList<String>()
        compose.setContent { said = listOf(at(2026, 11, 4, 12), at(2027, 1, 1, 0), at(2025, 12, 31, 23, 59), at(2026, 3, 9, 7)).map { dateText(it) } }
        compose.waitForIdle()
        assertEquals(listOf("Nov 4, 2026", "Jan 1, 2027", "Dec 31, 2025", "Mar 9, 2026"), said)
    }

    @Test
    fun todayIsThePhonesDate() {
        var today = ""
        compose.setContent { today = rememberToday().toString() }
        compose.waitForIdle()
        assertEquals(LocalDate.now().toString(), today)
    }
}
