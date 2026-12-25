package app.lyrify.library

import app.lyrify.newCollator
import kotlin.random.Random
import kotlin.test.Test
import kotlin.test.assertEquals

/**
 * The A to Z headings and name orders every list uses (lyrify-bench handoff/ios/design.md 13, T-A12-1), as
 * [nameLetter], the Latin test and the JVM's Collator (java.text) in en_US gave them before they moved: accents, case,
 * Arabic, a leading "The", "ß", "ǆ", "Ł", a Deseret letter (outside the BMP, its capital too) and digits that are not
 * ASCII. ICU (Android phones, and Foundation's compare on iPhone, A-36) orders these the same
 * (handoff/ios/a12-icu-probe). The JVM runs them in en_US (shared/build.gradle.kts); the simulator in the device's own
 * language.
 */
class NameOrderTest {
    private val collator = newCollator()

    @Test
    fun `each name files under its heading`() {
        HEADINGS.forEach { (name, heading) -> assertEquals(heading, nameLetter(name), name) }
    }

    @Test
    fun `names go by heading then by the collator with numbers by their value`() {
        assertEquals(ORDER, ORDER.reversed().sortedWith(nameOrder(collator)))
        assertEquals(ORDER, ORDER.shuffled(Random(12)).sortedWith(nameOrder(collator)))
    }

    @Test
    fun `a Latin heading goes before every other script even where the collator puts it after`() {
        assertEquals(SCRIPTS, SCRIPTS.reversed().sortedWith(nameOrder(collator)))
    }

    @Test
    fun `folder names go in the collator's order with numbers by their value`() {
        assertEquals(FOLDERS, FOLDERS.reversed().sortedWith(numericOrder(collator)))
        assertEquals(FOLDERS, FOLDERS.shuffled(Random(12)).sortedWith(numericOrder(collator)))
    }

    private companion object {
        const val DESERET = "𐐨𐐯𐑅𐐨𐑉𐐯𐐻"

        // No "Ł" here: the JDK's rules put it after "Z", ICU's (phones, Foundation) after "L". SCRIPTS orders it.
        val ORDER = listOf(
            "", "!!!", "#1 Hits", "2 Rivers", "٣ Rivers", "10 Rivers", "１０ Rivers", "...And Kit", "auk", "Auk",
            "(Don't Go) Home", "ǆungla", "Émile Kit", "eve lumen", "Eve Lumen", "Ève Lumen", "Lumen Auk", "Mira",
            "ßeta Kit", "The Auk Choir", "the wren band", "'Til Dawn", "Track 2", "Track ٢", "Track 02", "Track 10",
            "Ｗren", "Zoe Wren", "Zoë Wren", "Кино", "أحمد", "باسم", DESERET,
        )

        /** The JDK's collator puts the Greek, Cyrillic and Arabic letters before "ẞ"; the heading puts every Latin one first. */
        val SCRIPTS = listOf("Łódź Wren", "ẞtadt Kit", "Ωmega Auk", "Кино", "باسم")

        val FOLDERS = listOf("disc 2b", "Disc １", "Disc 2", "Disc 02", "Disc ٣", "Disc 10")

        val HEADINGS = mapOf(
            "" to "#", "!!!" to "#", "#1 Hits" to "#", "2 Rivers" to "#", "٣ Rivers" to "#", "１０ Rivers" to "#",
            "...And Kit" to "A", "auk" to "A", "(Don't Go) Home" to "D", "ǆungla" to "D", "Émile Kit" to "E",
            "Ève Lumen" to "E", "eve lumen" to "E", "Łódź Wren" to "Ł", "ßeta Kit" to "ß",
            "ẞtadt Kit" to "ẞ", "the wren band" to "T", "'Til Dawn" to "T", "Track ٢" to "T", "Ｗren" to "W",
            "\uD83E\uDD0D Wren" to "W", "\uD840\uDC0B Wren" to "\uD840\uDC0B",
            "Zoë Wren" to "Z", "Ωmega Auk" to "Ω", "Кино" to "К",
            "أحمد" to "ا", "باسم" to "ب", DESERET to "𐐀",
        )
    }
}
