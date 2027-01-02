import type { ReactNode } from "react";
import {
  Area,
  AreaChart,
  CartesianGrid,
  Cell,
  Pie,
  PieChart,
  ResponsiveContainer,
  Tooltip,
  XAxis,
  YAxis,
} from "recharts";
import type { QueryResultPayload } from "../bridgeClient";

export const CHART_COLORS = [
  "#669df1",
  "#82b536",
  "#fbc828",
  "#af59e1",
  "#f87168",
  "#22a06b",
  "#e06c00",
  "#8fb8f6",
  "#c97cf4",
  "#7ee2b8",
];

export type ChartPoint = {
  key: string;
  label: string;
  value: number;
};

const TOOLTIP_STYLE = {
  background: "#2b2c2f",
  border: "1px solid rgba(227, 228, 242, 0.16)",
  borderRadius: 6,
  color: "#f4f5f7",
  fontSize: 12,
};

const TOOLTIP_TEXT = { color: "#f4f5f7" };

export function formatNumber(value: unknown): string {
  const n = Number(value ?? 0);
  if (!Number.isFinite(n)) {
    return String(value ?? "");
  }
  return new Intl.NumberFormat("en-GB").format(Math.round(n));
}

export function compactNumber(value: number): string {
  const abs = Math.abs(value);
  if (abs >= 1_000_000) {
    return `${(value / 1_000_000).toFixed(1)}m`;
  }
  if (abs >= 10_000) {
    return `${(value / 1_000).toFixed(1)}k`;
  }
  if (!Number.isInteger(value)) {
    return value.toFixed(1);
  }
  return formatNumber(value);
}

export function shortName(value: unknown): string {
  return String(value ?? "")
    .replace(/^stat\./, "")
    .replace(/^npc\./, "")
    .replace(/^obj\./, "");
}

export function pointsFromRows(
  result: QueryResultPayload | null,
  labelKey: string,
  valueKey: string,
): ChartPoint[] {
  return (result?.rows ?? [])
    .map((row) => ({
      key: String(row[labelKey] ?? "unknown"),
      label: shortName(row[labelKey] ?? "unknown"),
      value: Number(row[valueKey] ?? 0),
    }))
    .filter((point) => Number.isFinite(point.value) && point.value > 0);
}

export function topPoints(points: ChartPoint[], limit = 8): ChartPoint[] {
  if (points.length <= limit) {
    return points;
  }
  const head = points.slice(0, limit);
  const rest = points.slice(limit).reduce((sum, point) => sum + point.value, 0);
  if (rest <= 0) {
    return head;
  }
  return [...head, { key: "__other__", label: "other", value: rest }];
}

function percent(value: number, total: number): string {
  if (total <= 0) {
    return "0%";
  }
  return `${Math.round((value / total) * 100)}%`;
}

export function ChartCard({
  title,
  description,
  actions,
  children,
}: {
  title: string;
  description?: string;
  actions?: ReactNode;
  children: ReactNode;
}) {
  return (
    <section className="panel">
      <header className="panel-header">
        <div className="min-w-0">
          <div className="panel-title">{title}</div>
          {description ? <p className="text-xs text-muted-foreground">{description}</p> : null}
        </div>
        {actions ? <div className="ml-auto">{actions}</div> : null}
      </header>
      <div className="panel-body">{children}</div>
    </section>
  );
}

export function ChartToggle({
  value,
  onChange,
}: {
  value: "pie" | "plot";
  onChange: (value: "pie" | "plot") => void;
}) {
  return (
    <div className="chart-toggle" role="group" aria-label="Chart type">
      <button type="button" aria-pressed={value === "pie"} onClick={() => onChange("pie")}>
        Pie
      </button>
      <button type="button" aria-pressed={value === "plot"} onClick={() => onChange("plot")}>
        Plot
      </button>
    </div>
  );
}

