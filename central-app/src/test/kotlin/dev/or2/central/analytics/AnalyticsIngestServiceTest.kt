package dev.or2.central.analytics

import dev.or2.central.db.FlywayMigrator
import io.zonky.test.db.postgres.embedded.EmbeddedPostgres
import java.time.Duration
import java.util.UUID
import javax.sql.DataSource
import kotlin.test.assertEquals
import kotlin.test.assertTrue
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import org.junit.jupiter.api.AfterAll
import org.junit.jupiter.api.BeforeAll
import org.junit.jupiter.api.Test

class AnalyticsIngestServiceTest {
    @Test
    fun `acks contiguous sequences and ignores duplicates`() {
        seedWorld()
        val ingest = ingestService()
        val first = event(1, "PLAYER_LOGIN")
        val second = event(2, "XP_GAIN")
        val gap = event(4, "NPC_KILL")

        val partial = ingest.ingest(WORLD_ID, listOf(first, gap))
        assertEquals(1, partial.ackedSequence)
        assertTrue(partial.accepted >= 1)

        val filled = ingest.ingest(WORLD_ID, listOf(second, first))
        assertEquals(2, filled.ackedSequence)
        assertEquals(1, filled.duplicates)

        val done = ingest.ingest(WORLD_ID, listOf(event(3, "PLAYER_LOGOUT")))
        assertEquals(4, done.ackedSequence)
    }

    @Test
    fun `creates and transfers item lots`() {
        seedWorld()
        val ingest = ingestService()
        ingest.ingest(
            WORLD_ID,
            listOf(
                itemEvent(10, dest = "inv:10:inv.inv", qty = 100),
                itemEvent(11, source = "inv:10:inv.inv", dest = "inv:11:inv.inv", qty = 40),
            ),
        )
        dataSource.connection.use { conn ->
            conn.createStatement().use { stmt ->
                stmt.executeQuery(
                    "SELECT COALESCE(SUM(quantity),0) FROM analytics.item_lots WHERE item_id = 995 AND status = 'ACTIVE'",
                ).use { rs ->
                    rs.next()
                    assertEquals(100L, rs.getLong(1))
                }
                stmt.executeQuery(
                    "SELECT quantity FROM analytics.container_balances WHERE container_id = 'inv:10:inv.inv' AND item_id = 995",
                ).use { rs ->
                    rs.next()
                    assertEquals(60L, rs.getLong(1))
                }
                stmt.executeQuery(
                    "SELECT COUNT(*) FROM analytics.item_lot_parents WHERE relationship_type = 'STACK_SPLIT'",
                ).use { rs ->
                    rs.next()
                    assertEquals(1, rs.getInt(1))
                }
            }
        }

        ingest.ingest(
            WORLD_ID,
            listOf(itemEvent(12, source = "inv:11:inv.inv", qty = 40)),
        )
        dataSource.connection.use { conn ->
            conn.createStatement().use { stmt ->
                stmt.executeQuery(
                    "SELECT COALESCE(SUM(quantity),0) FROM analytics.item_lots WHERE item_id = 995 AND status = 'ACTIVE'",
                ).use { rs ->
                    rs.next()
                    assertEquals(60L, rs.getLong(1))
                }
            }
        }
    }

    @Test
    fun `duplicate delivery does not apply provenance twice`() {
        seedWorld()
        val ingest = ingestService()
        val created = itemEvent(1, dest = "inv:10:inv.inv", qty = 25)
        val first = ingest.ingest(WORLD_ID, listOf(created))
        assertEquals(1, first.accepted)
        val second = ingest.ingest(WORLD_ID, listOf(created))
        assertEquals(0, second.accepted)
        assertEquals(1, second.duplicates)
        assertEquals(1, second.ackedSequence)
        dataSource.connection.use { conn ->
            conn.createStatement().use { stmt ->
                stmt.executeQuery(
                    "SELECT COALESCE(SUM(quantity),0) FROM analytics.item_lots WHERE item_id = 995 AND status = 'ACTIVE'",
                ).use { rs ->
                    rs.next()
                    assertEquals(25L, rs.getLong(1))
                }
                stmt.executeQuery("SELECT COUNT(*) FROM analytics.item_movements").use { rs ->
                    rs.next()
                    assertEquals(1, rs.getInt(1))
                }
            }
        }
    }

