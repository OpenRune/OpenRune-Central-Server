export const CLUES_BY_DAY = `
SELECT
  to_char(to_timestamp(occurred_at / 1000.0), 'YYYY-MM-DD') AS day,
  COALESCE(payload->>'difficulty', 'unknown') AS tier,
  COUNT(*) AS opens
FROM analytics_events
WHERE event_type = 'CLUE_OPEN'
GROUP BY 1, 2
ORDER BY 1 DESC, 2 ASC
LIMIT 100
`.trim();

export const QUEST_COMPLETIONS = `
SELECT payload->>'questKey' AS quest_key, COUNT(*) AS completions
FROM analytics_events
WHERE event_type = 'QUEST_COMPLETE'
GROUP BY 1
ORDER BY completions DESC
LIMIT 50
`.trim();

export const ZONE_KILLS = `
SELECT COALESCE(zone, 'world') AS zone, COUNT(*) AS kills
FROM analytics_events
WHERE event_type = 'NPC_KILL'
  AND zone IN ('wilderness', 'bounty_hunter', 'revenant_caves')
GROUP BY 1
ORDER BY kills DESC
`.trim();

export const ZONE_DEATHS = `
SELECT COALESCE(zone, payload->>'zone', 'world') AS zone, COUNT(*) AS deaths
FROM analytics_events
WHERE event_type = 'PLAYER_DEATH'
  AND COALESCE(zone, payload->>'zone') IN ('wilderness', 'bounty_hunter', 'revenant_caves')
GROUP BY 1
ORDER BY deaths DESC
`.trim();

export const MOST_NPC_KILLS = `
SELECT
  COALESCE(payload->>'npcGameval', payload->>'npcName', npc_id::text, 'unknown') AS npc,
  COUNT(*) AS kills
FROM analytics_events
WHERE event_type = 'NPC_KILL'
GROUP BY 1
ORDER BY kills DESC
LIMIT 50
`.trim();

export const BOSS_KILLS = `
SELECT COALESCE(payload->>'npcGameval', payload->>'npcName', 'unknown') AS boss, COUNT(*) AS kills
FROM analytics_events
WHERE event_type = 'NPC_KILL' AND payload->>'boss' = '1'
GROUP BY 1
ORDER BY kills DESC
LIMIT 50
`.trim();

export const SLAYER_ACTIONS = `
SELECT
  COALESCE(payload->>'action', 'unknown') AS action,
  COALESCE(payload->>'taskId', 'unknown') AS task_id,
  COUNT(*) AS total
FROM analytics_events
WHERE event_type = 'SLAYER_TASK'
  AND payload->>'action' IN ('skip', 'extend', 'complete', 'assign')
GROUP BY 1, 2
ORDER BY total DESC
LIMIT 100
`.trim();

export const SLAYER_TOTALS = `
SELECT COALESCE(payload->>'action', 'unknown') AS action, COUNT(*) AS total
FROM analytics_events
WHERE event_type = 'SLAYER_TASK'
GROUP BY 1
ORDER BY total DESC
`.trim();

const ITEM_NAMES = `
SELECT item_id, MAX(payload->>'itemName') AS item
FROM analytics_events
WHERE item_id IS NOT NULL AND COALESCE(payload->>'itemName', '') <> ''
GROUP BY item_id
`;

export const TOP_ITEMS = `
WITH names AS (${ITEM_NAMES})
SELECT COALESCE(n.item, h.item_id::text) AS item, SUM(h.quantity) AS quantity
FROM item_lot_holdings h
LEFT JOIN names n ON n.item_id = h.item_id
GROUP BY 1
ORDER BY quantity DESC
LIMIT 100
`.trim();

export const LEAST_ITEMS = `
WITH names AS (${ITEM_NAMES})
SELECT COALESCE(n.item, h.item_id::text) AS item, SUM(h.quantity) AS quantity
FROM item_lot_holdings h
LEFT JOIN names n ON n.item_id = h.item_id
GROUP BY 1
ORDER BY quantity ASC
LIMIT 50
`.trim();

