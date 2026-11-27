# Phase 0 — Setup guide

**Goal:** every piece of the system starts and can talk to the others. There's no business logic yet.
**Done when:** `GET /api/health` reports Postgres, Redis and Kafka all `up`, and the map shows a green "gateway: connected" badge.
**Time:** about 1 hour, most of it waiting for Docker images and Maven downloads the first time.

---

## Step 0 — Check your tools

```bash
docker --version          # Docker Desktop running (whale icon in the menu bar)
java -version             # 21.x
mvn -version              # 3.9+
node -v                   # 20+ (22 recommended)
```

Missing something? `brew install --cask docker`, `brew install openjdk@21 maven node@22`.

---

## Step 1 — Understand the layout (2 min read)

```
ridematch/
├── docker-compose.yml     infra only: Postgres, Redis, Kafka, Kafka UI
├── infra/create-topics.sh creates the 4 Kafka topics
├── Makefile               shortcuts: make up, make core, make gateway ...
├── core/                  Spring Boot modular monolith (the brain)
│   └── com.ridematch.{location, matching, trip, pricing, common}
├── gateway/               Node.js + Socket.IO (holds WebSockets, talks to Kafka)
├── simulator/             Node.js fake drivers
└── web/                   React + Leaflet map
```

**Why infra in Docker but apps on your Mac?** Infra rarely changes, so a container is perfect. The apps change every few minutes, and running them directly gives you hot reload and a real debugger. In Phase 5 the apps get Dockerfiles too.

**Why are the core packages already split into location / matching / trip / pricing?** This is the modular monolith rule from the plan: each package owns its data and talks to the others only through Kafka topics. Open any `package-info.java` to see what that module owns. If you keep this rule, splitting into microservices in Phase 5 is mostly copy-paste.

---

## Step 2 — Start the infrastructure

```bash
cd ~/dev/ridematch
make up                  # same as: docker compose up -d
make ps                  # wait until postgres, redis, kafka show "healthy"
```

`kafka-init` runs once, creates the topics and exits. That's expected, so don't worry when it shows "Exited (0)".

**Verify:**

```bash
make topics
# driver-location
# ride-requests
# surge-updates
# trip-events
```

Open **Kafka UI → http://localhost:8085**. Click *Topics* and you'll see the 4 topics with their partition counts (12 / 6 / 6 / 3).

### What to understand here

