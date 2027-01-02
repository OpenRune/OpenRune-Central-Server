package dev.or2.central.analytics

import kotlinx.serialization.Serializable
import kotlinx.serialization.json.JsonObject

@Serializable
data class AnalyticsIngestRequest(
    val worldId: Int,
    val events: List<AnalyticsEventDto>,
)

@Serializable
data class AnalyticsEventDto(
    val eventId: String,
    val sequence: Long,
    val eventType: String,
    val occurredAt: Long,
    val worldType: String = "main",
    val accountId: Int? = null,
    val characterId: Int? = null,
    val payload: JsonObject = JsonObject(emptyMap()),
)

@Serializable
data class AnalyticsIngestResponse(
    val ackedSequence: Long,
    val accepted: Int,
    val duplicates: Int,
    val rejected: Int,
)
