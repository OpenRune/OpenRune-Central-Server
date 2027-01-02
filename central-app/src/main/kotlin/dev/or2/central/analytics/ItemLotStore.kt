package dev.or2.central.analytics

import java.sql.Connection
import java.sql.Types
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.contentOrNull
import kotlinx.serialization.json.intOrNull
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive

class ItemLotStore {
    fun apply(
        conn: Connection,
        eventType: String,
        characterId: Int?,
        occurredAt: Long,
        payload: JsonObject,
    ) {
        val itemId = payload.int("itemId") ?: return
        val quantity = payload.int("quantity") ?: return
        if (quantity <= 0) return
        val movement = payload.string("movementType") ?: eventType
        val source = payload.string("sourceContainer")
        val dest = payload.string("destinationContainer")
        val x = payload.int("x")
        val z = payload.int("z")
        val plane = payload.int("plane")
        val inputItemId = payload.int("inputItemId")
        when {
            eventType == "ITEM_TRANSFORM" && source != null && dest != null && inputItemId != null ->
                transform(conn, source, dest, inputItemId, itemId, quantity, characterId, occurredAt, x, z, plane)
            movement == "CREATED" && dest != null ->
                create(conn, dest, itemId, quantity, payload.string("originType") ?: "GAME_MECHANIC", characterId, occurredAt, x, z, plane)
            movement == "DESTROYED" && source != null ->
                destroy(conn, source, itemId, quantity, "DESTROYED", characterId, occurredAt, x, z, plane)
            eventType == "GROUND_SPAWN" && dest != null ->
                create(conn, dest, itemId, quantity, payload.string("originType") ?: "NPC_DROP", characterId, occurredAt, x, z, plane)
            eventType == "GROUND_DESPAWN" && source != null ->
                destroy(conn, source, itemId, quantity, "DESPAWNED", characterId, occurredAt, x, z, plane)
            source != null && dest != null ->
                move(conn, source, dest, itemId, quantity, movement, characterId, occurredAt, x, z, plane)
        }
    }

    fun seed(
        conn: Connection,
        characterId: Int?,
        worldType: String,
        occurredAt: Long,
        payload: JsonObject,
    ) {
        if (characterId == null) return
        conn.prepareStatement(
            "SELECT 1 FROM analytics_character_seeded WHERE character_id = ? AND world_type = ?",
        ).use { ps ->
            ps.setInt(1, characterId)
            ps.setString(2, worldType)
            ps.executeQuery().use { rs ->
                if (rs.next()) return
            }
        }
        val containers = payload["containers"] as? JsonObject ?: return
        for ((containerName, items) in containers) {
            val counts = items as? JsonObject ?: continue
            val container =
                if (
                    containerName.startsWith("virt:") ||
                        containerName.startsWith("inv:") ||
                        containerName.startsWith("ground:")
                ) {
                    containerName
                } else {
                    "inv:$worldType:$characterId:$containerName"
                }
            for ((itemKey, qtyElement) in counts) {
                val itemId = itemKey.toIntOrNull() ?: continue
                val quantity = (qtyElement as? JsonPrimitive)?.intOrNull ?: continue
                if (quantity <= 0) continue
                create(conn, container, itemId, quantity, "SNAPSHOT", characterId, occurredAt, null, null, null)
            }
        }
        conn.prepareStatement(
            "INSERT INTO analytics_character_seeded (character_id, world_type) VALUES (?, ?) ON CONFLICT DO NOTHING",
        ).use { ps ->
            ps.setInt(1, characterId)
            ps.setString(2, worldType)
            ps.executeUpdate()
        }
    }

