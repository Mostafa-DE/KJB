package app.lyrify.huddle

import io.ktor.server.application.Application
import io.ktor.server.cio.CIO
import io.ktor.server.engine.embeddedServer
import kotlinx.coroutines.runBlocking

/** [use] with the port of a stand-in server on 127.0.0.1 made by [module], stopped after. */
internal fun <T> serve(module: Application.() -> Unit, use: suspend (port: Int) -> T): T = runBlocking {
    val server = embeddedServer(CIO, port = 0, host = "127.0.0.1", module = module).start(wait = false)
    try {
        use(server.engine.resolvedConnectors().first().port)
    } finally {
        server.stop(0, 0)
    }
}
