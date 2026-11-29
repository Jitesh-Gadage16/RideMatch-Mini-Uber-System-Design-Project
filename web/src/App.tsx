import { useEffect, useRef, useState } from "react";
import { Circle, CircleMarker, MapContainer, Rectangle, TileLayer, Tooltip, useMapEvents } from "react-leaflet";
import { io } from "socket.io-client";
import StatusPanel from "./StatusPanel";
import IndexPanel from "./IndexPanel";

const GATEWAY_URL = import.meta.env.VITE_GATEWAY_URL ?? "http://localhost:4000";
const CORE_URL = import.meta.env.VITE_CORE_URL ?? "http://localhost:8080";

// Simulation area: Midtown Manhattan. Its street grid makes driver movement easy to fake.
const CITY_CENTER: [number, number] = [40.758, -73.9855];
const SEARCH_RADIUS_M = 800;
const SEARCH_LIMIT = 5;
const SEARCH_REFRESH_MS = 3000;
const CELLS_REFRESH_MS = 2000;

type Status = "connecting" | "connected" | "disconnected";

type DriverPos = { driverId: string; lat: number; lng: number; heading: number; ts: number };
type NearbyDriver = { driverId: string; lat: number; lng: number; distanceM: number };
type NearbyResult = {
  index: string;
  tookMs: number;
  count: number;
  indexedDrivers: number;
  candidatesChecked: number; // -1 = unknown (Redis does it internally)
  cellsVisited: number;
  drivers: NearbyDriver[];
};
type Cell = { label: string; minLat: number; minLng: number; maxLat: number; maxLng: number; drivers: number };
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
  const [activeIndex, setActiveIndex] = useState<string>("");
  const [showCells, setShowCells] = useState(false);
  const [cells, setCells] = useState<Cell[]>([]);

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

  // When the active index changes, search again so you can compare the answers.
  useEffect(() => {
    if (searchPoint.current) void runSearch();
    // eslint-disable-next-line react-hooks/exhaustive-deps
  }, [activeIndex]);

  // Cell overlay: geohash cells that hold drivers, or every QuadTree leaf.
  useEffect(() => {
    if (!showCells) {
      setCells([]);
      return;
    }
    const load = async () => {
      try {
        const res = await fetch(`${CORE_URL}/api/drivers/cells`);
        if (res.ok) setCells(((await res.json()) as { cells: Cell[] }).cells);
      } catch {
        /* core down: keep the last cells */
      }
    };
    void load();
    const id = setInterval(load, CELLS_REFRESH_MS);
    return () => clearInterval(id);
  }, [showCells, activeIndex]);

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

          {cells.map((c, i) => (
            <Rectangle
              key={`${c.label}-${i}-${c.minLat}-${c.minLng}`}
              bounds={[
                [c.minLat, c.minLng],
                [c.maxLat, c.maxLng],
              ]}
              interactive={false}
              pathOptions={{
                color: "#7c3aed",
                weight: 1,
                opacity: 0.6,
                // darker = more drivers in this cell
                fillOpacity: c.drivers === 0 ? 0 : Math.min(0.06 + c.drivers / 120, 0.35),
              }}
            />
          ))}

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
                {/* key: react-leaflet can't switch a tooltip to "permanent" after it's created,
                    so a different key makes React create a fresh tooltip when the rank changes */}
                {r ? (
                  <Tooltip key="rank" permanent direction="right" offset={[8, 0]} className="rank-tip">
                    #{r}
                  </Tooltip>
                ) : (
                  <Tooltip key="id" direction="top">{d.driverId}</Tooltip>
                )}
              </CircleMarker>
            );
          })}
        </MapContainer>

        <StatusPanel />
        <IndexPanel showCells={showCells} onShowCellsChange={setShowCells} onActiveChange={setActiveIndex} />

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
                <div className="nearby-meta">
                  {search.result.candidatesChecked < 0
                    ? `Redis checked ? of ${search.result.indexedDrivers} drivers`
                    : `checked ${search.result.candidatesChecked} of ${search.result.indexedDrivers} drivers in ${search.result.cellsVisited} cells`}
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
