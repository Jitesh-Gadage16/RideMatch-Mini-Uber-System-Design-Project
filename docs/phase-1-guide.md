# Phase 1 — Location pipeline

**Goal:** 100 simulated drivers stream GPS every 3 s. Every ping goes through Kafka into Redis, and you can click the map to find the nearest drivers.
**Done when:** you see blue dots moving on the map, clicking shows 5 orange "#1–#5" drivers, and the status panel shows `Location: 100 in redis-geo`.

```
Simulator ──WebSocket──► Gateway ──produce──► Kafka "driver-location" (12 partitions, key = driverId)
 (100 drivers,            (Node)                    │                          │
  1 ping / 3 s each)                                │                          │
                         consumer group "location"  ▼                          ▼  consumer group "gateway-map-feed-gw-1"
                         Spring Boot core ── GEOADD ─► Redis          Gateway keeps latest position per driver
                                │                                              │
                 GET /api/drivers/nearby ◄── click on map            every 1 s "drivers:snapshot" ──► browser
```

---

## What changed

| Where | File | What it does |
| --- | --- | --- |
| Simulator | `simulator/src/index.ts` | 100 drivers drive along a 29°-rotated Manhattan grid, each on its own WebSocket, one ping every 3 s |
| Gateway | `gateway/src/index.ts` | `driver:location` → Kafka (key = driverId). A second consumer group feeds the live map |
| Core | `location/LocationConsumer.java` | `@KafkaListener` on `driver-location`, group `location`, 3 threads |
| Core | `location/DriverIndex.java` | The interface every spatial index implements (Phase 2 adds 2 more) |
| Core | `location/RedisGeoIndex.java` | `GEOADD` / `GEOSEARCH` implementation |
| Core | `location/DriverPresence.java` | Last-seen time per driver (sorted set), skips out-of-order pings |
| Core | `location/StaleDriverCleaner.java` | Removes drivers silent for 30 s |
| Core | `location/LocationController.java` | `GET /api/drivers/nearby`, `GET /api/drivers/stats` |
| Web | `App.tsx`, `StatusPanel.tsx` | Moving dots, click-to-search, "Location" row in the status panel |

---

## Run it

Same 4 terminals as before, plus the simulator in a 5th:

| Terminal | Command | Restart needed? |
| --- | --- | --- |
| 1. cmd | `make up` (if not running) | — |
| 2. core | Ctrl+C, `make core` | **Yes** — new Java classes |
| 3. gateway | auto-reloads (`tsx watch`); if not, Ctrl+C, `make gateway` | Usually no |
| 4. web | auto-reloads; refresh http://localhost:5173 | No |
| 5. simulator | `make simulator` | New |

Watch the logs. Every 10 s you'll see:

```
[sim]      100/100 connected · 333 pings in last 10s (33.3/s)
[gateway]  drivers=100 in=33.3/s produced=33.3/s consumed=33.3/s dropped=0 onMap=100
[location] 33.3 pings/s -> redis-geo | indexed drivers=100 | out-of-order skipped=0 malformed=0
```

The three numbers matching (33.3 in, 33.3 produced, 33.3 consumed) is the proof that nothing is lost between the hops.

**Why 33.3/s?** 100 drivers ÷ 3 s = 33.3 pings per second. Try `make simulator DRIVERS=1000` and you'll see 333/s.

---

## Verify each hop

**1. Kafka has the messages.** Open http://localhost:8085 → Topics → `driver-location` → Messages. Each message has a **key** like `d-042` and a JSON value. Look at the *Partition* column: every message for `d-042` is always in the same partition.

