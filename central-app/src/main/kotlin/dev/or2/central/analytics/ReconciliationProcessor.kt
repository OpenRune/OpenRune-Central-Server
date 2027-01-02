package dev.or2.central.analytics

import java.sql.Connection
import java.util.UUID
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive

/**
 * Stores inventory snapshots as immutable history, updates the latest per-container view, and
 * records ITEM_BALANCE_INCONSISTENCY investigations when the snapshot disagrees with
 * analytics.container_balances. Snapshot processing never rewrites lots or balances.
 */
class ReconciliationProcessor {
    fun apply(conn: Connection, worldId: Int, event: AnalyticsEventDto) {
        val eventId = UUID.fromString(event.eventId)
        if (alreadyStored(conn, eventId)) return
        val characterId = event.characterId ?: event.payload.int("characterId")
        val containerId = resolveContainer(event, characterId) ?: return
        val items = parseItems(event.payload) ?: return

        insertSnapshot(conn, worldId, event, eventId, characterId, containerId, items)
        if (characterId != null && shouldReplaceLatest(conn, characterId, containerId, event.occurredAt)) {
            replaceLatest(conn, characterId, containerId, eventId, event.occurredAt, items)
            reconcile(conn, worldId, event, characterId, containerId, items)
        }
    }

    private fun alreadyStored(conn: Connection, eventId: UUID): Boolean {
        conn.prepareStatement(
            "SELECT 1 FROM analytics.inventory_snapshots WHERE event_id = ? LIMIT 1",
        ).use { ps ->
            ps.setObject(1, eventId)
            ps.executeQuery().use { rs ->
                return rs.next()
            }
        }
    }

    private fun resolveContainer(event: AnalyticsEventDto, characterId: Int?): String? {
        event.payload.str("containerId")?.takeIf { it.isNotBlank() }?.let { return it }
        event.payload.str("container")?.takeIf { it.isNotBlank() }?.let { return it }
        if (characterId == null) return null
        return "inv:$characterId:inv"
    }

    private fun parseItems(payload: JsonObject): Map<Int, Long>? {
        val raw = payload["items"] as? JsonArray ?: return null
        val items = LinkedHashMap<Int, Long>()
        for (entry in raw) {
            val obj = entry as? JsonObject ?: continue
            val itemId = obj.int("itemId") ?: obj.int("id") ?: continue
            val quantity = obj.long("quantity") ?: obj.int("quantity")?.toLong() ?: continue
            if (itemId <= 0 || quantity < 0L) continue
            items[itemId] = (items[itemId] ?: 0L) + quantity
        }
        return items
    }

    private fun insertSnapshot(
        conn: Connection,
        worldId: Int,
        event: AnalyticsEventDto,
        eventId: UUID,
        characterId: Int?,
        containerId: String,
        items: Map<Int, Long>,
    ) {
        conn.prepareStatement(
            """
            INSERT INTO analytics.inventory_snapshots (
                snapshot_id, event_id, character_id, account_id, world_id, container_id,
                occurred_at, ingested_at, item_count
            ) VALUES (?, ?, ?, ?, ?, ?, ?, ?, ?)
            ON CONFLICT (event_id) DO NOTHING
            """.trimIndent(),
        ).use { ps ->
            ps.setObject(1, eventId)
            ps.setObject(2, eventId)
            setNullableInt(ps, 3, characterId)
            setNullableInt(ps, 4, event.accountId)
            ps.setInt(5, worldId)
            ps.setString(6, containerId)
            ps.setLong(7, event.occurredAt)
            ps.setLong(8, System.currentTimeMillis())
            ps.setInt(9, items.size)
            if (ps.executeUpdate() == 0) return
        }
        conn.prepareStatement(
            """
            INSERT INTO analytics.inventory_snapshot_items (snapshot_id, item_id, quantity)
            VALUES (?, ?, ?)
            ON CONFLICT (snapshot_id, item_id) DO NOTHING
            """.trimIndent(),
        ).use { ps ->
            for ((itemId, quantity) in items) {
                ps.setObject(1, eventId)
                ps.setInt(2, itemId)
                ps.setLong(3, quantity)
                ps.addBatch()
            }
            ps.executeBatch()
        }
    }

    private fun shouldReplaceLatest(
        conn: Connection,
        characterId: Int,
        containerId: String,
        occurredAt: Long,
    ): Boolean {
        conn.prepareStatement(
            """
            SELECT MAX(occurred_at) FROM analytics.inventory_snapshot_latest
            WHERE character_id = ? AND container_id = ?
            """.trimIndent(),
        ).use { ps ->
            ps.setInt(1, characterId)
            ps.setString(2, containerId)
            ps.executeQuery().use { rs ->
                if (!rs.next()) return true
                val latest = rs.getLong(1)
                if (rs.wasNull()) return true
                return occurredAt >= latest
            }
        }
    }

