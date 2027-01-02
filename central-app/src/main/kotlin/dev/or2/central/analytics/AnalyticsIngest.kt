package dev.or2.central.analytics

import java.io.ByteArrayInputStream
import java.sql.Connection
import java.sql.Types
import java.util.UUID
import java.util.zip.GZIPInputStream
import javax.sql.DataSource
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.contentOrNull
import kotlinx.serialization.json.intOrNull
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import kotlinx.serialization.json.longOrNull

class AnalyticsIngest(
    private val dataSource: DataSource,
) {
    private val json = Json { ignoreUnknownKeys = true }
    private val lots = ItemLotStore()

    fun ingest(worldId: Int, body: ByteArray, gzip: Boolean): Long {
        val text = if (gzip) gunzip(body) else body.toString(Charsets.UTF_8)
        val root = json.parseToJsonElement(text).jsonObject
        val events = root["events"] as? JsonArray ?: return 0L
        var acked = 0L
        dataSource.connection.use { conn ->
            conn.autoCommit = false
            try {
                for (element in events) {
                    val event = element.jsonObject
                    val sequence = event.long("sequence") ?: continue
                    if (insertEvent(conn, worldId, event)) {
                        applyDerived(conn, event)
                    }
                    if (sequence > acked) acked = sequence
                }
                conn.commit()
            } catch (e: Exception) {
                conn.rollback()
                throw e
            } finally {
                conn.autoCommit = true
            }
        }
        return acked
    }

    private fun insertEvent(conn: Connection, worldId: Int, event: JsonObject): Boolean {
        val payload = event["payload"]?.toString() ?: "{}"
        val payloadObj = event["payload"] as? JsonObject
        conn.prepareStatement(INSERT_EVENT).use { ps ->
            ps.setObject(1, UUID.fromString(event.string("eventId") ?: UUID.randomUUID().toString()))
            ps.setInt(2, worldId)
            ps.setLong(3, event.long("sequence") ?: 0L)
            ps.setString(4, event.string("eventType") ?: "UNKNOWN")
            ps.setLong(5, event.long("occurredAt") ?: System.currentTimeMillis())
            ps.setString(6, event.string("worldType") ?: "main")
            setInt(ps, 7, event.int("accountId"))
            setInt(ps, 8, event.int("characterId"))
            setInt(ps, 9, payloadObj?.int("itemId"))
            setInt(ps, 10, payloadObj?.int("quantity"))
            ps.setString(11, payloadObj?.string("movementType"))
            setInt(ps, 12, payloadObj?.int("npcId"))
            ps.setString(13, payloadObj?.string("zone"))
            ps.setString(14, payloadObj?.string("stat"))
            setInt(ps, 15, payloadObj?.int("xp"))
            ps.setString(16, payload)
            return ps.executeUpdate() > 0
        }
    }

    private fun applyDerived(conn: Connection, event: JsonObject) {
        val type = event.string("eventType") ?: return
        val payload = event["payload"] as? JsonObject ?: JsonObject(emptyMap())
        val occurredAt = event.long("occurredAt") ?: System.currentTimeMillis()
        val characterId = event.int("characterId") ?: payload.int("characterId")
        when (type) {
            "PLAYER_LOGIN" -> insertPlayerLog(conn, characterId, occurredAt, 1, null, null, payload)
            "PLAYER_LOGOUT" -> insertPlayerLog(conn, characterId, occurredAt, 2, null, null, payload)
            "TRADE_COMPLETE" ->
                insertPlayerLog(conn, characterId, occurredAt, 3, payload.int("partnerCharacterId"), null, payload)
            "CHAT_PUBLIC" -> insertPlayerLog(conn, characterId, occurredAt, 4, null, payload.string("message"), payload)
            "CHAT_PRIVATE" ->
                insertPlayerLog(
                    conn,
                    characterId,
                    occurredAt,
                    5,
                    null,
                    payload.string("message"),
                    payload,
                )
            "ITEM_DELTA", "ITEM_MOVE", "ITEM_TRANSFORM", "GROUND_SPAWN", "GROUND_DESPAWN" ->
                lots.apply(conn, type, characterId, occurredAt, payload)
            "INVENTORY_SNAPSHOT" ->
                lots.seed(
                    conn,
                    characterId,
                    event.string("worldType") ?: "main",
                    occurredAt,
                    payload,
                )
            "ITEM_COST_CATALOG" -> storeItemCosts(conn, payload)
        }
    }

    private fun storeItemCosts(conn: Connection, payload: JsonObject) {
        val costs = payload["costs"] as? JsonObject ?: return
        conn.prepareStatement(
            """
            INSERT INTO item_costs (item_id, cost) VALUES (?, ?)
            ON CONFLICT (item_id) DO UPDATE SET cost = EXCLUDED.cost
            """.trimIndent(),
        ).use { ps ->
            for ((itemKey, costElement) in costs) {
                val itemId = itemKey.toIntOrNull() ?: continue
                val cost = (costElement as? JsonPrimitive)?.intOrNull ?: continue
                ps.setInt(1, itemId)
                ps.setInt(2, cost)
                ps.addBatch()
            }
            ps.executeBatch()
        }
    }

    private fun insertPlayerLog(
        conn: Connection,
        characterId: Int?,
        occurredAt: Long,
        kind: Int,
        otherCharacterId: Int?,
        message: String?,
        payload: JsonObject,
    ) {
        if (characterId == null) return
        conn.prepareStatement(INSERT_PLAYER_LOG).use { ps ->
            ps.setInt(1, characterId)
            ps.setLong(2, occurredAt)
            ps.setInt(3, kind)
            setInt(ps, 4, otherCharacterId)
            ps.setString(5, message)
            ps.setString(6, payload.toString())
            ps.executeUpdate()
        }
    }

    private fun gunzip(body: ByteArray): String =
        GZIPInputStream(ByteArrayInputStream(body)).use { it.readBytes().toString(Charsets.UTF_8) }

    private companion object {
        const val INSERT_EVENT =
            """
            INSERT INTO analytics_events (
              event_id, world_id, sequence, event_type, occurred_at, world_type,
              account_id, character_id, item_id, quantity, movement_type, npc_id, zone, stat, xp, payload
            ) VALUES (?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?::jsonb)
            ON CONFLICT (event_id) DO NOTHING
            """

        const val INSERT_PLAYER_LOG =
            """
            INSERT INTO player_logs (character_id, occurred_at, kind, other_character_id, message, payload)
            VALUES (?, ?, ?, ?, ?, ?::jsonb)
            """
    }
}

private fun JsonObject.string(key: String): String? =
    (this[key] as? JsonPrimitive)?.contentOrNull

private fun JsonObject.int(key: String): Int? =
    (this[key] as? JsonPrimitive)?.intOrNull

private fun JsonObject.long(key: String): Long? =
    (this[key] as? JsonPrimitive)?.longOrNull

private fun setInt(ps: java.sql.PreparedStatement, index: Int, value: Int?) {
    if (value == null) ps.setNull(index, Types.INTEGER) else ps.setInt(index, value)
}
