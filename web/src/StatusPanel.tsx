import { useEffect, useState } from "react";

/**
 * System status panel: polls the health endpoints every few seconds
 * and shows a green / red / grey dot per part of the system.
 *
 *   gateway  -> GET http://localhost:4000/health
 *   core     -> GET http://localhost:8080/api/health  (also reports Postgres, Redis, Kafka)
 */
const GATEWAY_URL = import.meta.env.VITE_GATEWAY_URL ?? "http://localhost:4000";
const CORE_URL = import.meta.env.VITE_CORE_URL ?? "http://localhost:8080";
const POLL_MS = 3000;

type State = "up" | "down" | "unknown";
type Row = { name: string; state: State; detail: string };

type GatewayHealth = {
  gateway: string;
  kafka: string;
  connectedClients: number;
  clientsByRole?: Record<string, number>;
  pipeline?: { pingsInPerSec: number; producedPerSec: number; consumedPerSec: number; droppedLast10s: number };
};
type CoreHealth = Record<string, string>; // { postgres: "up (...)", redis: "...", kafka: "..." }
type LocationStats = { index: string; indexedDrivers: number; activeDrivers: number; pingsPerSec: number };

async function fetchJson<T>(url: string): Promise<{ data: T; ms: number }> {
  const controller = new AbortController();
  const timer = setTimeout(() => controller.abort(), 2000);
  const start = performance.now();
  try {
    const res = await fetch(url, { signal: controller.signal });
    if (!res.ok) throw new Error(`HTTP ${res.status}`);
    const data = (await res.json()) as T;
    return { data, ms: Math.round(performance.now() - start) };
  } finally {
    clearTimeout(timer);
  }
}

// "up (all 4 topics present)" -> { state: "up", detail: "all 4 topics present" }
function parseCoreValue(value: string | undefined): { state: State; detail: string } {
  if (!value) return { state: "unknown", detail: "no data" };
  if (value.startsWith("up")) {
    const inside = value.match(/\((.*)\)/)?.[1] ?? "";
    return { state: "up", detail: inside };
  }
  return { state: "down", detail: value.replace(/^DOWN:\s*/, "").slice(0, 40) };
}

async function checkAll(): Promise<Row[]> {
  const [gw, core, loc] = await Promise.allSettled([
    fetchJson<GatewayHealth>(`${GATEWAY_URL}/health`),
    fetchJson<CoreHealth>(`${CORE_URL}/api/health`),
    fetchJson<LocationStats>(`${CORE_URL}/api/drivers/stats`),
  ]);

  const rows: Row[] = [];

  if (gw.status === "fulfilled") {
    const g = gw.value.data;
    rows.push({ name: "Gateway", state: "up", detail: `${gw.value.ms} ms · ${g.connectedClients} clients` });
  } else {
    rows.push({ name: "Gateway", state: "down", detail: "not reachable on :4000" });
  }

  if (core.status === "fulfilled") {
    rows.push({ name: "Core", state: "up", detail: `${core.value.ms} ms` });
    const c = core.value.data;
    rows.push({ name: "Postgres", ...parseCoreValue(c.postgres) });
    rows.push({ name: "Redis", ...parseCoreValue(c.redis) });
    rows.push({ name: "Kafka", ...parseCoreValue(c.kafka) });
  } else {
    rows.push({ name: "Core", state: "down", detail: "not reachable on :8080" });
    for (const name of ["Postgres", "Redis", "Kafka"]) {
      rows.push({ name, state: "unknown", detail: "core is down" });
    }
  }

  if (gw.status === "fulfilled") {
    const drivers = gw.value.data.clientsByRole?.driver ?? 0;
    rows.push({
      name: "Simulator",
      state: drivers > 0 ? "up" : "unknown",
      detail: drivers > 0
        ? `${drivers} drivers · ${gw.value.data.pipeline?.producedPerSec ?? 0} pings/s to Kafka`
        : "not running",
    });
  } else {
    rows.push({ name: "Simulator", state: "unknown", detail: "gateway is down" });
  }

  // Phase 1: proves the whole pipeline (sim -> gateway -> Kafka -> core -> Redis) works.
  if (loc.status === "fulfilled") {
    const s = loc.value.data;
    rows.push({
      name: "Location",
      state: s.indexedDrivers > 0 ? "up" : "unknown",
      detail: `${s.indexedDrivers} in ${s.index} · ${s.pingsPerSec} pings/s`,
    });
  } else {
    rows.push({ name: "Location", state: "unknown", detail: "core is down" });
  }

  return rows;
}

export default function StatusPanel() {
  const [rows, setRows] = useState<Row[]>([]);
  const [checkedAt, setCheckedAt] = useState<Date | null>(null);
  const [open, setOpen] = useState(true);

  useEffect(() => {
    let cancelled = false;
    const run = async () => {
      const result = await checkAll();
      if (!cancelled) {
        setRows(result);
        setCheckedAt(new Date());
      }
    };
    void run();
    const id = setInterval(run, POLL_MS);
    return () => {
      cancelled = true;
      clearInterval(id);
    };
  }, []);

  const allUp = rows.length > 0 && rows.filter((r) => r.name !== "Simulator" && r.name !== "Location").every((r) => r.state === "up");

  return (
    <div className="status-panel">
      <button className="status-head" onClick={() => setOpen((o) => !o)}>
        <span className={`dot ${allUp ? "up" : "down"}`} />
        System status
        <span className="chev">{open ? "▾" : "▸"}</span>
      </button>
      {open && (
        <>
          <ul>
            {rows.map((r) => (
              <li key={r.name}>
                <span className={`dot ${r.state}`} />
                <span className="name">{r.name}</span>
                <span className="detail">{r.detail}</span>
              </li>
            ))}
          </ul>
          <div className="checked">
            {checkedAt ? `checked ${checkedAt.toLocaleTimeString()} · every ${POLL_MS / 1000}s` : "checking..."}
          </div>
        </>
      )}
    </div>
  );
}