**2. Two consumer groups read the same topic.** Kafka UI → Consumers. You'll see:
- `location` — 3 members (the core's 3 threads), 4 partitions each
- `gateway-map-feed-gw-1` — 1 member, all 12 partitions

Both groups get **every** message. Inside one group, the partitions are **split** between members.

**3. Redis has the positions.**

```bash
make redis
> ZCARD drivers:geo                    # 100
> GEOPOS drivers:geo d-001             # current lng/lat of d-001
> GEOSEARCH drivers:geo FROMLONLAT -73.9855 40.758 BYRADIUS 500 m ASC COUNT 3 WITHDIST
> ZSCORE drivers:geo d-001             # a big number: the 52-bit geohash!
> ZRANGE drivers:lastseen 0 2 WITHSCORES
> exit
```

**4. The API answers.**

```bash
make stats     # {"index":"redis-geo","indexedDrivers":100,"activeDrivers":100,"pingsPerSec":33.3,...}
make nearby    # 5 nearest drivers to Times Square, with distances
```

**5. The map.** Click anywhere in Midtown. The red dot is the "rider", the orange circle is the 800 m search radius, and the orange #1–#5 dots are the nearest drivers. The search refreshes every 3 s, so watch the ranking change as drivers move.

**6. Stale cleanup.** Stop the simulator (Ctrl+C). Within about 40 s the core logs `removed 100 stale drivers` and the status panel shows 0.

---

## What to understand here

### 1. The partition key gives you ordering, for free

The gateway sends every ping with `key = driverId`. Kafka hashes the key to choose the partition, so all of d-042's pings go to the same partition, **in order**. A partition is read by exactly one consumer thread in a group.

That is why `DriverPresence.markSeen()` can do "read last-seen, then write" **without a lock**: no other thread will ever process d-042 at the same time. If you sent pings with no key, they'd be spread round-robin across partitions, two threads could process d-042 concurrently, and an older position could overwrite a newer one.

### 2. Consumer groups: "share the work" vs "everyone gets a copy"

- **Same group** → Kafka **splits** partitions between members. The core uses group `location`: run 2 instances of the core and each takes 6 of the 12 partitions. This is how the location path scales.
- **Different groups** → each group gets **all** messages. The gateway's map feed is a separate group, so it sees every ping without stealing any from the core.

Rule of thumb: one group per *purpose*, many members per group for *scale*.

**Why 12 partitions?** Partitions are the upper limit on parallelism inside one group: 12 partitions means up to 12 consumer threads. 12 divides evenly by 1, 2, 3, 4, 6 and 12, so load stays balanced as you scale.

### 3. How Redis GEO actually works (the bridge to Phase 2)

`GEOADD` converts (lng, lat) into a **52-bit geohash** and stores it as the *score* of the member in a **sorted set**. Run `ZSCORE drivers:geo d-001` and you'll see that number.

Geohash interleaves the bits of longitude and latitude, so points that are close in space usually have close numbers. `GEOSEARCH` works out which few score ranges cover your search circle, scans only those, and computes exact distances for the candidates.

In Phase 2 you build this yourself: encode a geohash, find the 8 neighbour cells, and compare it with a QuadTree.

### 4. Why the gateway batches the map feed

100 drivers × 1 ping / 3 s = 33 updates/s. Forwarding each one to every browser means 33 small WebSocket messages per second per viewer. Instead, the gateway keeps the latest position per driver in memory and sends **one snapshot per second**. Fewer, bigger messages are cheaper for the network and the browser. This is the same reason real apps don't redraw the car on every GPS fix.

### 5. Positions expire, the index doesn't

Redis GEO members have no TTL. A driver whose phone dies would stay "available" forever and could get matched. `drivers:lastseen` (sorted set of last ping time) + `StaleDriverCleaner` every 10 s fixes that. In an interview this is the answer to *"what happens when a driver goes offline without telling you?"*

### 6. Bad messages must not block the line

If `LocationConsumer` threw an exception on malformed JSON, Spring Kafka would retry the same message and the partition would be stuck behind it (a "poison pill"). We catch it, count it, and move on. In Phase 5 we'll send these to a dead-letter topic instead.

---

## Done checklist

- [ ] Simulator prints `100/100 connected`
- [ ] Gateway: `in`, `produced`, `consumed` all ≈ 33/s, `dropped=0`
- [ ] Core logs `[location] 33.3 pings/s` and `indexed drivers=100`
- [ ] Kafka UI shows both consumer groups
- [ ] `ZCARD drivers:geo` = 100
- [ ] Dots move on the map; click shows #1–#5
- [ ] Stopping the simulator removes drivers after ~40 s
- [ ] Commit: `git commit -am "Phase 1: location pipeline"` (plus `git add` for the new Java files)

---

## Troubleshooting

| Symptom | Cause | Fix |
| --- | --- | --- |
| Gateway `dropped` = in | Gateway's Kafka not connected | Check gateway log for `[kafka] connect failed`; `make ps` |
| Map has no dots, but gateway `produced` > 0 | Map-feed consumer not running | Restart the gateway; check Kafka UI → Consumers for `gateway-map-feed-gw-1` |
| Core shows 0 indexed drivers | Core not restarted, or listener not started | Restart core; look for `partitions assigned` in its log |
| Click shows "Core not reachable" | Core down, or old core without `/api/drivers` | Restart core |
| Dots jump instead of gliding | Expected: positions update every 3 s | — |
| `TimeoutNegativeWarning` in gateway | Known KafkaJS + new Node warning | Harmless |

---

## Questions to answer before Phase 2

1. Why is it safe to read-then-write `drivers:lastseen` without a lock?
2. You start a second core instance. What happens to partition assignment, and why does nothing break?
3. Why does the gateway use its own consumer group instead of joining `location`?
4. What would break if the gateway sent pings with no key?
5. What does the number from `ZSCORE drivers:geo d-001` represent?
