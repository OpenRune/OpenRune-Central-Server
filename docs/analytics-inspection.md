# Analytics platform — existing infrastructure inspection

Inspection date: 2027-01-02. This report is the Phase 1 deliverable for the centralised analytics, economy, and item provenance platform. Implementation follows these findings.

## Existing central architecture

OpenRune Central is a Kotlin/Ktor service (`central-app`) with three Gradle modules:

| Module | Role |
|---|---|
| `central-common` | Shared DB, Flyway, SQL, accounts, rights, activity logs |
| `central-worldlink` | TCP world-link protocol (opcodes, packets) |
| `central-app` | HTTP + world-link runtime, sessions, social, Discord |
| `openrune-central-admin-web` | Local React/Vite admin SPA |

Runtime entry: `dev.or2.central.CentralApplication`. Boot order: Hikari datasource → `FlywayMigrator.migrate` → Koin → Ktor HTTP → world-link TCP (`9091`) → scheduler (online samples, world list, jav config).

Embedded Central can also run inside a game world (`OpenRuneCentralEmbeddedServer`) when `central.same-instance: true`.

There is **no** Kafka, Redis, RabbitMQ, or separate analytics process.

## Existing relevant classes and methods

| Area | Class | Notes |
|---|---|---|
| Boot | `CentralApplication.configure` | Flyway, Koin, HTTP routes, scheduler |
| HTTP | `centralHttpRoutes` | `/worldslist.ws`, `/worlds.js`, `/jav_config.ws`, `/health` |
| World auth | `HelloHandler`, `WorldKeyVerifier`, `WorldRepository.findForAuth` | Per-world `world_key_sha256` |
| Sessions | `SessionService`, `SessionRepository`, `SessionReaper` | Login tokens, TTL sweep |
| Activity logs | `CentralActivityLog`, `CentralActivityLogRepository`, `CentralActivityLogPublisher` | JSONB `activity_logs` |
| Online samples | `OnlineSampler` | Hourly `online_samples` |
| Notify | `PgNotifyService` | LISTEN/NOTIFY → world-link pushes |
| Admin UI | `App.tsx`, `AdminShell.tsx`, `BridgeDb` | Direct Postgres via local pg-bridge |

Game-server counterparts:

| Area | Class |
|---|---|
| World-link client | `OpenRuneCentralWorldLink` |
| Activity JDBC writer | `CentralActivityLogWriter` |
| Boot / login / drop logs | `NetworkScript` |
| Config | `OpenRuneCentralGameConfig` (`host`, `http-port`, `link-port`, `world-key`, postgres) |

## Existing database structure

PostgreSQL, Flyway `V01`–`V29` in `central-common/src/main/resources/db/migration`.

Identity and worlds (reuse, do not duplicate):

- `realms`, `worlds` (`world_id`, `world_key_sha256`, flags, login gates)
- `accounts` (`id`, `account_name`, `rights`)
- `account_characters` (`character_id`, `account_id`, display name)
- `sessions`
- Per-world-type save schemas (`main`, leagues, …) with `inventory_objs`, `stats`, `character_progress`
- Cross-mode views `public.progress_all`, `public.stats_all`

Existing analytics-adjacent tables:

- `activity_logs` + `activity_log_items` + `activity_log_attachments`
- `online_samples`
- `punishments`

`activity_logs` is an ops/moderation log, not a provenance ledger. Item ids are text names. There is no lot identity, container balance, heatmap, or economy rollup.

## Existing APIs and communication

Worlds talk to Central on **two** paths today:

1. **World-link TCP** (`PROTOCOL_VERSION = 8`, magic `OR21`): HELLO (world id + key), LOGIN, HEARTBEAT, LOGOUT, social, Discord, inbound pushes (kick, mute, reboot, PM). Short-lived request connections plus one inbound watch.
2. **JDBC into Central Postgres**: `CentralActivityLogWriter` inserts login/logout/command/drop/destroy. Failures are logged and discarded. No batching, no spool, no ack.

HTTP is public game-client config only. There is no authenticated analytics ingest or query API.

## Authentication and permission model

