import { useCallback, useEffect, useMemo, useState } from "react";
import type { BridgeDb } from "../bridge/BridgeDb";
import type { QueryResultPayload } from "../bridgeClient";
import { ResultTable } from "./ResultTable";
import { Button } from "@/components/ui/button";
import { Card, CardContent, CardDescription, CardHeader, CardTitle } from "@/components/ui/card";
import { Input } from "@/components/ui/input";
import { Label } from "@/components/ui/label";

type Section =
  | "overview"
  | "worlds"
  | "players"
  | "items"
  | "lineage"
  | "economy"
  | "skills"
  | "activity"
  | "slayer"
  | "clues"
  | "quests"
  | "pvp"
  | "map"
  | "chat"
  | "investigations"
  | "audit"
  | "health";

const SECTIONS: { id: Section; label: string }[] = [
  { id: "overview", label: "Overview" },
  { id: "worlds", label: "Worlds" },
  { id: "players", label: "Players" },
  { id: "items", label: "Items" },
  { id: "lineage", label: "Provenance" },
  { id: "economy", label: "Economy" },
  { id: "skills", label: "Skills" },
  { id: "activity", label: "Bosses / NPCs" },
  { id: "slayer", label: "Slayer" },
  { id: "clues", label: "Clues" },
  { id: "quests", label: "Quests" },
  { id: "pvp", label: "PvP / deaths" },
  { id: "map", label: "Map" },
  { id: "chat", label: "Chat" },
  { id: "investigations", label: "Investigations" },
  { id: "audit", label: "Staff audit" },
  { id: "health", label: "Ingest health" },
];

type HeatCell = { cellX: number; cellZ: number; samples: number };