    @Test
    fun `out of order sequences keep a gap until the missing event arrives`() {
        seedWorld()
        val ingest = ingestService()
        val later = ingest.ingest(WORLD_ID, listOf(event(3, "XP_GAIN"), event(1, "PLAYER_LOGIN")))
        assertEquals(1, later.ackedSequence)
        assertEquals(2, later.accepted)
        dataSource.connection.use { conn ->
            conn.createStatement().use { stmt ->
                stmt.executeQuery(
                    "SELECT pending_gap, last_received_sequence FROM analytics.world_sequences WHERE world_id = $WORLD_ID",
                ).use { rs ->
                    rs.next()
                    assertTrue(rs.getBoolean(1))
                    assertEquals(3L, rs.getLong(2))
                }
            }
        }
        val filled = ingest.ingest(WORLD_ID, listOf(event(2, "PLAYER_LOGOUT")))
        assertEquals(3, filled.ackedSequence)
        dataSource.connection.use { conn ->
            conn.createStatement().use { stmt ->
                stmt.executeQuery(
                    "SELECT pending_gap FROM analytics.world_sequences WHERE world_id = $WORLD_ID",
                ).use { rs ->
                    rs.next()
                    assertTrue(!rs.getBoolean(1))
                }
            }
        }
    }

    @Test
    fun `transform events consume input lots and create output lots`() {
        seedWorld()
        val ingest = ingestService()
        ingest.ingest(
            WORLD_ID,
            listOf(
                itemEvent(40, dest = "inv:10:inv.inv", qty = 1, itemId = 1511),
                transformEvent(41, inputItemId = 1511, outputItemId = 1513, qty = 1),
            ),
        )
        dataSource.connection.use { conn ->
            conn.createStatement().use { stmt ->
                stmt.executeQuery(
                    "SELECT COALESCE(SUM(quantity),0) FROM analytics.item_lots WHERE item_id = 1511 AND status = 'ACTIVE'",
                ).use { rs ->
                    rs.next()
                    assertEquals(0L, rs.getLong(1))
                }
                stmt.executeQuery(
                    "SELECT COALESCE(SUM(quantity),0) FROM analytics.item_lots WHERE item_id = 1513 AND status = 'ACTIVE'",
                ).use { rs ->
                    rs.next()
                    assertEquals(1L, rs.getLong(1))
                }
                stmt.executeQuery(
                    "SELECT COUNT(*) FROM analytics.item_lot_parents WHERE relationship_type = 'TRANSFORMED'",
                ).use { rs ->
                    rs.next()
                    assertEquals(1, rs.getInt(1))
                }
                stmt.executeQuery(
                    "SELECT quantity FROM analytics.container_balances WHERE container_id = 'inv:10:inv.inv' AND item_id = 1513",
                ).use { rs ->
                    rs.next()
                    assertEquals(1L, rs.getLong(1))
                }
            }
        }
    }

    @Test
    fun `destroy events consume lots and reduce balances`() {
        seedWorld()
        val ingest = ingestService()
        ingest.ingest(
            WORLD_ID,
            listOf(
                itemEvent(50, dest = "inv:10:inv.inv", qty = 10),
                destroyEvent(51, source = "inv:10:inv.inv", qty = 4),
            ),
        )
        dataSource.connection.use { conn ->
            conn.createStatement().use { stmt ->
                stmt.executeQuery(
                    "SELECT COALESCE(SUM(quantity),0) FROM analytics.item_lots WHERE item_id = 995 AND status = 'ACTIVE'",
                ).use { rs ->
                    rs.next()
                    assertEquals(6L, rs.getLong(1))
                }
                stmt.executeQuery(
                    "SELECT quantity FROM analytics.container_balances WHERE container_id = 'inv:10:inv.inv' AND item_id = 995",
                ).use { rs ->
                    rs.next()
                    assertEquals(6L, rs.getLong(1))
                }
                stmt.executeQuery(
                    "SELECT COALESCE(SUM(value),0) FROM analytics.daily_rollups WHERE metric = 'item_destroyed'",
                ).use { rs ->
                    rs.next()
                    assertEquals(4L, rs.getLong(1))
                }
            }
        }
    }

