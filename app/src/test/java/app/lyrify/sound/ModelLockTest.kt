package app.lyrify.sound

import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.async
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeout
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import java.io.File
import java.nio.channels.FileChannel
import java.nio.file.StandardOpenOption

/**
 * The models' lock across KJB's processes: another process holding `models.lock` (here a second JVM, as `:readalong`
 * would) ends a tried holder and keeps a waiting one waiting; its death lets go of the lock; two holders in one process
 * never throw on a second Java FileLock.
 */
class ModelLockTest {
    @get:Rule val folder = TemporaryFolder()

    /** A second JVM that holds [file]'s lock until it is killed. */
    private fun otherProcess(file: File): Process {
        val classpath = listOf(LockHolder::class.java, Unit::class.java).joinToString(File.pathSeparator) { File(it.protectionDomain.codeSource.location.toURI()).path }
        val process = ProcessBuilder(File(System.getProperty("java.home"), "bin/java").path, "-cp", classpath, LockHolder::class.java.name, file.path).start()
        assertEquals("held", process.inputStream.bufferedReader().readLine())
        return process
    }

    @Test
    fun `another process holding the lock ends a tried holder, and its death lets go of the lock`() = runBlocking {
        val file = folder.newFile("models.lock")
        val other = otherProcess(file)
        val lock = ModelLock(file)
        var ran = false
        assertNull(lock.holding(wait = false) { ran = true })
        assertFalse(ran)
        other.destroyForcibly().waitFor()
        assertEquals("ran", lock.holding(wait = false) { "ran" })
    }

    @Test
    fun `a waiting holder gets the lock once the other process dies`() = runBlocking {
        val file = folder.newFile("models.lock")
        val other = otherProcess(file)
        val lock = ModelLock(file)
        val waiting = async(Dispatchers.IO) { lock.holding(wait = true) { "ran" } }
        Thread.sleep(300)
        assertFalse(waiting.isCompleted)
        other.destroyForcibly().waitFor()
        assertEquals("ran", withTimeout(10_000) { waiting.await() })
    }

    @Test
    fun `a second holder in the same process is refused while the first holds, and never throws`() = runBlocking {
        val lock = ModelLock(folder.newFile("models.lock"))
        val inner = lock.holding(wait = false) { lock.holding(wait = false) { "second" } }
        assertNull(inner)
        assertEquals("again", lock.holding(wait = false) { "again" })
    }
}

/** The other process: takes the lock, says so, and holds it until it is killed. */
object LockHolder {
    @JvmStatic
    fun main(args: Array<String>) {
        FileChannel.open(File(args[0]).toPath(), StandardOpenOption.CREATE, StandardOpenOption.WRITE).lock()
        println("held")
        System.out.flush()
        Thread.sleep(Long.MAX_VALUE)
    }
}
