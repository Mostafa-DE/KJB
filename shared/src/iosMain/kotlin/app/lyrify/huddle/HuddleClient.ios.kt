package app.lyrify.huddle

/** [HttpPort] over Ktor's Darwin engine (NSURLSession). */
class KtorHttp : HttpPort {
    override suspend fun exchange(request: HttpRequest): HttpAnswer = HttpAnswer.Unsent
}
