import { useCallback, useEffect, useRef, useState } from "react";
import { AdminShell } from "./admin/AdminShell";
import { bridgeUrlFromWindow } from "./bridgeClient";
import { BridgeDb } from "./bridge/BridgeDb";
import { Button } from "@/components/ui/button";
import { Card, CardContent, CardDescription, CardFooter, CardHeader, CardTitle } from "@/components/ui/card";
import { Input } from "@/components/ui/input";
import { Label } from "@/components/ui/label";

type ConnForm = {
  host: string;
  port: string;
  database: string;
  user: string;
  password: string;
  ssl: boolean;
};

const defaultForm = (): ConnForm => ({
  host: "127.0.0.1",
  port: "52787",
  database: "postgres",
  user: "postgres",
  password: "",
  ssl: false,
});

type Step = "credentials" | "admin";

export function App() {
  const [step, setStep] = useState<Step>("credentials");
  const [form, setForm] = useState<ConnForm>(defaultForm);
  const [bridgeWsUrl] = useState(() => bridgeUrlFromWindow());
  const [ws, setWs] = useState<WebSocket | null>(null);
  const [db, setDb] = useState<BridgeDb | null>(null);
  const dbRef = useRef<BridgeDb | null>(null);
  const wsRef = useRef<WebSocket | null>(null);
  const [status, setStatus] = useState<string>("Disconnected");
  const [lastError, setLastError] = useState<string | null>(null);
  const [connectBusy, setConnectBusy] = useState(false);

  useEffect(() => {
    return () => {
      dbRef.current?.dispose();
      dbRef.current = null;
      wsRef.current?.close();
      wsRef.current = null;
    };
  }, []);

  const connectWs = useCallback(() => {
    setLastError(null);
    dbRef.current?.dispose();
    dbRef.current = null;
    setDb(null);
    wsRef.current?.close();
    wsRef.current = null;
    setWs(null);
    setStatus("Connecting…");
    const s = new WebSocket(bridgeWsUrl);
    s.addEventListener("open", () => {
      wsRef.current = s;
      setWs(s);
      const d = new BridgeDb(s);
      dbRef.current = d;
      setDb(d);
      setStep("credentials");
      setStatus("Connected to bridge");
    });
    s.addEventListener("close", () => {
      dbRef.current?.dispose();
      dbRef.current = null;
      wsRef.current = null;
      setDb(null);
      setWs(null);
      setStep("credentials");
      setStatus("Disconnected");
    });
    s.addEventListener("error", () => {
      setLastError(`WebSocket failed (${bridgeWsUrl}). Run npm run dev in openrune-central-admin-web.`);
      setStatus("Error");
    });
  }, [bridgeWsUrl]);

  useEffect(() => {
    connectWs();
  }, [connectWs]);

  const sendDbConnect = useCallback(async () => {
    const d = dbRef.current;
    const sock = wsRef.current;
    if (!d || !sock || sock.readyState !== WebSocket.OPEN) {
      return;
    }
    setLastError(null);
    setConnectBusy(true);
    try {
      await d.connectPg({
        host: form.host.trim(),
        port: Number(form.port) || 52787,
        database: form.database.trim(),
        user: form.user.trim(),
        password: form.password,
        ssl: form.ssl,
      });
      setStep("admin");
      setStatus("Connected");
    } catch (e) {
      setLastError(e instanceof Error ? e.message : String(e));
      setStatus("Connection failed");
    } finally {
      setConnectBusy(false);
    }
  }, [form]);

  if (step === "admin" && db) {
    return (
      <div className="flex h-full flex-col">
        <AdminShell db={db} status={status} />
        {lastError && (
          <div className="border-t border-destructive/40 bg-destructive/10 px-4 py-2 font-mono text-xs text-destructive">
            {lastError}
          </div>
        )}
      </div>
    );
  }

  return (
    <div className="flex h-full flex-col">
      <header className="top-nav">
        <div className="flex items-center gap-2">
          <div className="grid h-8 w-8 place-items-center rounded-md bg-[#c97cf4] text-xs font-semibold text-[#1f1f21]">
            OR
          </div>
          <div>
            <div className="text-base font-semibold leading-5">OpenRune Central</div>
            <div className="text-xs text-muted-foreground">Connect to the database</div>
          </div>
        </div>
        <div />
        <div className="flex items-center justify-end gap-2">
          <span className={`lozenge ${ws ? "lozenge-success" : "lozenge-neutral"}`}>{status}</span>
        </div>
      </header>
      <div className="flex flex-1 items-start justify-center overflow-y-auto p-6 md:p-10">
        <Card className="w-full max-w-xl">
          <CardHeader>
            <CardTitle className="text-lg">Database</CardTitle>
            <CardDescription className="flex items-center gap-2">
              <span>{status}</span>
              {!ws && (
                <Button type="button" variant="outline" size="sm" onClick={connectWs}>
                  Retry bridge
                </Button>
              )}
            </CardDescription>
          </CardHeader>
          <CardContent className="grid gap-4 sm:grid-cols-2">
            <div className="space-y-2">
              <Label htmlFor="db-host">Host</Label>
              <Input id="db-host" value={form.host} onChange={(e) => setForm({ ...form, host: e.target.value })} />
            </div>
            <div className="space-y-2">
              <Label htmlFor="db-port">Port</Label>
              <Input id="db-port" value={form.port} onChange={(e) => setForm({ ...form, port: e.target.value })} />
            </div>
            <div className="space-y-2 sm:col-span-2">
              <Label htmlFor="db-name">Database</Label>
              <Input id="db-name" value={form.database} onChange={(e) => setForm({ ...form, database: e.target.value })} />
              <p className="text-xs text-muted-foreground">
                Local game server uses database postgres. The port is the one in the
                PostgreSQL: postgres@localhost:PORT/postgres log line. Standalone Central uses
                openrune_central.
              </p>
            </div>
            <div className="space-y-2 sm:col-span-2">
              <Label htmlFor="db-user">User</Label>
              <Input id="db-user" value={form.user} onChange={(e) => setForm({ ...form, user: e.target.value })} />
            </div>
            <div className="space-y-2 sm:col-span-2">
              <Label htmlFor="db-pass">Password</Label>
              <Input
                id="db-pass"
                type="password"
                value={form.password}
                onChange={(e) => setForm({ ...form, password: e.target.value })}
              />
            </div>
            <div className="flex items-center gap-2 sm:col-span-2">
              <input
                id="db-ssl"
                type="checkbox"
                className="h-4 w-4 rounded border border-input bg-[hsl(var(--input-bg))]"
                checked={form.ssl}
                onChange={(e) => setForm({ ...form, ssl: e.target.checked })}
              />
              <Label htmlFor="db-ssl" className="cursor-pointer font-normal text-muted-foreground">
                SSL
              </Label>
            </div>
          </CardContent>
          <CardFooter>
            <Button type="button" disabled={connectBusy || !db || !ws} onClick={sendDbConnect}>
              {connectBusy ? "Connecting…" : "Connect"}
            </Button>
          </CardFooter>
        </Card>
      </div>
      {lastError && (
        <div className="border-t border-destructive/40 bg-destructive/10 px-4 py-3">
          <div className="text-sm font-medium text-destructive">Error</div>
          <div className="whitespace-pre-wrap font-mono text-xs text-destructive/90">{lastError}</div>
        </div>
      )}
    </div>
  );
}
