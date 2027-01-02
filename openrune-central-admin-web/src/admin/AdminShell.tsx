import { useState } from "react";
import { BarChart3, Globe, Shield, Users } from "lucide-react";
import type { BridgeDb } from "../bridge/BridgeDb";
import { AccountsTab } from "./AccountsTab";
import { AnalyticsTab } from "./AnalyticsTab";
import { RealmsTab } from "./RealmsTab";
import { WorldsTab } from "./WorldsTab";

export type AdminSectionId = "realms" | "worlds" | "accounts" | "analytics";

const nav: { id: AdminSectionId; label: string; icon: typeof Globe }[] = [
  { id: "realms", label: "Realms", icon: Shield },
  { id: "worlds", label: "Worlds", icon: Globe },
  { id: "accounts", label: "Accounts", icon: Users },
  { id: "analytics", label: "Analytics", icon: BarChart3 },
];

export function AdminShell({ db, status }: { db: BridgeDb; status: string }) {
  const [section, setSection] = useState<AdminSectionId>("analytics");
  const current = nav.find((item) => item.id === section);

  return (
    <div className="flex h-full min-h-0 flex-col">
      <header className="top-nav">
        <div className="flex items-center gap-2">
          <div className="grid h-8 w-8 place-items-center rounded-md bg-[#c97cf4] text-xs font-semibold text-[#1f1f21]">
            OR
          </div>
          <div>
            <div className="text-base font-semibold leading-5">OpenRune Central</div>
            <div className="text-xs text-muted-foreground">Administration</div>
          </div>
        </div>
        <div className="text-center text-sm text-muted-foreground">{current?.label}</div>
        <div className="flex items-center justify-end gap-2">
          <span className="lozenge lozenge-success">{status}</span>
        </div>
      </header>
      <div className="flex min-h-0 flex-1">
        <nav className="side-nav">
          <div className="px-2 pb-3">
            <div className="text-xs font-medium uppercase tracking-wide text-muted-foreground">Workspace</div>
          </div>
          <div className="grid gap-1">
            {nav.map((item) => {
              const Icon = item.icon;
              return (
                <button
                  key={item.id}
                  type="button"
                  className="side-nav-item"
                  aria-current={section === item.id ? "page" : undefined}
                  onClick={() => setSection(item.id)}
                >
                  <Icon className="h-4 w-4" />
                  {item.label}
                </button>
              );
            })}
          </div>
        </nav>
        <main className="min-h-0 min-w-0 flex-1 overflow-y-auto">
          <div className="p-5 md:p-6">
            {section === "realms" && <RealmsTab db={db} />}
            {section === "worlds" && <WorldsTab db={db} />}
            {section === "accounts" && <AccountsTab db={db} />}
            {section === "analytics" && <AnalyticsTab db={db} />}
          </div>
        </main>
      </div>
    </div>
  );
}
