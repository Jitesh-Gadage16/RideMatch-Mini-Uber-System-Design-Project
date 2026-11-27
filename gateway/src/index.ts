/**
 * RideMatch gateway (Phase 0 skeleton).
 *
 * Job: hold every WebSocket connection (riders + drivers) and bridge them to Kafka.
 * It never contains business logic; the Spring Boot core does the thinking.
 *
 * Phase 0 proves three things:
 *   1. HTTP works          -> GET  http://localhost:4000/health
 *   2. Kafka is reachable  -> producer connects on startup
 *   3. WebSockets work     -> clients get a "welcome" event and "rt:pong" replies
 */
import express from "express";
import { createServer } from "node:http";
import { Server } from "socket.io";
import { Kafka, logLevel } from "kafkajs";

const PORT = Number(process.env.PORT ?? 4000);
const KAFKA_BROKERS = (process.env.KAFKA_BROKERS ?? "localhost:9092").split(",");

const app = express();
const httpServer = createServer(app);
const io = new Server(httpServer, {
  cors: { origin: "*" }, // dev only: lets the Vite app on :5173 connect
});

const kafka = new Kafka({
  clientId: "ridematch-gateway",
  brokers: KAFKA_BROKERS,
  logLevel: logLevel.WARN,
});
const producer = kafka.producer();
let kafkaConnected = false;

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
  });
});

io.on("connection", (socket) => {
  // Clients say who they are in the handshake: io(url, { auth: { role: "rider" } })
  const role = (socket.handshake.auth?.role as string | undefined) ?? "unknown";
  console.log(`[ws] connected ${socket.id} role=${role}`);
  socket.emit("welcome", { socketId: socket.id, role });

  // Round-trip test used by the web app and simulator in Phase 0.
  socket.on("rt:ping", (sentAt: number) => {
    socket.emit("rt:pong", { sentAt, serverTime: Date.now() });
  });

  // Phase 1 adds: socket.on("driver:location", ...) -> producer.send(driver-location)

  socket.on("disconnect", (reason) => {
    console.log(`[ws] disconnected ${socket.id} (${reason})`);
  });
});

async function connectKafka(): Promise<void> {
  try {
    await producer.connect();
    kafkaConnected = true;
    console.log(`[kafka] producer connected to ${KAFKA_BROKERS.join(",")}`);
  } catch (err) {
    console.error("[kafka] connect failed, retrying in 5s:", (err as Error).message);
    setTimeout(connectKafka, 5000);
  }
}

httpServer.listen(PORT, () => {
  console.log(`[gateway] listening on http://localhost:${PORT}`);
  void connectKafka();
});

async function shutdown(): Promise<void> {
  console.log("[gateway] shutting down");
  io.close();
  await producer.disconnect().catch(() => undefined);
  process.exit(0);
}
process.on("SIGINT", shutdown);
process.on("SIGTERM", shutdown);
