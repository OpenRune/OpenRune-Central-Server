package dev.or2.central.http

import dev.or2.central.analytics.AnalyticsIngest
import dev.or2.central.db.repositories.WorldRepository
import io.ktor.http.ContentType
import io.ktor.http.HttpHeaders
import io.ktor.http.HttpStatusCode
import io.ktor.server.request.header
import io.ktor.server.request.receive
import io.ktor.server.response.respond
import io.ktor.server.response.respondBytes
import io.ktor.server.response.respondText
import io.ktor.server.routing.Route
import io.ktor.server.routing.get
import io.ktor.server.routing.post

private fun io.ktor.server.application.ApplicationCall.allowBrowserRead() {
    response.headers.append(HttpHeaders.AccessControlAllowOrigin, "*")
}

fun Route.centralHttpRoutes(
    worldListCache: WorldListCache,
    javConfigCache: JavConfigCache,
    analyticsIngest: AnalyticsIngest? = null,
    worldRepository: WorldRepository? = null,
    worldKeyVerifier: WorldKeyVerifier? = null,
) {
    post("/internal/analytics/ingest") {
        val ingest = analyticsIngest
        val worlds = worldRepository
        val verifier = worldKeyVerifier
        if (ingest == null || worlds == null || verifier == null) {
            call.respondText("analytics unavailable", ContentType.Text.Plain, HttpStatusCode.ServiceUnavailable)
            return@post
        }
        val worldId = call.request.header("X-World-Id")?.toIntOrNull()
        val worldKey = call.request.header("X-World-Key").orEmpty()
        if (worldId == null) {
            call.respondText("missing world", ContentType.Text.Plain, HttpStatusCode.Unauthorized)
            return@post
        }
        val auth = worlds.findForAuth(worldId)
        if (auth == null || !verifier.verify(auth, worldKey.toByteArray(Charsets.UTF_8))) {
            call.respondText("unauthorized", ContentType.Text.Plain, HttpStatusCode.Unauthorized)
            return@post
        }
        val gzip = call.request.header(HttpHeaders.ContentEncoding)?.contains("gzip", ignoreCase = true) == true
        val acked = ingest.ingest(worldId, call.receive(), gzip)
        call.respondText("""{"ackedSequence":$acked}""", ContentType.Application.Json)
    }
    get("/worldslist.ws") {
        val bytes = worldListCache.snapshot()
        call.response.headers.append(HttpHeaders.CacheControl, "no-store")
        call.allowBrowserRead()
        call.respondBytes(bytes, ContentType.Application.OctetStream)
    }

    get("/worlds.js") {
        val body = worldListCache.worldListJsSnapshot()
        call.response.headers.append(HttpHeaders.CacheControl, "no-store")
        call.allowBrowserRead()
        call.respondText(body, ContentType.Application.Json)
    }

    get("/jav_config.ws") {
        val body =
            javConfigCache.snapshot()
                ?: run {
                    call.allowBrowserRead()
                    call.respondText(
                        "jav_config unavailable",
                        ContentType.Text.Plain,
                        HttpStatusCode.ServiceUnavailable,
                    )
                    return@get
                }
        call.response.headers.append(HttpHeaders.CacheControl, "no-store")
        call.allowBrowserRead()
        call.respondText(body, ContentType.Text.Plain)
    }

    get("/health") {
        call.respondText("ok", ContentType.Text.Plain)
    }
}