    @Test
    fun `snapshot reconciliation records mismatches and keeps history`() {
        seedWorld()
        val ingest = ingestService()
        ingest.ingest(
            WORLD_ID,
            listOf(
                itemEvent(60, dest = "inv:10:inv.inv", qty = 100),
                snapshotEvent(61, quantity = 40),
            ),
        )
        dataSource.connection.use { conn ->
            conn.createStatement().use { stmt ->
                stmt.executeQuery(
                    "SELECT COUNT(*) FROM analytics.investigations WHERE detection_type = 'ITEM_BALANCE_INCONSISTENCY'",
                ).use { rs ->
                    rs.next()
                    assertEquals(1, rs.getInt(1))
                }
                stmt.executeQuery(
                    "SELECT quantity FROM analytics.container_balances WHERE container_id = 'inv:10:inv.inv' AND item_id = 995",
                ).use { rs ->
                    rs.next()
                    assertEquals(100L, rs.getLong(1))
                }
                stmt.executeQuery("SELECT COUNT(*) FROM analytics.inventory_snapshots").use { rs ->
                    rs.next()
                    assertEquals(1, rs.getInt(1))
                }
            }
        }
        ingest.ingest(WORLD_ID, listOf(snapshotEvent(62, quantity = 100)))
        dataSource.connection.use { conn ->
            conn.createStatement().use { stmt ->
                stmt.executeQuery("SELECT COUNT(*) FROM analytics.inventory_snapshots").use { rs ->
                    rs.next()
                    assertEquals(2, rs.getInt(1))
                }
                stmt.executeQuery(
                    "SELECT quantity FROM analytics.inventory_snapshot_latest WHERE character_id = 10 AND item_id = 995",
                ).use { rs ->
                    rs.next()
                    assertEquals(100L, rs.getLong(1))
                }
                stmt.executeQuery(
                    "SELECT COUNT(*) FROM analytics.investigations WHERE detection_type = 'ITEM_BALANCE_INCONSISTENCY'",
                ).use { rs ->
                    rs.next()
                    assertEquals(1, rs.getInt(1))
                }
            }
        }
    }

    @Test
    fun `activity events persist slayer clues teleports and deaths`() {
        seedWorld()
        val ingest = ingestService()
        ingest.ingest(
            WORLD_ID,
            listOf(
                typedEvent(70, "SLAYER_TASK", mapOf("taskKey" to "bloodveld", "amount" to 120, "remaining" to 120)),
                typedEvent(71, "CLUE_OPEN", mapOf("clueTier" to "hard")),
                typedEvent(72, "CLUE_COMPLETE", mapOf("clueTier" to "hard")),
                typedEvent(73, "TELEPORT", mapOf("x" to 3222, "z" to 3218, "plane" to 0, "destination" to "lumbridge")),
                typedEvent(74, "PLAYER_DEATH", mapOf("x" to 3222, "z" to 3218, "plane" to 0, "pvp" to 0)),
            ),
        )
        dataSource.connection.use { conn ->
            conn.createStatement().use { stmt ->
                stmt.executeQuery("SELECT COUNT(*) FROM analytics.slayer_tasks").use { rs ->
                    rs.next()
                    assertEquals(1, rs.getInt(1))
                }
                stmt.executeQuery("SELECT COUNT(*) FROM analytics.clue_events").use { rs ->
                    rs.next()
                    assertEquals(2, rs.getInt(1))
                }
                stmt.executeQuery("SELECT COUNT(*) FROM analytics.teleports").use { rs ->
                    rs.next()
                    assertEquals(1, rs.getInt(1))
                }
                stmt.executeQuery("SELECT COUNT(*) FROM analytics.player_deaths").use { rs ->
                    rs.next()
                    assertEquals(1, rs.getInt(1))
                }
            }
        }
    }

    private fun seedWorld() {
        dataSource.connection.use { conn ->
            conn.createStatement().use { stmt ->
                stmt.execute("INSERT INTO realms (realm_id, name) VALUES (1, 'Main') ON CONFLICT DO NOTHING")
                stmt.execute(
                    "INSERT INTO worlds (world_id, host, activity, realm_id) VALUES ($WORLD_ID, 'localhost', 'Test', 1) ON CONFLICT DO NOTHING",
                )
                stmt.execute("DELETE FROM analytics.inventory_snapshot_latest")
                stmt.execute("DELETE FROM analytics.inventory_snapshot_items")
                stmt.execute("DELETE FROM analytics.inventory_snapshots")
                stmt.execute("DELETE FROM analytics.item_lot_parents")
                stmt.execute("DELETE FROM analytics.item_movements")
                stmt.execute("DELETE FROM analytics.item_lots")
                stmt.execute("DELETE FROM analytics.container_balances")
                stmt.execute("DELETE FROM analytics.xp_gains")
                stmt.execute("DELETE FROM analytics.npc_kills")
                stmt.execute("DELETE FROM analytics.player_sessions")
                stmt.execute("DELETE FROM analytics.slayer_tasks")
                stmt.execute("DELETE FROM analytics.clue_events")
                stmt.execute("DELETE FROM analytics.teleports")
                stmt.execute("DELETE FROM analytics.player_deaths")
                stmt.execute("DELETE FROM analytics.investigations")
                stmt.execute("DELETE FROM analytics.daily_rollups")
                stmt.execute("DELETE FROM analytics.heatmap_aggregates")
                stmt.execute("DELETE FROM analytics.game_events")
                stmt.execute("DELETE FROM analytics.world_sequences")
            }
        }
    }

    private fun ingestService() =
        AnalyticsIngestService(dataSource, AnalyticsEventProcessor(dataSource, ProvenanceProcessor()))

