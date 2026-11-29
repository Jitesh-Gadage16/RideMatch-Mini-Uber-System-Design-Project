# RideMatch — Code walkthrough (after Phase 1)

How every part of the system works and how the parts connect. Read it next to the code: references like `gateway/src/index.ts:129` mean file and line number (Cmd+P in VS Code, type the file name, then `:129`).

**How to read this:** Section 1 is the map. Sections 2–4 follow one piece of data through the whole system: that's where the connections click. Section 5 is the file-by-file reference. Section 8 tests yourself.

---

## 1. The big picture

There are **5 programs you run** and **3 infrastructure services** in Docker.

```
 YOUR PROGRAMS                                        INFRASTRUCTURE (Docker)
 ─────────────                                        ───────────────────────
 simulator/   Node   fake driver phones   ──┐
                                            │ WebSocket (Socket.IO) :4000
 web/         React  map in the browser  ───┤
                                            ▼
 gateway/     Node   holds connections  ── Kafka protocol ──►  Kafka   :9092  (message log)
                                                                 │
 core/        Java   the brain  ◄────── Kafka protocol ──────────┘
                     │  ── Redis protocol ───────────────────►  Redis   :6379  (live positions)
                     │  ── JDBC (SQL) ───────────────────────►  Postgres:5433  (durable data)
                     └─ HTTP REST :8080 ◄── browser (nearby search, health)
```

**Who talks to whom, and how:**

| From → To | How | Why |
| --- | --- | --- |
| Simulator → Gateway | WebSocket, event `driver:location` | A phone keeps one open connection and pushes updates |
| Browser → Gateway | WebSocket, events `map:join`, `rt:ping` | Receive live driver positions |
| Gateway → Kafka | Produce to topic `driver-location` | Hand the ping to the backbone |
| Kafka → Core | Consumer group `location` | Core processes every ping |
| Kafka → Gateway | Consumer group `gateway-map-feed-gw-1` | Gateway also sees every ping, to draw the map |
| Core → Redis | `GEOADD`, `ZADD`, `GEOSEARCH` | Store and search positions |
| Core → Postgres | SQL | Users, drivers, trips (used from Phase 3) |
| Browser → Core | HTTP `GET /api/drivers/nearby` | "Who is near this point?" |
| Browser → Gateway + Core | HTTP `/health`, `/api/health`, `/api/drivers/stats` | Status panel |

**One rule to remember:** the **gateway never thinks**, it only moves data. The **core never holds connections**, it only thinks. Kafka sits between them, so neither one has to know the other exists.

---

## 2. Journey 1 — One GPS ping, from phone to Redis

Follow driver `d-042` sending one location. This is the most important flow in the system.

### Step 1 — The driver moves and emits (simulator)

`simulator/src/index.ts`

```
spawn()  :122   creates driver d-042: random start corner, direction, speed, its own socket
  └─ ping()  :138   runs every 3 s (setInterval)
       ├─ move(d, 3)      :91   advance ~30 m along the street, maybe turn at a corner
       ├─ toLatLng(s, a)  :48   grid position -> real latitude/longitude
       └─ socket.emit("driver:location", {...})  :142
```

The payload that leaves the "phone":

```json
{ "driverId": "d-042", "lat": 40.7601, "lng": -73.9844, "heading": 29, "speedMps": 9.4, "ts": 1795800000000 }
```

