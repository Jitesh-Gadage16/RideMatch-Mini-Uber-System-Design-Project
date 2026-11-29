/**
 * Driver simulator (Phase 1).
 *
 * Spawns N fake drivers that drive along Manhattan's street grid and send
 * a GPS ping to the gateway every few seconds, exactly like a real driver app.
 *
 *   DRIVERS=100 INTERVAL_MS=3000 npm run dev
 *
 * Each driver has its OWN WebSocket connection (like a real phone would),
 * and pings are spread across the interval so the load is smooth.
 */
import { io, type Socket } from "socket.io-client";

const GATEWAY_URL = process.env.GATEWAY_URL ?? "http://localhost:4000";
const DRIVERS = Number(process.env.DRIVERS ?? 100);
const INTERVAL_MS = Number(process.env.INTERVAL_MS ?? 3000);

// ---------------------------------------------------------------------------
// The Manhattan grid
// ---------------------------------------------------------------------------
// Manhattan's streets are not aligned with true north: "uptown" points about
// 29 degrees east of north. We model the grid in (street, avenue) coordinates
// and convert to lat/lng at the end.
//
//   s = street index  (+1 = one block uptown,   ~80 m)
//   a = avenue index  (+1 = one avenue west,   ~250 m)
const ORIGIN = { lat: 40.758, lng: -73.9855 }; // Times Square
const GRID_BEARING_DEG = 29;
const STREET_BLOCK_M = 80;
const AVENUE_BLOCK_M = 250;
const S_MIN = -20, S_MAX = 20; // ~40 streets
const A_MIN = -2, A_MAX = 2; // 5 avenues

type Dir = "N" | "S" | "E" | "W"; // N = uptown, W = toward higher avenues
const STEP: Record<Dir, [number, number]> = { N: [1, 0], S: [-1, 0], W: [0, 1], E: [0, -1] };
const REVERSE: Record<Dir, Dir> = { N: "S", S: "N", E: "W", W: "E" };
const HEADING: Record<Dir, number> = {
  N: GRID_BEARING_DEG,
  S: GRID_BEARING_DEG + 180,
  W: GRID_BEARING_DEG + 270,
  E: GRID_BEARING_DEG + 90,
};

const M_PER_DEG_LAT = 111_320;
const rad = (deg: number) => (deg * Math.PI) / 180;

/** Grid position -> lat/lng (rotate the grid by 29 degrees, then metres -> degrees). */
function toLatLng(s: number, a: number): { lat: number; lng: number } {
  const uptownM = s * STREET_BLOCK_M;
  const westM = a * AVENUE_BLOCK_M;
  const b = rad(GRID_BEARING_DEG);
  const w = rad(GRID_BEARING_DEG - 90); // "west along the grid" bearing (299 degrees)
  const northM = uptownM * Math.cos(b) + westM * Math.cos(w);
  const eastM = uptownM * Math.sin(b) + westM * Math.sin(w);
  return {
    lat: ORIGIN.lat + northM / M_PER_DEG_LAT,
    lng: ORIGIN.lng + eastM / (M_PER_DEG_LAT * Math.cos(rad(ORIGIN.lat))),
  };
}

// ---------------------------------------------------------------------------
// One driver
// ---------------------------------------------------------------------------
interface Driver {
  id: string;
  s: number;
  a: number;
  dir: Dir;
  speedMps: number;
  socket: Socket;
  timers: ReturnType<typeof setTimeout>[];
}

const randInt = (min: number, max: number) => min + Math.floor(Math.random() * (max - min + 1));
const inBounds = (s: number, a: number) => s >= S_MIN && s <= S_MAX && a >= A_MIN && a <= A_MAX;

/** At an intersection: usually keep going straight, sometimes turn, never U-turn unless stuck. */
function chooseDir(d: Driver): Dir {
  const s = Math.round(d.s), a = Math.round(d.a);
  const allowed = (Object.keys(STEP) as Dir[]).filter((dir) => {
    const [ds, da] = STEP[dir];
    return inBounds(s + ds, a + da);
  });
  const forward = allowed.filter((dir) => dir !== REVERSE[d.dir]);
  if (forward.includes(d.dir) && Math.random() < 0.7) return d.dir;
  const options = forward.length > 0 ? forward : allowed;
  return options[randInt(0, options.length - 1)];
}

