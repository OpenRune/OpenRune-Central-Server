package dev.or2.central.analytics

import java.sql.Connection
import java.util.UUID

/**
 * Applies item quantity mutations to lots and container balances.
 *
 * Stackables share quantity lots. A gain with no source creates a lot. A loss with no destination
 * consumes lots FIFO and marks them destroyed when empty. Transfers keep lot identity when the
 * whole lot moves; otherwise the lot is split.
 */
class ProvenanceProcessor {
    fun apply(conn: Connection, worldId: Int, event: AnalyticsEventDto) {
        if (alreadyApplied(conn, event.eventId)) return
        if (event.eventType == "ITEM_TRANSFORM") {
            applyTransform(conn, worldId, event)
            return
        }
        val itemId = event.payload.int("itemId") ?: return
        val quantity = (event.payload.long("quantity") ?: event.payload.int("quantity")?.toLong() ?: return)
        if (quantity == 0L) return
        val absQty = kotlin.math.abs(quantity)
        val movementType = event.payload.str("movementType") ?: event.eventType
        val source =
            event.payload.str("sourceContainer")
                ?: if (event.eventType == "ITEM_DESTROY") event.payload.str("container") else null
        val dest =
            if (event.eventType == "ITEM_DESTROY") {
                null
            } else {
                event.payload.str("destinationContainer")
            }
        val origin = event.payload.str("originType") ?: defaultOrigin(event.eventType, movementType)

        if (source != null) {
            ensureContainer(conn, source, event, worldId)
        }
        if (dest != null) {
            ensureContainer(conn, dest, event, worldId)
        }

        val lotId =
            when {
                source == null && dest != null -> createLot(conn, worldId, event, itemId, absQty, origin, dest)
                source != null && dest == null -> consumeLots(conn, source, itemId, absQty)
                source != null && dest != null -> transferLots(conn, worldId, event, source, dest, itemId, absQty)
                else -> null
            }

        if (source != null) {
            adjustBalance(conn, source, itemId, -absQty, event.occurredAt)
        }
        if (dest != null) {
            adjustBalance(conn, dest, itemId, absQty, event.occurredAt)
        }

        insertMovement(conn, worldId, event, lotId, itemId, absQty, source, dest, movementType)

        if (source == null && dest != null) {
            bumpCreated(conn, event.occurredAt, worldId, itemId, absQty)
        }
        if (source != null && dest == null) {
            bumpDestroyed(conn, event.occurredAt, worldId, itemId, absQty)
        }
        if (source != null && dest != null && source != dest) {
            detectNegative(conn, source, itemId, event, worldId)
        }
    }

    private fun applyTransform(conn: Connection, worldId: Int, event: AnalyticsEventDto) {
        val outputId = event.payload.int("itemId") ?: return
        val inputId = event.payload.int("inputItemId") ?: return
        val quantity = (event.payload.long("quantity") ?: event.payload.int("quantity")?.toLong() ?: return)
        if (quantity <= 0L) return
        val source = event.payload.str("sourceContainer") ?: return
        val dest = event.payload.str("destinationContainer") ?: source
        ensureContainer(conn, source, event, worldId)
        ensureContainer(conn, dest, event, worldId)
        val consumed = consumeLots(conn, source, inputId, quantity)
        adjustBalance(conn, source, inputId, -quantity, event.occurredAt)
        val created = createLot(conn, worldId, event, outputId, quantity, "TRANSFORMED", dest)
        adjustBalance(conn, dest, outputId, quantity, event.occurredAt)
        if (consumed != null) {
            conn.prepareStatement(
                """
                INSERT INTO analytics.item_lot_parents (parent_lot_id, child_lot_id, contributed_quantity, relationship_type)
                VALUES (?, ?, ?, 'TRANSFORMED')
                """.trimIndent(),
            ).use { ps ->
                ps.setObject(1, consumed)
                ps.setObject(2, created)
                ps.setLong(3, quantity)
                ps.executeUpdate()
            }
        }
        insertMovement(conn, worldId, event, created, outputId, quantity, source, dest, "TRANSFORMED")
    }

