import { useCallback, useEffect, useMemo, useRef, useState } from "react";
import type { BridgeDb } from "../bridge/BridgeDb";
import type { QueryResultPayload } from "../bridgeClient";
import {
  AVG_SKILL_LEVELS,
  AVG_STATS,
  BOSS_INTERVALS,
  BOSS_KC,
  BOSS_KILLS,
  CHAT_VOLUME,
  CLUE_COMPLETIONS,
  CLUES_BY_DAY,
  COIN_FLOW,
  COIN_OVER_TIME,
  COIN_SOURCES,
  COLLECTION_UNLOCKS,
  DEATH_FEES,
  DEATH_LOSSES,
  DROP_RATES,
  EVENT_TYPE_COUNTS,
  GEAR_DISTRIBUTION,
  HIGHEST_VALUES,
  IRONMAN_TRADES,
  LEAST_ITEMS,
  LOOT_RECEIVED,
  LOT_EVENTS,
  LOT_LOOKUP,
  LOT_SEARCH_ITEM,
  MINIGAMES,
  MOST_DROPPED,
  MOST_NPC_KILLS,
  MOST_TRADED,
  NINETY_NINES,
  ONLINE_OVER_TIME,
  OVERVIEW,
  PET_COUNTS,
  PLAYTIME_AVERAGES,
  PLAYER_LOGS,
  POSITION_HOTSPOTS,
  PVP_DEATHS,
  QUEST_COMPLETIONS,
  QUEST_DURATIONS,
  RECENT_EVENTS,
  RECENT_NINETY_NINES,
  SHOP_BUYS,
  SHOP_SELLS,
  SKILL_ACTIONS,
  SLAYER_TOTALS,
  STAFF_COMMANDS,
  TELEPORTS,
  TOP_ITEMS,
  UNKNOWN_XP_SOURCES,
  WEALTH,
  WEALTH_BY_MODE,
  XP_OVER_TIME,
  XP_OVER_TIME_FOR_STAT,
  XP_SOURCE_STATS,
  XP_SOURCES_FOR_STAT,
  XP_TOTALS,
  ZONE_DEATHS,
  ZONE_KILLS,
} from "./analyticsQueries";
import {
  ChartCard,
  ChartToggle,
  DonutChart,
  PlotChart,
  compactNumber,
  formatNumber,
  pointsFromRows,
  shortName,
} from "./AnalyticsCharts";
import { ResultTable } from "./ResultTable";
import { Button } from "@/components/ui/button";
import { Input } from "@/components/ui/input";
import { Label } from "@/components/ui/label";

type AnalyticsSection =
  | "overview"
  | "combat"
  | "skills"
  | "economy"
  | "players"
  | "lots"
  | "logs"
  | "events";

const SECTIONS: { id: AnalyticsSection; label: string }[] = [
  { id: "overview", label: "Overview" },
  { id: "combat", label: "Combat" },
  { id: "skills", label: "Skills" },
  { id: "economy", label: "Economy" },
  { id: "players", label: "Players" },
  { id: "lots", label: "Item lots" },
  { id: "logs", label: "Player logs" },
  { id: "events", label: "Events" },
];

function formatDuration(ms: unknown): string {
  const n = Number(ms ?? 0);
  if (!Number.isFinite(n) || n <= 0) {
    return "0s";
  }
  const totalSeconds = Math.round(n / 1000);
  const hours = Math.floor(totalSeconds / 3600);
  const minutes = Math.floor((totalSeconds % 3600) / 60);
  const seconds = totalSeconds % 60;
  if (hours > 0) {
    return `${hours}h ${minutes}m`;
  }
  if (minutes > 0) {
    return `${minutes}m ${seconds}s`;
  }
  return `${seconds}s`;
}

function seriesPoints(
  result: QueryResultPayload | null,
  labelKey: string,
  valueKey: string,
) {
  return (result?.rows ?? [])
    .map((row) => ({
      key: String(row[labelKey] ?? "unknown"),
      label: String(row[labelKey] ?? "unknown"),
      value: Number(row[valueKey] ?? 0),
    }))
    .filter((point) => Number.isFinite(point.value));
}