export function AnalyticsTab({ db }: { db: BridgeDb }) {
  const [section, setSection] = useState<Section>("overview");
  const [worldId, setWorldId] = useState("");
  const [characterId, setCharacterId] = useState("");
  const [itemId, setItemId] = useState("");
  const [lotId, setLotId] = useState("");
  const [hours, setHours] = useState("24");
  const [result, setResult] = useState<QueryResultPayload | null>(null);
  const [error, setError] = useState<string | null>(null);
  const [chatUnlocked, setChatUnlocked] = useState(false);
  const [coverageNote, setCoverageNote] = useState<string | null>(null);
  const [heatCells, setHeatCells] = useState<HeatCell[]>([]);

  const worldFilter = worldId.trim() === "" ? null : Number(worldId);
  const characterFilter = characterId.trim() === "" ? null : Number(characterId);
  const itemFilter = itemId.trim() === "" ? null : Number(itemId);
  const sinceMs = Date.now() - Math.max(1, Number(hours) || 24) * 3_600_000;

  const run = useCallback(
    async (sql: string, params: unknown[] = []) => {
      setError(null);
      try {
        const payload = await db.query(sql, params);
        setResult(payload);
        return payload;
      } catch (e) {
        setError(e instanceof Error ? e.message : String(e));
        setResult(null);
        return null;
      }
    },
    [db],
  );

  const load = useCallback(async () => {
    setCoverageNote(null);
    setHeatCells([]);
    switch (section) {
      case "overview":
        await run(
          `SELECT
             (SELECT COUNT(*) FROM sessions) AS online_players,
             (SELECT COUNT(DISTINCT account_id) FROM analytics.player_sessions WHERE login_at >= $1) AS dau,
             (SELECT COUNT(DISTINCT account_id) FROM analytics.player_sessions WHERE login_at >= $2) AS wau,
             (SELECT COUNT(DISTINCT a.account_id)
                FROM analytics.player_sessions a
               WHERE a.login_at >= $1
                 AND EXISTS (
                   SELECT 1 FROM analytics.player_sessions b
                    WHERE b.account_id = a.account_id AND b.login_at < $1
                 )) AS returning_players,
             (SELECT COUNT(DISTINCT yesterday.account_id)
                FROM analytics.player_sessions yesterday
               WHERE (TIMESTAMP WITH TIME ZONE 'epoch' + (yesterday.login_at / 1000.0) * INTERVAL '1 second')::date
                     = CURRENT_DATE - 1
                 AND EXISTS (
                   SELECT 1 FROM analytics.player_sessions today
                    WHERE today.account_id = yesterday.account_id
                      AND (TIMESTAMP WITH TIME ZONE 'epoch' + (today.login_at / 1000.0) * INTERVAL '1 second')::date
                          = CURRENT_DATE
                 )) AS day1_return,
             (SELECT COALESCE(SUM(xp),0) FROM analytics.xp_gains WHERE occurred_at >= $1) AS xp_period,
             (SELECT COALESCE(SUM(value),0) FROM analytics.daily_rollups WHERE metric = 'item_created' AND day = CURRENT_DATE) AS items_created_today,
             (SELECT COALESCE(SUM(value),0) FROM analytics.daily_rollups WHERE metric = 'item_destroyed' AND day = CURRENT_DATE) AS items_destroyed_today,
             (SELECT COUNT(*) FROM analytics.investigations WHERE status = 'OPEN') AS open_alerts,
             (SELECT COUNT(*) FROM analytics.game_events WHERE processed = FALSE) AS unprocessed_events`,
          [sinceMs, Date.now() - 7 * 86_400_000],
        );
        break;
      case "worlds":
        await run(
          `SELECT w.world_id, w.activity, COALESCE(s.last_contiguous_sequence,0) AS acked_sequence,
                  COALESCE(s.last_received_sequence,0) AS received_sequence, s.pending_gap, s.last_ingest_at
           FROM worlds w
           LEFT JOIN analytics.world_sequences s ON s.world_id = w.world_id
           ORDER BY w.world_id`,
        );
        break;
      case "players":
        if (characterFilter != null) {
          const coverage = await db.query(
            `SELECT COUNT(*) FILTER (WHERE processed = FALSE) AS unprocessed,
                    COUNT(*) AS events,
                    COUNT(*) FILTER (WHERE event_type IN ('SLAYER_TASK','CLUE_OPEN','CLUE_COMPLETE','TELEPORT','INVENTORY_SNAPSHOT')) AS specialised
             FROM analytics.game_events
             WHERE character_id = $1`,
            [characterFilter],
          );
          const row = coverage.rows[0] ?? {};
          const unprocessed = Number(row.unprocessed ?? 0);
          const events = Number(row.events ?? 0);
          if (events === 0) {
            setCoverageNote("No analytics events stored for this character yet.");
          } else if (unprocessed > 0) {
            setCoverageNote(
              `${unprocessed} of ${events} events for this character are still unprocessed, so the timeline can miss derived sessions, deaths, slayer, clues, and snapshots.`,
            );
          } else {
            setCoverageNote(
              "Timeline lists stored game events. Coverage depends on worlds emitting login, XP, item, death, slayer, clue, teleport, and snapshot events.",
            );
          }
          await run(
            `SELECT event_type, occurred_at, world_id, processed, payload
             FROM analytics.game_events
             WHERE character_id = $1 AND occurred_at >= $2
             ORDER BY occurred_at DESC
             LIMIT 200`,
            [characterFilter, sinceMs],
          );
        } else {
          await run(
            `SELECT character_id, account_id, world_id, username, login_at, logout_at, logout_reason
             FROM analytics.player_sessions
             WHERE login_at >= $1
             ORDER BY login_at DESC
             LIMIT 100`,
            [sinceMs],
          );
        }
        break;
      case "items":
        if (itemFilter != null) {
          await run(
            `SELECT lot_id, item_id, quantity, origin_type, origin_world_id, status, container_id, creation_timestamp
             FROM analytics.item_lots
             WHERE item_id = $1
             ORDER BY creation_timestamp DESC
             LIMIT 200`,
            [itemFilter],
          );
        } else {
          await run(
            `SELECT item_id, SUM(quantity) AS supply
             FROM analytics.item_lots
             WHERE status = 'ACTIVE'
             GROUP BY item_id
             ORDER BY supply DESC
             LIMIT 100`,
          );
        }
        break;
      case "lineage":
        if (lotId.trim() !== "") {
          await run(
            `SELECT 'self' AS relation, l.lot_id, l.item_id, l.quantity, l.status, l.container_id,
                    NULL::uuid AS related_lot_id, NULL::bigint AS contributed_quantity,
                    l.origin_type AS relationship_type, l.creation_timestamp AS occurred_at,
                    NULL::text AS movement_type, NULL::text AS source_container_id,
                    NULL::text AS destination_container_id
             FROM analytics.item_lots l
             WHERE l.lot_id = $1::uuid
             UNION ALL
             SELECT 'parent', parent.lot_id, parent.item_id, parent.quantity, parent.status, parent.container_id,
                    p.parent_lot_id, p.contributed_quantity, p.relationship_type, parent.creation_timestamp,
                    NULL, NULL, NULL
             FROM analytics.item_lot_parents p
             JOIN analytics.item_lots parent ON parent.lot_id = p.parent_lot_id
             WHERE p.child_lot_id = $1::uuid
             UNION ALL
             SELECT 'child', child.lot_id, child.item_id, child.quantity, child.status, child.container_id,
                    p.child_lot_id, p.contributed_quantity, p.relationship_type, child.creation_timestamp,
                    NULL, NULL, NULL
             FROM analytics.item_lot_parents p
             JOIN analytics.item_lots child ON child.lot_id = p.child_lot_id
             WHERE p.parent_lot_id = $1::uuid
             UNION ALL
             SELECT 'movement', m.lot_id, m.item_id, m.quantity, NULL, NULL,
                    m.lot_id, m.quantity, m.movement_type, m.occurred_at,
                    m.movement_type, m.source_container_id, m.destination_container_id
             FROM analytics.item_movements m
             WHERE m.lot_id = $1::uuid
             ORDER BY relation, occurred_at NULLS LAST`,
            [lotId.trim()],
          );
        } else if (itemFilter != null) {
          await run(
            `SELECT occurred_at, movement_type, quantity, source_container_id, destination_container_id, character_id, world_id, lot_id
             FROM analytics.item_movements
             WHERE item_id = $1 AND occurred_at >= $2
             ORDER BY occurred_at DESC
             LIMIT 200`,
            [itemFilter, sinceMs],
          );
        } else {
          await run(
            `SELECT container_id, item_id, quantity, last_updated
             FROM analytics.container_balances
             WHERE quantity <> 0
             ORDER BY last_updated DESC
             LIMIT 200`,
          );
        }
        break;
      case "economy":
        await run(
          `SELECT day, world_id, metric, key, value
           FROM analytics.daily_rollups
           WHERE metric IN (
             'item_created','item_destroyed','xp','npc_kills','logins',
             'slayer_task','slayer_complete','clue_open','clue_complete','teleports','player_deaths'
           )
           ORDER BY day DESC, metric, value DESC
           LIMIT 200`,
        );
        break;
      case "skills":
        await run(
          `SELECT stat, SUM(xp) AS xp, COUNT(*) AS gains, COUNT(DISTINCT character_id) AS players
           FROM analytics.xp_gains
           WHERE occurred_at >= $1 ${worldFilter == null ? "" : "AND world_id = $2"}
           GROUP BY stat
           ORDER BY xp DESC`,
          worldFilter == null ? [sinceMs] : [sinceMs, worldFilter],
        );
        break;
      case "activity":
        await run(
          `SELECT npc_id, npc_name, COUNT(*) AS kills, COUNT(DISTINCT character_id) AS players
           FROM analytics.npc_kills
           WHERE occurred_at >= $1 ${worldFilter == null ? "" : "AND world_id = $2"}
           GROUP BY npc_id, npc_name
           ORDER BY kills DESC
           LIMIT 50`,
          worldFilter == null ? [sinceMs] : [sinceMs, worldFilter],
        );
        break;
      case "slayer":
        await run(
          `SELECT COALESCE(task_key, npc_name, 'unknown') AS task, npc_id, master,
                  COUNT(*) AS events, COUNT(*) FILTER (WHERE completed) AS completed,
                  COUNT(DISTINCT character_id) AS players, COALESCE(SUM(amount),0) AS assigned
           FROM analytics.slayer_tasks
           WHERE occurred_at >= $1 ${worldFilter == null ? "" : "AND world_id = $2"}
           GROUP BY COALESCE(task_key, npc_name, 'unknown'), npc_id, master
           ORDER BY events DESC
           LIMIT 100`,
          worldFilter == null ? [sinceMs] : [sinceMs, worldFilter],
        );
        break;
      case "clues":
        await run(
          `SELECT event_type, COALESCE(clue_tier, 'unknown') AS clue_tier,
                  COUNT(*) AS events, COUNT(DISTINCT character_id) AS players
           FROM analytics.clue_events
           WHERE occurred_at >= $1 ${worldFilter == null ? "" : "AND world_id = $2"}
           GROUP BY event_type, COALESCE(clue_tier, 'unknown')
           ORDER BY events DESC
           LIMIT 100`,
          worldFilter == null ? [sinceMs] : [sinceMs, worldFilter],
        );
        break;
      case "quests":
        await run(
          `SELECT event_type, payload->>'questKey' AS quest, COUNT(*) AS events
           FROM analytics.game_events
           WHERE event_type IN ('QUEST_PROGRESS','QUEST_COMPLETE') AND occurred_at >= $1
           GROUP BY event_type, payload->>'questKey'
           ORDER BY events DESC
           LIMIT 100`,
          [sinceMs],
        );
        break;
      case "pvp":
        await run(
          `SELECT occurred_at, character_id, world_id, x, z, plane, pvp
           FROM analytics.player_deaths
           WHERE occurred_at >= $1
           UNION ALL
           SELECT e.occurred_at, e.character_id, e.world_id,
                  (e.payload->>'x')::int, (e.payload->>'z')::int, (e.payload->>'plane')::int,
                  COALESCE((e.payload->>'pvp') IN ('true','1'), FALSE)
           FROM analytics.game_events e
           WHERE e.event_type = 'PLAYER_DEATH' AND e.occurred_at >= $1
             AND NOT EXISTS (
               SELECT 1 FROM analytics.player_deaths d WHERE d.event_id = e.event_id
             )
           ORDER BY occurred_at DESC
           LIMIT 100`,
          [sinceMs],
        );
        break;
      case "map": {
        const payload = await run(
          `SELECT plane, cell_x, cell_z, activity_type, SUM(sample_count) AS samples
           FROM analytics.heatmap_aggregates
           WHERE resolution = 'region' AND bucket_start >= $1 ${worldFilter == null ? "" : "AND world_id = $2"}
           GROUP BY plane, cell_x, cell_z, activity_type
           ORDER BY samples DESC
           LIMIT 200`,
          worldFilter == null ? [sinceMs] : [sinceMs, worldFilter],
        );
        if (payload) {
          const totals = new Map<string, HeatCell>();
          for (const row of payload.rows) {
            const cellX = Number(row.cell_x);
            const cellZ = Number(row.cell_z);
            const samples = Number(row.samples ?? 0);
            if (!Number.isFinite(cellX) || !Number.isFinite(cellZ)) continue;
            const key = `${cellX}:${cellZ}`;
            const existing = totals.get(key);
            if (existing) existing.samples += samples;
            else totals.set(key, { cellX, cellZ, samples });
          }
          setHeatCells([...totals.values()].sort((a, b) => b.samples - a.samples).slice(0, 64));
        }
        break;
      }
      case "chat":
        if (!chatUnlocked) {
          setResult(null);
          return;
        }
        await db.query(
          `INSERT INTO analytics.audit_logs (actor, action, target, detail, occurred_at)
           VALUES ('admin-web', 'CHAT_SEARCH', $1, '{}'::jsonb, $2)`,
          [characterFilter == null ? "all" : String(characterFilter), Date.now()],
        );
        await run(
          `SELECT character_id, channel, recipient_name, content, occurred_at, world_id
           FROM analytics.chat_messages
           WHERE ($1::int IS NULL OR character_id = $1) AND occurred_at >= $2
           ORDER BY occurred_at DESC
           LIMIT 100`,
          [characterFilter, sinceMs],
        );
        break;
      case "investigations":
        await run(
          `SELECT alert_id, detection_type, severity, confidence, status, character_id, world_id, created_at, evidence
           FROM analytics.investigations
           ORDER BY created_at DESC
           LIMIT 100`,
        );
        break;
      case "audit":
        await run(
          `SELECT occurred_at, world_id, character_id, command, args
           FROM analytics.staff_actions
           ORDER BY occurred_at DESC
           LIMIT 100`,
        );
        break;
      case "health":
        await run(
          `SELECT sampled_at, world_id, online_players, spool_pending, spool_bytes, ingest_delay_ms, heap_used_bytes
           FROM analytics.world_metrics
           ORDER BY sampled_at DESC
           LIMIT 100`,
        );
        break;
    }
  }, [section, worldFilter, characterFilter, itemFilter, lotId, sinceMs, chatUnlocked, run, db]);

  useEffect(() => {
    void load();
  }, [load]);

  const exportCsv = () => {
    if (!result) return;
    const header = result.fields.map((f) => f.name).join(",");
    const rows = result.rows.map((row) =>
      result.fields
        .map((f) => {
          const value = row[f.name];
          const text = value == null ? "" : typeof value === "object" ? JSON.stringify(value) : String(value);
          return `"${text.replaceAll('"', '""')}"`;
        })
        .join(","),
    );
    const blob = new Blob([[header, ...rows].join("\n")], { type: "text/csv" });
    const url = URL.createObjectURL(blob);
    const link = document.createElement("a");
    link.href = url;
    link.download = `analytics-${section}.csv`;
    link.click();
    URL.revokeObjectURL(url);
  };

  return (
    <div className="space-y-4">
      <div className="flex flex-wrap gap-2">
        {SECTIONS.map((item) => (
          <Button
            key={item.id}
            type="button"
            size="sm"
            variant={section === item.id ? "secondary" : "ghost"}
            onClick={() => setSection(item.id)}
          >
            {item.label}
          </Button>
        ))}
      </div>
      <div className="grid gap-3 sm:grid-cols-5">
        <div className="space-y-1">
          <Label htmlFor="analytics-world">World</Label>
          <Input id="analytics-world" value={worldId} onChange={(e) => setWorldId(e.target.value)} />
        </div>
        <div className="space-y-1">
          <Label htmlFor="analytics-character">Character ID</Label>
          <Input id="analytics-character" value={characterId} onChange={(e) => setCharacterId(e.target.value)} />
        </div>
        <div className="space-y-1">
          <Label htmlFor="analytics-item">Item ID</Label>
          <Input id="analytics-item" value={itemId} onChange={(e) => setItemId(e.target.value)} />
        </div>
        <div className="space-y-1">
          <Label htmlFor="analytics-lot">Lot ID</Label>
          <Input id="analytics-lot" value={lotId} onChange={(e) => setLotId(e.target.value)} />
        </div>
        <div className="space-y-1">
          <Label htmlFor="analytics-hours">Hours</Label>
          <Input id="analytics-hours" value={hours} onChange={(e) => setHours(e.target.value)} />
        </div>
      </div>
      <div className="flex gap-2">
        <Button type="button" size="sm" variant="secondary" onClick={() => void load()}>
          Refresh
        </Button>
        <Button type="button" size="sm" variant="ghost" onClick={exportCsv} disabled={!result}>
          Export CSV
        </Button>
      </div>
      {section === "chat" && !chatUnlocked && (
        <Card>
          <CardHeader>
            <CardTitle className="text-base">Private and public chat</CardTitle>
            <CardDescription>
              Chat content is restricted. Confirming access writes an audit record.
            </CardDescription>
          </CardHeader>
          <CardContent>
            <Button type="button" onClick={() => setChatUnlocked(true)}>
              Confirm chat access
            </Button>
          </CardContent>
        </Card>
      )}
      {coverageNote && <p className="text-sm text-muted-foreground">{coverageNote}</p>}
      {section === "map" && heatCells.length > 0 && <RegionHeatGrid cells={heatCells} />}
      {error && <p className="text-sm text-destructive">{error}</p>}
      <ResultTable result={result} />
    </div>
  );
}