export const MOST_TRADED = `
WITH names AS (${ITEM_NAMES})
SELECT COALESCE(n.item, e.item_id::text) AS item, SUM(e.quantity) AS quantity
FROM analytics_events e
LEFT JOIN names n ON n.item_id = e.item_id
WHERE e.movement_type = 'TRADE'
GROUP BY 1
ORDER BY quantity DESC
LIMIT 50
`.trim();

export const MOST_DROPPED = `
WITH names AS (${ITEM_NAMES})
SELECT COALESCE(n.item, e.item_id::text) AS item, SUM(e.quantity) AS quantity
FROM analytics_events e
LEFT JOIN names n ON n.item_id = e.item_id
WHERE e.movement_type = 'GROUND_DROP'
GROUP BY 1
ORDER BY quantity DESC
LIMIT 50
`.trim();

export const HIGHEST_VALUES = `
WITH names AS (${ITEM_NAMES})
SELECT
  COALESCE(n.item, h.item_id::text) AS item,
  SUM(h.quantity) AS quantity,
  COALESCE(c.cost, 0) AS cost,
  SUM(h.quantity) * COALESCE(c.cost, 0) AS value
FROM item_lot_holdings h
LEFT JOIN item_costs c ON c.item_id = h.item_id
LEFT JOIN names n ON n.item_id = h.item_id
GROUP BY 1, c.cost
ORDER BY value DESC
LIMIT 50
`.trim();

export const COIN_INFLOW = `
SELECT occurred_at, SUM(quantity) AS quantity
FROM item_lot_events
WHERE item_id = 995 AND action = 'CREATED'
GROUP BY occurred_at
ORDER BY occurred_at DESC
LIMIT 100
`.trim();

export const PET_COUNTS = `
WITH names AS (${ITEM_NAMES})
SELECT COALESCE(n.item, pets.key) AS item, SUM(pets.value::bigint) AS quantity
FROM analytics_events,
LATERAL jsonb_each_text(payload->'containers'->'pets') AS pets(key, value)
LEFT JOIN names n ON n.item_id::text = pets.key
WHERE event_type = 'PET_SNAPSHOT'
GROUP BY 1
ORDER BY quantity DESC
LIMIT 50
`.trim();

export const AVG_STATS = `
SELECT
  AVG((payload->>'totalXp')::bigint) AS avg_total_xp,
  AVG((payload->>'nineties')::int) AS avg_99s,
  AVG((payload->>'combatLevel')::int) AS avg_combat
FROM analytics_events
WHERE event_type = 'STATS_SNAPSHOT'
`.trim();

export const AVG_SKILL_LEVELS = `
WITH latest AS (
  SELECT DISTINCT ON (character_id) character_id, payload
  FROM analytics_events
  WHERE event_type = 'STATS_DETAIL'
  ORDER BY character_id, occurred_at DESC
)
SELECT key AS stat, AVG(value::bigint) AS avg_xp
FROM latest, LATERAL jsonb_each_text(payload->'xp')
GROUP BY 1
ORDER BY 1
`.trim();

export const PLAYTIME_AVERAGES = `
WITH sessions AS (
  SELECT
    login.character_id,
    logout.occurred_at - login.occurred_at AS session_ms
  FROM player_logs login
  JOIN LATERAL (
    SELECT occurred_at
    FROM player_logs later
    WHERE later.character_id = login.character_id
      AND later.kind = 2
      AND later.occurred_at >= login.occurred_at
    ORDER BY later.occurred_at ASC
    LIMIT 1
  ) logout ON TRUE
  WHERE login.kind = 1
)
SELECT
  AVG(session_ms) AS avg_session_ms,
  AVG(playtime_ms) AS avg_playtime_ms,
  COUNT(*) AS sessions
FROM sessions
JOIN (
  SELECT character_id, SUM(session_ms) AS playtime_ms
  FROM sessions
  GROUP BY character_id
) totals ON totals.character_id = sessions.character_id
`.trim();

