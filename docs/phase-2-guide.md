# Phase 2 — Build your own spatial indexes

**Goal:** answer "which drivers are near this point?" without checking every driver, using two indexes you write yourself: **geohash** and **QuadTree**. Then prove they're correct and measure which is faster.
**Done when:** you can switch indexes on the map, see their cells, all unit tests pass, and the benchmark shows `diff = 0` for your indexes.

---

## The problem in one picture

Brute force asks every driver *"how far are you?"*. With 10,000 drivers that's 10,000 distance calculations for **every** rider who opens the app.

A spatial index groups drivers by **area** first, so a search only looks in the boxes around the rider:

```
brute force:   check all 10,000 drivers                      -> ~900 µs
geohash-6:     check drivers in ~6 cells around the rider    -> ~330 µs
quadtree-32:   check drivers in ~50 small leaves nearby      -> ~135 µs
```

(Measured at 500 m radius. Your numbers will be different; the ratios are what matter.)

---

## What changed

| File | What it is |
| --- | --- |
| `location/geo/Geohash.java` | **Your geohash:** `encode`, `bounds`, `neighbours`, `coveringCells` |
| `location/geo/QuadTree.java` | **Your QuadTree:** insert, split, remove, merge, range query |
| `location/geo/GeoMath.java` | Haversine distance, bounding box of a circle |
| `location/geo/TopK.java` | Keeps the k nearest with a max-heap (k-closest-points pattern) |
| `location/GeohashIndex.java` | `DriverIndex` built on Geohash: cell → set of drivers |
| `location/QuadTreeIndex.java` | `DriverIndex` built on QuadTree, with a read-write lock |
| `location/BruteForceIndex.java` | Checks everyone: slow but obviously right, the **reference** |
| `location/DriverIndexes.java` | Holds all live indexes: **writes go to all, reads go to the active one** |
| `location/IndexConfig.java` | Creates the 3 live indexes as Spring beans |
| `location/IndexBenchmark.java` | Same data + same queries through every index; compares to brute force |
| `location/LocationController.java` | New: `/indexes`, `/indexes/active`, `/cells`, `/benchmark`; `nearby` reports drivers checked |
| `test/.../GeohashTest.java` | 7 tests: known encodings, neighbours, covering cells |
| `test/.../IndexCorrectnessTest.java` | 20,000 random moves, then 2,000 searches: **must equal brute force** |
| `web/src/IndexPanel.tsx` | Index switcher, "Show cells", benchmark table |
| `application.yml` | `ridematch.index.active / geohash-precision / quadtree-capacity` |

Nothing changed in the gateway or the simulator.

---

## Run it

1. **Tests first** (Terminal 1):
   ```bash
   cd core && mvn test
   ```
   Expect `Tests run: 9, Failures: 0`.
2. **Core:** Ctrl+C, then `make core`. The log shows:
   `driver indexes [redis-geo, geohash-6, quadtree-32] - active: redis-geo`
3. Gateway, simulator and web keep running. Refresh http://localhost:5173.

A new **Spatial index** panel appears on the left.

---

## Try these, in order

**1. Same answer, different engine.** Click the map. Note the 5 drivers. Switch between `redis-geo`, `geohash-6` and `quadtree-32`. The list stays the same, but the line *"checked X of 100 drivers in Y cells"* changes. That number is what an index is for.

**2. See the geohash grid.** Select `geohash-6`, tick **Show cells**. You'll see a fixed grid of rectangles about 611 m × 926 m, drawn only where drivers are. Darker = more drivers. Every cell is the same size, whether it holds 1 driver or 40.

**3. See the QuadTree adapt.** Select `quadtree-32` with cells on. Zoom out: huge empty boxes over the rest of New York, then smaller and smaller boxes toward Midtown. No box holds more than 32 drivers. Run `make simulator DRIVERS=1000` in another tab and watch the boxes split as the area fills up; stop it and watch them merge back.

**4. Run the benchmark.** 10,000 drivers, 500 m, **Run**. Then try 50,000 drivers, and 1,500 m. Check that `diff` is **0** for geohash and quadtree rows.

---

## Benchmark results (my sandbox, 1,000 searches each)

Same synthetic city: 70 % of drivers spread over Midtown, 30 % bunched around Times Square.

**10,000 drivers, 500 m radius**

| index | avg µs | p99 µs | drivers checked | cells visited | diff |
| --- | --- | --- | --- | --- | --- |
| brute-force | 924 | 1,731 | 10,000 | 1 | 0 |
| geohash-5 | 1,220 | 2,196 | 9,844 | 1 | 0 |
| geohash-6 | 326 | 1,309 | 1,733 | 6 | 0 |
| geohash-7 | 213 | 1,118 | 779 | 73 | 0 |
| quadtree-16 | 131 | 750 | 730 | 109 | 0 |
| quadtree-32 | 136 | 775 | 788 | 52 | 0 |
| quadtree-64 | 138 | 800 | 846 | 34 | 0 |