function RegionHeatGrid({ cells }: { cells: HeatCell[] }) {
  const maxSamples = Math.max(...cells.map((cell) => cell.samples), 1);
  const xs = cells.map((cell) => cell.cellX);
  const zs = cells.map((cell) => cell.cellZ);
  const minX = Math.min(...xs);
  const maxX = Math.max(...xs);
  const minZ = Math.min(...zs);
  const maxZ = Math.max(...zs);
  const width = Math.max(1, maxX - minX + 1);
  const height = Math.max(1, maxZ - minZ + 1);
  const lookup = useMemo(() => {
    const map = new Map<string, number>();
    for (const cell of cells) map.set(`${cell.cellX}:${cell.cellZ}`, cell.samples);
    return map;
  }, [cells]);

  if (width * height > 400) {
    return (
      <p className="text-sm text-muted-foreground">
        Top region cells span too wide an area for a compact grid. Use the table below.
      </p>
    );
  }

  const rows: number[] = [];
  for (let z = maxZ; z >= minZ; z--) rows.push(z);
  const cols: number[] = [];
  for (let x = minX; x <= maxX; x++) cols.push(x);

  return (
    <div className="space-y-2">
      <p className="text-sm text-muted-foreground">
        Region sample grid for the top cells in this window. Darker tiles have more samples.
      </p>
      <div
        className="inline-grid gap-px rounded border border-border bg-border p-px"
        style={{ gridTemplateColumns: `repeat(${width}, minmax(12px, 18px))` }}
      >
        {rows.flatMap((z) =>
          cols.map((x) => {
            const samples = lookup.get(`${x}:${z}`) ?? 0;
            const intensity = samples === 0 ? 0 : 0.2 + 0.8 * (samples / maxSamples);
            return (
              <div
                key={`${x}:${z}`}
                title={`region ${x},${z}: ${samples}`}
                className="h-4 w-4"
                style={{ backgroundColor: samples === 0 ? "transparent" : `rgba(255, 152, 31, ${intensity})` }}
              />
            );
          }),
        )}
      </div>
    </div>
  );
}