export const XP_TOTALS = `
SELECT COALESCE(stat, 'unknown') AS stat, COALESCE(SUM(xp), 0) AS xp
FROM analytics_events
WHERE event_type = 'XP_GAIN'
GROUP BY 1
ORDER BY xp DESC
`.trim();

export const QUEST_DURATIONS = `
SELECT
  c.character_id,
  c.payload->>'questKey' AS quest_key,
  MIN(s.occurred_at) AS started_at,
  c.occurred_at AS completed_at,
  c.occurred_at - MIN(s.occurred_at) AS duration_ms
FROM analytics_events c
JOIN analytics_events s
  ON s.character_id = c.character_id
 AND s.event_type = 'QUEST_PROGRESS'
 AND s.payload->>'questKey' = c.payload->>'questKey'
WHERE c.event_type = 'QUEST_COMPLETE'
GROUP BY c.character_id, c.payload->>'questKey', c.occurred_at
ORDER BY c.occurred_at DESC
LIMIT 50
`.trim();

export const GEAR_DISTRIBUTION = `
SELECT payload->>'weaponId' AS weapon_id, payload->>'attackStyle' AS attack_style, COUNT(*) AS samples
FROM analytics_events
WHERE event_type = 'GEAR_SNAPSHOT'
GROUP BY 1, 2
ORDER BY samples DESC
LIMIT 50
`.trim();

export const XP_SOURCES = `
SELECT stat, payload->>'source' AS source, SUM(xp) AS xp
FROM analytics_events
WHERE event_type = 'XP_GAIN'
GROUP BY 1, 2
ORDER BY xp DESC
LIMIT 100
`.trim();

export const NINETY_NINES = `
WITH latest AS (
  SELECT DISTINCT ON (character_id) character_id, payload
  FROM analytics_events
  WHERE event_type = 'STATS_DETAIL'
  ORDER BY character_id, occurred_at DESC
)
SELECT key AS stat, COUNT(*) AS nineties
FROM latest, LATERAL jsonb_each_text(payload->'xp')
WHERE value::bigint >= 13034431
GROUP BY 1
ORDER BY nineties DESC
`.trim();

export const LOT_LOOKUP = `
SELECT lot_id, item_id, origin_type, created_at, created_character_id, closed_at
FROM item_lots
WHERE lot_id = $1
`.trim();

export const LOT_EVENTS = `
SELECT occurred_at, action, character_id, from_container, to_container, quantity, item_id, x, z, plane
FROM item_lot_events
WHERE lot_id = $1
ORDER BY occurred_at ASC, id ASC
`.trim();

export const LOT_SEARCH_ITEM = `
SELECT lot_id, item_id, origin_type, created_at, created_character_id, closed_at
FROM item_lots
WHERE item_id = $1
ORDER BY created_at DESC
LIMIT 50
`.trim();

export const PLAYER_LOGS = `
SELECT occurred_at, kind, other_character_id, message, payload
FROM player_logs
WHERE character_id = $1
ORDER BY occurred_at DESC
LIMIT 200
`.trim();

export const RECENT_EVENTS = `
SELECT occurred_at, event_type, character_id, item_id, quantity, movement_type, zone, stat, xp
FROM analytics_events
ORDER BY occurred_at DESC
LIMIT 100
`.trim();

export const OVERVIEW = `
SELECT
  (SELECT COUNT(*) FROM analytics_events) AS events,
  (SELECT COUNT(DISTINCT character_id) FROM analytics_events WHERE character_id IS NOT NULL) AS characters,
  (SELECT COALESCE(SUM(xp), 0) FROM analytics_events WHERE event_type = 'XP_GAIN') AS xp,
  (SELECT COUNT(*) FROM analytics_events WHERE event_type = 'NPC_KILL') AS npc_kills,
  (SELECT COUNT(*) FROM analytics_events WHERE event_type = 'QUEST_COMPLETE') AS quests,
  (SELECT COUNT(*) FROM analytics_events WHERE event_type = 'CLUE_OPEN') AS clues
`.trim();

