package app.lyrify.player

import org.junit.Assert.assertEquals
import org.junit.Test
import org.junit.runner.JUnitCore
import org.junit.runner.Request

/** Never to land: each mutant of the late reads against the tests of them. */
class LateMutantsTest {
    @Test
    fun `each mutant`() {
        val tests = listOf(ExtrasDriverTest::class.java, QueueStoreTest::class.java).flatMap { type ->
            type.methods.filter { it.isAnnotationPresent(Test::class.java) && WORDS.any { word -> word in it.name } }.map { type to it.name }
        }
        // Name of each failed test, and whether an assertion of its own failed it.
        fun failed() = tests.flatMap { (type, name) -> JUnitCore().run(Request.method(type, name)).failures.map { name.take(50) to (it.exception is AssertionError && "run to completion" !in it.message.orEmpty()) } }
        assertEquals("with no mutant, of ${tests.size}", emptyList<Pair<String, Boolean>>(), failed())
        val killed = NAMES.mapIndexed { at, name ->
            lateMutant = at + 1
            name to failed()
        }
        lateMutant = 0
        val alive = killed.filter { it.second.isEmpty() }.map { it.first }
        val noAssertion = killed.filter { (_, by) -> by.isNotEmpty() && by.none { it.second } }.map { it.first }
        throw AssertionError("MUTANTS ${killed.size}, ${tests.size} tests; ALIVE $alive; KILLED BY NO ASSERTION $noAssertion; tests per mutant ${killed.map { it.second.size }}")
    }

    private companion object {
        val WORDS = listOf("only later", "only after the start", "late queues", "waiting queue was made meanwhile", "cannot be read close the player")
        val NAMES = listOf(
            "the usual speed kept wins",
            "the usual speed of meanwhile always wins",
            "the kept speeds win",
            "the kept part wins",
            "the kept part is lost",
            "the ids of meanwhile are lost",
            "the bookmarks of meanwhile are lost",
            "the places of meanwhile are lost",
            "song state is not read again",
            "song state stays unwritten after its late read",
            "song state counts as unreadable after its late read",
            "song state is taken as it was kept",
            "queues are not read again",
            "queues no version can read are read again",
            "late queues that could not be written count",
            "late queues are never written",
            "a queue made as the late ones are written is lost",
            "the queues stay unwritten after their late read",
            "the kept Repeat is lost",
            "the kept Repeat wins",
            "the late queues are not shown",
            "Repeat is not told with the late queues",
            "nothing is kept after the late read",
            "none made is a book of its own",
            "the kept queues keep their ids",
            "the kept songs keep their uids",
            "the kept order before Shuffle is lost",
            "the kept Recent is lost",
            "the kept Saved are lost",
            "the kept pins are lost",
            "the next queue takes an id in use",
            "the next song takes a uid in use",
            "the kept queue playing takes over",
            "the kept queue playing is no longer playing",
            "a kept Camp queue goes with no Camp live",
            "a second copy of the live Camp's queue comes in",
        )
    }
}