    private fun create(
        conn: Connection,
        container: String,
        itemId: Int,
        quantity: Int,
        origin: String,
        characterId: Int?,
        occurredAt: Long,
        x: Int?,
        z: Int?,
        plane: Int?,
    ) {
        val lotId =
            conn.prepareStatement(
                "INSERT INTO item_lots (item_id, origin_type, created_at, created_character_id) VALUES (?, ?, ?, ?) RETURNING lot_id",
            ).use { ps ->
                ps.setInt(1, itemId)
                ps.setString(2, origin)
                ps.setLong(3, occurredAt)
                setInt(ps, 4, characterId)
                ps.executeQuery().use { rs ->
                    rs.next()
                    rs.getLong(1)
                }
            }
        upsertHolding(conn, lotId, container, itemId, quantity)
        insertLotEvent(conn, lotId, occurredAt, "CREATED", characterId, null, null, container, quantity, itemId, x, z, plane)
    }

    private fun move(
        conn: Connection,
        from: String,
        to: String,
        itemId: Int,
        quantity: Int,
        action: String,
        characterId: Int?,
        occurredAt: Long,
        x: Int?,
        z: Int?,
        plane: Int?,
    ) {
        var remaining = quantity
        for (holding in holdings(conn, from, itemId)) {
            if (remaining <= 0) break
            val qty = minOf(holding.quantity, remaining)
            remaining -= qty
            adjustHolding(conn, holding.lotId, from, holding.itemId, holding.quantity - qty)
            upsertHolding(conn, holding.lotId, to, itemId, qty)
            insertLotEvent(conn, holding.lotId, occurredAt, action, characterId, null, from, to, qty, itemId, x, z, plane)
        }
        if (remaining > 0) {
            create(conn, to, itemId, remaining, "UNTRACKED", characterId, occurredAt, x, z, plane)
        }
    }

    private fun destroy(
        conn: Connection,
        from: String,
        itemId: Int,
        quantity: Int,
        action: String,
        characterId: Int?,
        occurredAt: Long,
        x: Int?,
        z: Int?,
        plane: Int?,
    ) {
        var remaining = quantity
        for (holding in holdings(conn, from, itemId)) {
            if (remaining <= 0) break
            val qty = minOf(holding.quantity, remaining)
            remaining -= qty
            adjustHolding(conn, holding.lotId, from, holding.itemId, holding.quantity - qty)
            insertLotEvent(conn, holding.lotId, occurredAt, action, characterId, null, from, null, qty, itemId, x, z, plane)
            closeIfEmpty(conn, holding.lotId, occurredAt)
        }
    }

    private fun transform(
        conn: Connection,
        from: String,
        to: String,
        inputItemId: Int,
        outputItemId: Int,
        quantity: Int,
        characterId: Int?,
        occurredAt: Long,
        x: Int?,
        z: Int?,
        plane: Int?,
    ) {
        var remaining = quantity
        for (holding in holdings(conn, from, inputItemId)) {
            if (remaining <= 0) break
            val qty = minOf(holding.quantity, remaining)
            remaining -= qty
            adjustHolding(conn, holding.lotId, from, holding.itemId, holding.quantity - qty)
            upsertHolding(conn, holding.lotId, to, outputItemId, qty)
            conn.prepareStatement("UPDATE item_lots SET item_id = ? WHERE lot_id = ?").use { ps ->
                ps.setInt(1, outputItemId)
                ps.setLong(2, holding.lotId)
                ps.executeUpdate()
            }
            insertLotEvent(conn, holding.lotId, occurredAt, "TRANSFORMED", characterId, null, from, to, qty, outputItemId, x, z, plane)
        }
        if (remaining > 0) {
            create(conn, to, outputItemId, remaining, "UNTRACKED", characterId, occurredAt, x, z, plane)
        }
    }

    private data class Holding(val lotId: Long, val itemId: Int, val quantity: Int)

