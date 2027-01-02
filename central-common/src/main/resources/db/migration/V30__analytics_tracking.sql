-- Compact analytics ingest, item lots, item costs, and per-player logs.

CREATE TABLE IF NOT EXISTS analytics_events (
    id BIGSERIAL PRIMARY KEY,
    event_id UUID NOT NULL,
    world_id INTEGER NOT NULL,
    sequence BIGINT NOT NULL,
    event_type TEXT NOT NULL,
    occurred_at BIGINT NOT NULL,
    world_type TEXT NOT NULL DEFAULT 'main',
    account_id INTEGER NULL,
    character_id INTEGER NULL,
    item_id INTEGER NULL,
    quantity INTEGER NULL,
    movement_type TEXT NULL,
    npc_id INTEGER NULL,
    zone TEXT NULL,
    stat TEXT NULL,
    xp INTEGER NULL,
    payload JSONB NOT NULL
);

CREATE UNIQUE INDEX IF NOT EXISTS uq_analytics_events_event_id
    ON analytics_events (event_id);

CREATE INDEX IF NOT EXISTS idx_analytics_events_type_time
    ON analytics_events (event_type, occurred_at DESC);

CREATE INDEX IF NOT EXISTS idx_analytics_events_character_time
    ON analytics_events (character_id, occurred_at DESC)
    WHERE character_id IS NOT NULL;

CREATE INDEX IF NOT EXISTS idx_analytics_events_item_time
    ON analytics_events (item_id, occurred_at DESC)
    WHERE item_id IS NOT NULL;

CREATE INDEX IF NOT EXISTS idx_analytics_events_world_seq
    ON analytics_events (world_id, sequence DESC);

CREATE TABLE IF NOT EXISTS item_costs (
    item_id INTEGER PRIMARY KEY,
    cost INTEGER NOT NULL
);

CREATE TABLE IF NOT EXISTS item_lots (
    lot_id BIGSERIAL PRIMARY KEY,
    item_id INTEGER NOT NULL,
    origin_type TEXT NOT NULL,
    created_at BIGINT NOT NULL,
    created_character_id INTEGER NULL,
    closed_at BIGINT NULL
);

CREATE INDEX IF NOT EXISTS idx_item_lots_item
    ON item_lots (item_id, created_at DESC);

CREATE TABLE IF NOT EXISTS item_lot_holdings (
    lot_id BIGINT NOT NULL REFERENCES item_lots (lot_id) ON DELETE CASCADE,
    container TEXT NOT NULL,
    item_id INTEGER NOT NULL,
    quantity INTEGER NOT NULL CHECK (quantity > 0),
    PRIMARY KEY (lot_id, container)
);

CREATE INDEX IF NOT EXISTS idx_item_lot_holdings_container_item
    ON item_lot_holdings (container, item_id, lot_id);

CREATE TABLE IF NOT EXISTS item_lot_events (
    id BIGSERIAL PRIMARY KEY,
    lot_id BIGINT NOT NULL REFERENCES item_lots (lot_id) ON DELETE CASCADE,
    occurred_at BIGINT NOT NULL,
    action TEXT NOT NULL,
    character_id INTEGER NULL,
    other_character_id INTEGER NULL,
    from_container TEXT NULL,
    to_container TEXT NULL,
    quantity INTEGER NOT NULL,
    item_id INTEGER NOT NULL,
    x INTEGER NULL,
    z INTEGER NULL,
    plane SMALLINT NULL
);

CREATE INDEX IF NOT EXISTS idx_item_lot_events_lot_time
    ON item_lot_events (lot_id, occurred_at ASC);

CREATE INDEX IF NOT EXISTS idx_item_lot_events_character_time
    ON item_lot_events (character_id, occurred_at DESC)
    WHERE character_id IS NOT NULL;

CREATE TABLE IF NOT EXISTS player_logs (
    id BIGSERIAL PRIMARY KEY,
    character_id INTEGER NOT NULL,
    occurred_at BIGINT NOT NULL,
    kind SMALLINT NOT NULL,
    other_character_id INTEGER NULL,
    message TEXT NULL,
    payload JSONB NOT NULL DEFAULT '{}'::jsonb
);

CREATE INDEX IF NOT EXISTS idx_player_logs_character_time
    ON player_logs (character_id, occurred_at DESC);

CREATE INDEX IF NOT EXISTS idx_player_logs_kind_time
    ON player_logs (kind, occurred_at DESC);

CREATE TABLE IF NOT EXISTS analytics_character_seeded (
    character_id INTEGER PRIMARY KEY
);
