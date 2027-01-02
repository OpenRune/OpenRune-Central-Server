CREATE UNIQUE INDEX IF NOT EXISTS idx_analytics_xp_event
    ON analytics.xp_gains (event_id);
CREATE UNIQUE INDEX IF NOT EXISTS idx_analytics_npc_kills_event
    ON analytics.npc_kills (event_id);
CREATE UNIQUE INDEX IF NOT EXISTS idx_analytics_chat_event
    ON analytics.chat_messages (event_id);
CREATE UNIQUE INDEX IF NOT EXISTS idx_analytics_staff_event
    ON analytics.staff_actions (event_id);
CREATE UNIQUE INDEX IF NOT EXISTS idx_analytics_movements_event
    ON analytics.item_movements (event_id);