export const EVENT_TYPE_COUNTS = `
SELECT event_type, COUNT(*) AS total
FROM analytics_events
GROUP BY 1
ORDER BY total DESC
`.trim();

export const XP_SOURCE_STATS = `
SELECT COALESCE(stat, 'unknown') AS stat, COALESCE(SUM(xp), 0) AS xp, COUNT(*) AS gains
FROM analytics_events
WHERE event_type = 'XP_GAIN'
GROUP BY 1
ORDER BY xp DESC
`.trim();

export const XP_SOURCES_FOR_STAT = `
SELECT COALESCE(payload->>'source', 'unknown') AS source, COALESCE(SUM(xp), 0) AS xp, COUNT(*) AS gains
FROM analytics_events
WHERE event_type = 'XP_GAIN' AND COALESCE(stat, 'unknown') = $1
GROUP BY 1
ORDER BY xp DESC
LIMIT 100
`.trim();

export const UNKNOWN_XP_SOURCES = `
SELECT COALESCE(stat, 'unknown') AS stat, COALESCE(SUM(xp), 0) AS xp, COUNT(*) AS gains
FROM analytics_events
WHERE event_type = 'XP_GAIN'
  AND COALESCE(payload->>'source', 'unknown') = 'unknown'
GROUP BY 1
ORDER BY xp DESC
`.trim();

export const XP_OVER_TIME = `
SELECT
  to_char(to_timestamp(occurred_at / 1000.0), 'MM-DD HH24:00') AS bucket,
  COALESCE(SUM(xp), 0) AS xp
FROM analytics_events
WHERE event_type = 'XP_GAIN'
GROUP BY 1
ORDER BY MIN(occurred_at)
LIMIT 168
`.trim();

export const XP_OVER_TIME_FOR_STAT = `
SELECT
  to_char(to_timestamp(occurred_at / 1000.0), 'MM-DD HH24:00') AS bucket,
  COALESCE(SUM(xp), 0) AS xp,
  COUNT(*) AS gains
FROM analytics_events
WHERE event_type = 'XP_GAIN' AND COALESCE(stat, 'unknown') = $1
GROUP BY 1
ORDER BY MIN(occurred_at)
LIMIT 168
`.trim();

export const SHOP_BUYS = `
SELECT
  COALESCE(payload->>'itemName', item_id::text, 'unknown') AS item,
  SUM(COALESCE((payload->>'quantity')::bigint, quantity, 0)) AS quantity,
  SUM(COALESCE((payload->>'cost')::bigint, 0)) AS gp,
  COALESCE(payload->>'gamemode', 'unknown') AS gamemode
FROM analytics_events
WHERE event_type = 'SHOP_BUY'
GROUP BY 1, gamemode
ORDER BY gp DESC
LIMIT 50
`.trim();

export const SHOP_SELLS = `
SELECT
  COALESCE(payload->>'itemName', item_id::text, 'unknown') AS item,
  SUM(COALESCE((payload->>'quantity')::bigint, quantity, 0)) AS quantity,
  SUM(COALESCE((payload->>'payment')::bigint, 0)) AS gp,
  COALESCE(payload->>'gamemode', 'unknown') AS gamemode
FROM analytics_events
WHERE event_type = 'SHOP_SELL'
GROUP BY 1, gamemode
ORDER BY gp DESC
LIMIT 50
`.trim();

export const LOOT_RECEIVED = `
SELECT
  COALESCE(payload->>'sourceType', 'unknown') AS source_type,
  COALESCE(payload->>'source', 'unknown') AS source,
  COALESCE(payload->>'itemName', item_id::text, 'unknown') AS item,
  SUM(COALESCE((payload->>'quantity')::bigint, quantity, 0)) AS quantity
FROM analytics_events
WHERE event_type = 'LOOT_RECEIVED'
GROUP BY 1, 2, 3
ORDER BY quantity DESC
LIMIT 100
`.trim();