    private fun alreadyApplied(conn: Connection, eventId: String): Boolean {
        conn.prepareStatement(
            "SELECT 1 FROM analytics.item_movements WHERE event_id = ? LIMIT 1",
        ).use { ps ->
            ps.setObject(1, UUID.fromString(eventId))
            ps.executeQuery().use { rs ->
                return rs.next()
            }
        }
    }

    private fun createLot(
        conn: Connection,
        worldId: Int,
        event: AnalyticsEventDto,
        itemId: Int,
        quantity: Long,
        origin: String,
        dest: String,
    ): UUID {
        val lotId = UUID.randomUUID()
        conn.prepareStatement(
            """
            INSERT INTO analytics.item_lots (
                lot_id, item_id, quantity, creation_event_id, origin_type, origin_world_id,
                creation_timestamp, status, container_id
            ) VALUES (?, ?, ?, ?, ?, ?, ?, 'ACTIVE', ?)
            """.trimIndent(),
        ).use { ps ->
            ps.setObject(1, lotId)
            ps.setInt(2, itemId)
            ps.setLong(3, quantity)
            ps.setObject(4, UUID.fromString(event.eventId))
            ps.setString(5, origin)
            ps.setInt(6, worldId)
            ps.setLong(7, event.occurredAt)
            ps.setString(8, dest)
            ps.executeUpdate()
        }
        return lotId
    }

    private fun consumeLots(conn: Connection, source: String, itemId: Int, quantity: Long): UUID? {
        var remaining = quantity
        var lastLot: UUID? = null
        val lots = loadLots(conn, source, itemId)
        for (lot in lots) {
            if (remaining <= 0L) break
            val take = minOf(lot.quantity, remaining)
            val left = lot.quantity - take
            if (left == 0L) {
                updateLot(conn, lot.lotId, 0L, "DESTROYED", null)
            } else {
                updateLot(conn, lot.lotId, left, "ACTIVE", source)
            }
            remaining -= take
            lastLot = lot.lotId
        }
        return lastLot
    }

    private fun transferLots(
        conn: Connection,
        worldId: Int,
        event: AnalyticsEventDto,
        source: String,
        dest: String,
        itemId: Int,
        quantity: Long,
    ): UUID? {
        var remaining = quantity
        var lastLot: UUID? = null
        val lots = loadLots(conn, source, itemId)
        for (lot in lots) {
            if (remaining <= 0L) break
            val take = minOf(lot.quantity, remaining)
            if (take == lot.quantity) {
                updateLot(conn, lot.lotId, lot.quantity, "ACTIVE", dest)
                lastLot = lot.lotId
            } else {
                updateLot(conn, lot.lotId, lot.quantity - take, "ACTIVE", source)
                val child = UUID.randomUUID()
                conn.prepareStatement(
                    """
                    INSERT INTO analytics.item_lots (
                        lot_id, item_id, quantity, creation_event_id, origin_type, origin_world_id,
                        creation_timestamp, status, container_id
                    ) VALUES (?, ?, ?, ?, ?, ?, ?, 'ACTIVE', ?)
                    """.trimIndent(),
                ).use { ps ->
                    ps.setObject(1, child)
                    ps.setInt(2, itemId)
                    ps.setLong(3, take)
                    ps.setObject(4, UUID.fromString(event.eventId))
                    ps.setString(5, "STACK_SPLIT")
                    ps.setInt(6, worldId)
                    ps.setLong(7, event.occurredAt)
                    ps.setString(8, dest)
                    ps.executeUpdate()
                }
                conn.prepareStatement(
                    """
                    INSERT INTO analytics.item_lot_parents (parent_lot_id, child_lot_id, contributed_quantity, relationship_type)
                    VALUES (?, ?, ?, 'STACK_SPLIT')
                    """.trimIndent(),
                ).use { ps ->
                    ps.setObject(1, lot.lotId)
                    ps.setObject(2, child)
                    ps.setLong(3, take)
                    ps.executeUpdate()
                }
                lastLot = child
            }
            remaining -= take
        }
        if (remaining > 0L) {
            lastLot = createLot(conn, worldId, event, itemId, remaining, "LEGACY_BASELINE", dest)
            adjustBalance(conn, source, itemId, remaining, event.occurredAt)
        }
        return lastLot
    }

