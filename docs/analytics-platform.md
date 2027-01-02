# Analytics, economy, and item provenance

Worlds capture authoritative game events, spool them locally, and POST gzip batches to Central. Central authenticates the world key, stores immutable events, and builds provenance and analytics.

## Flow

1. Game world `api/analytics` records events off the mutation/event bus.
2. Events append to `.data/analytics-spool/`.
3. A background sender posts to `http://{central.host}:{central.http-port}/internal/analytics/ingest`.
4. Central verifies `X-World-Id` + `X-World-Key` with the existing world-key hash.
5. Duplicate `event_id` values are ignored. The response acks the highest **contiguous** sequence.
6. Provenance, reconciliation, and rollup workers update lots, balances, snapshots, sessions, activity tables, and heatmaps.

Gameplay never waits for Central. If Central is down, the spool grows and the sender retries with backoff.

Worlds pair same-tick inventory, ground, and trade deltas before spooling, so bank moves, drops, pickups, and trades keep lot identity. Direct inventory rewrites (death, bank incinerate, gauntlet holding, ToA chest clear, gravestone retrieval) publish the same `PlayerInvChangedEvent` path as transactions.

## Schema

Flyway `V30__analytics.sql` creates the `analytics` schema. `V31__analytics_idempotency.sql` adds unique event indexes. `V32__analytics_reconciliation_activity.sql` adds snapshot history, latest snapshot views, and queryable slayer, clue, teleport, and death tables. Existing `accounts`, `account_characters`, `worlds`, `activity_logs`, and `online_samples` are reused.

## Processors

`AnalyticsEventProcessor` stores every accepted event in `analytics.game_events`, then dispatches known types. Unknown types stay in `game_events` so the taxonomy can grow without a schema change.

| Event | Processor result |
|---|---|
| `ITEM_DELTA`, `ITEM_MOVE`, `ITEM_TRANSFORM`, `ITEM_DESTROY`, ground and clear events | Lots, movements, container balances |
| `INVENTORY_SNAPSHOT` | Immutable snapshot history, latest per character/container/item, mismatch investigations |
| `PLAYER_LOGIN` / `PLAYER_LOGOUT` | Sessions and login rollups |
| `XP_GAIN`, `NPC_KILL`, chat, staff commands, world metrics | Dedicated tables and daily rollups |
| `SLAYER_TASK` | `analytics.slayer_tasks` and daily rollups |
| `CLUE_OPEN`, `CLUE_COMPLETE` | `analytics.clue_events` and daily rollups |
| `TELEPORT` | `analytics.teleports`, heatmap, daily rollups |
| `PLAYER_DEATH` | `analytics.player_deaths`, heatmap, daily rollups |
| `POSITION_SAMPLE` | Heatmap aggregates |

### Reconciliation

`INVENTORY_SNAPSHOT` payloads should include `containerId` (or `container`) and an `items` array of `{itemId, quantity}` with integer quantities. Central stores every snapshot and its items. History rows are never updated or deleted. The latest snapshot for a character and container is a projection used only for comparison.

Reconciliation compares that latest snapshot with `analytics.container_balances`. Each item whose snapshot quantity differs from the ledger quantity inserts an `analytics.investigations` row with `detection_type = ITEM_BALANCE_INCONSISTENCY`. Snapshot processing does not rewrite lots or balances.

## Dashboard

Open the existing admin web app, connect to the Central database, then use the Analytics sections. Chat content is hidden until an administrator confirms access; that confirmation is written to `analytics.audit_logs`.

Overview includes DAU, WAU, returning players in the selected window, and a simple one-day return count from `analytics.player_sessions`. Slayer and clue sections read the activity tables. Provenance lookup by lot id lists the lot, parent lots, child lots, and movements. The map keeps region aggregates and draws a compact grid of the top cells. A character timeline lists stored events and labels missing coverage when events are unprocessed or absent.

Item market prices are not estimated.

## Remaining gaps

- Game worlds currently emit login, XP, NPC kill, chat, trade, quest, shop, loot, death, position, metrics, and item-flow events. They do not yet emit `INVENTORY_SNAPSHOT`, `SLAYER_TASK`, `CLUE_OPEN`, `CLUE_COMPLETE`, or `TELEPORT`. Central will persist those events when worlds start sending them.
- `SHOP_BUY`, `SHOP_SELL`, and `LOOT_RECEIVED` are stored as raw events. Shop and loot item identity is not fully applied to lots unless a matching item-flow event arrives.
- Charged or attributed items lose metadata on the ground, so lot identity is quantity-based.
- Cross-world item transfer does not exist; world ownership stays separate.
- Snapshot reconciliation needs periodic container snapshots from worlds. Without them, balance checks only fire on negative ledger quantities during transfers.
- Admin analytics still sits behind the existing local DB-credential gate. There is no separate query token.
- One-day return uses session login dates. It is not a cohort retention curve.
- The region grid is a compact sample view, not a full game map overlay.

## Config

Central ingest is on by default. Optional:

```yaml
openrune:
  analytics:
    ingestEnabled: true
    rollupIntervalSeconds: 60
```

Game worlds use existing `central.host`, `central.http-port`, and `central.world-key`. Spool directory defaults to `.data/analytics-spool`.
