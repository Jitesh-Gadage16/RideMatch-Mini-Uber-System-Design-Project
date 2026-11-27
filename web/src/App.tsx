import { useEffect, useState } from "react";
import { MapContainer, TileLayer } from "react-leaflet";
import { io } from "socket.io-client";
import StatusPanel from "./StatusPanel";

const GATEWAY_URL = import.meta.env.VITE_GATEWAY_URL ?? "http://localhost:4000";

// Simulation area: Midtown Manhattan. Its street grid makes driver movement easy to fake.
const CITY_CENTER: [number, number] = [40.758, -73.9855];

type Status = "connecting" | "connected" | "disconnected";

export default function App() {
  const [status, setStatus] = useState<Status>("connecting");
  const [latencyMs, setLatencyMs] = useState<number | null>(null);

  // Phase 0: prove the browser can hold a WebSocket to the gateway.
  useEffect(() => {
    const socket = io(GATEWAY_URL, { auth: { role: "rider" } });
    let timer: ReturnType<typeof setInterval> | undefined;

    socket.on("connect", () => {
      setStatus("connected");
      timer = setInterval(() => socket.emit("rt:ping", Date.now()), 2000);
    });
    socket.on("rt:pong", (msg: { sentAt: number }) => setLatencyMs(Date.now() - msg.sentAt));
    socket.on("disconnect", () => setStatus("disconnected"));
    socket.on("connect_error", () => setStatus("disconnected"));

    return () => {
      if (timer) clearInterval(timer);
      socket.close();
    };
  }, []);

  return (
    <div className="app">
      <header className="bar">
        <strong>RideMatch</strong>
        <span className={`pill ${status}`}>
          gateway: {status}
          {status === "connected" && latencyMs !== null ? ` · ${latencyMs} ms` : ""}
        </span>
      </header>
      <div className="map-wrap">
        <MapContainer center={CITY_CENTER} zoom={14} className="map">
          <TileLayer
            attribution='&copy; <a href="https://www.openstreetmap.org/copyright">OpenStreetMap</a> contributors'
            url="https://{s}.tile.openstreetmap.org/{z}/{x}/{y}.png"
          />
          {/* Phase 1: driver markers go here */}
        </MapContainer>
        <StatusPanel />
      </div>
    </div>
  );
}