    private fun loadLots(conn: Connection, containerId: String, itemId: Int): List<LotRow> {
        conn.prepareStatement(
            """
            SELECT lot_id, quantity FROM analytics.item_lots
            WHERE container_id = ? AND item_id = ? AND status = 'ACTIVE' AND quantity > 0
            ORDER BY creation_timestamp ASC, lot_id ASC
            """.trimIndent(),
        ).use { ps ->
            ps.setString(1, containerId)
            ps.setInt(2, itemId)
            ps.executeQuery().use { rs ->
                return buildList {
                    while (rs.next()) {
                        add(LotRow(rs.getObject("lot_id") as UUID, rs.getLong("quantity")))
                    }
                }
            }
        }
    }

    private fun updateLot(conn: Connection, lotId: UUID, quantity: Long, status: String, containerId: String?) {
        conn.prepareStatement(
            "UPDATE analytics.item_lots SET quantity = ?, status = ?, container_id = ? WHERE lot_id = ?",
        ).use { ps ->
            ps.setLong(1, quantity)
            ps.setString(2, status)
            ps.setString(3, containerId)
            ps.setObject(4, lotId)
            ps.executeUpdate()
        }
    }

    private fun ensureContainer(conn: Connection, containerId: String, event: AnalyticsEventDto, worldId: Int) {
        val type = containerId.substringBefore(':').ifBlank { "unknown" }
        conn.prepareStatement(
            """
            INSERT INTO analytics.item_containers (container_id, container_type, owner_id, world_id, world_type, location)
            VALUES (?, ?, ?, ?, ?, ?)
            ON CONFLICT (container_id) DO NOTHING
            """.trimIndent(),
        ).use { ps ->
            ps.setString(1, containerId)
            ps.setString(2, type)
            if (event.characterId != null) ps.setInt(3, event.characterId) else ps.setNull(3, java.sql.Types.INTEGER)
            ps.setInt(4, worldId)
            ps.setString(5, event.worldType)
            ps.setString(6, event.payload.str("location"))
            ps.executeUpdate()
        }
    }

    private fun adjustBalance(conn: Connection, containerId: String, itemId: Int, delta: Long, at: Long) {
        conn.prepareStatement(
            """
            INSERT INTO analytics.container_balances (container_id, item_id, quantity, last_updated)
            VALUES (?, ?, ?, ?)
            ON CONFLICT (container_id, item_id)
            DO UPDATE SET quantity = analytics.container_balances.quantity + EXCLUDED.quantity,
                          last_updated = EXCLUDED.last_updated
            """.trimIndent(),
        ).use { ps ->
            ps.setString(1, containerId)
            ps.setInt(2, itemId)
            ps.setLong(3, delta)
            ps.setLong(4, at)
            ps.executeUpdate()
        }
    }