function shareOf(part: number, whole: number): string {
  if (whole <= 0) {
    return "0%";
  }
  return `${Math.round((part / whole) * 100)}%`;
}

export function AnalyticsTab({ db }: { db: BridgeDb }) {
  const [section, setSection] = useState<AnalyticsSection>("overview");
  const [overview, setOverview] = useState<QueryResultPayload | null>(null);
  const [eventTypes, setEventTypes] = useState<QueryResultPayload | null>(null);
  const [clues, setClues] = useState<QueryResultPayload | null>(null);
  const [quests, setQuests] = useState<QueryResultPayload | null>(null);
  const [zoneKills, setZoneKills] = useState<QueryResultPayload | null>(null);
  const [zoneDeaths, setZoneDeaths] = useState<QueryResultPayload | null>(null);
  const [npcKills, setNpcKills] = useState<QueryResultPayload | null>(null);
  const [bosses, setBosses] = useState<QueryResultPayload | null>(null);
  const [slayerTotals, setSlayerTotals] = useState<QueryResultPayload | null>(null);
  const [topItems, setTopItems] = useState<QueryResultPayload | null>(null);
  const [leastItems, setLeastItems] = useState<QueryResultPayload | null>(null);
  const [traded, setTraded] = useState<QueryResultPayload | null>(null);
  const [dropped, setDropped] = useState<QueryResultPayload | null>(null);
  const [values, setValues] = useState<QueryResultPayload | null>(null);
  const [pets, setPets] = useState<QueryResultPayload | null>(null);
  const [averages, setAverages] = useState<QueryResultPayload | null>(null);
  const [skillAverages, setSkillAverages] = useState<QueryResultPayload | null>(null);
  const [playtime, setPlaytime] = useState<QueryResultPayload | null>(null);
  const [xpTotals, setXpTotals] = useState<QueryResultPayload | null>(null);
  const [questTimes, setQuestTimes] = useState<QueryResultPayload | null>(null);
  const [gear, setGear] = useState<QueryResultPayload | null>(null);
  const [xpSourceStats, setXpSourceStats] = useState<QueryResultPayload | null>(null);
  const [unknownXp, setUnknownXp] = useState<QueryResultPayload | null>(null);
  const [nineties, setNineties] = useState<QueryResultPayload | null>(null);
  const [xpSeries, setXpSeries] = useState<QueryResultPayload | null>(null);
  const [recent, setRecent] = useState<QueryResultPayload | null>(null);
  const [shopBuys, setShopBuys] = useState<QueryResultPayload | null>(null);
  const [shopSells, setShopSells] = useState<QueryResultPayload | null>(null);
  const [loot, setLoot] = useState<QueryResultPayload | null>(null);
  const [dropRates, setDropRates] = useState<QueryResultPayload | null>(null);
  const [coinFlow, setCoinFlow] = useState<QueryResultPayload | null>(null);
  const [coinSources, setCoinSources] = useState<QueryResultPayload | null>(null);
  const [coinSeries, setCoinSeries] = useState<QueryResultPayload | null>(null);
  const [teleports, setTeleports] = useState<QueryResultPayload | null>(null);
  const [clueCompletions, setClueCompletions] = useState<QueryResultPayload | null>(null);
  const [staffCommands, setStaffCommands] = useState<QueryResultPayload | null>(null);
  const [onlineSeries, setOnlineSeries] = useState<QueryResultPayload | null>(null);
  const [pvpDeaths, setPvpDeaths] = useState<QueryResultPayload | null>(null);
  const [wealth, setWealth] = useState<QueryResultPayload | null>(null);
  const [wealthByMode, setWealthByMode] = useState<QueryResultPayload | null>(null);
  const [collection, setCollection] = useState<QueryResultPayload | null>(null);
  const [minigames, setMinigames] = useState<QueryResultPayload | null>(null);
  const [deathFees, setDeathFees] = useState<QueryResultPayload | null>(null);
  const [deathLosses, setDeathLosses] = useState<QueryResultPayload | null>(null);
  const [ironmanTrades, setIronmanTrades] = useState<QueryResultPayload | null>(null);
  const [bossKc, setBossKc] = useState<QueryResultPayload | null>(null);
  const [bossIntervals, setBossIntervals] = useState<QueryResultPayload | null>(null);
  const [hotspots, setHotspots] = useState<QueryResultPayload | null>(null);
  const [skillActions, setSkillActions] = useState<QueryResultPayload | null>(null);
  const [chatVolume, setChatVolume] = useState<QueryResultPayload | null>(null);
  const [recentNineties, setRecentNineties] = useState<QueryResultPayload | null>(null);
  const [selectedStat, setSelectedStat] = useState<string>("");
  const [statSources, setStatSources] = useState<QueryResultPayload | null>(null);
  const [statSeries, setStatSeries] = useState<QueryResultPayload | null>(null);
  const [chartMode, setChartMode] = useState<"pie" | "plot">("pie");
  const [sourceFilter, setSourceFilter] = useState("");
  const [lotId, setLotId] = useState("");
  const [itemId, setItemId] = useState("995");
  const [lot, setLot] = useState<QueryResultPayload | null>(null);
  const [lotEvents, setLotEvents] = useState<QueryResultPayload | null>(null);
  const [lotSearch, setLotSearch] = useState<QueryResultPayload | null>(null);
  const [characterId, setCharacterId] = useState("");
  const [playerLogs, setPlayerLogs] = useState<QueryResultPayload | null>(null);
  const [err, setErr] = useState<string | null>(null);
  const [busy, setBusy] = useState(false);
  const selectedStatRef = useRef("");
  selectedStatRef.current = selectedStat;

  const loadSources = useCallback(
    async (stat: string) => {
      if (!stat) {
        setStatSources(null);
        setStatSeries(null);
        return;
      }
      const [sources, series] = await Promise.all([
        db.query(XP_SOURCES_FOR_STAT, [stat]),
        db.query(XP_OVER_TIME_FOR_STAT, [stat]),
      ]);
      setStatSources(sources);
      setStatSeries(series);
    },
    [db],
  );

  const load = useCallback(async () => {
    setErr(null);
    setBusy(true);
    try {
      const rows = await Promise.all([
        db.query(OVERVIEW),
        db.query(EVENT_TYPE_COUNTS),
        db.query(CLUES_BY_DAY),
        db.query(QUEST_COMPLETIONS),
        db.query(ZONE_KILLS),
        db.query(ZONE_DEATHS),
        db.query(MOST_NPC_KILLS),
        db.query(BOSS_KILLS),
        db.query(SLAYER_TOTALS),
        db.query(TOP_ITEMS),
        db.query(LEAST_ITEMS),
        db.query(MOST_TRADED),
        db.query(MOST_DROPPED),
        db.query(HIGHEST_VALUES),
        db.query(PET_COUNTS),
        db.query(AVG_STATS),
        db.query(AVG_SKILL_LEVELS),
        db.query(PLAYTIME_AVERAGES),
        db.query(XP_TOTALS),
        db.query(QUEST_DURATIONS),
        db.query(GEAR_DISTRIBUTION),
        db.query(XP_SOURCE_STATS),
        db.query(UNKNOWN_XP_SOURCES),
        db.query(NINETY_NINES),
        db.query(XP_OVER_TIME),
        db.query(RECENT_EVENTS),
      ]);
      setOverview(rows[0]);
      setEventTypes(rows[1]);
      setClues(rows[2]);
      setQuests(rows[3]);
      setZoneKills(rows[4]);
      setZoneDeaths(rows[5]);
      setNpcKills(rows[6]);
      setBosses(rows[7]);
      setSlayerTotals(rows[8]);
      setTopItems(rows[9]);
      setLeastItems(rows[10]);
      setTraded(rows[11]);
      setDropped(rows[12]);
      setValues(rows[13]);
      setPets(rows[14]);
      setAverages(rows[15]);
      setSkillAverages(rows[16]);
      setPlaytime(rows[17]);
      setXpTotals(rows[18]);
      setQuestTimes(rows[19]);
      setGear(rows[20]);
      setXpSourceStats(rows[21]);
      setUnknownXp(rows[22]);
      setNineties(rows[23]);
      setXpSeries(rows[24]);
      setRecent(rows[25]);
      const extra = await Promise.allSettled([
        db.query(SHOP_BUYS),
        db.query(SHOP_SELLS),
        db.query(LOOT_RECEIVED),
        db.query(DROP_RATES),
        db.query(COIN_FLOW),
        db.query(COIN_SOURCES),
        db.query(COIN_OVER_TIME),
        db.query(TELEPORTS),
        db.query(CLUE_COMPLETIONS),
        db.query(STAFF_COMMANDS),
        db.query(ONLINE_OVER_TIME),
        db.query(PVP_DEATHS),
        db.query(WEALTH),
        db.query(WEALTH_BY_MODE),
        db.query(COLLECTION_UNLOCKS),
        db.query(MINIGAMES),
        db.query(DEATH_FEES),
        db.query(DEATH_LOSSES),
        db.query(IRONMAN_TRADES),
        db.query(BOSS_KC),
        db.query(BOSS_INTERVALS),
        db.query(POSITION_HOTSPOTS),
        db.query(SKILL_ACTIONS),
        db.query(CHAT_VOLUME),
        db.query(RECENT_NINETY_NINES),
      ]);
      const extraRow = (index: number): QueryResultPayload | null => {
        const result = extra[index];
        return result.status === "fulfilled" ? result.value : null;
      };
      const extraError = extra.find((result) => result.status === "rejected");
      if (extraError && extraError.status === "rejected") {
        setErr(extraError.reason instanceof Error ? extraError.reason.message : String(extraError.reason));
      }
      setShopBuys(extraRow(0));
      setShopSells(extraRow(1));
      setLoot(extraRow(2));
      setDropRates(extraRow(3));
      setCoinFlow(extraRow(4));
      setCoinSources(extraRow(5));
      setCoinSeries(extraRow(6));
      setTeleports(extraRow(7));
      setClueCompletions(extraRow(8));
      setStaffCommands(extraRow(9));
      setOnlineSeries(extraRow(10));
      setPvpDeaths(extraRow(11));
      setWealth(extraRow(12));
      setWealthByMode(extraRow(13));
      setCollection(extraRow(14));
      setMinigames(extraRow(15));
      setDeathFees(extraRow(16));
      setDeathLosses(extraRow(17));
      setIronmanTrades(extraRow(18));
      setBossKc(extraRow(19));
      setBossIntervals(extraRow(20));
      setHotspots(extraRow(21));
      setSkillActions(extraRow(22));
      setChatVolume(extraRow(23));
      setRecentNineties(extraRow(24));
      const stats = (rows[21]?.rows ?? []).map((row) => String(row.stat ?? ""));
      const firstStat = stats[0] ?? "";
      const nextStat =
        selectedStatRef.current && stats.includes(selectedStatRef.current) ? selectedStatRef.current : firstStat;
      setSelectedStat(nextStat);
      if (nextStat) {
        await loadSources(nextStat);
      }
    } catch (e) {
      setErr(e instanceof Error ? e.message : String(e));
    } finally {
      setBusy(false);
    }
  }, [db, loadSources]);

  useEffect(() => {
    load().catch((e) => setErr(e instanceof Error ? e.message : String(e)));
  }, [load]);

  const sourcePoints = useMemo(() => {
    const points = pointsFromRows(statSources, "source", "xp");
    const q = sourceFilter.trim().toLowerCase();
    if (!q) {
      return points;
    }
    return points.filter((point) => point.key.toLowerCase().includes(q) || point.label.toLowerCase().includes(q));
  }, [sourceFilter, statSources]);

  const overviewRow = overview?.rows[0] ?? {};
  const averagesRow = averages?.rows[0] ?? {};
  const playtimeRow = playtime?.rows[0] ?? {};
  const selectedSkill = (xpSourceStats?.rows ?? []).find((row) => String(row.stat) === selectedStat);
  const selectedXp = Number(selectedSkill?.xp ?? 0);
  const selectedGains = Number(selectedSkill?.gains ?? 0);
  const allXp = Number(overviewRow.xp ?? 0);
  const topSource = sourcePoints[0];
  const unknownSource = sourcePoints.find((point) => point.key === "unknown");
  const sourceTotal = sourcePoints.reduce((sum, point) => sum + point.value, 0);

  const lookupLot = async () => {
    setErr(null);
    try {
      const id = Number(lotId);
      setLot(await db.query(LOT_LOOKUP, [id]));
      setLotEvents(await db.query(LOT_EVENTS, [id]));
    } catch (e) {
      setErr(e instanceof Error ? e.message : String(e));
    }
  };

  const searchLots = async () => {
    setErr(null);
    try {
      setLotSearch(await db.query(LOT_SEARCH_ITEM, [Number(itemId)]));
    } catch (e) {
      setErr(e instanceof Error ? e.message : String(e));
    }
  };

  const lookupPlayer = async () => {
    setErr(null);
    try {
      setPlayerLogs(await db.query(PLAYER_LOGS, [Number(characterId)]));
    } catch (e) {
      setErr(e instanceof Error ? e.message : String(e));
    }
  };

  const selectStat = async (stat: string) => {
    setSelectedStat(stat);
    setSection("skills");
    setErr(null);
    try {
      await loadSources(stat);
    } catch (e) {
      setErr(e instanceof Error ? e.message : String(e));
    }
  };

  return (
    <div className="space-y-4">
      <div className="flex flex-wrap items-end justify-between gap-3">
        <div>
          <h1 className="text-2xl font-semibold leading-7">Analytics</h1>
          <p className="mt-1 text-sm text-muted-foreground">
            Click a skill to open its training mix. Combat XP is attributed to the NPC being fought.
          </p>
        </div>
        <Button type="button" variant="secondary" disabled={busy} onClick={() => load()}>
          {busy ? "Refreshing…" : "Refresh"}
        </Button>
      </div>

      <div className="flex flex-wrap gap-1">
        {SECTIONS.map((item) => (
          <button
            key={item.id}
            type="button"
            className="side-nav-item w-auto"
            aria-current={section === item.id ? "page" : undefined}
            onClick={() => setSection(item.id)}
          >
            {item.label}
          </button>
        ))}
      </div>

      {err && <p className="text-sm text-destructive">{err}</p>}

      {section === "overview" && (
        <div className="space-y-4">
          <div className="grid gap-3 sm:grid-cols-2 xl:grid-cols-6">
            <div className="kpi">
              <div className="kpi-label">Events</div>
              <div className="kpi-value">{formatNumber(overviewRow.events)}</div>
            </div>
            <div className="kpi">
              <div className="kpi-label">Characters</div>
              <div className="kpi-value">{formatNumber(overviewRow.characters)}</div>
            </div>
            <div className="kpi">
              <div className="kpi-label">XP gained</div>
              <div className="kpi-value">{formatNumber(overviewRow.xp)}</div>
            </div>
            <div className="kpi">
              <div className="kpi-label">NPC kills</div>
              <div className="kpi-value">{formatNumber(overviewRow.npc_kills)}</div>
            </div>
            <div className="kpi">
              <div className="kpi-label">Quests</div>
              <div className="kpi-value">{formatNumber(overviewRow.quests)}</div>
            </div>
            <div className="kpi">
              <div className="kpi-label">Clues opened</div>
              <div className="kpi-value">{formatNumber(overviewRow.clues)}</div>
            </div>
          </div>
          <div className="grid gap-4 xl:grid-cols-2">
            <ChartCard title="XP by skill" description="Click a slice to open that skill.">
              <DonutChart points={pointsFromRows(xpTotals, "stat", "xp")} onSelect={selectStat} />
            </ChartCard>
            <ChartCard title="XP over time" description="Hourly XP gained across every skill.">
              <PlotChart points={pointsFromRows(xpSeries, "bucket", "xp")} />
            </ChartCard>
            <ChartCard title="Players online" description="World metrics samples.">
              <PlotChart points={seriesPoints(onlineSeries, "bucket", "online")} name="Online" />
            </ChartCard>
            <ChartCard title="Net coins" description="Hourly coins created minus coins removed.">
              <PlotChart points={seriesPoints(coinSeries, "bucket", "net")} name="Net coins" />
            </ChartCard>
          </div>
          <div className="grid gap-4 xl:grid-cols-2">
            <ChartCard title="Most NPCs killed">
              <ResultTable result={npcKills} />
            </ChartCard>
            <ChartCard title="Event types">
              <ResultTable result={eventTypes} />
            </ChartCard>
          </div>
        </div>
      )}

      {section === "combat" && (
        <div className="space-y-4">
          <div className="grid gap-4 xl:grid-cols-2">
            <ChartCard title="Most NPCs killed">
              <ResultTable result={npcKills} />
            </ChartCard>
            <ChartCard title="Boss kills">
              <ResultTable result={bosses} />
            </ChartCard>
          </div>
          <div className="grid gap-4 xl:grid-cols-2">
            <ChartCard title="Wilderness, BH, and rev cave kills">
              <ResultTable result={zoneKills} />
            </ChartCard>
            <ChartCard title="Wilderness, BH, and rev cave deaths">
              <ResultTable result={zoneDeaths} />
            </ChartCard>
          </div>
          <div className="grid gap-4 xl:grid-cols-2">
            <ChartCard title="Slayer actions">
              <ResultTable result={slayerTotals} />
            </ChartCard>
            <ChartCard title="Gear and attack styles">
              <ResultTable result={gear} />
            </ChartCard>
          </div>
          <div className="grid gap-4 xl:grid-cols-2">
            <ChartCard title="PvP deaths">
              <ResultTable result={pvpDeaths} />
            </ChartCard>
            <ChartCard title="Minigame and raid completions">
              <ResultTable result={minigames} />
            </ChartCard>
          </div>
          <div className="grid gap-4 xl:grid-cols-2">
            <ChartCard title="Boss kill count by character">
              <ResultTable result={bossKc} />
            </ChartCard>
            <ChartCard title="Time between boss kills">
              <ResultTable result={bossIntervals} />
            </ChartCard>
          </div>
          <ChartCard title="Observed drop rates" description="Drops received divided by NPC kills. Lower rates are rarer.">
            <ResultTable result={dropRates} />
          </ChartCard>
          <ChartCard title="Items lost on death">
            <ResultTable result={deathLosses} />
          </ChartCard>
        </div>
      )}

      {section === "skills" && (
        <div className="space-y-4">
          <div className="grid gap-4 xl:grid-cols-[260px_minmax(0,1fr)]">
            <div className="metric-list">
              {(xpSourceStats?.rows ?? []).map((row) => {
                const stat = String(row.stat ?? "unknown");
                return (
                  <button
                    key={stat}
                    type="button"
                    className="metric-row"
                    aria-current={selectedStat === stat}
                    onClick={() => selectStat(stat)}
                  >
                    <div className="flex items-center justify-between gap-2">
                      <span className="truncate font-medium">{shortName(stat)}</span>
                      <span className="font-mono text-xs text-muted-foreground">{compactNumber(Number(row.xp ?? 0))}</span>
                    </div>
                    <div className="text-xs text-muted-foreground">{formatNumber(row.gains)} gains</div>
                  </button>
                );
              })}
              {(!xpSourceStats || xpSourceStats.rows.length === 0) && (
                <p className="px-2 py-6 text-center text-sm text-muted-foreground">No XP gains yet.</p>
              )}
            </div>
            <div className="space-y-4">
              <div className="grid gap-3 sm:grid-cols-4">
                <div className="kpi">
                  <div className="kpi-label">{selectedStat ? shortName(selectedStat) : "Skill"} XP</div>
                  <div className="kpi-value">{formatNumber(selectedXp)}</div>
                </div>
                <div className="kpi">
                  <div className="kpi-label">Share of all XP</div>
                  <div className="kpi-value">{shareOf(selectedXp, allXp)}</div>
                </div>
                <div className="kpi">
                  <div className="kpi-label">Top method</div>
                  <div className="kpi-value truncate text-lg" title={topSource?.key}>
                    {topSource ? topSource.label : "—"}
                  </div>
                </div>
                <div className="kpi">
                  <div className="kpi-label">Unknown share</div>
                  <div className="kpi-value">{shareOf(unknownSource?.value ?? 0, sourceTotal)}</div>
                </div>
              </div>
              <ChartCard
                title={selectedStat ? `${shortName(selectedStat)} distribution` : "Skill distribution"}
                description={`${formatNumber(selectedGains)} gains. Pie shows how the XP was earned. Plot shows when it was earned.`}
                actions={<ChartToggle value={chartMode} onChange={setChartMode} />}
              >
                <div className="mb-3">
                  <Label htmlFor="sourceFilter">Filter methods</Label>
                  <Input
                    id="sourceFilter"
                    value={sourceFilter}
                    onChange={(e) => setSourceFilter(e.target.value)}
                    placeholder="npc.goblin, bury:obj.bones, hunter:…"
                  />
                </div>
                {chartMode === "pie" ? (
                  <DonutChart points={sourcePoints} />
                ) : (
                  <PlotChart points={pointsFromRows(statSeries, "bucket", "xp")} />
                )}
              </ChartCard>
            </div>
          </div>
          <div className="grid gap-4 xl:grid-cols-2">
            <ChartCard title="Unknown XP" description="Gains with no recorded training method.">
              <ResultTable result={unknownXp} />
            </ChartCard>
            <ChartCard title="99s by skill">
              <ResultTable result={nineties} />
            </ChartCard>
          </div>
          <ChartCard title="Average skill XP">
            <ResultTable result={skillAverages} />
          </ChartCard>
          <ChartCard title="Skill actions">
            <ResultTable result={skillActions} />
          </ChartCard>
          <ChartCard title="Recent 99s">
            <ResultTable result={recentNineties} />
          </ChartCard>
        </div>
      )}

      {section === "economy" && (
        <div className="space-y-4">
          <ChartCard title="Highest item value in game">
            <ResultTable result={values} />
          </ChartCard>
          <div className="grid gap-4 xl:grid-cols-2">
            <ChartCard title="Most items in game">
              <ResultTable result={topItems} />
            </ChartCard>
            <ChartCard title="Least items in game">
              <ResultTable result={leastItems} />
            </ChartCard>
          </div>
          <div className="grid gap-4 xl:grid-cols-2">
            <ChartCard title="Most traded">
              <ResultTable result={traded} />
            </ChartCard>
            <ChartCard title="Most dropped">
              <ResultTable result={dropped} />
            </ChartCard>
          </div>
          <ChartCard title="Pets">
            <ResultTable result={pets} />
          </ChartCard>
          <div className="grid gap-4 xl:grid-cols-2">
            <ChartCard title="Shop buys">
              <ResultTable result={shopBuys} />
            </ChartCard>
            <ChartCard title="Shop sells">
              <ResultTable result={shopSells} />
            </ChartCard>
          </div>
          <ChartCard title="Loot received">
            <ResultTable result={loot} />
          </ChartCard>
          <div className="grid gap-4 xl:grid-cols-2">
            <ChartCard title="Coin flow">
              <ResultTable result={coinFlow} />
            </ChartCard>
            <ChartCard title="Coin sources">
              <ResultTable result={coinSources} />
            </ChartCard>
          </div>
          <div className="grid gap-4 xl:grid-cols-2">
            <ChartCard title="Wealth by character">
              <ResultTable result={wealth} />
            </ChartCard>
            <ChartCard title="Wealth by gamemode">
              <ResultTable result={wealthByMode} />
            </ChartCard>
          </div>
          <div className="grid gap-4 xl:grid-cols-2">
            <ChartCard title="Trades by gamemode">
              <ResultTable result={ironmanTrades} />
            </ChartCard>
            <ChartCard title="Death reclaim fees">
              <ResultTable result={deathFees} />
            </ChartCard>
          </div>
        </div>
      )}

      {section === "players" && (
        <div className="space-y-4">
          <div className="grid gap-3 sm:grid-cols-3">
            <div className="kpi">
              <div className="kpi-label">Average total XP</div>
              <div className="kpi-value">{formatNumber(averagesRow.avg_total_xp)}</div>
            </div>
            <div className="kpi">
              <div className="kpi-label">Average combat</div>
              <div className="kpi-value">{formatNumber(averagesRow.avg_combat)}</div>
            </div>
            <div className="kpi">
              <div className="kpi-label">Average 99s</div>
              <div className="kpi-value">{formatNumber(averagesRow.avg_99s)}</div>
            </div>
          </div>
          <div className="grid gap-3 sm:grid-cols-3">
            <div className="kpi">
              <div className="kpi-label">Average playtime</div>
              <div className="kpi-value">{formatDuration(playtimeRow.avg_playtime_ms)}</div>
            </div>
            <div className="kpi">
              <div className="kpi-label">Average session</div>
              <div className="kpi-value">{formatDuration(playtimeRow.avg_session_ms)}</div>
            </div>
            <div className="kpi">
              <div className="kpi-label">Sessions</div>
              <div className="kpi-value">{formatNumber(playtimeRow.sessions)}</div>
            </div>
          </div>
          <div className="grid gap-4 xl:grid-cols-2">
            <ChartCard title="Quest completions">
              <ResultTable result={quests} />
            </ChartCard>
            <ChartCard title="Clue opens by day and tier">
              <ResultTable result={clues} />
            </ChartCard>
          </div>
          <ChartCard title="Quest completion time" description="Wall clock from first progress to completion.">
            <ResultTable result={questTimes} />
          </ChartCard>
          <div className="grid gap-4 xl:grid-cols-2">
            <ChartCard title="Clue completions">
              <ResultTable result={clueCompletions} />
            </ChartCard>
            <ChartCard title="Collection log unlocks">
              <ResultTable result={collection} />
            </ChartCard>
          </div>
          <ChartCard title="Teleports">
            <ResultTable result={teleports} />
          </ChartCard>
          <div className="grid gap-4 xl:grid-cols-2">
            <ChartCard title="Staff commands">
              <ResultTable result={staffCommands} />
            </ChartCard>
            <ChartCard title="Chat volume">
              <ResultTable result={chatVolume} />
            </ChartCard>
          </div>
          <ChartCard title="Busiest tiles">
            <ResultTable result={hotspots} />
          </ChartCard>
        </div>
      )}

      {section === "lots" && (
        <ChartCard title="Item lot lifecycle" description="Stacks, notes, and bank merges share lots and split FIFO.">
          <div className="flex flex-wrap items-end gap-2">
            <div>
              <Label htmlFor="lotId">Lot id</Label>
              <Input id="lotId" value={lotId} onChange={(e) => setLotId(e.target.value)} />
            </div>
            <Button type="button" onClick={() => lookupLot()}>
              Trace lot
            </Button>
            <div>
              <Label htmlFor="itemId">Item id</Label>
              <Input id="itemId" value={itemId} onChange={(e) => setItemId(e.target.value)} />
            </div>
            <Button type="button" variant="secondary" onClick={() => searchLots()}>
              Find lots
            </Button>
          </div>
          <div className="mt-3 space-y-3">
            <ResultTable result={lot} />
            <ResultTable result={lotEvents} />
            <ResultTable result={lotSearch} />
          </div>
        </ChartCard>
      )}

      {section === "logs" && (
        <ChartCard title="Player logs" description="Logins, logouts, trades, and chat.">
          <div className="flex flex-wrap items-end gap-2">
            <div>
              <Label htmlFor="characterId">Character id</Label>
              <Input id="characterId" value={characterId} onChange={(e) => setCharacterId(e.target.value)} />
            </div>
            <Button type="button" onClick={() => lookupPlayer()}>
              Load logs
            </Button>
          </div>
          <div className="mt-3">
            <ResultTable result={playerLogs} />
          </div>
        </ChartCard>
      )}

      {section === "events" && (
        <ChartCard title="Recent events">
          <ResultTable result={recent} />
        </ChartCard>
      )}
    </div>
  );
}