export const DROP_RATES = `
WITH kills AS (
  SELECT COALESCE(payload->>'npcGameval', 'unknown') AS npc, COUNT(*) AS kills
  FROM analytics_events
  WHERE event_type = 'NPC_KILL'
  GROUP BY 1
),
drops AS (
  SELECT
    COALESCE(payload->>'source', 'unknown') AS npc,
    COALESCE(payload->>'itemName', 'unknown') AS item,
    SUM(COALESCE((payload->>'quantity')::bigint, quantity, 1)) AS quantity,
    COUNT(*) AS drops
  FROM analytics_events
  WHERE event_type = 'LOOT_RECEIVED' AND payload->>'sourceType' = 'npc'
  GROUP BY 1, 2
)
SELECT
  d.npc,
  d.item,
  d.quantity,
  d.drops,
  COALESCE(k.kills, 0) AS kills,
  CASE
    WHEN COALESCE(k.kills, 0) = 0 THEN NULL
    ELSE ROUND(d.drops::numeric / k.kills, 4)
  END AS observed_rate
FROM drops d
LEFT JOIN kills k ON k.npc = d.npc
ORDER BY observed_rate ASC NULLS LAST, d.drops DESC
LIMIT 100
`.trim();

export const COIN_FLOW = `
SELECT
  action,
  SUM(quantity) AS quantity
FROM item_lot_events
WHERE item_id = 995 AND action IN ('CREATED', 'DESTROYED', 'DESPAWNED')
GROUP BY 1
ORDER BY quantity DESC
`.trim();

export const COIN_SOURCES = `
SELECT l.origin_type, SUM(e.quantity) AS quantity
FROM item_lot_events e
JOIN item_lots l ON l.lot_id = e.lot_id
WHERE e.item_id = 995 AND e.action = 'CREATED'
GROUP BY 1
ORDER BY quantity DESC
LIMIT 30
`.trim();

export const COIN_OVER_TIME = `
SELECT
  to_char(to_timestamp(occurred_at / 1000.0), 'MM-DD HH24:00') AS bucket,
  SUM(CASE WHEN action = 'CREATED' THEN quantity ELSE -quantity END) AS net
FROM item_lot_events
WHERE item_id = 995 AND action IN ('CREATED', 'DESTROYED', 'DESPAWNED')
GROUP BY 1
ORDER BY MIN(occurred_at)
LIMIT 168
`.trim();

export const TELEPORTS = `
SELECT
  COALESCE(payload->>'teleportType', 'unknown') AS teleport_type,
  payload->>'x' AS x,
  payload->>'z' AS z,
  payload->>'plane' AS plane,
  COUNT(*) AS total
FROM analytics_events
WHERE event_type = 'TELEPORT'
GROUP BY 1, 2, 3, 4
ORDER BY total DESC
LIMIT 50
`.trim();

export const CLUE_COMPLETIONS = `
SELECT
  COALESCE(payload->>'difficulty', 'unknown') AS tier,
  COUNT(*) AS completions
FROM analytics_events
WHERE event_type = 'CLUE_COMPLETE'
GROUP BY 1
ORDER BY completions DESC
`.trim();

export const STAFF_COMMANDS = `
SELECT
  COALESCE(payload->>'command', 'unknown') AS command,
  character_id,
  COUNT(*) AS total
FROM analytics_events
WHERE event_type = 'STAFF_COMMAND'
GROUP BY 1, 2
ORDER BY total DESC
LIMIT 50
`.trim();

export const ONLINE_OVER_TIME = `
SELECT
  to_char(to_timestamp(occurred_at / 1000.0), 'MM-DD HH24:MI') AS bucket,
  MAX((payload->>'onlinePlayers')::int) AS online
FROM analytics_events
WHERE event_type = 'WORLD_METRICS'
GROUP BY 1
ORDER BY MIN(occurred_at)
LIMIT 168
`.trim();

