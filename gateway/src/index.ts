/**
 * RideMatch gateway (Phase 1).
 *
 * Job: hold every WebSocket connection (riders + drivers) and bridge them to Kafka.
 * It never contains business logic; the Spring Boot core does the thinking.
 *
 * Phase 1 data flow:
 *
 *   driver phone --"driver:location"--> gateway --produce--> Kafka [driver-location]
 *                                                               |            |
 *                              group "location" (Spring core) --+            |
 *                              group "gateway-map-feed-<id>" (this file) ----+
 *                                        |
 *                     every 1 s: "drivers:snapshot" --> browsers in room "map"
 *
 * Two consumer groups read the SAME topic and each gets EVERY message:
 *   - the core writes positions to Redis (for matching)
 *   - the gateway keeps the latest position per driver (for drawing the map)
 */
import express from "express";
import { createServer } from "node:http";
import { Server } from "socket.io";
import { Kafka, logLevel } from "kafkajs";

const PORT = Number(process.env.PORT ?? 4000);
const KAFKA_BROKERS = (process.env.KAFKA_BROKERS ?? "localhost:9092").split(",");
// Each gateway instance needs ALL pings to draw its own clients' maps,
// so each instance gets its own consumer group (same group = share messages).
const GATEWAY_ID = process.env.GATEWAY_ID ?? "gw-1";

const TOPIC_DRIVER_LOCATION = "driver-location";
const MAP_ROOM = "map";
const SNAPSHOT_EVERY_MS = 1000;
const DRIVER_STALE_MS = 15_000; // not drawn if no ping for 15 s

type LocationPing = {
  driverId: string;
  lat: number;
  lng: number;
  heading: number;
  speedMps: number;
  ts: number;
};

const app = express();
const httpServer = createServer(app);
const io = new Server(httpServer, {
  cors: { origin: "*" }, // dev only: lets the Vite app on :5173 connect
});

const kafka = new Kafka({
  clientId: `ridematch-gateway-${GATEWAY_ID}`,
  brokers: KAFKA_BROKERS,
  logLevel: logLevel.WARN,
});
const producer = kafka.producer();
const mapFeedConsumer = kafka.consumer({ groupId: `gateway-map-feed-${GATEWAY_ID}` });
let kafkaConnected = false;

// Latest known position of every driver, filled from Kafka (not from the sockets directly),
// so the map shows exactly what went through the pipeline.
const latest = new Map<string, LocationPing>();

// Counters for the last 10 s window (shown in /health and the status panel).
const counters = { pingsIn: 0, produced: 0, dropped: 0, consumed: 0 };
let rates = { pingsInPerSec: 0, producedPerSec: 0, consumedPerSec: 0, droppedLast10s: 0 };
setInterval(() => {
  rates = {
    pingsInPerSec: +(counters.pingsIn / 10).toFixed(1),
    producedPerSec: +(counters.produced / 10).toFixed(1),
    consumedPerSec: +(counters.consumed / 10).toFixed(1),
    droppedLast10s: counters.dropped,
  };
  counters.pingsIn = counters.produced = counters.dropped = counters.consumed = 0;
}, 10_000);

// Dev only: let the web app on :5173 call /health from the browser (CORS).
app.use((_req, res, next) => {
  res.setHeader("Access-Control-Allow-Origin", "*");
  next();
});

app.get("/health", (_req, res) => {
  // Count connected sockets by the role they sent in the handshake (rider / driver).
  const clientsByRole: Record<string, number> = {};
  for (const s of io.of("/").sockets.values()) {
    const role = (s.handshake.auth?.role as string | undefined) ?? "unknown";
    clientsByRole[role] = (clientsByRole[role] ?? 0) + 1;
  }
  res.json({
    gateway: "up",
    kafka: kafkaConnected ? "up" : "DOWN",
    connectedClients: io.engine.clientsCount,
    clientsByRole,
    pipeline: { ...rates, driversOnMap: activeDrivers().length },
  });
});

function isValidPing(p: unknown): p is LocationPing {
  const x = p as Partial<LocationPing> | null;
  return (
    !!x &&
    typeof x.driverId === "string" &&
    typeof x.lat === "number" && x.lat >= -90 && x.lat <= 90 &&
    typeof x.lng === "number" && x.lng >= -180 && x.lng <= 180 &&
    typeof x.ts === "number"
  );
}

