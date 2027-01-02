package dev.or2.central.analytics

import java.sql.Connection
import java.sql.Types
import java.util.UUID
import javax.sql.DataSource
import kotlinx.serialization.json.Json
import org.postgresql.util.PGobject
import org.slf4j.LoggerFactory

class AnalyticsIngestService(
    private val dataSource: DataSource,
    private val processor: AnalyticsEventProcessor,
) {
    private val log = LoggerFactory.getLogger(AnalyticsIngestService::class.java)
    private val json = Json { ignoreUnknownKeys = true }

    fun ingest(worldId: Int, events: List<AnalyticsEventDto>): AnalyticsIngestResponse {
        if (events.isEmpty()) {
            return AnalyticsIngestResponse(ackedSequence(worldId), 0, 0, 0)
        }
        require(events.size <= MAX_BATCH) { "batch exceeds $MAX_BATCH events" }

        var accepted = 0
        var duplicates = 0
        var rejected = 0
        val newlyAccepted = ArrayList<AnalyticsEventDto>()

        dataSource.connection.use { conn ->
            conn.autoCommit = false
            try {
                ensureSequenceRow(conn, worldId)
                for (event in events.sortedBy { it.sequence }) {
                    when (insertEvent(conn, worldId, event)) {
                        InsertResult.ACCEPTED -> {
                            accepted++
                            newlyAccepted += event
                        }
                        InsertResult.DUPLICATE -> duplicates++
                        InsertResult.REJECTED -> rejected++
                    }
                }
                val acked = refreshContiguous(conn, worldId)
                conn.commit()
                if (newlyAccepted.isNotEmpty()) {
                    runCatching { processor.process(worldId, newlyAccepted) }
                        .onFailure { log.warn("Analytics processing failed for world {}", worldId, it) }
                }
                return AnalyticsIngestResponse(acked, accepted, duplicates, rejected)
            } catch (t: Throwable) {
                conn.rollback()
                recordFailure(worldId, t.message ?: t.javaClass.simpleName)
                throw t
            } finally {
                conn.autoCommit = true
            }
        }
    }

    fun ackedSequence(worldId: Int): Long {
        dataSource.connection.use { conn ->
            conn.prepareStatement(
                "SELECT last_contiguous_sequence FROM analytics.world_sequences WHERE world_id = ?",
            ).use { ps ->
                ps.setInt(1, worldId)
                ps.executeQuery().use { rs ->
                    return if (rs.next()) rs.getLong(1) else 0L
                }
            }
        }
    }

    private fun insertEvent(conn: Connection, worldId: Int, event: AnalyticsEventDto): InsertResult {
        val eventId =
            try {
                UUID.fromString(event.eventId)
            } catch (_: IllegalArgumentException) {
                return InsertResult.REJECTED
            }
        if (event.sequence <= 0L || event.eventType.isBlank()) {
            return InsertResult.REJECTED
        }
        conn.prepareStatement(
            """
            INSERT INTO analytics.game_events (
                event_id, world_id, world_type, sequence, event_type, occurred_at,
                account_id, character_id, payload, ingested_at
            ) VALUES (?, ?, ?, ?, ?, ?, ?, ?, ?, ?)
            ON CONFLICT DO NOTHING
            """.trimIndent(),
        ).use { ps ->
            ps.setObject(1, eventId)
            ps.setInt(2, worldId)
            ps.setString(3, event.worldType.ifBlank { "main" })
            ps.setLong(4, event.sequence)
            ps.setString(5, event.eventType)
            ps.setLong(6, event.occurredAt)
            if (event.accountId != null) ps.setInt(7, event.accountId) else ps.setNull(7, Types.INTEGER)
            if (event.characterId != null) ps.setInt(8, event.characterId) else ps.setNull(8, Types.INTEGER)
            ps.setObject(9, jsonb(json.encodeToString(JsonObjectSerializer, event.payload)))
            ps.setLong(10, System.currentTimeMillis())
            val inserted = ps.executeUpdate()
            if (inserted == 0) {
                return InsertResult.DUPLICATE
            }
        }
        conn.prepareStatement(
            """
            UPDATE analytics.world_sequences
            SET last_received_sequence = GREATEST(last_received_sequence, ?),
                last_event_at = ?,
                last_ingest_at = ?
            WHERE world_id = ?
            """.trimIndent(),
        ).use { ps ->
            ps.setLong(1, event.sequence)
            ps.setLong(2, event.occurredAt)
            ps.setLong(3, System.currentTimeMillis())
            ps.setInt(4, worldId)
            ps.executeUpdate()
        }
        return InsertResult.ACCEPTED
    }

    private fun refreshContiguous(conn: Connection, worldId: Int): Long {
        var contiguous = 0L
        conn.prepareStatement(
            "SELECT last_contiguous_sequence FROM analytics.world_sequences WHERE world_id = ? FOR UPDATE",
        ).use { ps ->
            ps.setInt(1, worldId)
            ps.executeQuery().use { rs ->
                if (rs.next()) contiguous = rs.getLong(1)
            }
        }
        conn.prepareStatement(
            """
            SELECT sequence FROM analytics.game_events
            WHERE world_id = ? AND sequence > ?
            ORDER BY sequence ASC
            """.trimIndent(),
        ).use { ps ->
            ps.setInt(1, worldId)
            ps.setLong(2, contiguous)
            ps.executeQuery().use { rs ->
                while (rs.next()) {
                    val seq = rs.getLong(1)
                    if (seq == contiguous + 1) {
                        contiguous = seq
                    } else if (seq > contiguous + 1) {
                        break
                    }
                }
            }
        }
        val lastReceived =
            conn.prepareStatement(
                "SELECT last_received_sequence FROM analytics.world_sequences WHERE world_id = ?",
            ).use { ps ->
                ps.setInt(1, worldId)
                ps.executeQuery().use { rs -> if (rs.next()) rs.getLong(1) else 0L }
            }
        conn.prepareStatement(
            """
            UPDATE analytics.world_sequences
            SET last_contiguous_sequence = ?, pending_gap = ?
            WHERE world_id = ?
            """.trimIndent(),
        ).use { ps ->
            ps.setLong(1, contiguous)
            ps.setBoolean(2, lastReceived > contiguous)
            ps.setInt(3, worldId)
            ps.executeUpdate()
        }
        return contiguous
    }

    private fun ensureSequenceRow(conn: Connection, worldId: Int) {
        conn.prepareStatement(
            """
            INSERT INTO analytics.world_sequences (world_id)
            VALUES (?)
            ON CONFLICT (world_id) DO NOTHING
            """.trimIndent(),
        ).use { ps ->
            ps.setInt(1, worldId)
            ps.executeUpdate()
        }
    }

    private fun recordFailure(worldId: Int, reason: String) {
        runCatching {
            dataSource.connection.use { conn ->
                conn.prepareStatement(
                    "INSERT INTO analytics.ingest_failures (world_id, reason, occurred_at) VALUES (?, ?, ?)",
                ).use { ps ->
                    ps.setInt(1, worldId)
                    ps.setString(2, reason.take(500))
                    ps.setLong(3, System.currentTimeMillis())
                    ps.executeUpdate()
                }
            }
        }
    }

    private fun jsonb(value: String): PGobject =
        PGobject().apply {
            type = "jsonb"
            this.value = value
        }

    private enum class InsertResult { ACCEPTED, DUPLICATE, REJECTED }

    companion object {
        const val MAX_BATCH = 500
        private val JsonObjectSerializer = kotlinx.serialization.json.JsonObject.serializer()
    }
}