export const PVP_DEATHS = `
SELECT
  COALESCE(zone, payload->>'zone', 'world') AS zone,
  character_id,
  COUNT(*) AS deaths
FROM analytics_events
WHERE event_type = 'PLAYER_DEATH'
  AND (payload->>'pvp' = 'true' OR payload->>'activity' = 'pvp_death')
GROUP BY 1, 2
ORDER BY deaths DESC
LIMIT 50
`.trim();

export const WEALTH = `
WITH latest AS (
  SELECT DISTINCT ON (character_id) character_id, payload
  FROM analytics_events
  WHERE event_type = 'INVENTORY_SNAPSHOT' AND character_id IS NOT NULL
  ORDER BY character_id, occurred_at DESC
),
modes AS (
  SELECT DISTINCT ON (character_id) character_id, COALESCE(payload->>'gamemode', 'unknown') AS gamemode
  FROM analytics_events
  WHERE event_type IN ('STATS_SNAPSHOT', 'PLAYER_LOGIN') AND character_id IS NOT NULL
  ORDER BY character_id, occurred_at DESC
),
items AS (
  SELECT
    l.character_id,
    COALESCE(m.gamemode, 'unknown') AS gamemode,
    i.key::int AS item_id,
    i.value::bigint AS quantity
  FROM latest l
  LEFT JOIN modes m ON m.character_id = l.character_id
  CROSS JOIN LATERAL jsonb_each(l.payload->'containers') AS c(container, items)
  CROSS JOIN LATERAL jsonb_each_text(c.items) AS i(key, value)
)
SELECT
  items.character_id,
  items.gamemode,
  SUM(items.quantity * COALESCE(c.cost, 0))::bigint AS wealth
FROM items
LEFT JOIN item_costs c ON c.item_id = items.item_id
GROUP BY 1, 2
ORDER BY wealth DESC
LIMIT 50
`.trim();

export const WEALTH_BY_MODE = `
WITH latest AS (
  SELECT DISTINCT ON (character_id) character_id, payload
  FROM analytics_events
  WHERE event_type = 'INVENTORY_SNAPSHOT' AND character_id IS NOT NULL
  ORDER BY character_id, occurred_at DESC
),
modes AS (
  SELECT DISTINCT ON (character_id) character_id, COALESCE(payload->>'gamemode', 'unknown') AS gamemode
  FROM analytics_events
  WHERE event_type IN ('STATS_SNAPSHOT', 'PLAYER_LOGIN') AND character_id IS NOT NULL
  ORDER BY character_id, occurred_at DESC
),
items AS (
  SELECT
    l.character_id,
    COALESCE(m.gamemode, 'unknown') AS gamemode,
    i.key::int AS item_id,
    i.value::bigint AS quantity
  FROM latest l
  LEFT JOIN modes m ON m.character_id = l.character_id
  CROSS JOIN LATERAL jsonb_each(l.payload->'containers') AS c(container, items)
  CROSS JOIN LATERAL jsonb_each_text(c.items) AS i(key, value)
),
wealth AS (
  SELECT
    items.character_id,
    items.gamemode,
    SUM(items.quantity * COALESCE(c.cost, 0))::bigint AS wealth
  FROM items
  LEFT JOIN item_costs c ON c.item_id = items.item_id
  GROUP BY 1, 2
)
SELECT gamemode, COUNT(*) AS characters, SUM(wealth) AS wealth, ROUND(AVG(wealth)) AS avg_wealth
FROM wealth
GROUP BY 1
ORDER BY wealth DESC
`.trim();

export const COLLECTION_UNLOCKS = `
SELECT
  COALESCE(payload->>'itemName', 'unknown') AS item,
  COUNT(*) AS unlocks
FROM analytics_events
WHERE event_type = 'COLLECTION_UNLOCK'
GROUP BY 1
ORDER BY unlocks DESC
LIMIT 50
`.trim();

export const MINIGAMES = `
SELECT
  COALESCE(payload->>'activity', 'unknown') AS activity,
  COALESCE(payload->>'mode', 'normal') AS mode,
  COUNT(*) AS completions,
  ROUND(AVG(NULLIF((payload->>'durationTicks')::numeric, 0))) AS avg_ticks
FROM analytics_events
WHERE event_type = 'MINIGAME_COMPLETE'
GROUP BY 1, 2
ORDER BY completions DESC
`.trim();

