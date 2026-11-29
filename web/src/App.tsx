import { useEffect, useRef, useState } from "react";
import { Circle, CircleMarker, MapContainer, TileLayer, Tooltip, useMapEvents } from "react-leaflet";
import { io } from "socket.io-client";
import StatusPanel from "./StatusPanel";

const GATEWAY_URL = import.meta.env.VITE_GATEWAY_URL ?? "http://localhost:4000";
const CORE_URL = import.meta.env.VITE_CORE_URL ?? "http://localhost:8080";

// Simulation area: Midtown Manhattan. Its street grid makes driver movement easy to fake.
const CITY_CENTER: [number, number] = [40.758, -73.9855];
const SEARCH_RADIUS_M = 800;
const SEARCH_LIMIT = 5;
const SEARCH_REFRESH_MS = 3000;

type Status = "connecting" | "connected" | "disconnected";

type DriverPos = { driverId: string; lat: number; lng: number; heading: number; ts: number };
type NearbyDriver = { driverId: string; lat: number; lng: number; distanceM: number };
type NearbyResult = { index: string; tookMs: number; count: number; drivers: NearbyDriver[] };
type Search = { lat: number; lng: number; result: NearbyResult | null; error: string | null };

/** Captures clicks on the map: a click = "a rider is standing here". */
function ClickToSearch({ onPick }: { onPick: (lat: number, lng: number) => void }) {
  useMapEvents({ click: (e) => onPick(e.latlng.lat, e.latlng.lng) });
  return null;
}

async function fetchNearby(lat: number, lng: number): Promise<NearbyResult> {
  const url = `${CORE_URL}/api/drivers/nearby?lat=${lat}&lng=${lng}&radius=${SEARCH_RADIUS_M}&limit=${SEARCH_LIMIT}`;
  const res = await fetch(url);
  if (!res.ok) throw new Error(`HTTP ${res.status}`);
  return (await res.json()) as NearbyResult;
}

export default function App() {
  const [status, setStatus] = useState<Status>("connecting");
  const [latencyMs, setLatencyMs] = useState<number | null>(null);
  const [drivers, setDrivers] = useState<DriverPos[]>([]);
  const [search, setSearch] = useState<Search | null>(null);
  const searchPoint = useRef<{ lat: number; lng: number } | null>(null);

  // Live connection to the gateway: latency pings + driver snapshots.
  useEffect(() => {
    const socket = io(GATEWAY_URL, { auth: { role: "rider" } });
    let timer: ReturnType<typeof setInterval> | undefined;

    socket.on("connect", () => {
      setStatus("connected");
      socket.emit("map:join"); // ask the gateway for "drivers:snapshot" every second
      timer = setInterval(() => socket.emit("rt:ping", Date.now()), 2000);
    });
    socket.on("rt:pong", (msg: { sentAt: number }) => setLatencyMs(Date.now() - msg.sentAt));
    socket.on("drivers:snapshot", (list: DriverPos[]) => setDrivers(list));
    socket.on("disconnect", () => setStatus("disconnected"));
    socket.on("connect_error", () => setStatus("disconnected"));

    return () => {
      if (timer) clearInterval(timer);
      socket.close();
    };
  }, []);

  // Run the nearby search for the picked point, and keep refreshing it so you can
  // watch the nearest drivers change as they move.
  const runSearch = async () => {
    const p = searchPoint.current;
    if (!p) return;
    try {
      const result = await fetchNearby(p.lat, p.lng);
      if (searchPoint.current === p) setSearch({ ...p, result, error: null });
    } catch (e) {
      if (searchPoint.current === p) setSearch({ ...p, result: null, error: (e as Error).message });
    }
  };

  useEffect(() => {
    if (!search) return;
    const id = setInterval(runSearch, SEARCH_REFRESH_MS);
    return () => clearInterval(id);
    // eslint-disable-next-line react-hooks/exhaustive-deps
  }, [search?.lat, search?.lng]);

  const pick = (lat: number, lng: number) => {
    searchPoint.current = { lat, lng };
    setSearch({ lat, lng, result: null, error: null });
    void runSearch();
  };

  const clearSearch = () => {
    searchPoint.current = null;
    setSearch(null);
  };

  // driverId -> rank (1 = nearest) for highlighting.
  const rank = new Map<string, number>();
  search?.result?.drivers.forEach((d, i) => rank.set(d.driverId, i + 1));

  return (
    <div className="app">
      <header className="bar">
        <strong>RideMatch</strong>
        <span className="hint">Click the map to find the nearest drivers</span>
        <span className={`pill ${status}`}>
          gateway: {status}
          {status === "connected" && latencyMs !== null ? ` · ${latencyMs} ms` : ""}
        </span>
      </header>
      <div className="map-wrap">
        {/* preferCanvas: draws markers on one canvas -> smooth even with 1,000+ drivers */}
        <MapContainer center={CITY_CENTER} zoom={15} className="map" preferCanvas>
          <TileLayer
            attribution='&copy; <a href="https://www.openstreetmap.org/copyright">OpenStreetMap</a> contributors'
            url="https://{s}.tile.openstreetmap.org/{z}/{x}/{y}.png"
          />
          <ClickToSearch onPick={pick} />

          {search && (
            <>
              <Circle
                center={[search.lat, search.lng]}
                radius={SEARCH_RADIUS_M}
                pathOptions={{ color: "#f97316", weight: 1, fillOpacity: 0.06 }}
              />
              <CircleMarker
                center={[search.lat, search.lng]}
                radius={8}
                pathOptions={{ color: "#fff", weight: 2, fillColor: "#dc2626", fillOpacity: 1 }}
              >
                <Tooltip direction="top" offset={[0, -8]}>Rider</Tooltip>
              </CircleMarker>
            </>
          )}

          {drivers.map((d) => {
            const r = rank.get(d.driverId);
            return (
              <CircleMarker
                key={d.driverId}
                center={[d.lat, d.lng]}
                radius={r ? 7 : 4}
                pathOptions={{
                  color: r ? "#c2410c" : "#1d4ed8",
                  weight: 1,
                  fillColor: r ? "#f97316" : "#3b82f6",
                  fillOpacity: 0.9,
                }}
              >
                {r ? (
                  <Tooltip permanent direction="right" offset={[8, 0]} className="rank-tip">
                    #{r}
                  </Tooltip>
                ) : (
                  <Tooltip direction="top">{d.driverId}</Tooltip>
                )}
              </CircleMarker>
            );
          })}
        </MapContainer>

        <StatusPanel />

        {search && (
          <div className="nearby-panel">
            <div className="nearby-head">
              <strong>Nearest drivers</strong>
              <button onClick={clearSearch} aria-label="Clear search">✕</button>
            </div>
            {search.error && <div className="nearby-error">Core not reachable ({search.error})</div>}
            {!search.error && !search.result && <div className="nearby-meta">searching…</div>}
            {search.result && (
              <>
                <div className="nearby-meta">
                  {search.result.count} within {SEARCH_RADIUS_M} m · {search.result.index} · {search.result.tookMs} ms
                </div>
                <ol>
                  {search.result.drivers.map((d) => (
                    <li key={d.driverId}>
                      <span>{d.driverId}</span>
                      <span>{Math.round(d.distanceM)} m</span>
                    </li>
                  ))}
                </ol>
                {search.result.count === 0 && <div className="nearby-meta">No drivers nearby. Is the simulator running?</div>}
              </>
            )}
          </div>
        )}
      </div>
    </div>
  );
}
