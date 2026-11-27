/**
 * Driver simulator (Phase 0 smoke test).
 *
 * Phase 0: connect ONE fake driver, measure a WebSocket round trip, exit.
 * Phase 1: spawn 100+ drivers that move along Manhattan's street grid
 *          and emit "driver:location" every 3 seconds.
 */
import { io } from "socket.io-client";

const GATEWAY_URL = process.env.GATEWAY_URL ?? "http://localhost:4000";

const socket = io(GATEWAY_URL, { auth: { role: "driver" }, timeout: 5000 });

socket.on("welcome", (msg: { socketId: string }) => {
  console.log(`[sim] connected as ${msg.socketId}`);
  socket.emit("rt:ping", Date.now());
});

socket.on("rt:pong", (msg: { sentAt: number }) => {
  console.log(`[sim] round trip ${Date.now() - msg.sentAt} ms - gateway OK`);
  socket.close();
  process.exit(0);
});

socket.on("connect_error", (err) => {
  console.error(`[sim] cannot reach gateway at ${GATEWAY_URL}: ${err.message}`);
  process.exit(1);
});