io.on("connection", (socket) => {
  // Clients say who they are in the handshake: io(url, { auth: { role: "rider" } })
  const role = (socket.handshake.auth?.role as string | undefined) ?? "unknown";
  if (role !== "driver") console.log(`[ws] connected ${socket.id} role=${role}`);
  socket.emit("welcome", { socketId: socket.id, role });

  // Round-trip test used by the web app.
  socket.on("rt:ping", (sentAt: number) => {
    socket.emit("rt:pong", { sentAt, serverTime: Date.now() });
  });

  // Browsers that want live driver positions join the "map" room.
  socket.on("map:join", () => {
    void socket.join(MAP_ROOM);
    socket.emit("drivers:snapshot", activeDrivers());
  });

  // Driver GPS ping -> Kafka. The KEY is the driverId, so every ping from one
  // driver lands in the same partition and stays in order.
  socket.on("driver:location", async (ping: unknown) => {
    counters.pingsIn++;
    if (!isValidPing(ping) || !kafkaConnected) {
      counters.dropped++;
      return;
    }
    try {
      await producer.send({
        topic: TOPIC_DRIVER_LOCATION,
        messages: [{ key: ping.driverId, value: JSON.stringify(ping) }],
      });
      counters.produced++;
    } catch (err) {
      counters.dropped++;
      console.error("[kafka] produce failed:", (err as Error).message);
    }
  });

  socket.on("disconnect", (reason) => {
    if (role !== "driver") console.log(`[ws] disconnected ${socket.id} (${reason})`);
  });
});

function activeDrivers(): LocationPing[] {
  const cutoff = Date.now() - DRIVER_STALE_MS;
  return [...latest.values()].filter((p) => p.ts >= cutoff);
}

// Push one compact snapshot per second instead of forwarding every single ping:
// 100 drivers x 1 msg/3 s would be ~33 tiny messages/s per browser; one batch/s is cheaper.
setInterval(() => {
  const cutoff = Date.now() - 60_000;
  for (const [id, p] of latest) if (p.ts < cutoff) latest.delete(id); // forget long-gone drivers
  if (io.sockets.adapter.rooms.get(MAP_ROOM)?.size) {
    io.to(MAP_ROOM).emit("drivers:snapshot", activeDrivers());
  }
}, SNAPSHOT_EVERY_MS);

async function connectKafka(): Promise<void> {
  try {
    await producer.connect();
    await mapFeedConsumer.connect();
    // fromBeginning: false -> only new pings; old positions are useless for a live map.
    await mapFeedConsumer.subscribe({ topic: TOPIC_DRIVER_LOCATION, fromBeginning: false });
    await mapFeedConsumer.run({
      eachMessage: async ({ message }) => {
        if (!message.value) return;
        const ping = JSON.parse(message.value.toString()) as LocationPing;
        const prev = latest.get(ping.driverId);
        if (!prev || ping.ts >= prev.ts) latest.set(ping.driverId, ping);
        counters.consumed++;
      },
    });
    kafkaConnected = true;
    console.log(`[kafka] producer + map-feed consumer connected to ${KAFKA_BROKERS.join(",")}`);
  } catch (err) {
    kafkaConnected = false;
    console.error("[kafka] connect failed, retrying in 5s:", (err as Error).message);
    setTimeout(connectKafka, 5000);
  }
}

httpServer.listen(PORT, () => {
  console.log(`[gateway] ${GATEWAY_ID} listening on http://localhost:${PORT}`);
  void connectKafka();
});

// Print throughput every 10 s so you can watch the pipeline in this terminal.
setInterval(() => {
  const drivers = [...io.of("/").sockets.values()].filter((s) => s.handshake.auth?.role === "driver").length;
  console.log(
    `[gateway] drivers=${drivers} in=${rates.pingsInPerSec}/s produced=${rates.producedPerSec}/s ` +
      `consumed=${rates.consumedPerSec}/s dropped=${rates.droppedLast10s} onMap=${activeDrivers().length}`,
  );
}, 10_000);

async function shutdown(): Promise<void> {
  console.log("[gateway] shutting down");
  io.close();
  await mapFeedConsumer.disconnect().catch(() => undefined);
  await producer.disconnect().catch(() => undefined);
  process.exit(0);
}
process.on("SIGINT", shutdown);
process.on("SIGTERM", shutdown);
