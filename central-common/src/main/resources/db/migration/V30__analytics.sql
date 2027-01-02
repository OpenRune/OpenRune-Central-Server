-- Centralised analytics, provenance, and investigation store.
-- Reuses public.worlds, public.accounts, and public.account_characters.

CREATE SCHEMA IF NOT EXISTS analytics;

CREATE TABLE IF NOT EXISTS analytics.world_sequences (
    world_id INTEGER PRIMARY KEY REFERENCES worlds (world_id) ON DELETE CASCADE,
    last_contiguous_sequence BIGINT NOT NULL DEFAULT 0,
    last_received_sequence BIGINT NOT NULL DEFAULT 0,
    last_event_at BIGINT NULL,
    last_ingest_at BIGINT NULL,
    pending_gap BOOLEAN NOT NULL DEFAULT FALSE
);

CREATE TABLE IF NOT EXISTS analytics.game_events (
    event_id UUID PRIMARY KEY,
    world_id INTEGER NOT NULL REFERENCES worlds (world_id) ON DELETE CASCADE,
    world_type TEXT NOT NULL DEFAULT 'main',
    sequence BIGINT NOT NULL,
    event_type TEXT NOT NULL,
    occurred_at BIGINT NOT NULL,
    account_id INTEGER NULL,
    character_id INTEGER NULL,
    payload JSONB NOT NULL DEFAULT '{}'::jsonb,
    ingested_at BIGINT NOT NULL,
    processed BOOLEAN NOT NULL DEFAULT FALSE,
    UNIQUE (world_id, sequence)
);

CREATE INDEX IF NOT EXISTS idx_analytics_events_type_time
    ON analytics.game_events (event_type, occurred_at DESC);
CREATE INDEX IF NOT EXISTS idx_analytics_events_character_time
    ON analytics.game_events (character_id, occurred_at DESC)
    WHERE character_id IS NOT NULL AND character_id > 0;
CREATE INDEX IF NOT EXISTS idx_analytics_events_world_time
    ON analytics.game_events (world_id, occurred_at DESC);
CREATE INDEX IF NOT EXISTS idx_analytics_events_unprocessed
    ON analytics.game_events (ingested_at)
    WHERE processed = FALSE;
CREATE INDEX IF NOT EXISTS idx_analytics_events_account_time
    ON analytics.game_events (account_id, occurred_at DESC)
    WHERE account_id IS NOT NULL;

CREATE TABLE IF NOT EXISTS analytics.item_containers (
    container_id TEXT PRIMARY KEY,
    container_type TEXT NOT NULL,
    owner_id INTEGER NULL,
    world_id INTEGER NOT NULL,
    world_type TEXT NOT NULL DEFAULT 'main',
    location TEXT NULL,
    metadata JSONB NOT NULL DEFAULT '{}'::jsonb
);

CREATE TABLE IF NOT EXISTS analytics.item_lots (
    lot_id UUID PRIMARY KEY,
    item_id INTEGER NOT NULL,
    quantity BIGINT NOT NULL CHECK (quantity >= 0),
    creation_event_id UUID NULL,
    origin_type TEXT NOT NULL,
    origin_world_id INTEGER NOT NULL,
    creation_timestamp BIGINT NOT NULL,
    status TEXT NOT NULL DEFAULT 'ACTIVE',
    container_id TEXT NULL
);

CREATE INDEX IF NOT EXISTS idx_analytics_lots_item ON analytics.item_lots (item_id, status);
CREATE INDEX IF NOT EXISTS idx_analytics_lots_container ON analytics.item_lots (container_id);

CREATE TABLE IF NOT EXISTS analytics.item_lot_parents (
    parent_lot_id UUID NOT NULL REFERENCES analytics.item_lots (lot_id),
    child_lot_id UUID NOT NULL REFERENCES analytics.item_lots (lot_id),
    contributed_quantity BIGINT NOT NULL CHECK (contributed_quantity > 0),
    relationship_type TEXT NOT NULL,
    PRIMARY KEY (parent_lot_id, child_lot_id, relationship_type)
);

