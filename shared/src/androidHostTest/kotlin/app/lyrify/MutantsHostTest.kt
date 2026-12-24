package app.lyrify

import java.util.concurrent.CompletableFuture
import java.util.concurrent.TimeUnit
import java.util.concurrent.TimeoutException
import kotlin.concurrent.thread
import org.junit.Assert.fail
import org.junit.Test
import org.junit.runner.JUnitCore
import org.junit.runner.Request
import org.junit.runner.RunWith
import org.junit.runners.Parameterized

/** Every case fails, on purpose: the gate lists a failed test with its message, here the verdict on one mutant. */
@RunWith(Parameterized::class)
class MutantsHostTest(private val what: String, private val owner: String, private val start: String, private val number: Int) {
    @Test
    fun mutant() {
        val asIs = asIs.getOrPut(owner to start) { listOf(run(owner, start)) }.single()
        mutantMet = false
        mutantOn = number
        val why = try { run(owner, start) } finally { mutantOn = 0 }
        fail(
            when {
                asIs != null -> "NOT RUN, its test fails as it is"
                !mutantMet -> "NOT RUN, its test never came to it"
                why == null -> "ALIVE"
                else -> "KILLED"
            } + " | $start | ${asIs ?: why}",
        )
    }

    /** Why the test fails, null when it passes. */
    private fun run(owner: String, start: String): String? {
        val type = Class.forName(owner)
        val name = type.methods.map { it.name }.single { it.startsWith(start) }
        val answer = CompletableFuture<String?>()
        thread(isDaemon = true) {
            val result = JUnitCore().run(Request.method(type, name))
            answer.complete(if (result.runCount != 1) "ran ${result.runCount}" else result.failures.firstOrNull()?.let { "${it.exception::class.simpleName}: ${it.message.orEmpty().take(150).replace('\n', ' ')}" })
        }
        return try {
            answer.get(150, TimeUnit.SECONDS)
        } catch (e: TimeoutException) {
            "no answer in 150 s"
        }
    }

    companion object {
        private val asIs = mutableMapOf<Pair<String, String>, List<String?>>()

        @JvmStatic
        @Parameterized.Parameters(name = "{3} {0}")
        fun mutants(): List<Array<Any>> = listOf(
            arrayOf<Any>("a negative count is taken", "app.lyrify.books.FileChaptersTest", "a Nero list cut short is no chapters", 62),
            arrayOf<Any>("no limit on ID3 chapters", "app.lyrify.books.FileChaptersTest", "only so many ID3 chapters", 66),
            arrayOf<Any>("compressed chapters are read", "app.lyrify.books.FileChaptersTest", "an ID3 chapter with a large picture", 67),
            arrayOf<Any>("chapters no larger than lyrics", "app.lyrify.books.FileChaptersTest", "an ID3 chapter with a large picture", 68),
            arrayOf<Any>("the root table is not asked", "app.lyrify.books.FileChaptersTest", "ID3 chapters that start together", 69),
            arrayOf<Any>("chapters not listed come first", "app.lyrify.books.FileChaptersTest", "ID3 chapters that start together", 70),
            arrayOf<Any>("a chapter without its times is read", "app.lyrify.books.FileChaptersTest", "an ID3 chapter cut short", 71),
            arrayOf<Any>("a chapter may end before it starts", "app.lyrify.books.FileChaptersTest", "an ID3 chapter cut short", 72),
            arrayOf<Any>("the last title wins", "app.lyrify.books.FileChaptersTest", "ID3 chapters of either version", 73),
            arrayOf<Any>("a compressed title is read", "app.lyrify.books.FileChaptersTest", "an ID3 chapter with a large picture", 74),
            arrayOf<Any>("a table cut short is read", "app.lyrify.books.FileChaptersTest", "an ID3 chapter cut short", 75),
            arrayOf<Any>("any table is the root", "app.lyrify.books.FileChaptersTest", "ID3 chapters that start together", 76),
        )
    }
}