**50,000 drivers, 500 m:** brute force 4,198 µs, geohash-7 1,311 µs, quadtree-32 921 µs.
**10,000 drivers, 1,500 m:** everything is around 950–1,500 µs. A 1.5 km circle covers most of Midtown, so there's little to skip.

You'll also see a `redis-geo` row on your machine. It includes a network round trip per search and computes distances slightly differently (see the "diff" note below).

### How to read this

1. **Brute force grows linearly.** 5× the drivers means 5× the time. Indexes grow much more slowly.
2. **Geohash precision is a trade-off.** Too coarse (precision 5, ~4.9 km cells) and one cell holds everyone, so you're back to brute force. Too fine (precision 7, ~150 m cells) and you check few drivers but visit 73 cells. The sweet spot is cells about the size of the search radius.
3. **The QuadTree adapts.** It has no precision to tune. Crowded Times Square gets tiny leaves, empty areas get huge ones, so it checks the fewest drivers. Capacity 16 / 32 / 64 barely matters.
4. **Indexes help most when the answer is small.** At 1,500 m, most drivers are inside the circle anyway.
5. **`diff = 0` is the most important column.** A fast index that returns the wrong drivers is useless.

---

## What to understand here

### 1. Geohash, step by step

Encoding Times Square (40.758, −73.9855):

```
bit 1  longitude: is -73.98 in the top half of [-180, 180]?  no  -> 0, keep [-180, 0]
bit 2  latitude:  is  40.76 in the top half of [ -90,  90]?  yes -> 1, keep [0, 90]
bit 3  longitude: is -73.98 in the top half of [-180, 0]?    yes -> 1, keep [-90, 0]
bit 4  latitude:  is  40.76 in the top half of [0, 90]?      no  -> 0, keep [0, 45]
bit 5  longitude: is -73.98 in the top half of [-90, 0]?     no  -> 0, keep [-90, -45]

5 bits: 01100 = 12  ->  character #12 of the alphabet below = "d"
```

Every 5 bits become one character of `0123456789bcdefghjkmnpqrstuvwxyz` (no a, i, l, o, which are easy to misread). Keep going and you get **`dr5ru7`** at 6 characters: the "d" covers roughly the eastern US and Atlantic, "dr" the US Northeast, and so on down to a ~600 m box at Times Square. See `Geohash.encode`. The unit test `encodesTimesSquare` checks exactly this.

**Prefix = containment.** `dr5ru7xy` is inside `dr5ru7`, which is inside `dr5ru`. Each extra character makes the box 32× smaller.

| precision | cell in New York |
| --- | --- |
| 5 | 4.9 km × 3.7 km |
| 6 | 611 m × 926 m |
| 7 | 153 m × 116 m |
| 8 | 19 m × 29 m |

**The border problem.** Two drivers 5 m apart on either side of a cell edge can have completely different hashes. So you **never search one cell**. `coveringCells` walks every cell touching the search circle's bounding box: the cell + 8 neighbours for a small radius, more for a big one.

**How the index uses it** (`GeohashIndex`): a map `cell → {drivers}`. Moving a driver is O(1): compute the new cell, and if it changed, move the id from the old set to the new set.

### 2. QuadTree, step by step

```
1 box for all of NYC, 0 drivers
   insert drivers... 33rd driver arrives in a box with capacity 32
-> SPLIT into 4 children (SW, SE, NW, NE), push the 33 drivers down
   Midtown keeps filling -> its child splits again, and again (depth 10-12)
   drivers leave -> 4 sibling leaves hold <= 16 together
-> MERGE them back into their parent
```

- **Split** (`QuadTree.split`): one box becomes 4 equal boxes; points move to the child that contains them.
- **Merge** (`tryMerge`): uses half the capacity (16), not 32, so a driver hopping across a border doesn't cause split → merge → split flapping. This is called **hysteresis**.
- **Search** (`QuadTree.query`): start at the root; skip any box that doesn't touch the search area. That one `if` is where the speed comes from: whole branches of the city are never visited.
- **maxDepth = 18** stops infinite splitting if 33 drivers stand at the exact same spot.

**Thread safety:** a split rewires the tree, so two threads can't change it at once. `QuadTreeIndex` uses a **read-write lock**: any number of searches together, one writer at a time. Geohash doesn't need that, because each cell is an independent `ConcurrentHashMap` entry.