export const DEATH_FEES = `
SELECT
  COALESCE(payload->>'place', 'death_fee') AS place,
  COALESCE(payload->>'source', 'unknown') AS source,
  COUNT(*) AS payments,
  SUM(COALESCE((payload->>'fee')::bigint, 0)) AS gp
FROM analytics_events
WHERE event_type = 'DEATH_FEE'
GROUP BY 1, 2
ORDER BY gp DESC
`.trim();

export const DEATH_LOSSES = `
SELECT
  COALESCE(payload->>'fate', 'unknown') AS fate,
  COALESCE(payload->>'itemName', 'unknown') AS item,
  SUM(COALESCE((payload->>'quantity')::bigint, 0)) AS quantity
FROM analytics_events
WHERE event_type = 'DEATH_LOSS'
GROUP BY 1, 2
ORDER BY quantity DESC
LIMIT 50
`.trim();

export const IRONMAN_TRADES = `
SELECT
  COALESCE(payload->>'gamemode', 'unknown') AS gamemode,
  COALESCE(payload->>'partnerGamemode', 'unknown') AS partner,
  COUNT(*) AS trades
FROM analytics_events
WHERE event_type = 'TRADE_COMPLETE'
GROUP BY 1, 2
ORDER BY trades DESC
`.trim();

export const BOSS_KC = `
SELECT
  character_id,
  COALESCE(payload->>'npcGameval', 'unknown') AS npc,
  COUNT(*) AS kills
FROM analytics_events
WHERE event_type = 'NPC_KILL' AND payload->>'boss' = '1'
GROUP BY 1, 2
ORDER BY kills DESC
LIMIT 50
`.trim();

export const BOSS_INTERVALS = `
WITH kills AS (
  SELECT
    character_id,
    COALESCE(payload->>'npcGameval', 'unknown') AS npc,
    occurred_at - LAG(occurred_at) OVER (
      PARTITION BY character_id, payload->>'npcGameval'
      ORDER BY occurred_at
    ) AS gap_ms
  FROM analytics_events
  WHERE event_type = 'NPC_KILL' AND payload->>'boss' = '1'
)
SELECT
  character_id,
  npc,
  COUNT(*) + 1 AS kills,
  ROUND(AVG(gap_ms) / 1000.0, 1) AS avg_gap_s
FROM kills
WHERE gap_ms IS NOT NULL
GROUP BY 1, 2
ORDER BY kills DESC
LIMIT 50
`.trim();

export const POSITION_HOTSPOTS = `
SELECT
  payload->>'x' AS x,
  payload->>'z' AS z,
  payload->>'plane' AS plane,
  COUNT(*) AS samples
FROM analytics_events
WHERE event_type = 'POSITION_SAMPLE'
GROUP BY 1, 2, 3
ORDER BY samples DESC
LIMIT 40
`.trim();

export const SKILL_ACTIONS = `
SELECT
  COALESCE(payload->>'source', 'unknown') AS source,
  COUNT(*) AS actions,
  SUM(COALESCE((payload->>'xp')::bigint, 0)) AS xp
FROM analytics_events
WHERE event_type = 'SKILL_ACTION'
GROUP BY 1
ORDER BY actions DESC
LIMIT 100
`.trim();

export const CHAT_VOLUME = `
SELECT event_type, COUNT(*) AS messages
FROM analytics_events
WHERE event_type IN ('CHAT_PUBLIC', 'CHAT_PRIVATE')
GROUP BY 1
ORDER BY messages DESC
`.trim();

export const RECENT_NINETY_NINES = `
SELECT occurred_at, character_id, COALESCE(stat, payload->>'stat', 'unknown') AS stat
FROM analytics_events
WHERE event_type = 'LEVEL_99'
ORDER BY occurred_at DESC
LIMIT 50
`.trim();