    private fun replaceLatest(
        conn: Connection,
        characterId: Int,
        containerId: String,
        snapshotId: UUID,
        occurredAt: Long,
        items: Map<Int, Long>,
    ) {
        conn.prepareStatement(
            """
            DELETE FROM analytics.inventory_snapshot_latest
            WHERE character_id = ? AND container_id = ?
            """.trimIndent(),
        ).use { ps ->
            ps.setInt(1, characterId)
            ps.setString(2, containerId)
            ps.executeUpdate()
        }
        conn.prepareStatement(
            """
            INSERT INTO analytics.inventory_snapshot_latest (
                character_id, container_id, item_id, quantity, snapshot_id, occurred_at
            ) VALUES (?, ?, ?, ?, ?, ?)
            """.trimIndent(),
        ).use { ps ->
            for ((itemId, quantity) in items) {
                ps.setInt(1, characterId)
                ps.setString(2, containerId)
                ps.setInt(3, itemId)
                ps.setLong(4, quantity)
                ps.setObject(5, snapshotId)
                ps.setLong(6, occurredAt)
                ps.addBatch()
            }
            ps.executeBatch()
        }
    }

    private fun reconcile(
        conn: Connection,
        worldId: Int,
        event: AnalyticsEventDto,
        characterId: Int,
        containerId: String,
        snapshotItems: Map<Int, Long>,
    ) {
        val balances = loadBalances(conn, containerId)
        val itemIds = LinkedHashSet<Int>()
        itemIds.addAll(snapshotItems.keys)
        itemIds.addAll(balances.keys)
        for (itemId in itemIds) {
            val snapshotQty = snapshotItems[itemId] ?: 0L
            val balanceQty = balances[itemId] ?: 0L
            if (snapshotQty == balanceQty) continue
            insertMismatch(conn, worldId, event, characterId, containerId, itemId, snapshotQty, balanceQty)
        }
    }

    private fun loadBalances(conn: Connection, containerId: String): Map<Int, Long> {
        conn.prepareStatement(
            """
            SELECT item_id, quantity FROM analytics.container_balances
            WHERE container_id = ? AND quantity <> 0
            """.trimIndent(),
        ).use { ps ->
            ps.setString(1, containerId)
            ps.executeQuery().use { rs ->
                return buildMap {
                    while (rs.next()) {
                        put(rs.getInt("item_id"), rs.getLong("quantity"))
                    }
                }
            }
        }
    }

    private fun insertMismatch(
        conn: Connection,
        worldId: Int,
        event: AnalyticsEventDto,
        characterId: Int,
        containerId: String,
        itemId: Int,
        snapshotQty: Long,
        balanceQty: Long,
    ) {
        val eventId = UUID.fromString(event.eventId)
        conn.prepareStatement(
            """
            SELECT 1 FROM analytics.investigations
            WHERE detection_type = 'ITEM_BALANCE_INCONSISTENCY'
              AND related_event_ids @> ARRAY[?]::uuid[]
              AND evidence->>'itemId' = ?
            LIMIT 1
            """.trimIndent(),
        ).use { ps ->
            ps.setObject(1, eventId)
            ps.setString(2, itemId.toString())
            ps.executeQuery().use { rs ->
                if (rs.next()) return
            }
        }
        val evidence =
            JsonObject(
                mapOf(
                    "containerId" to JsonPrimitive(containerId),
                    "itemId" to JsonPrimitive(itemId),
                    "snapshotQuantity" to JsonPrimitive(snapshotQty),
                    "balanceQuantity" to JsonPrimitive(balanceQty),
                ),
            ).toString()
        conn.prepareStatement(
            """
            INSERT INTO analytics.investigations (
                alert_id, account_id, character_id, world_id, detection_type, severity,
                confidence, created_at, evidence, related_event_ids
            ) VALUES (?, ?, ?, ?, 'ITEM_BALANCE_INCONSISTENCY', 'HIGH', 85, ?, ?::jsonb, ARRAY[?]::uuid[])
            """.trimIndent(),
        ).use { ps ->
            ps.setObject(1, UUID.randomUUID())
            setNullableInt(ps, 2, event.accountId)
            ps.setInt(3, characterId)
            ps.setInt(4, worldId)
            ps.setLong(5, event.occurredAt)
            ps.setString(6, evidence)
            ps.setObject(7, eventId)
            ps.executeUpdate()
        }
    }

    private fun setNullableInt(ps: java.sql.PreparedStatement, index: Int, value: Int?) {
        if (value == null) ps.setNull(index, java.sql.Types.INTEGER) else ps.setInt(index, value)
    }
}