### 3. Geohash vs QuadTree vs Redis GEO

| | Geohash (ours) | QuadTree (ours) | Redis GEO |
| --- | --- | --- | --- |
| Cell size | Fixed, you pick the precision | Adapts to density | 52-bit geohash, fixed |
| Update cost | O(1): move id between 2 sets | O(depth) + occasional split/merge | O(log n) sorted-set update |
| Crowded hotspot | One cell gets huge | Splits until each leaf is small | Many entries in one score range |
| Easy to share between servers | Yes: cells are just keys (e.g. Redis sets) | Hard: it's a pointer tree in memory | Yes, it's already in Redis |
| Lives | In the core's memory | In the core's memory | In Redis (shared, survives restarts) |

**Redis GEO is literally geohash.** `ZSCORE drivers:geo d-001` returns the 52-bit geohash. Your `GeohashIndex` uses strings and sets; Redis uses integers in a sorted set. Same idea.

### 4. The in-memory trade-off (an interview favourite)

Our geohash and QuadTree live **inside the core's memory**. That's why they're fast (no network), but:

- **Restart the core and they're empty** until the next pings (about 3 s). Redis survives the restart.
- **Run two core instances and each sees only half the drivers.** Group `location` splits the 12 partitions, so each instance's in-memory index only gets its own partitions' drivers. Fixes:
  - give each instance its **own consumer group** so it sees every ping (like the gateway's map feed), or
  - keep the index in a **shared store** (Redis), or
  - **shard by area:** each instance owns a region of the city. Uber's real system does a version of this, routing by cell.

This is exactly why Phase 5 has to make a decision here.

### 5. Writes to all, reads from one

`DriverIndexes.upsertAll` writes every ping to all 3 indexes; searches use only the active one. That costs a bit of extra CPU per ping, but switching is instant, and comparisons are honest because every index holds the same drivers. In a real system you'd keep only one.

### 6. Top-k with a heap

A 1.5 km search might find 2,000 drivers inside the circle, but we return 5. Sorting 2,000 is O(m log m). `TopK` keeps a **max-heap of size 5**: the top is the worst of the best 5; a closer driver replaces it, anything else is dropped in O(1). Total O(m log k). This is the classic "k closest points to origin" problem.

### 7. Correctness first: the brute-force oracle

`IndexCorrectnessTest` throws 20,000 random inserts, moves and removals at all indexes (40 % into a tight hotspot to force deep splits), then runs 2,000 random searches and requires **identical** answers. Ties are broken by driver id (`NearbyDriver.BY_DISTANCE`), so the order is deterministic. Whenever you optimise an index, run this test.

**Why can `redis-geo` show a small `diff`?** Redis stores positions as a 52-bit geohash (about 0.6 m rounding) and uses a slightly different Earth radius. A driver sitting almost exactly on the radius edge can be in for one and out for the other. That's a precision difference, not a bug.

---

## Done checklist

- [ ] `mvn test` → 9 tests, 0 failures
- [ ] Core log lists `[redis-geo, geohash-6, quadtree-32]`
- [ ] Switching index keeps the same 5 drivers; "checked X of Y" changes
- [ ] Geohash cells look like a fixed grid; QuadTree boxes shrink toward Midtown
- [ ] With `DRIVERS=1000` the QuadTree visibly splits; stopping the simulator merges it
- [ ] Benchmark at 10k and 50k: `diff = 0` for geohash-* and quadtree-*
- [ ] #1–#5 labels now show next to the orange drivers
- [ ] Commit: `git add -A && git commit -m "Phase 2: hand-built geohash + QuadTree indexes, benchmark"`

## Troubleshooting

| Symptom | Fix |
| --- | --- |
| Core fails: `ridematch.index.active=... is not one of [...]` | Name in `application.yml` must match: `redis-geo`, `geohash-6`, `quadtree-32` |
| Core fails: `expected single matching bean but found 3` | Something still injects `DriverIndex` directly; inject `DriverIndexes` instead |
| geohash/quadtree show 0 drivers right after restart | Normal: in-memory, refilled within ~3 s by the next pings |
| Benchmark takes long at 50k | The Redis contender does 50,000 inserts over the network; give it ~10 s |

---

## Questions to answer before Phase 3

1. Why must a geohash search look at neighbouring cells, not just the rider's cell?
2. Your search radius becomes 3 km. Which geohash precision would you pick, and why?
3. Why does the QuadTree merge at capacity/2 instead of capacity?
4. Why does `QuadTreeIndex` need a lock but `GeohashIndex` doesn't?
5. You run 3 core instances. What goes wrong with the in-memory indexes, and how would you fix it?
6. In the benchmark at 1,500 m, why do all indexes look about the same?
