package dev.or2.central.analytics

import dev.or2.central.db.repositories.WorldRepository
import dev.or2.central.http.WorldKeyVerifier
import io.ktor.http.ContentType
import io.ktor.http.HttpStatusCode
import io.ktor.server.request.header
import io.ktor.server.request.receive
import io.ktor.server.response.respond
import io.ktor.server.response.respondText
import io.ktor.server.routing.Route
import io.ktor.server.routing.get
import io.ktor.server.routing.post
import java.io.ByteArrayInputStream
import java.util.zip.GZIPInputStream
import kotlinx.serialization.json.Json

private val ingestJson = Json { ignoreUnknownKeys = true }

fun Route.analyticsHttpRoutes(
    worldRepository: WorldRepository,
    worldKeyVerifier: WorldKeyVerifier,
    ingestService: AnalyticsIngestService,
    ingestEnabled: Boolean,
) {
    post("/internal/analytics/ingest") {
        if (!ingestEnabled) {
            call.respondText("ingest disabled", status = HttpStatusCode.ServiceUnavailable)
            return@post
        }
        val worldId = call.request.header("X-World-Id")?.toIntOrNull()
        val worldKey = call.request.header("X-World-Key").orEmpty()
        if (worldId == null) {
            call.respondText("missing world id", status = HttpStatusCode.Unauthorized)
            return@post
        }
        val row = worldRepository.findForAuth(worldId)
        if (row == null || !row.enabled || !worldKeyVerifier.verify(row, worldKey.toByteArray(Charsets.UTF_8))) {
            call.respondText("unauthorized", status = HttpStatusCode.Unauthorized)
            return@post
        }
        val raw = call.receive<ByteArray>()
        val decoded =
            if (call.request.header("Content-Encoding").equals("gzip", ignoreCase = true)) {
                GZIPInputStream(ByteArrayInputStream(raw)).readBytes()
            } else {
                raw
            }
        val request =
            try {
                ingestJson.decodeFromString(AnalyticsIngestRequest.serializer(), decoded.decodeToString())
            } catch (_: Exception) {
                call.respondText("invalid payload", status = HttpStatusCode.BadRequest)
                return@post
            }
        if (request.worldId != worldId) {
            call.respondText("world mismatch", status = HttpStatusCode.BadRequest)
            return@post
        }
        val response =
            try {
                ingestService.ingest(worldId, request.events)
            } catch (e: IllegalArgumentException) {
                call.respondText(e.message ?: "bad request", status = HttpStatusCode.BadRequest)
                return@post
            }
        call.respond(response)
    }

    get("/internal/analytics/health") {
        call.respondText("ok", ContentType.Text.Plain)
    }
}