export function DonutChart({
  points,
  onSelect,
}: {
  points: ChartPoint[];
  onSelect?: (key: string) => void;
}) {
  const slices = topPoints(points);
  const total = slices.reduce((sum, point) => sum + point.value, 0);
  if (slices.length === 0) {
    return <p className="py-10 text-center text-sm text-muted-foreground">No data yet.</p>;
  }
  return (
    <div className="grid items-center gap-3 md:grid-cols-[220px_minmax(0,1fr)]">
      <div className="h-56">
        <ResponsiveContainer width="100%" height="100%">
          <PieChart>
            <Pie
              data={slices}
              dataKey="value"
              nameKey="label"
              innerRadius={58}
              outerRadius={86}
              paddingAngle={2}
              stroke="#1f1f21"
              onClick={(_, index) => {
                const key = slices[index]?.key;
                if (key && key !== "__other__") {
                  onSelect?.(key);
                }
              }}
            >
              {slices.map((point, index) => (
                <Cell
                  key={point.key}
                  fill={CHART_COLORS[index % CHART_COLORS.length]}
                  className={onSelect && point.key !== "__other__" ? "cursor-pointer" : undefined}
                />
              ))}
            </Pie>
            <Tooltip
              contentStyle={TOOLTIP_STYLE}
              itemStyle={TOOLTIP_TEXT}
              labelStyle={TOOLTIP_TEXT}
              formatter={(value) => formatNumber(Number(value))}
            />
          </PieChart>
        </ResponsiveContainer>
      </div>
      <ul className="grid gap-1">
        {slices.map((point, index) => (
          <li key={point.key}>
            <button
              type="button"
              className="flex w-full items-center gap-2 rounded px-2 py-1 text-left text-xs hover:bg-secondary disabled:cursor-default"
              disabled={!onSelect || point.key === "__other__"}
              onClick={() => onSelect?.(point.key)}
            >
              <span
                className="h-2.5 w-2.5 shrink-0 rounded-sm"
                style={{ background: CHART_COLORS[index % CHART_COLORS.length] }}
              />
              <span className="min-w-0 flex-1 truncate font-mono" title={point.key}>
                {point.label}
              </span>
              <span className="font-mono text-muted-foreground">{percent(point.value, total)}</span>
              <span className="w-16 text-right font-mono">{compactNumber(point.value)}</span>
            </button>
          </li>
        ))}
      </ul>
    </div>
  );
}

export function PlotChart({ points, name = "XP" }: { points: ChartPoint[]; name?: string }) {
  if (points.length === 0) {
    return <p className="py-10 text-center text-sm text-muted-foreground">No data yet.</p>;
  }
  return (
    <div className="h-64">
      <ResponsiveContainer width="100%" height="100%">
        <AreaChart data={points} margin={{ top: 8, right: 8, left: 0, bottom: 0 }}>
          <defs>
            <linearGradient id="xpFill" x1="0" y1="0" x2="0" y2="1">
              <stop offset="0%" stopColor="#669df1" stopOpacity={0.45} />
              <stop offset="100%" stopColor="#669df1" stopOpacity={0.02} />
            </linearGradient>
          </defs>
          <CartesianGrid stroke="rgba(227,228,242,0.08)" vertical={false} />
          <XAxis dataKey="label" tick={{ fill: "#96999e", fontSize: 11 }} interval="preserveStartEnd" />
          <YAxis
            tick={{ fill: "#96999e", fontSize: 11 }}
            tickFormatter={compactNumber}
            width={48}
            allowDecimals={false}
          />
          <Tooltip
            contentStyle={TOOLTIP_STYLE}
            itemStyle={TOOLTIP_TEXT}
            labelStyle={TOOLTIP_TEXT}
            formatter={(value) => [formatNumber(Number(value)), name]}
          />
          <Area type="monotone" dataKey="value" name={name} stroke="#669df1" fill="url(#xpFill)" strokeWidth={2} />
        </AreaChart>
      </ResponsiveContainer>
    </div>
  );
}