- Worlds: `WORLD_HELLO` with `world_id` + world key; Central compares SHA-256 to `worlds.world_key_sha256`. Empty key is allowed only when the stored hash is empty (same-instance/dev).
- Players: account name + password via world-link LOGIN; rights on `accounts.rights` (`NONE` / `MOD` / `ADMINISTRATOR`).
- Admin SPA: **no application login**. Access is “whoever can open the local pg-bridge and supply DB credentials”. README describes it as a local inspection tool.

Reuse: world key verification for ingest. Extend: admin analytics still sits behind the existing DB-credential gate; add an optional query token later without inventing a second account system. Chat and investigation reads must be explicit and audited.

## Existing reusable components

- PostgreSQL + Flyway + Hikari + `OpenRuneSql`
- World identity and world-key auth
- Account / character / world / world-type identifiers
- `activity_logs` for moderation evidence (keep writing existing types)
- `online_samples` as a population time series
- Ktor HTTP on Central
- Existing scheduler thread
- Admin SPA (React, Tailwind, shadcn-style components, pg-bridge)
- Game event bus (`PlayerInvChangedEvent`, `PlayerXpEvents.Gain`, `NpcKilledEvent`, `PlayerShopEvents`, `SessionStateEvent`, `HeldDropEvents`)
- `NpcDeathKillHook` / `NpcKilledEvent`
- Java 21 `HttpClient` on the game server (no new HTTP stack)

## What can be reused

1. Central process, config, and database.
2. World registration and world-key authentication.
3. Player/account/character/world identifiers.
4. Flyway migrations in `central-common`.
5. Existing activity log writer for the five types already emitted (keep as moderation trail).
6. Admin web shell, tables, and DB bridge.
7. Game event bus as the capture surface.

## What needs extending

1. Central HTTP: authenticated world ingest + contiguous sequence acks.
2. Flyway: dedicated `analytics` schema (events, sequences, lots, balances, sessions, heatmaps, investigations, audit).
3. Admin SPA: analytics sections on the existing shell.
4. Game `CentralActivityLogWriter` remains; add a durable tracking agent beside it.
5. Item mutation layer: emit deltas from `PlayerInvChangedEvent` and close bypasses (`invClear`, ground objs, direct slot writes).
6. Config: game `central.http-port` already exists; worlds POST batches to Central HTTP.

## What genuinely needs building

- Durable local event spool and async batch sender on each world.
- Idempotent ingest, per-world sequences, contiguous acks.
- Item lot / movement / container balance processor.
- Analytics rollups, heatmap aggregates, investigation records.
- Dashboard views over the new schema.
- Tests for duplicate, out-of-order, gap, spool replay, and provenance invariants.

Do **not** build a second central server, second database, second auth system, Kafka, or ClickHouse.

## Compatibility and performance concerns

- Gameplay must never wait on Central HTTP or analytics JDBC.
- Current activity writer is in-memory and drops events on failure; provenance events must not follow that path.
- World-link is the wrong pipe for high-volume telemetry (short connections, ops protocol). HTTP batch ingest reuses world keys and Central’s existing HTTP port.
- `PlayerInvChangedEvent` misses login restore, `invClear`, virtual storage, and direct slot writes. Those paths need explicit coverage.
- Ground `Obj` has no `vars`; charged items lose metadata on drop.
- Cross-world item transfer does not exist; keep world ownership separate, report globally.
- Admin SPA has no RBAC. Sensitive chat/investigation views must be gated in the UI and audited.
- 100–500 concurrent players: batch ~500 events / ~1s flush is a starting point; spool disk must be monitored.
- Game server currently resolves `central-common` from Maven `2.0.2`. New analytics types live in JSON over HTTP so worlds do not need a Central library bump to emit events.
- Transactional outbox with gameplay is not practical: item mutations are in-memory; character saves are periodic. Durable spool + replay is the reliable path.

## Integration shape (from this inspection)

```
Game world tracking agent
  capture on game thread (no I/O)
  append durable spool
  async gzip HTTP POST /internal/analytics/ingest
       headers: X-World-Id, X-World-Key
Existing Central
  WorldKeyVerifier
  idempotent insert analytics.game_events
  ack highest contiguous sequence
  provenance + rollup workers
Existing Postgres (analytics schema)
Existing admin SPA (new sections)
```

Worlds remain authoritative for live state. Central owns the historical analytics record.