- **KRaft mode.** Older Kafka needed a separate ZooKeeper cluster to store metadata. Since Kafka 3.3, Kafka manages this itself through the Raft protocol, so we run 1 container instead of 2. Our single node plays both roles: `broker,controller`.
- **Two listeners — the most common Kafka setup bug.** A Kafka client first asks the broker "where are you?", and the broker replies with its *advertised* address. Containers must reach it as `kafka:29092` (Docker's internal DNS). Your Mac must reach it as `localhost:9092`. One listener can't give both answers, so we define `INTERNAL` and `EXTERNAL`.
- **Partitions and keys.** `driver-location` has 12 partitions and is keyed by `driverId`. Kafka hashes the key to pick a partition, so all pings from driver 42 land in the same partition, **in order**. 12 partitions means up to 12 consumer instances can share the load later.
- **`AUTO_CREATE_TOPICS_ENABLE=false`.** A typo like `driver-locaton` should fail loudly, not silently create a new empty topic.

---

## Step 3 — Run the Spring Boot core

```bash
make core                # same as: cd core && mvn spring-boot:run
```

On first start, Maven downloads dependencies (a few minutes). Then watch the log for:

```
Successfully applied 1 migration to schema "public", now at version v1
Tomcat started on port 8080
```

**Verify** (new terminal):

```bash
curl -s localhost:8080/api/health
```

Expected:

```json
{
  "postgres": "up (3 seeded drivers)",
  "redis": "up (PONG)",
  "kafka": "up (all 4 topics present)"
}
```

If one shows `DOWN: ...`, the message tells you which connection failed. See Troubleshooting below.

### What to understand here

- **Flyway owns the schema.** `V1__init.sql` runs exactly once, and Flyway records it in a `flyway_schema_history` table. Never edit V1 after it has run. To change the schema, add `V2__...sql`. This is how real teams version databases.
- **`ddl-auto: validate`.** Hibernate only *checks* that entities match the tables and never changes them. `update` is convenient but dangerous: it can silently produce a schema nobody reviewed.
- **The `version` column on `trips`** is for optimistic locking in Phase 3. If two requests update the same trip at once, the second one fails instead of overwriting the first.
- **`HealthController`** is a temporary smoke test. Read it: it uses `JdbcTemplate`, `StringRedisTemplate` and Kafka's `AdminClient`, the same three clients you'll use for real work later.

Optional: peek at the database in pgAdmin or with `docker exec -it rm-postgres psql -U ridematch -c '\dt'`.

---

## Step 4 — Run the Node gateway

```bash
(cd gateway && npm install)  # first time only
make gateway   # run from the repo root
```

Log should show:

```
[gateway] listening on http://localhost:4000
[kafka] producer connected to localhost:9092
```

**Verify:** `curl -s localhost:4000/health` → `{"gateway":"up","kafka":"up","connectedClients":0}`

### What to understand here

- The gateway has **no business logic**. In Phase 1 it receives `driver:location` over a WebSocket and forwards it to Kafka; in Phase 3 it consumes `trip-events` and pushes them to the right rider. That's all.
- **Why Socket.IO instead of raw WebSockets?** It gives auto-reconnect, rooms (useful later: one room per trip) and a fallback transport. Clients identify themselves in the handshake (`auth: { role }`).
- If Kafka is down, the gateway keeps running and retries every 5 s. An edge service should never crash just because a dependency blinked.

---

## Step 5 — Smoke-test with the simulator

```bash
(cd simulator && npm install)  # first time only
make simulator
```

Expected:

```
[sim] connected as AbC123...
[sim] round trip 2 ms - gateway OK
```

In Phase 1 this file grows into 100+ drivers moving along Manhattan's street grid.

---

## Step 6 — Run the web app

```bash
(cd web && npm install)  # first time only
make web
```

Open **http://localhost:5173**. You should see a map of Midtown Manhattan and a green **gateway: connected · N ms** badge in the top right. Stop the gateway (Ctrl+C) and the badge turns red; start it again and it reconnects by itself.

---

## Step 7 — First commit

```bash
cd ~/dev/ridematch
git init
git add .
git commit -m "Phase 0: infra, core, gateway, simulator and web skeletons"
```

Create a GitHub repo and push. Commit at the end of every phase so the history tells the build story.

---

## Done checklist

- [ ] `make ps` shows postgres, redis, kafka healthy
- [ ] Kafka UI shows 4 topics at http://localhost:8085
- [ ] `/api/health` on :8080 shows all three `up`
- [ ] `/health` on :4000 shows `kafka: up`
- [ ] Simulator prints "gateway OK"
- [ ] Map loads with a green badge
- [ ] First commit pushed

---

## Troubleshooting

| Symptom | Cause | Fix |
| --- | --- | --- |
| `port 5432 already in use` | A local Postgres (e.g. Postgres.app or Homebrew) is running | `brew services stop postgresql` or quit Postgres.app; or change the compose port to `5433:5432` and the URL in `application.yml` |
| Core says `kafka: DOWN ... TimeoutException` | Kafka still starting | Wait for `healthy` in `make ps`, then retry |
| Core says `up but missing topics` | `kafka-init` ran before Kafka was ready, or failed | `docker compose up kafka-init` and check its logs |
| Gateway logs `ECONNREFUSED 127.0.0.1:9092` | Kafka container not running | `make up` |
| Flyway `checksum mismatch` | You edited `V1__init.sql` after it ran | Dev only: `make reset` (wipes the DB), then `make up` |
| Map tiles grey | No internet or OpenStreetMap rate limit | Reload; tiles come from tile.openstreetmap.org |

---

## Questions to answer yourself before Phase 1

You'll get these in interviews, so make sure you can explain them in your own words:

1. Why does Kafka need two listeners in this setup?
2. Why key `driver-location` by `driverId`, and what breaks if you don't use a key?
3. Why Flyway + `validate` instead of `ddl-auto: update`?
4. Why does the gateway hold connections while the core holds logic? What does that buy you when scaling?