**Key ideas in this file:**
- The simulator thinks in **grid coordinates** (`s` = street, `a` = avenue) because moving along a grid is easy: add or subtract. Only at the end does `toLatLng` rotate by 29° (Manhattan's tilt) and convert metres to degrees.
- `move()` handles **overshooting a corner**: if the driver has 30 m to go but the corner is 10 m away, it moves 10 m, picks a new direction (`chooseDir`), and spends the remaining 20 m in the new direction. That's the `while (remainingM > 0)` loop.
- Each driver gets a **random start offset** (`offset`, near line 157) so 100 drivers don't all ping in the same millisecond. Real phones are naturally spread out like this.

### Step 2 — The gateway validates and produces to Kafka

`gateway/src/index.ts`

```
io.on("connection")                     :110  a new socket connects (role read from handshake)
  └─ socket.on("driver:location")       :129
       ├─ isValidPing(ping)             :99   reject garbage (lat out of range, missing id...)
       └─ producer.send({                :136
            topic: "driver-location",
            messages: [{ key: ping.driverId, value: JSON.stringify(ping) }]
          })
```

**The single most important line in Phase 1 is `key: ping.driverId`.**
Kafka hashes the key to choose one of 12 partitions: `partition = hash("d-042") % 12`. Same key always gives the same partition, so **all of d-042's pings sit in one partition, in the order they were sent**.

### Step 3 — Kafka stores it

There's no code here; Kafka is the infrastructure. The topic was created by `infra/create-topics.sh` with 12 partitions. Kafka appends the message to the end of partition N's log and gives it an **offset** (its position number in that partition). The message stays there (for 7 days by default) whether anyone reads it or not.

You can see it in Kafka UI → Topics → `driver-location` → Messages: key, partition, offset, value.

### Step 4 — The core consumes it

`core/src/main/java/com/ridematch/location/LocationConsumer.java`

```java
@KafkaListener(topics = Topics.DRIVER_LOCATION, groupId = "location", concurrency = "3")  // :41
public void onPing(String payload) {                                                       // :42
    ping = mapper.readValue(payload, LocationPing.class);   // JSON text -> Java record
    if (!presence.markSeen(ping.driverId(), ping.ts())) {   // :52  older than what we have? skip
        outOfOrder.increment(); return;
    }
    index.upsert(ping.driverId(), ping.lat(), ping.lng());  // :56  write position
}
```

**What `@KafkaListener` does for you:** Spring Kafka starts 3 consumer threads (`concurrency = "3"`), joins group `location`, gets 4 of the 12 partitions per thread, polls Kafka in a loop, and calls `onPing()` once per message. It also **commits the offset** after your method returns, which is Kafka's bookmark of "group `location` has processed up to here". If the core restarts, it continues from the bookmark.

**`LocationPing.java`** is just the shape of the JSON as a Java `record`. `@JsonIgnoreProperties(ignoreUnknown = true)` means that if the simulator later adds a field, the core won't crash.

### Step 5 — Out-of-order check (DriverPresence)

`DriverPresence.java:36`

```java
Double previous = redis.opsForZSet().score("drivers:lastseen", "d-042");  // ZSCORE
if (previous != null && previous > ts) return false;                      // older ping: ignore
redis.opsForZSet().add("drivers:lastseen", "d-042", ts);                  // ZADD
```

`drivers:lastseen` is a Redis **sorted set**: member = driverId, score = time of the newest ping. It does two jobs:
1. **Ordering guard:** never let an old position overwrite a newer one.
2. **Presence:** lets us find drivers who went silent (Journey 4).

Why no lock is needed is explained in section 6.1.

### Step 6 — Write the position (RedisGeoIndex)

`RedisGeoIndex.java:43`

```java
redis.opsForGeo().add("drivers:geo", new Point(lng, lat), "d-042");   // GEOADD drivers:geo -73.98 40.76 d-042
```

Watch out for the order: **longitude first** (x), then latitude (y). Getting this backwards is a classic bug that puts every driver in Antarctica.

If `d-042` already exists, GEOADD **moves** it. One member per driver, always the latest position.

**Done.** About 5 ms after the phone emitted, Redis knows where d-042 is.

---

## 3. Journey 2 — A click on the map: "who is nearest?"

### Step 1 — The click (web)

`web/src/App.tsx`

```
ClickToSearch  :23   listens for map clicks (react-leaflet's useMapEvents)
  └─ pick(lat, lng)  :83   remember the point, show "searching…"
       └─ runSearch()  :65
            └─ fetchNearby()  :28   GET http://localhost:8080/api/drivers/nearby?lat=..&lng=..&radius=800&limit=5
```

There's also a `setInterval(runSearch, 3000)` effect: while a point is selected, it searches again every 3 s, so you see the ranking change as drivers move.

### Step 2 — The REST endpoint (core)

`LocationController.java:34`

```java
@GetMapping("/nearby")
public Map<String,Object> nearby(@RequestParam double lat, @RequestParam double lng, ...) {
    // clamp radius to 50..5000 m and limit to 1..50  (never trust input)
    List<NearbyDriver> drivers = index.nearby(lat, lng, radiusM, max);   // :43
    // return { index, tookMs, query, count, drivers }
}
```

Spring turns the URL's `?lat=40.758` into the `double lat` parameter, and the returned `Map` into JSON automatically.

### Step 3 — The geo search (RedisGeoIndex)

`RedisGeoIndex.java:54`

```java
redis.opsForGeo().search("drivers:geo",
    GeoReference.fromCoordinate(lng, lat),           // FROMLONLAT -73.98 40.75
    new Distance(800, METERS),                       // BYRADIUS 800 m
    newGeoSearchArgs().includeDistance()             // WITHDIST
                      .includeCoordinates()          // WITHCOORD
                      .sortAscending()               // ASC (nearest first)
                      .limit(5));                    // COUNT 5
```

That's one Redis command: `GEOSEARCH drivers:geo FROMLONLAT -73.98 40.75 BYRADIUS 800 m ASC COUNT 5 WITHDIST WITHCOORD`. Each result is converted into a `NearbyDriver(driverId, lat, lng, distanceM)` record.

**How Redis answers so fast (the 3.92 ms you saw):** each member's score is a **52-bit geohash** of its position. Nearby places have similar geohashes, so they sit next to each other in the sorted set. Redis computes which few score ranges cover your 800 m circle, scans only those, then checks exact distances. It never looks at most of the drivers. **Phase 2 = you build this trick yourself.**

### Step 4 — Draw the result (web)

Back in `App.tsx`: `rank.set(driverId, i + 1)` (line 96) builds a lookup "d-048 → #1". When drawing the driver dots (line 134), any driver in that map is drawn bigger and orange. The bottom-left panel lists them with distances.

---

## 4. Journey 3 & 4 — The live map feed, and drivers who disappear

### Journey 3 — How the dots move on your screen

The browser does **not** read Redis. It gets positions from the gateway:

```
gateway: connectKafka()  :167
  └─ mapFeedConsumer.run({ eachMessage })  :173   group "gateway-map-feed-gw-1"
        └─ latest.set(driverId, ping)              keep only the newest ping per driver (a Map)

gateway: setInterval every 1 s
  └─ io.to("map").emit("drivers:snapshot", activeDrivers())  :163   one batch for all drivers

browser: socket.emit("map:join")   App.tsx:49   "put me in the map room"
         socket.on("drivers:snapshot", setDrivers)   :53   React re-draws the dots
```

**Why read from Kafka instead of just forwarding the socket message?** Because then the map shows what actually went **through the pipeline**. If Kafka were down, the dots would freeze, which is honest. It's also how this would scale: with 3 gateway instances, each consumes Kafka independently and serves its own browsers.

**Why a separate consumer group?** If the gateway joined group `location`, Kafka would **split** partitions between the core and the gateway, and each would see only some drivers. A different group means **each group receives every message**.

**Socket.IO rooms:** `socket.join("map")` adds the browser to a named group of connections. `io.to("map").emit(...)` sends to everyone in that room. Drivers never join, so they don't receive the map data they don't need.

### Journey 4 — A driver's phone dies

`StaleDriverCleaner.java`, every 10 s:

```java
stale = presence.staleSince(now - 30_000);   // ZRANGEBYSCORE drivers:lastseen 0 <30 s ago>
index.remove(stale);                          // ZREM from drivers:geo
presence.remove(stale);                       // ZREM from drivers:lastseen
```

Redis GEO entries never expire by themselves. Without this job, a crashed driver would stay "available" forever and could be matched to a rider.

---

## 5. File-by-file reference

### Core (Spring Boot) — `core/src/main/java/com/ridematch/`

| File | Responsibility | Key part | Depends on |
| --- | --- | --- | --- |
| `CoreApplication.java` | Starts Spring | `@SpringBootApplication` scans all packages; `@EnableScheduling` turns on `@Scheduled` jobs | — |
| `common/Topics.java` | Topic names in one place | String constants, no typos | — |
| `common/HealthController.java` | `GET /api/health` | Pings Postgres (SQL), Redis (PING), Kafka (list topics) | JdbcTemplate, Redis, Kafka AdminClient |
| `location/LocationPing.java` | Shape of a ping | Java `record` = immutable data class | Jackson |
| `location/NearbyDriver.java` | Shape of a search result | `record` | — |
| `location/DriverIndex.java` | **The contract** for any spatial index | `upsert`, `remove`, `nearby`, `size`, `name` | — |
| `location/RedisGeoIndex.java` | Implementation #1 (Redis) | `GEOADD`, `GEOSEARCH`, `ZCARD` | StringRedisTemplate |
| `location/DriverPresence.java` | Last-seen per driver | `markSeen` (ordering guard), `staleSince` | StringRedisTemplate |
| `location/LocationConsumer.java` | Kafka → index | `@KafkaListener onPing`, throughput log every 10 s | ObjectMapper, DriverIndex, DriverPresence |
| `location/StaleDriverCleaner.java` | Remove silent drivers | `@Scheduled` every 10 s, 30 s threshold | DriverIndex, DriverPresence |
| `location/LocationController.java` | REST API | `/api/drivers/nearby`, `/api/drivers/stats` | DriverIndex, DriverPresence, LocationConsumer |
| `*/package-info.java` | Documents each module's ownership | Read these: they are the module rules | — |

**How Spring connects these files (dependency injection):** every class marked `@Component`, `@RestController` etc. becomes a **bean** that Spring creates once at startup. When a constructor asks for something, for example `LocationConsumer(ObjectMapper mapper, DriverIndex index, DriverPresence presence)`, Spring finds the matching beans and passes them in. You never write `new RedisGeoIndex()`.

Note that `LocationConsumer` asks for **`DriverIndex` (the interface)**, not `RedisGeoIndex`. Spring finds the only class implementing it. In Phase 2 there will be three implementations, and a config setting picks one. The consumer and controller code won't change at all. **That's the payoff of coding against an interface.**

**Resources:**
- `resources/application.yml` holds connection settings: Postgres `localhost:5433`, Redis `6379`, Kafka `9092`, plus `ddl-auto: validate` and Flyway on.
- `resources/db/migration/V1__init.sql` holds the tables `users`, `drivers`, `trips`, `trip_events` and 3 seeded drivers. Flyway runs it once.

### Gateway (Node) — `gateway/src/index.ts`, one file in 5 parts

| Lines (approx.) | Part | What it does |
| --- | --- | --- |
| 1–65 | Setup | Express app, Socket.IO server, Kafka producer + map-feed consumer, the `latest` Map, rate counters |
| 77–97 | HTTP | CORS header; `GET /health` with clients by role and pipeline rates |
| 99–150 | WebSocket | `isValidPing`; on connection: `rt:ping`, `map:join`, `driver:location` → Kafka |
| 152–165 | Map feed | `activeDrivers()` (seen in last 15 s); every 1 s emit snapshot to room `map` |
| 167–end | Lifecycle | `connectKafka()` with retry every 5 s; listen on :4000; throughput log; graceful shutdown |

### Simulator (Node) — `simulator/src/index.ts`

| Part | What it does |
| --- | --- |
| Grid constants | Origin (Times Square), 29° bearing, block sizes 80 m × 250 m, bounds |
| `toLatLng` | Rotate the grid and convert metres → degrees (1° lat ≈ 111,320 m; 1° lng = that × cos(lat)) |
| `chooseDir` | At a corner: 70 % straight, otherwise turn; no U-turn unless boxed in |
| `move` | Walk `speed × time` metres, turning at every corner passed |
| `spawn` | One driver = state + own socket + ping timer with a random start offset |
| Main loop | Spawn N drivers 10 ms apart; print stats every 10 s; Ctrl+C closes all sockets |

### Web (React) — `web/src/`

| File | What it does |
| --- | --- |
| `main.tsx` | Mounts `<App/>`, loads Leaflet's CSS |
| `App.tsx` | Socket connection (latency + `drivers:snapshot`), map, driver dots, click-to-search, nearest-drivers panel |
| `StatusPanel.tsx` | Every 3 s calls 3 endpoints in parallel (`Promise.allSettled`) and turns the answers into green, red or grey rows |
| `styles.css` | Layout; the panels float over the map with `z-index: 1000` (Leaflet uses up to ~800) |

**React in one sentence:** state (`useState`) holds data; when it changes, React re-runs the component function and updates the screen. `useEffect` is for side effects such as opening the socket, with a cleanup function that closes it.

### Infrastructure and glue

| File | What it does |
| --- | --- |
| `docker-compose.yml` | Postgres (5433→5432), Redis, Kafka in KRaft mode with 2 listeners, a one-shot topic creator, Kafka UI (8085) |
| `infra/create-topics.sh` | Creates the 4 topics with fixed partition counts (auto-create is off on purpose) |
| `Makefile` | Shortcuts; `make core` = `cd core && mvn spring-boot:run` |
| `*/package.json` | Node dependencies + scripts (`npm run dev`) |
| `core/pom.xml` | Java dependencies: web, actuator, JPA, Postgres, Flyway, Redis, Kafka |

---

## 6. The ideas that hold it together

### 6.1 Partition key = ordering + no locks

Same key → same partition → one consumer thread at a time. So for any one driver, pings are processed **one by one, in order**, by **one thread**. That's why `markSeen` can safely read, compare and write without a lock: no other thread will ever handle d-042 at the same moment. Without a key, two threads could process d-042 in parallel, and an old position could overwrite a new one.

### 6.2 Consumer groups: split vs copy

- **Same group:** partitions are **split** among members (scale out). Core group `location`: 3 threads × 4 partitions.
- **Different groups:** each group gets **every** message (fan out). `location` and `gateway-map-feed-gw-1` both see all pings.

### 6.3 Interface first: `DriverIndex`

The consumer and controller only know "something that can upsert and search". Swapping the implementation is a config change. Phase 2 tests this for real.

### 6.4 Keep hot data and durable data apart

Positions change every 3 s and are worthless after a minute, so they go to **Redis** (memory, fast). Users and trips must survive restarts and need transactions, so they go to **Postgres**. Kafka is the **log** that connects them and absorbs bursts.

### 6.5 Defensive edges

- The gateway validates input (`isValidPing`).
- The core skips malformed JSON instead of crashing (avoids a poison pill blocking the partition).
- The API clamps radius and limit.
- Stale drivers are removed.
- The gateway retries Kafka every 5 s instead of crashing.

---

## 7. How to remember the flow

**"Phone → Door → Log → Brain → Memory"**

| Word | Component | One-line job |
| --- | --- | --- |
| Phone | simulator | emits `driver:location` every 3 s |
| Door | gateway | validates, `key = driverId`, produces |
| Log | Kafka | 12 ordered partitions, keeps everything |
| Brain | core `LocationConsumer` | in-order check, then upsert |
| Memory | Redis | `drivers:geo` (where), `drivers:lastseen` (when) |

And the read path is the reverse: **click → REST → `DriverIndex.nearby` → `GEOSEARCH` → ranked list**.

For any piece of code, ask three questions:
1. **What triggers it?** (a socket event, a Kafka message, a timer, an HTTP request)
2. **What does it read or write?** (Kafka, Redis, memory, the screen)
3. **Who uses its output next?**

---

## 8. Check yourself

Try answering out loud before opening each answer.

<details><summary>1. A ping is emitted by d-042. List every hop until it is in Redis.</summary>

Simulator `ping()` → socket event `driver:location` → gateway `isValidPing` → `producer.send` (key d-042) → Kafka partition hash(d-042)%12 → core thread owning that partition → `onPing` → `markSeen` (ZSCORE/ZADD `drivers:lastseen`) → `upsert` (GEOADD `drivers:geo`).
</details>

<details><summary>2. Why does the map show what's in Kafka, not what the gateway received?</summary>

The gateway's map comes from its own Kafka consumer group, so it reflects what actually made it through the pipeline. If Kafka breaks, the map freezes instead of lying.
</details>

<details><summary>3. You start a second core instance. What happens?</summary>

It joins group `location`. Kafka rebalances: the 12 partitions are spread over 6 threads (2 instances × 3), 2 each. Every driver still maps to exactly one thread, so ordering and the lock-free `markSeen` still hold.
</details>

<details><summary>4. Where would you change the search radius used by the map? And the max allowed by the API?</summary>

Map: `SEARCH_RADIUS_M` in `web/src/App.tsx`. API cap: the `Math.min(..., 5000)` clamp in `LocationController.nearby`.
</details>

<details><summary>5. A driver's app crashes. What removes them, and how long does it take?</summary>

`StaleDriverCleaner` runs every 10 s and removes drivers whose last ping is older than 30 s, so 30–40 s.
</details>

<details><summary>6. Why does `LocationConsumer` depend on `DriverIndex` and not `RedisGeoIndex`?</summary>

So the implementation can be swapped (geohash, QuadTree in Phase 2) without touching the consumer or the controller. Spring injects whichever implementation is active.
</details>

<details><summary>7. What is the number you get from `ZSCORE drivers:geo d-001`?</summary>

The 52-bit geohash of d-001's position, interleaved longitude/latitude bits, stored as the sorted-set score. That's what makes range scans by area possible.
</details>