/** Move the driver along the grid for dtSec seconds, turning at intersections. */
function move(d: Driver, dtSec: number): void {
  let remainingM = d.speedMps * dtSec;
  while (remainingM > 0) {
    const [ds, da] = STEP[d.dir];
    const alongStreetAxis = ds !== 0;
    const pos = alongStreetAxis ? d.s : d.a;
    const step = alongStreetAxis ? ds : da;
    const blockM = alongStreetAxis ? STREET_BLOCK_M : AVENUE_BLOCK_M;
    // Next intersection in the direction of travel.
    const target = step > 0 ? Math.floor(pos + 1e-9) + 1 : Math.ceil(pos - 1e-9) - 1;
    const toTargetM = Math.abs(target - pos) * blockM;

    if (remainingM < toTargetM) {
      const delta = (remainingM / blockM) * step;
      if (alongStreetAxis) d.s += delta; else d.a += delta;
      remainingM = 0;
    } else {
      if (alongStreetAxis) d.s = target; else d.a = target;
      remainingM -= toTargetM;
      d.dir = chooseDir(d);
    }
  }
}

// ---------------------------------------------------------------------------
// Run
// ---------------------------------------------------------------------------
const drivers: Driver[] = [];
let pingsSent = 0;
let connected = 0;

function spawn(index: number): Driver {
  const id = `d-${String(index + 1).padStart(3, "0")}`;
  const d: Driver = {
    id,
    s: randInt(S_MIN, S_MAX),
    a: randInt(A_MIN, A_MAX),
    dir: (["N", "S", "E", "W"] as Dir[])[randInt(0, 3)],
    speedMps: 6 + Math.random() * 6, // 6-12 m/s = ~13-27 mph, city traffic
    socket: io(GATEWAY_URL, { auth: { role: "driver", driverId: id }, reconnection: true }),
    timers: [],
  };
  d.dir = chooseDir(d);

  d.socket.on("connect", () => connected++);
  d.socket.on("disconnect", () => connected--);

  const ping = () => {
    move(d, INTERVAL_MS / 1000);
    if (!d.socket.connected) return;
    const { lat, lng } = toLatLng(d.s, d.a);
    d.socket.emit("driver:location", {
      driverId: d.id,
      lat: Number(lat.toFixed(6)),
      lng: Number(lng.toFixed(6)),
      heading: HEADING[d.dir] % 360,
      speedMps: Number(d.speedMps.toFixed(1)),
      ts: Date.now(),
    });
    pingsSent++;
  };

  // Spread drivers across the interval so pings don't all arrive at the same instant.
  const offset = Math.random() * INTERVAL_MS;
  d.timers.push(
    setTimeout(() => {
      ping();
      d.timers.push(setInterval(ping, INTERVAL_MS));
    }, offset),
  );
  return d;
}

console.log(`[sim] starting ${DRIVERS} drivers -> ${GATEWAY_URL}, ping every ${INTERVAL_MS} ms`);
for (let i = 0; i < DRIVERS; i++) {
  // Connect in small batches instead of opening every socket in the same millisecond.
  setTimeout(() => drivers.push(spawn(i)), i * 10);
}

const STATS_EVERY_MS = 10_000;
setInterval(() => {
  const rate = (pingsSent / (STATS_EVERY_MS / 1000)).toFixed(1);
  console.log(`[sim] ${connected}/${DRIVERS} connected · ${pingsSent} pings in last 10s (${rate}/s)`);
  pingsSent = 0;
}, STATS_EVERY_MS);

function shutdown(): void {
  console.log("\n[sim] stopping drivers");
  for (const d of drivers) {
    d.timers.forEach(clearTimeout);
    d.socket.close();
  }
  process.exit(0);
}
process.on("SIGINT", shutdown);
process.on("SIGTERM", shutdown);