    private fun holdings(conn: Connection, container: String, itemId: Int): List<Holding> =
        conn.prepareStatement(
            """
            SELECT lot_id, item_id, quantity
            FROM item_lot_holdings
            WHERE container = ? AND item_id = ?
            ORDER BY lot_id ASC
            FOR UPDATE
            """.trimIndent(),
        ).use { ps ->
            ps.setString(1, container)
            ps.setInt(2, itemId)
            ps.executeQuery().use { rs ->
                buildList {
                    while (rs.next()) {
                        add(Holding(rs.getLong("lot_id"), rs.getInt("item_id"), rs.getInt("quantity")))
                    }
                }
            }
        }

    private fun upsertHolding(conn: Connection, lotId: Long, container: String, itemId: Int, quantity: Int) {
        conn.prepareStatement(
            """
            INSERT INTO item_lot_holdings (lot_id, container, item_id, quantity)
            VALUES (?, ?, ?, ?)
            ON CONFLICT (lot_id, container)
            DO UPDATE SET quantity = item_lot_holdings.quantity + EXCLUDED.quantity, item_id = EXCLUDED.item_id
            """.trimIndent(),
        ).use { ps ->
            ps.setLong(1, lotId)
            ps.setString(2, container)
            ps.setInt(3, itemId)
            ps.setInt(4, quantity)
            ps.executeUpdate()
        }
    }

    private fun adjustHolding(conn: Connection, lotId: Long, container: String, itemId: Int, quantity: Int) {
        if (quantity <= 0) {
            conn.prepareStatement("DELETE FROM item_lot_holdings WHERE lot_id = ? AND container = ?").use { ps ->
                ps.setLong(1, lotId)
                ps.setString(2, container)
                ps.executeUpdate()
            }
            return
        }
        conn.prepareStatement(
            "UPDATE item_lot_holdings SET quantity = ?, item_id = ? WHERE lot_id = ? AND container = ?",
        ).use { ps ->
            ps.setInt(1, quantity)
            ps.setInt(2, itemId)
            ps.setLong(3, lotId)
            ps.setString(4, container)
            ps.executeUpdate()
        }
    }

    private fun closeIfEmpty(conn: Connection, lotId: Long, occurredAt: Long) {
        conn.prepareStatement(
            """
            UPDATE item_lots
            SET closed_at = ?
            WHERE lot_id = ?
              AND NOT EXISTS (SELECT 1 FROM item_lot_holdings WHERE lot_id = ?)
            """.trimIndent(),
        ).use { ps ->
            ps.setLong(1, occurredAt)
            ps.setLong(2, lotId)
            ps.setLong(3, lotId)
            ps.executeUpdate()
        }
    }

    private fun insertLotEvent(
        conn: Connection,
        lotId: Long,
        occurredAt: Long,
        action: String,
        characterId: Int?,
        otherCharacterId: Int?,
        from: String?,
        to: String?,
        quantity: Int,
        itemId: Int,
        x: Int?,
        z: Int?,
        plane: Int?,
    ) {
        conn.prepareStatement(
            """
            INSERT INTO item_lot_events (
              lot_id, occurred_at, action, character_id, other_character_id,
              from_container, to_container, quantity, item_id, x, z, plane
            ) VALUES (?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?)
            """.trimIndent(),
        ).use { ps ->
            ps.setLong(1, lotId)
            ps.setLong(2, occurredAt)
            ps.setString(3, action)
            setInt(ps, 4, characterId)
            setInt(ps, 5, otherCharacterId)
            ps.setString(6, from)
            ps.setString(7, to)
            ps.setInt(8, quantity)
            ps.setInt(9, itemId)
            setInt(ps, 10, x)
            setInt(ps, 11, z)
            setInt(ps, 12, plane)
            ps.executeUpdate()
        }
    }
}

private fun JsonObject.string(key: String): String? =
    (this[key] as? JsonPrimitive)?.contentOrNull

private fun JsonObject.int(key: String): Int? =
    (this[key] as? JsonPrimitive)?.intOrNull

private fun setInt(ps: java.sql.PreparedStatement, index: Int, value: Int?) {
    if (value == null) ps.setNull(index, Types.INTEGER) else ps.setInt(index, value)
}