    private fun event(sequence: Long, type: String) =
        AnalyticsEventDto(
            eventId = UUID.randomUUID().toString(),
            sequence = sequence,
            eventType = type,
            occurredAt = System.currentTimeMillis(),
            characterId = 10,
            accountId = 1,
            payload =
                if (type == "XP_GAIN") {
                    JsonObject(mapOf("stat" to JsonPrimitive("attack"), "xp" to JsonPrimitive(10)))
                } else {
                    JsonObject(emptyMap())
                },
        )

    private fun itemEvent(
        sequence: Long,
        source: String? = null,
        dest: String? = null,
        qty: Int,
        itemId: Int = 995,
    ) = AnalyticsEventDto(
        eventId = UUID.randomUUID().toString(),
        sequence = sequence,
        eventType = "ITEM_DELTA",
        occurredAt = System.currentTimeMillis(),
        characterId = 10,
        accountId = 1,
        payload =
            JsonObject(
                buildMap {
                    put("itemId", JsonPrimitive(itemId))
                    put("quantity", JsonPrimitive(qty))
                    if (source != null) put("sourceContainer", JsonPrimitive(source))
                    if (dest != null) put("destinationContainer", JsonPrimitive(dest))
                    put("movementType", JsonPrimitive("INVENTORY_TRANSFER"))
                },
            ),
    )

    private fun transformEvent(
        sequence: Long,
        inputItemId: Int,
        outputItemId: Int,
        qty: Int,
    ) = AnalyticsEventDto(
        eventId = UUID.randomUUID().toString(),
        sequence = sequence,
        eventType = "ITEM_TRANSFORM",
        occurredAt = System.currentTimeMillis(),
        characterId = 10,
        accountId = 1,
        payload =
            JsonObject(
                mapOf(
                    "itemId" to JsonPrimitive(outputItemId),
                    "inputItemId" to JsonPrimitive(inputItemId),
                    "quantity" to JsonPrimitive(qty),
                    "sourceContainer" to JsonPrimitive("inv:10:inv.inv"),
                    "destinationContainer" to JsonPrimitive("inv:10:inv.inv"),
                    "movementType" to JsonPrimitive("TRANSFORMED"),
                ),
            ),
    )

    private fun destroyEvent(sequence: Long, source: String, qty: Int) =
        AnalyticsEventDto(
            eventId = UUID.randomUUID().toString(),
            sequence = sequence,
            eventType = "ITEM_DESTROY",
            occurredAt = System.currentTimeMillis(),
            characterId = 10,
            accountId = 1,
            payload =
                JsonObject(
                    mapOf(
                        "itemId" to JsonPrimitive(995),
                        "quantity" to JsonPrimitive(qty),
                        "sourceContainer" to JsonPrimitive(source),
                        "movementType" to JsonPrimitive("DESTROYED"),
                    ),
                ),
        )

    private fun snapshotEvent(sequence: Long, quantity: Int) =
        AnalyticsEventDto(
            eventId = UUID.randomUUID().toString(),
            sequence = sequence,
            eventType = "INVENTORY_SNAPSHOT",
            occurredAt = System.currentTimeMillis() + sequence,
            characterId = 10,
            accountId = 1,
            payload =
                JsonObject(
                    mapOf(
                        "containerId" to JsonPrimitive("inv:10:inv.inv"),
                        "items" to
                            kotlinx.serialization.json.JsonArray(
                                listOf(
                                    JsonObject(
                                        mapOf(
                                            "itemId" to JsonPrimitive(995),
                                            "quantity" to JsonPrimitive(quantity),
                                        ),
                                    ),
                                ),
                            ),
                    ),
                ),
        )

    private fun typedEvent(sequence: Long, type: String, fields: Map<String, Any>) =
        AnalyticsEventDto(
            eventId = UUID.randomUUID().toString(),
            sequence = sequence,
            eventType = type,
            occurredAt = System.currentTimeMillis(),
            characterId = 10,
            accountId = 1,
            payload =
                JsonObject(
                    fields.mapValues { (_, value) ->
                        when (value) {
                            is Int -> JsonPrimitive(value)
                            is Long -> JsonPrimitive(value)
                            is Boolean -> JsonPrimitive(value)
                            else -> JsonPrimitive(value.toString())
                        }
                    },
                ),
        )

    companion object {
        private const val WORLD_ID = 255
        private lateinit var postgres: EmbeddedPostgres
        private lateinit var dataSource: DataSource

        @BeforeAll
        @JvmStatic
        fun startDatabase() {
            postgres = EmbeddedPostgres.builder().setPGStartupWait(Duration.ofSeconds(60)).start()
            dataSource = postgres.postgresDatabase
            FlywayMigrator.migrate(dataSource)
        }

        @AfterAll
        @JvmStatic
        fun stopDatabase() {
            postgres.close()
        }
    }
}