    private fun detectNegative(
        conn: Connection,
        containerId: String,
        itemId: Int,
        event: AnalyticsEventDto,
        worldId: Int,
    ) {
        conn.prepareStatement(
            "SELECT quantity FROM analytics.container_balances WHERE container_id = ? AND item_id = ?",
        ).use { ps ->
            ps.setString(1, containerId)
            ps.setInt(2, itemId)
            ps.executeQuery().use { rs ->
                if (rs.next() && rs.getLong(1) < 0L) {
                    conn.prepareStatement(
                        """
                        INSERT INTO analytics.investigations (
                            alert_id, account_id, character_id, world_id, detection_type, severity,
                            confidence, created_at, evidence, related_event_ids
                        ) VALUES (?, ?, ?, ?, 'ITEM_BALANCE_INCONSISTENCY', 'HIGH', 80, ?, ?::jsonb, ARRAY[?]::uuid[])
                        """.trimIndent(),
                    ).use { alert ->
                        alert.setObject(1, UUID.randomUUID())
                        if (event.accountId != null) alert.setInt(2, event.accountId) else alert.setNull(2, java.sql.Types.INTEGER)
                        if (event.characterId != null) alert.setInt(3, event.characterId) else alert.setNull(3, java.sql.Types.INTEGER)
                        alert.setInt(4, worldId)
                        alert.setLong(5, event.occurredAt)
                        alert.setString(6, """{"containerId":"$containerId","itemId":$itemId}""")
                        alert.setObject(7, UUID.fromString(event.eventId))
                        alert.executeUpdate()
                    }
                }
            }
        }
    }

    private fun bumpCreated(conn: Connection, at: Long, worldId: Int, itemId: Int, qty: Long) {
        bump(conn, at, worldId, "item_created", itemId.toString(), qty)
    }

    private fun bumpDestroyed(conn: Connection, at: Long, worldId: Int, itemId: Int, qty: Long) {
        bump(conn, at, worldId, "item_destroyed", itemId.toString(), qty)
    }

    private fun bump(conn: Connection, at: Long, worldId: Int, metric: String, key: String, delta: Long) {
        conn.prepareStatement(
            """
            INSERT INTO analytics.daily_rollups (day, world_id, metric, key, value)
            VALUES ((TIMESTAMP WITH TIME ZONE 'epoch' + (? / 1000.0) * INTERVAL '1 second')::date, ?, ?, ?, ?)
            ON CONFLICT (day, world_id, metric, key)
            DO UPDATE SET value = analytics.daily_rollups.value + EXCLUDED.value
            """.trimIndent(),
        ).use { ps ->
            ps.setLong(1, at)
            ps.setInt(2, worldId)
            ps.setString(3, metric)
            ps.setString(4, key)
            ps.setLong(5, delta)
            ps.executeUpdate()
        }
    }

    private fun insertMovement(
        conn: Connection,
        worldId: Int,
        event: AnalyticsEventDto,
        lotId: UUID?,
        itemId: Int,
        quantity: Long,
        source: String?,
        dest: String?,
        movementType: String,
    ) {
        conn.prepareStatement(
            """
            INSERT INTO analytics.item_movements (
                event_id, lot_id, item_id, quantity, source_container_id, destination_container_id,
                character_id, world_id, occurred_at, movement_type
            ) VALUES (?, ?, ?, ?, ?, ?, ?, ?, ?, ?)
            """.trimIndent(),
        ).use { ps ->
            ps.setObject(1, UUID.fromString(event.eventId))
            if (lotId != null) ps.setObject(2, lotId) else ps.setObject(2, null)
            ps.setInt(3, itemId)
            ps.setLong(4, quantity)
            ps.setString(5, source)
            ps.setString(6, dest)
            if (event.characterId != null) ps.setInt(7, event.characterId) else ps.setNull(7, java.sql.Types.INTEGER)
            ps.setInt(8, worldId)
            ps.setLong(9, event.occurredAt)
            ps.setString(10, movementType)
            ps.executeUpdate()
        }
    }

    private fun defaultOrigin(eventType: String, movementType: String): String =
        when {
            eventType == "SHOP_BUY" -> "SHOP_PURCHASE"
            eventType == "GROUND_SPAWN" -> "NPC_DROP"
            movementType.contains("ADMIN") -> "ADMIN_CREATED"
            else -> "GAME_MECHANIC"
        }

    private data class LotRow(val lotId: UUID, val quantity: Long)
}
