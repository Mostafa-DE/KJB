package app.lyrify.huddle

import org.junit.Assert.assertEquals
import org.junit.Test
import java.util.Locale

/** CardsTest's phone-language test, left on the JVM when the rest moved to commonTest (design row A10): it sets the JVM's Locale. */
class CardsLocaleTest {
    private val lantern = CardSong("Paper Lantern", "Kit Calloway", "Harbour Glass", 201_000)

    @Test
    fun `a now's state is written the same in any phone language, so a Turkish phone's playing reads on every other`() {
        val now = Message.Now("m1", 1_700_000_000_000, lantern, NowState.PLAYING, 72_000)
        val before = Locale.getDefault()
        val sealed = try {
            // Turkish lower-cases "I" to a dotless "ı": "playıng" would read on no other phone.
            Locale.setDefault(Locale.forLanguageTag("tr-TR"))
            Messages.encode(now)
        } finally {
            Locale.setDefault(before)
        }
        assertEquals(now, Messages.decode(sealed))
    }
}
