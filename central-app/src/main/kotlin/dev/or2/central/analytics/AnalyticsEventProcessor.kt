package dev.or2.central.analytics

import java.util.UUID
import javax.sql.DataSource
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.contentOrNull
import kotlinx.serialization.json.intOrNull
import kotlinx.serialization.json.jsonPrimitive
import kotlinx.serialization.json.longOrNull
import org.slf4j.LoggerFactory

class AnalyticsEventProcessor(
    private val dataSource: DataSource,
    private val provenance: ProvenanceProcessor,
    private val reconciliation: ReconciliationProcessor = ReconciliationProcessor(),
) {
    private val log = LoggerFactory.getLogger(AnalyticsEventProcessor::class.java)

    fun process(worldId: Int, events: List<AnalyticsEventDto>) {
        dataSource.connection.use { conn ->
            conn.autoCommit = false
            try {
                for (event in events) {
                    val processed =
                        runCatching { dispatch(conn, worldId, event) }
                            .onFailure { log.warn("Failed processing {} {}", event.eventType, event.eventId, it) }
                            .isSuccess
                    if (processed) {
                        conn.prepareStatement(
                            "UPDATE analytics.game_events SET processed = TRUE WHERE event_id = ?",
                        ).use { ps ->
                            ps.setObject(1, UUID.fromString(event.eventId))
                            ps.executeUpdate()
                        }
                    }
                }
                conn.commit()
            } catch (t: Throwable) {
                conn.rollback()
                throw t
            } finally {
                conn.autoCommit = true
            }
        }
    }

    fun processUnprocessed(limit: Int = 500) {
        val pending = ArrayList<Pair<Int, AnalyticsEventDto>>()
        dataSource.connection.use { conn ->
            conn.prepareStatement(
                """
                SELECT event_id, world_id, world_type, sequence, event_type, occurred_at,
                       account_id, character_id, payload
                FROM analytics.game_events
                WHERE processed = FALSE
                ORDER BY world_id, sequence
                LIMIT ?
                """.trimIndent(),
            ).use { ps ->
                ps.setInt(1, limit)
                ps.executeQuery().use { rs ->
                    val json = kotlinx.serialization.json.Json { ignoreUnknownKeys = true }
                    while (rs.next()) {
                        val payload =
                            json.decodeFromString(
                                JsonObject.serializer(),
                                rs.getString("payload") ?: "{}",
                            )
                        pending +=
                            rs.getInt("world_id") to
                                AnalyticsEventDto(
                                    eventId = rs.getObject("event_id").toString(),
                                    sequence = rs.getLong("sequence"),
                                    eventType = rs.getString("event_type"),
                                    occurredAt = rs.getLong("occurred_at"),
                                    worldType = rs.getString("world_type") ?: "main",
                                    accountId = rs.getObject("account_id") as Int?,
                                    characterId = rs.getObject("character_id") as Int?,
                                    payload = payload,
                                )
                    }
                }
            }
        }
        pending.groupBy({ it.first }, { it.second }).forEach { (worldId, events) ->
            process(worldId, events)
        }
    }

    private fun dispatch(conn: java.sql.Connection, worldId: Int, event: AnalyticsEventDto) {
        when (event.eventType) {
            "PLAYER_LOGIN" -> upsertLogin(conn, worldId, event)
            "PLAYER_LOGOUT" -> closeSession(conn, event)
            "XP_GAIN" -> insertXp(conn, worldId, event)
            "NPC_KILL", "BOSS_KILL" -> insertKill(conn, worldId, event)
            "CHAT_PUBLIC", "CHAT_PRIVATE" -> insertChat(conn, worldId, event)
            "STAFF_COMMAND" -> insertStaff(conn, worldId, event)
            "WORLD_METRICS" -> insertMetrics(conn, worldId, event)
            "POSITION_SAMPLE" -> insertHeat(conn, worldId, event)
            "TELEPORT" -> {
                insertTeleport(conn, worldId, event)
                insertHeat(conn, worldId, event)
            }
            "PLAYER_DEATH" -> {
                insertDeath(conn, worldId, event)
                insertHeat(conn, worldId, event)
            }
            "SLAYER_TASK" -> insertSlayer(conn, worldId, event)
            "CLUE_OPEN", "CLUE_COMPLETE" -> insertClue(conn, worldId, event)
            "INVENTORY_SNAPSHOT" -> reconciliation.apply(conn, worldId, event)
            "ITEM_DELTA", "ITEM_MOVE", "ITEM_TRANSFORM", "ITEM_DESTROY", "GROUND_SPAWN",
            "GROUND_DESPAWN", "GROUND_PICKUP", "GROUND_DROP", "INV_CLEAR",
            -> provenance.apply(conn, worldId, event)
            "TRADE_COMPLETE" -> maybeTradeAnomaly(conn, worldId, event)
            else -> Unit
        }
        if (event.eventType == "XP_GAIN") {
            maybeXpAnomaly(conn, worldId, event)
        }
    }

    private fun upsertLogin(conn: java.sql.Connection, worldId: Int, event: AnalyticsEventDto) {
        val characterId = event.characterId ?: return
        val accountId = event.accountId ?: return
        conn.prepareStatement(
            """
            INSERT INTO analytics.player_sessions (
                session_id, account_id, character_id, world_id, world_type, username, login_at, last_x, last_z, last_plane
            ) VALUES (?, ?, ?, ?, ?, ?, ?, ?, ?, ?)
            ON CONFLICT (session_id) DO NOTHING
            """.trimIndent(),
        ).use { ps ->
            ps.setObject(1, UUID.fromString(event.eventId))
            ps.setInt(2, accountId)
            ps.setInt(3, characterId)
            ps.setInt(4, worldId)
            ps.setString(5, event.worldType)
            ps.setString(6, event.payload.str("username"))
            ps.setLong(7, event.occurredAt)
            setNullableInt(ps, 8, event.payload.int("x"))
            setNullableInt(ps, 9, event.payload.int("z"))
            setNullableInt(ps, 10, event.payload.int("plane"))
            if (ps.executeUpdate() == 0) return
        }
        bumpDaily(conn, event.occurredAt, worldId, "logins", "", 1)
    }

    private fun closeSession(conn: java.sql.Connection, event: AnalyticsEventDto) {
        val characterId = event.characterId ?: return
        conn.prepareStatement(
            """
            UPDATE analytics.player_sessions
            SET logout_at = ?, logout_reason = ?
            WHERE character_id = ? AND logout_at IS NULL
            """.trimIndent(),
        ).use { ps ->
            ps.setLong(1, event.occurredAt)
            ps.setString(2, event.payload.str("reason") ?: "logout")
            ps.setInt(3, characterId)
            ps.executeUpdate()
        }
    }

    private fun insertXp(conn: java.sql.Connection, worldId: Int, event: AnalyticsEventDto) {
        val characterId = event.characterId ?: return
        val xp = event.payload.int("xp") ?: return
        conn.prepareStatement(
            """
            INSERT INTO analytics.xp_gains (event_id, character_id, world_id, stat, xp, source, occurred_at)
            VALUES (?, ?, ?, ?, ?, ?, ?)
            ON CONFLICT (event_id) DO NOTHING
            """.trimIndent(),
        ).use { ps ->
            ps.setObject(1, UUID.fromString(event.eventId))
            ps.setInt(2, characterId)
            ps.setInt(3, worldId)
            ps.setString(4, event.payload.str("stat") ?: "unknown")
            ps.setInt(5, xp)
            ps.setString(6, event.payload.str("source") ?: "natural")
            ps.setLong(7, event.occurredAt)
            if (ps.executeUpdate() == 0) return
        }
        bumpDaily(conn, event.occurredAt, worldId, "xp", event.payload.str("stat") ?: "unknown", xp.toLong())
    }

    private fun insertKill(conn: java.sql.Connection, worldId: Int, event: AnalyticsEventDto) {
        val characterId = event.characterId ?: return
        conn.prepareStatement(
            """
            INSERT INTO analytics.npc_kills (
                event_id, character_id, world_id, npc_id, npc_name, damage, is_hero, x, z, plane, occurred_at
            ) VALUES (?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?)
            ON CONFLICT (event_id) DO NOTHING
            """.trimIndent(),
        ).use { ps ->
            ps.setObject(1, UUID.fromString(event.eventId))
            ps.setInt(2, characterId)
            ps.setInt(3, worldId)
            ps.setInt(4, event.payload.int("npcId") ?: 0)
            ps.setString(5, event.payload.str("npcName"))
            ps.setInt(6, event.payload.int("damage") ?: 0)
            ps.setBoolean(7, event.payload.str("hero") == "true" || event.payload.int("hero") == 1)
            setNullableInt(ps, 8, event.payload.int("x"))
            setNullableInt(ps, 9, event.payload.int("z"))
            setNullableInt(ps, 10, event.payload.int("plane"))
            ps.setLong(11, event.occurredAt)
            if (ps.executeUpdate() == 0) return
        }
        insertHeat(conn, worldId, event, "combat")
        bumpDaily(conn, event.occurredAt, worldId, "npc_kills", (event.payload.int("npcId") ?: 0).toString(), 1)
    }

    private fun insertChat(conn: java.sql.Connection, worldId: Int, event: AnalyticsEventDto) {
        val characterId = event.characterId ?: return
        val accountId = event.accountId ?: return
        conn.prepareStatement(
            """
            INSERT INTO analytics.chat_messages (
                event_id, character_id, account_id, world_id, channel, recipient_character_id, recipient_name, content, occurred_at
            ) VALUES (?, ?, ?, ?, ?, ?, ?, ?, ?)
            ON CONFLICT (event_id) DO NOTHING
            """.trimIndent(),
        ).use { ps ->
            ps.setObject(1, UUID.fromString(event.eventId))
            ps.setInt(2, characterId)
            ps.setInt(3, accountId)
            ps.setInt(4, worldId)
            ps.setString(5, if (event.eventType == "CHAT_PRIVATE") "private" else "public")
            setNullableInt(ps, 6, event.payload.int("recipientCharacterId"))
            ps.setString(7, event.payload.str("recipientName"))
            ps.setString(8, event.payload.str("message") ?: "")
            ps.setLong(9, event.occurredAt)
            ps.executeUpdate()
        }
    }

    private fun insertStaff(conn: java.sql.Connection, worldId: Int, event: AnalyticsEventDto) {
        conn.prepareStatement(
            """
            INSERT INTO analytics.staff_actions (event_id, account_id, character_id, world_id, command, args, occurred_at)
            VALUES (?, ?, ?, ?, ?, ?::jsonb, ?)
            ON CONFLICT (event_id) DO NOTHING
            """.trimIndent(),
        ).use { ps ->
            ps.setObject(1, UUID.fromString(event.eventId))
            setNullableInt(ps, 2, event.accountId)
            setNullableInt(ps, 3, event.characterId)
            ps.setInt(4, worldId)
            ps.setString(5, event.payload.str("command") ?: "")
            ps.setString(6, event.payload["args"]?.toString() ?: "[]")
            ps.setLong(7, event.occurredAt)
            ps.executeUpdate()
        }
    }

    private fun insertMetrics(conn: java.sql.Connection, worldId: Int, event: AnalyticsEventDto) {
        conn.prepareStatement(
            """
            INSERT INTO analytics.world_metrics (
                sampled_at, world_id, online_players, spool_pending, spool_bytes, ingest_delay_ms, tick_duration_ms, heap_used_bytes
            ) VALUES (?, ?, ?, ?, ?, ?, ?, ?)
            ON CONFLICT (sampled_at, world_id) DO UPDATE SET
                online_players = EXCLUDED.online_players,
                spool_pending = EXCLUDED.spool_pending,
                spool_bytes = EXCLUDED.spool_bytes,
                ingest_delay_ms = EXCLUDED.ingest_delay_ms,
                tick_duration_ms = EXCLUDED.tick_duration_ms,
                heap_used_bytes = EXCLUDED.heap_used_bytes
            """.trimIndent(),
        ).use { ps ->
            ps.setLong(1, event.occurredAt)
            ps.setInt(2, worldId)
            ps.setInt(3, event.payload.int("onlinePlayers") ?: 0)
            ps.setLong(4, event.payload.long("spoolPending") ?: 0L)
            ps.setLong(5, event.payload.long("spoolBytes") ?: 0L)
            ps.setLong(6, event.payload.long("ingestDelayMs") ?: 0L)
            setNullableInt(ps, 7, event.payload.int("tickDurationMs"))
            if (event.payload.long("heapUsedBytes") != null) {
                ps.setLong(8, event.payload.long("heapUsedBytes")!!)
            } else {
                ps.setNull(8, java.sql.Types.BIGINT)
            }
            ps.executeUpdate()
        }
    }

    private fun insertSlayer(conn: java.sql.Connection, worldId: Int, event: AnalyticsEventDto) {
        val characterId = event.characterId ?: return
        val completed =
            event.payload.str("completed") == "true" ||
                event.payload.int("completed") == 1 ||
                event.payload.int("remaining") == 0
        conn.prepareStatement(
            """
            INSERT INTO analytics.slayer_tasks (
                event_id, character_id, world_id, task_key, npc_id, npc_name, amount, remaining,
                master, completed, occurred_at
            ) VALUES (?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?)
            ON CONFLICT (event_id) DO NOTHING
            """.trimIndent(),
        ).use { ps ->
            ps.setObject(1, UUID.fromString(event.eventId))
            ps.setInt(2, characterId)
            ps.setInt(3, worldId)
            ps.setString(4, event.payload.str("taskKey") ?: event.payload.str("task"))
            setNullableInt(ps, 5, event.payload.int("npcId"))
            ps.setString(6, event.payload.str("npcName"))
            setNullableInt(ps, 7, event.payload.int("amount"))
            setNullableInt(ps, 8, event.payload.int("remaining"))
            ps.setString(9, event.payload.str("master"))
            ps.setBoolean(10, completed)
            ps.setLong(11, event.occurredAt)
            if (ps.executeUpdate() == 0) return
        }
        val key = event.payload.str("taskKey") ?: event.payload.str("npcName") ?: "unknown"
        bumpDaily(conn, event.occurredAt, worldId, if (completed) "slayer_complete" else "slayer_task", key, 1)
    }

    private fun insertClue(conn: java.sql.Connection, worldId: Int, event: AnalyticsEventDto) {
        val characterId = event.characterId ?: return
        conn.prepareStatement(
            """
            INSERT INTO analytics.clue_events (
                event_id, character_id, world_id, event_type, clue_tier, clue_item_id, occurred_at
            ) VALUES (?, ?, ?, ?, ?, ?, ?)
            ON CONFLICT (event_id) DO NOTHING
            """.trimIndent(),
        ).use { ps ->
            ps.setObject(1, UUID.fromString(event.eventId))
            ps.setInt(2, characterId)
            ps.setInt(3, worldId)
            ps.setString(4, event.eventType)
            ps.setString(5, event.payload.str("clueTier") ?: event.payload.str("tier"))
            setNullableInt(ps, 6, event.payload.int("itemId") ?: event.payload.int("clueItemId"))
            ps.setLong(7, event.occurredAt)
            if (ps.executeUpdate() == 0) return
        }
        val metric = if (event.eventType == "CLUE_COMPLETE") "clue_complete" else "clue_open"
        val key = event.payload.str("clueTier") ?: event.payload.str("tier") ?: "unknown"
        bumpDaily(conn, event.occurredAt, worldId, metric, key, 1)
    }

    private fun insertTeleport(conn: java.sql.Connection, worldId: Int, event: AnalyticsEventDto) {
        conn.prepareStatement(
            """
            INSERT INTO analytics.teleports (
                event_id, character_id, world_id, x, z, plane, from_x, from_z, from_plane,
                destination, occurred_at
            ) VALUES (?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?)
            ON CONFLICT (event_id) DO NOTHING
            """.trimIndent(),
        ).use { ps ->
            ps.setObject(1, UUID.fromString(event.eventId))
            setNullableInt(ps, 2, event.characterId)
            ps.setInt(3, worldId)
            setNullableInt(ps, 4, event.payload.int("x"))
            setNullableInt(ps, 5, event.payload.int("z"))
            setNullableInt(ps, 6, event.payload.int("plane"))
            setNullableInt(ps, 7, event.payload.int("fromX"))
            setNullableInt(ps, 8, event.payload.int("fromZ"))
            setNullableInt(ps, 9, event.payload.int("fromPlane"))
            ps.setString(10, event.payload.str("destination") ?: event.payload.str("dest"))
            ps.setLong(11, event.occurredAt)
            if (ps.executeUpdate() == 0) return
        }
        bumpDaily(conn, event.occurredAt, worldId, "teleports", event.payload.str("destination") ?: "", 1)
    }

    private fun insertDeath(conn: java.sql.Connection, worldId: Int, event: AnalyticsEventDto) {
        val characterId = event.characterId ?: return
        val pvp = event.payload.str("pvp") == "true" || event.payload.int("pvp") == 1
        conn.prepareStatement(
            """
            INSERT INTO analytics.player_deaths (
                event_id, character_id, world_id, x, z, plane, pvp, occurred_at
            ) VALUES (?, ?, ?, ?, ?, ?, ?, ?)
            ON CONFLICT (event_id) DO NOTHING
            """.trimIndent(),
        ).use { ps ->
            ps.setObject(1, UUID.fromString(event.eventId))
            ps.setInt(2, characterId)
            ps.setInt(3, worldId)
            setNullableInt(ps, 4, event.payload.int("x"))
            setNullableInt(ps, 5, event.payload.int("z"))
            setNullableInt(ps, 6, event.payload.int("plane"))
            ps.setBoolean(7, pvp)
            ps.setLong(8, event.occurredAt)
            if (ps.executeUpdate() == 0) return
        }
        bumpDaily(conn, event.occurredAt, worldId, "player_deaths", if (pvp) "pvp" else "pvm", 1)
    }

    private fun insertHeat(
        conn: java.sql.Connection,
        worldId: Int,
        event: AnalyticsEventDto,
        activityOverride: String? = null,
    ) {
        val x = event.payload.int("x") ?: return
        val z = event.payload.int("z") ?: return
        val plane = event.payload.int("plane") ?: 0
        val activity = activityOverride ?: event.payload.str("activity") ?: event.eventType.lowercase()
        val bucket = event.occurredAt - (event.occurredAt % 300_000L)
        upsertHeat(conn, bucket, worldId, plane, "tile", x, z, activity)
        upsertHeat(conn, bucket, worldId, plane, "chunk", x shr 3, z shr 3, activity)
        upsertHeat(conn, bucket, worldId, plane, "region", x shr 6, z shr 6, activity)
    }

    private fun upsertHeat(
        conn: java.sql.Connection,
        bucket: Long,
        worldId: Int,
        plane: Int,
        resolution: String,
        cellX: Int,
        cellZ: Int,
        activity: String,
    ) {
        conn.prepareStatement(
            """
            INSERT INTO analytics.heatmap_aggregates (
                bucket_start, world_id, plane, resolution, cell_x, cell_z, activity_type, sample_count
            ) VALUES (?, ?, ?, ?, ?, ?, ?, 1)
            ON CONFLICT (bucket_start, world_id, plane, resolution, cell_x, cell_z, activity_type)
            DO UPDATE SET sample_count = analytics.heatmap_aggregates.sample_count + 1
            """.trimIndent(),
        ).use { ps ->
            ps.setLong(1, bucket)
            ps.setInt(2, worldId)
            ps.setInt(3, plane)
            ps.setString(4, resolution)
            ps.setInt(5, cellX)
            ps.setInt(6, cellZ)
            ps.setString(7, activity)
            ps.executeUpdate()
        }
    }

    private fun bumpDaily(
        conn: java.sql.Connection,
        occurredAt: Long,
        worldId: Int,
        metric: String,
        key: String,
        delta: Long,
    ) {
        conn.prepareStatement(
            """
            INSERT INTO analytics.daily_rollups (day, world_id, metric, key, value)
            VALUES ((TIMESTAMP WITH TIME ZONE 'epoch' + (? / 1000.0) * INTERVAL '1 second')::date, ?, ?, ?, ?)
            ON CONFLICT (day, world_id, metric, key)
            DO UPDATE SET value = analytics.daily_rollups.value + EXCLUDED.value
            """.trimIndent(),
        ).use { ps ->
            ps.setLong(1, occurredAt)
            ps.setInt(2, worldId)
            ps.setString(3, metric)
            ps.setString(4, key)
            ps.setLong(5, delta)
            ps.executeUpdate()
        }
    }

    private fun maybeXpAnomaly(conn: java.sql.Connection, worldId: Int, event: AnalyticsEventDto) {
        val xp = event.payload.int("xp") ?: return
        if (xp < 50_000) return
        insertAlert(
            conn,
            event,
            worldId,
            "UNUSUAL_XP",
            "MEDIUM",
            60,
            """{"xp":$xp,"stat":"${event.payload.str("stat") ?: ""}"}""",
        )
    }

    private fun maybeTradeAnomaly(conn: java.sql.Connection, worldId: Int, event: AnalyticsEventDto) {
        val value = event.payload.long("estimatedValue") ?: return
        if (value < 10_000_000L) return
        insertAlert(conn, event, worldId, "HIGH_VALUE_TRADE", "LOW", 40, """{"estimatedValue":$value}""")
    }

    private fun insertAlert(
        conn: java.sql.Connection,
        event: AnalyticsEventDto,
        worldId: Int,
        type: String,
        severity: String,
        confidence: Int,
        evidence: String,
    ) {
        conn.prepareStatement(
            """
            INSERT INTO analytics.investigations (
                alert_id, account_id, character_id, world_id, detection_type, severity, confidence, created_at, evidence, related_event_ids
            ) VALUES (?, ?, ?, ?, ?, ?, ?, ?, ?::jsonb, ARRAY[?]::uuid[])
            """.trimIndent(),
        ).use { ps ->
            ps.setObject(1, UUID.randomUUID())
            setNullableInt(ps, 2, event.accountId)
            setNullableInt(ps, 3, event.characterId)
            ps.setInt(4, worldId)
            ps.setString(5, type)
            ps.setString(6, severity)
            ps.setInt(7, confidence)
            ps.setLong(8, event.occurredAt)
            ps.setString(9, evidence)
            ps.setObject(10, UUID.fromString(event.eventId))
            ps.executeUpdate()
        }
    }

    private fun setNullableInt(ps: java.sql.PreparedStatement, index: Int, value: Int?) {
        if (value == null) ps.setNull(index, java.sql.Types.INTEGER) else ps.setInt(index, value)
    }
}

internal fun JsonObject.str(key: String): String? = this[key]?.jsonPrimitive?.contentOrNull

internal fun JsonObject.int(key: String): Int? = this[key]?.jsonPrimitive?.intOrNull

internal fun JsonObject.long(key: String): Long? = this[key]?.jsonPrimitive?.longOrNull