CREATE TABLE IF NOT EXISTS analytics.item_movements (
    movement_id BIGSERIAL PRIMARY KEY,
    event_id UUID NOT NULL REFERENCES analytics.game_events (event_id),
    lot_id UUID NULL,
    item_id INTEGER NOT NULL,
    quantity BIGINT NOT NULL,
    source_container_id TEXT NULL,
    destination_container_id TEXT NULL,
    character_id INTEGER NULL,
    world_id INTEGER NOT NULL,
    occurred_at BIGINT NOT NULL,
    movement_type TEXT NOT NULL
);

CREATE INDEX IF NOT EXISTS idx_analytics_movements_item_time
    ON analytics.item_movements (item_id, occurred_at DESC);
CREATE INDEX IF NOT EXISTS idx_analytics_movements_character
    ON analytics.item_movements (character_id, occurred_at DESC);
CREATE INDEX IF NOT EXISTS idx_analytics_movements_lot
    ON analytics.item_movements (lot_id);

CREATE TABLE IF NOT EXISTS analytics.container_balances (
    container_id TEXT NOT NULL,
    item_id INTEGER NOT NULL,
    quantity BIGINT NOT NULL,
    last_updated BIGINT NOT NULL,
    PRIMARY KEY (container_id, item_id)
);

CREATE TABLE IF NOT EXISTS analytics.player_sessions (
    session_id UUID PRIMARY KEY,
    account_id INTEGER NOT NULL,
    character_id INTEGER NOT NULL,
    world_id INTEGER NOT NULL,
    world_type TEXT NOT NULL DEFAULT 'main',
    username TEXT NULL,
    login_at BIGINT NOT NULL,
    logout_at BIGINT NULL,
    logout_reason TEXT NULL,
    last_x INTEGER NULL,
    last_z INTEGER NULL,
    last_plane INTEGER NULL
);

CREATE INDEX IF NOT EXISTS idx_analytics_sessions_character
    ON analytics.player_sessions (character_id, login_at DESC);
CREATE INDEX IF NOT EXISTS idx_analytics_sessions_world
    ON analytics.player_sessions (world_id, login_at DESC);

CREATE TABLE IF NOT EXISTS analytics.xp_gains (
    id BIGSERIAL PRIMARY KEY,
    event_id UUID NOT NULL REFERENCES analytics.game_events (event_id),
    character_id INTEGER NOT NULL,
    world_id INTEGER NOT NULL,
    stat TEXT NOT NULL,
    xp INTEGER NOT NULL,
    source TEXT NOT NULL DEFAULT 'natural',
    occurred_at BIGINT NOT NULL
);

CREATE INDEX IF NOT EXISTS idx_analytics_xp_stat_time
    ON analytics.xp_gains (stat, occurred_at DESC);
CREATE INDEX IF NOT EXISTS idx_analytics_xp_character
    ON analytics.xp_gains (character_id, occurred_at DESC);

CREATE TABLE IF NOT EXISTS analytics.npc_kills (
    id BIGSERIAL PRIMARY KEY,
    event_id UUID NOT NULL REFERENCES analytics.game_events (event_id),
    character_id INTEGER NOT NULL,
    world_id INTEGER NOT NULL,
    npc_id INTEGER NOT NULL,
    npc_name TEXT NULL,
    damage INTEGER NOT NULL DEFAULT 0,
    is_hero BOOLEAN NOT NULL DEFAULT FALSE,
    x INTEGER NULL,
    z INTEGER NULL,
    plane INTEGER NULL,
    occurred_at BIGINT NOT NULL
);

CREATE INDEX IF NOT EXISTS idx_analytics_npc_kills_npc
    ON analytics.npc_kills (npc_id, occurred_at DESC);

