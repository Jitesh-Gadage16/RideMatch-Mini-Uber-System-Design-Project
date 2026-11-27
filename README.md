# RideMatch — a mini Uber backend

An event-driven ride-matching system built to understand Uber-style system design by implementing it: geohashing, QuadTrees, Kafka, ETA and surge pricing.

**Stack:** Spring Boot 3 (Java 21) · Node.js + Socket.IO · Kafka (KRaft) · Redis · PostgreSQL · React + Leaflet · Docker Compose

```
Rider web app ─┐                         ┌─ Location ─┐
               ├─ WebSocket ─ Gateway ─ Kafka ─ Matching ─┼─ Redis
Driver sim  ───┘   (Node.js)              ├─ Trip     ─┤
                                          └─ Pricing  ─┴─ PostgreSQL
                                     Core: Spring Boot modular monolith
```

## Quick start

```bash
make up          # Postgres, Redis, Kafka, topics, Kafka UI
make core        # Spring Boot on :8080   (new terminal)
make gateway     # Node gateway on :4000  (new terminal)
make web         # React map on :5173     (new terminal)
make check       # health of everything
```

| URL | What |
| --- | --- |
| http://localhost:5173 | Map UI |
| http://localhost:8080/api/health | Core health (Postgres, Redis, Kafka) |
| http://localhost:4000/health | Gateway health |
| http://localhost:8085 | Kafka UI |

First time? Follow [docs/phase-0-guide.md](docs/phase-0-guide.md). It explains every piece.

## Roadmap

- [x] Phase 0 — Setup
- [ ] Phase 1 — Location pipeline (simulated drivers → Kafka → Redis GEO → live map)
- [ ] Phase 2 — Hand-built geohash and QuadTree indexes + benchmark
- [ ] Phase 3 — Matching with driver locks, trip state machine
- [ ] Phase 4 — ETA and surge pricing
- [ ] Phase 5 — Split into services, retries/DLQ, load test
