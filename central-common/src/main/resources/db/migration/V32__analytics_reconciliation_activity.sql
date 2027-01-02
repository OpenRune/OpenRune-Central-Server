-- Snapshot history, latest container views, and queryable activity tables.
-- History rows are insert-only. Latest snapshot rows are a projection for reconciliation.

CREATE TABLE IF NOT EXISTS analytics.inventory_snapshots (
    snapshot_id UUID PRIMARY KEY,
    event_id UUID NOT NULL UNIQUE REFERENCES analytics.game_events (event_id),
    character_id INTEGER NULL,
    account_id INTEGER NULL,
    world_id INTEGER NOT NULL,
    container_id TEXT NOT NULL,
    occurred_at BIGINT NOT NULL,
    ingested_at BIGINT NOT NULL,
    item_count INTEGER NOT NULL DEFAULT 0
);

CREATE INDEX IF NOT EXISTS idx_analytics_snapshots_character
    ON analytics.inventory_snapshots (character_id, occurred_at DESC);
CREATE INDEX IF NOT EXISTS idx_analytics_snapshots_container
    ON analytics.inventory_snapshots (container_id, occurred_at DESC);

CREATE TABLE IF NOT EXISTS analytics.inventory_snapshot_items (
    snapshot_id UUID NOT NULL REFERENCES analytics.inventory_snapshots (snapshot_id),
    item_id INTEGER NOT NULL,
    quantity BIGINT NOT NULL CHECK (quantity >= 0),
    PRIMARY KEY (snapshot_id, item_id)
);

CREATE TABLE IF NOT EXISTS analytics.inventory_snapshot_latest (
    character_id INTEGER NOT NULL,
    container_id TEXT NOT NULL,
    item_id INTEGER NOT NULL,
    quantity BIGINT NOT NULL CHECK (quantity >= 0),
    snapshot_id UUID NOT NULL REFERENCES analytics.inventory_snapshots (snapshot_id),
    occurred_at BIGINT NOT NULL,
    PRIMARY KEY (character_id, container_id, item_id)
);

CREATE TABLE IF NOT EXISTS analytics.slayer_tasks (
    event_id UUID PRIMARY KEY REFERENCES analytics.game_events (event_id),
    character_id INTEGER NOT NULL,
    world_id INTEGER NOT NULL,
    task_key TEXT NULL,
    npc_id INTEGER NULL,
    npc_name TEXT NULL,
    amount INTEGER NULL,
    remaining INTEGER NULL,
    master TEXT NULL,
    completed BOOLEAN NOT NULL DEFAULT FALSE,
    occurred_at BIGINT NOT NULL
);

CREATE INDEX IF NOT EXISTS idx_analytics_slayer_character
    ON analytics.slayer_tasks (character_id, occurred_at DESC);
CREATE INDEX IF NOT EXISTS idx_analytics_slayer_time
    ON analytics.slayer_tasks (occurred_at DESC);

CREATE TABLE IF NOT EXISTS analytics.clue_events (
    event_id UUID PRIMARY KEY REFERENCES analytics.game_events (event_id),
    character_id INTEGER NOT NULL,
    world_id INTEGER NOT NULL,
    event_type TEXT NOT NULL,
    clue_tier TEXT NULL,
    clue_item_id INTEGER NULL,
    occurred_at BIGINT NOT NULL
);

CREATE INDEX IF NOT EXISTS idx_analytics_clues_character
    ON analytics.clue_events (character_id, occurred_at DESC);
CREATE INDEX IF NOT EXISTS idx_analytics_clues_time
    ON analytics.clue_events (event_type, occurred_at DESC);

CREATE TABLE IF NOT EXISTS analytics.teleports (
    event_id UUID PRIMARY KEY REFERENCES analytics.game_events (event_id),
    character_id INTEGER NULL,
    world_id INTEGER NOT NULL,
    x INTEGER NULL,
    z INTEGER NULL,
    plane INTEGER NULL,
    from_x INTEGER NULL,
    from_z INTEGER NULL,
    from_plane INTEGER NULL,
    destination TEXT NULL,
    occurred_at BIGINT NOT NULL
);

CREATE INDEX IF NOT EXISTS idx_analytics_teleports_character
    ON analytics.teleports (character_id, occurred_at DESC);
CREATE INDEX IF NOT EXISTS idx_analytics_teleports_time
    ON analytics.teleports (occurred_at DESC);

CREATE TABLE IF NOT EXISTS analytics.player_deaths (
    event_id UUID PRIMARY KEY REFERENCES analytics.game_events (event_id),
    character_id INTEGER NOT NULL,
    world_id INTEGER NOT NULL,
    x INTEGER NULL,
    z INTEGER NULL,
    plane INTEGER NULL,
    pvp BOOLEAN NOT NULL DEFAULT FALSE,
    occurred_at BIGINT NOT NULL
);

CREATE INDEX IF NOT EXISTS idx_analytics_deaths_character
    ON analytics.player_deaths (character_id, occurred_at DESC);
CREATE INDEX IF NOT EXISTS idx_analytics_deaths_time
    ON analytics.player_deaths (occurred_at DESC);