CREATE TABLE IF NOT EXISTS analytics.chat_messages (
    id BIGSERIAL PRIMARY KEY,
    event_id UUID NOT NULL REFERENCES analytics.game_events (event_id),
    character_id INTEGER NOT NULL,
    account_id INTEGER NOT NULL,
    world_id INTEGER NOT NULL,
    channel TEXT NOT NULL,
    recipient_character_id INTEGER NULL,
    recipient_name TEXT NULL,
    content TEXT NOT NULL,
    occurred_at BIGINT NOT NULL
);

CREATE INDEX IF NOT EXISTS idx_analytics_chat_character
    ON analytics.chat_messages (character_id, occurred_at DESC);
CREATE INDEX IF NOT EXISTS idx_analytics_chat_time
    ON analytics.chat_messages (occurred_at DESC);

CREATE TABLE IF NOT EXISTS analytics.heatmap_aggregates (
    bucket_start BIGINT NOT NULL,
    world_id INTEGER NOT NULL,
    plane INTEGER NOT NULL,
    resolution TEXT NOT NULL,
    cell_x INTEGER NOT NULL,
    cell_z INTEGER NOT NULL,
    activity_type TEXT NOT NULL,
    sample_count INTEGER NOT NULL DEFAULT 0,
    PRIMARY KEY (bucket_start, world_id, plane, resolution, cell_x, cell_z, activity_type)
);

CREATE TABLE IF NOT EXISTS analytics.world_metrics (
    sampled_at BIGINT NOT NULL,
    world_id INTEGER NOT NULL,
    online_players INTEGER NOT NULL DEFAULT 0,
    spool_pending BIGINT NOT NULL DEFAULT 0,
    spool_bytes BIGINT NOT NULL DEFAULT 0,
    ingest_delay_ms BIGINT NOT NULL DEFAULT 0,
    tick_duration_ms INTEGER NULL,
    heap_used_bytes BIGINT NULL,
    PRIMARY KEY (sampled_at, world_id)
);

CREATE TABLE IF NOT EXISTS analytics.daily_rollups (
    day DATE NOT NULL,
    world_id INTEGER NOT NULL,
    metric TEXT NOT NULL,
    key TEXT NOT NULL DEFAULT '',
    value BIGINT NOT NULL,
    PRIMARY KEY (day, world_id, metric, key)
);

CREATE TABLE IF NOT EXISTS analytics.investigations (
    alert_id UUID PRIMARY KEY,
    account_id INTEGER NULL,
    character_id INTEGER NULL,
    world_id INTEGER NULL,
    detection_type TEXT NOT NULL,
    severity TEXT NOT NULL,
    confidence INTEGER NOT NULL,
    created_at BIGINT NOT NULL,
    evidence JSONB NOT NULL DEFAULT '{}'::jsonb,
    related_event_ids UUID[] NOT NULL DEFAULT '{}',
    status TEXT NOT NULL DEFAULT 'OPEN',
    notes TEXT NULL,
    resolution TEXT NULL
);

CREATE INDEX IF NOT EXISTS idx_analytics_investigations_status
    ON analytics.investigations (status, created_at DESC);

CREATE TABLE IF NOT EXISTS analytics.audit_logs (
    id BIGSERIAL PRIMARY KEY,
    actor TEXT NOT NULL,
    action TEXT NOT NULL,
    target TEXT NULL,
    detail JSONB NOT NULL DEFAULT '{}'::jsonb,
    occurred_at BIGINT NOT NULL
);

CREATE TABLE IF NOT EXISTS analytics.ingest_failures (
    id BIGSERIAL PRIMARY KEY,
    world_id INTEGER NULL,
    reason TEXT NOT NULL,
    occurred_at BIGINT NOT NULL
);

CREATE TABLE IF NOT EXISTS analytics.staff_actions (
    id BIGSERIAL PRIMARY KEY,
    event_id UUID NOT NULL REFERENCES analytics.game_events (event_id),
    account_id INTEGER NULL,
    character_id INTEGER NULL,
    world_id INTEGER NOT NULL,
    command TEXT NOT NULL,
    args JSONB NOT NULL DEFAULT '[]'::jsonb,
    occurred_at BIGINT NOT NULL
);
