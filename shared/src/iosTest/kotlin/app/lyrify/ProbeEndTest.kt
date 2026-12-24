package app.lyrify

import kotlin.system.exitProcess
import kotlin.test.Test
import platform.posix.abort

/** Throwaway: a process that ends halfway by itself, its exit code 0. */
class ProbeExitTest {
    @Test
    fun a() = Unit

    @Test
    fun b() {
        exitProcess(0)
    }

    @Test
    fun c() = Unit
}

/** Throwaway: a process that crashes halfway. */
class ProbeAbortTest {
    @Test
    fun a() = Unit

    @Test
    fun b() {
        abort()
    }

    @Test
    fun c() = Unit
}
