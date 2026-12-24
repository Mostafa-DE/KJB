package app.lyrify.huddle

import app.lyrify.syncFile
import kotlinx.cinterop.ExperimentalForeignApi
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancelAndJoin
import kotlinx.coroutines.job
import kotlinx.coroutines.runBlocking
import okio.FileSystem
import okio.Path
import platform.posix.O_RDONLY
import platform.posix.close
import platform.posix.fcntl
import platform.posix.fsync
import platform.posix.open
import kotlin.random.Random
import kotlin.test.Test
import kotlin.test.assertTrue
import kotlin.time.TimeSource

/** Not for merging: one write's time with each kind of sync. */
@OptIn(ExperimentalForeignApi::class)
class SyncTimeIosTest {
    private fun id(n: Int) = "0123456789abcdefghijkl$n".takeLast(22)
    private fun big(friends: Int): HuddleState = HuddleState(
        name = "Wren", self = id(1), level = Messages.LEVEL,
        friends = (1..friends).map { f ->
            Friend(id(f), "Kit $f", id(f + 100), id(f + 200), "k".repeat(43), "k".repeat(43), id(f + 300), addedAt = 1_800_000_000_000L, lastSentAt = 1_800_000_000_000L, seen = (1..200).map { id(f * 1000 + it) }, self = id(f + 400))
        },
        plays = (1..friends).map { FriendPlay(id(it), 1_800_000_000_000L, CardSong("Paper Lantern", "Kit Calloway", "Harbour Glass", 200_000)) },
        outbox = (1..friends).map { Outgoing(id(it + 500), id(it + 100), "d".repeat(700), Kind.PLAY, 1_800_000_000_000L) },
    )

    private fun full(path: Path, call: Int) {
        val fd = open(path.toString(), O_RDONLY)
        check(fd >= 0 && (if (call == 0) fsync(fd) else fcntl(fd, call)) != -1) { "call $call" }
        close(fd)
    }

    @Test
    fun times() = runBlocking {
        for (friends in listOf(3, 10)) for (round in 1..2) for ((name, sync) in listOf<Pair<String, (Path) -> Unit>>("none" to {}, "fsync" to { full(it, 0) }, "barrier" to { full(it, 85) }, "syncFile" to ::syncFile)) {
            val folder = FileSystem.SYSTEM_TEMPORARY_DIRECTORY / "kjb-time-${Random.nextLong().toULong()}"
            val scope = CoroutineScope(Dispatchers.Default + SupervisorJob())
            val store = OkioHuddleFiles(FileSystem.SYSTEM, folder / "huddle.json", folder, scope, { 0L }, sync) { println(it) }
            assertTrue(store.change { big(friends) })
            val took = (1..100).map { n ->
                val from = TimeSource.Monotonic.markNow()
                assertTrue(store.change { it.copy(push = "t$n") })
                from.elapsedNow().inWholeMicroseconds
            }.sorted()
            println("SYNCTIME friends=$friends bytes=${FileSystem.SYSTEM.metadata(folder / "huddle.json").size} round=$round $name median=${took[50]}us p95=${took[95]}us max=${took[99]}us")
            scope.coroutineContext.job.cancelAndJoin()
            FileSystem.SYSTEM.deleteRecursively(folder)
        }
    }
}
