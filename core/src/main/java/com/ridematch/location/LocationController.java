package com.ridematch.location;

import org.springframework.data.redis.core.StringRedisTemplate;
import org.springframework.http.HttpStatus;
import org.springframework.web.bind.annotation.CrossOrigin;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.PutMapping;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.RestController;
import org.springframework.web.server.ResponseStatusException;

import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

/**
 * Read API over the driver indexes, plus index switching, cell drawing and the benchmark.
 *
 *   GET  /api/drivers/nearby?lat=40.758&lng=-73.9855&radius=800&limit=5[&index=geohash-6]
 *   GET  /api/drivers/stats
 *   GET  /api/drivers/indexes
 *   PUT  /api/drivers/indexes/active?name=quadtree-32
 *   GET  /api/drivers/cells[?index=quadtree-32]
 *   POST /api/drivers/benchmark?drivers=10000&queries=1000&radius=500
 */
@RestController
@RequestMapping("/api/drivers")
@CrossOrigin(origins = "http://localhost:5173") // dev only
public class LocationController {

    private static final int MAX_CELLS_RETURNED = 3000;

    private final DriverIndexes indexes;
    private final DriverPresence presence;
    private final LocationConsumer consumer;
    private final StringRedisTemplate redis;

    public LocationController(DriverIndexes indexes, DriverPresence presence,
                              LocationConsumer consumer, StringRedisTemplate redis) {
        this.indexes = indexes;
        this.presence = presence;
        this.consumer = consumer;
        this.redis = redis;
    }

    @GetMapping("/nearby")
    public Map<String, Object> nearby(@RequestParam double lat,
                                      @RequestParam double lng,
                                      @RequestParam(defaultValue = "1000") double radius,
                                      @RequestParam(defaultValue = "5") int limit,
                                      @RequestParam(required = false) String index) {
        double radiusM = Math.min(Math.max(radius, 50), 5000); // keep queries sane
        int max = Math.min(Math.max(limit, 1), 50);
        DriverIndex ix = pick(index);

        long start = System.nanoTime();
        NearbyResult result = ix.nearby(lat, lng, radiusM, max);
        double tookMs = Math.round((System.nanoTime() - start) / 10_000.0) / 100.0;

        Map<String, Object> body = new LinkedHashMap<>();
        body.put("index", ix.name());
        body.put("tookMs", tookMs);
        body.put("query", Map.of("lat", lat, "lng", lng, "radiusM", radiusM, "limit", max));
        body.put("indexedDrivers", ix.size());
        body.put("candidatesChecked", result.candidatesChecked());
        body.put("cellsVisited", result.cellsVisited());
        body.put("count", result.drivers().size());
        body.put("drivers", result.drivers());
        return body;
    }

    @GetMapping("/stats")
    public Map<String, Object> stats() {
        Map<String, Object> body = new LinkedHashMap<>();
        body.put("index", indexes.active().name());
        body.put("indexedDrivers", indexes.active().size());
        body.put("activeDrivers", presence.count());
        body.put("pingsPerSec", consumer.pingsPerSec());
        body.put("outOfOrderSkipped", consumer.outOfOrderSkipped());
        body.put("malformedSkipped", consumer.malformedSkipped());
        return body;
    }

    @GetMapping("/indexes")
    public Map<String, Object> listIndexes() {
        List<Map<String, Object>> list = new ArrayList<>();
        for (DriverIndex ix : indexes.all()) list.add(Map.of("name", ix.name(), "drivers", ix.size()));
        return Map.of("active", indexes.active().name(), "indexes", list);
    }

    @PutMapping("/indexes/active")
    public Map<String, Object> setActive(@RequestParam String name) {
        try {
            indexes.setActive(name);
        } catch (IllegalArgumentException e) {
            throw new ResponseStatusException(HttpStatus.BAD_REQUEST, e.getMessage());
        }
        return listIndexes();
    }

    /** The index's cells (geohash cells with drivers, or QuadTree leaves), for the map overlay. */
    @GetMapping("/cells")
    public Map<String, Object> cells(@RequestParam(required = false) String index) {
        DriverIndex ix = pick(index);
        List<IndexCell> cells = ix.cells();
        Map<String, Object> body = new LinkedHashMap<>();
        body.put("index", ix.name());
        body.put("totalCells", cells.size());
        if (ix instanceof QuadTreeIndex qt) body.put("depth", qt.depth());
        body.put("cells", cells.size() > MAX_CELLS_RETURNED ? cells.subList(0, MAX_CELLS_RETURNED) : cells);
        return body;
    }

    /**
     * Runs every index on the same synthetic drivers and queries. Uses FRESH indexes (and a
     * separate Redis key), so the live drivers on the map are not touched.
     * synchronized: one benchmark at a time, so runs don't slow each other down.
     */
    @PostMapping("/benchmark")
    public synchronized Map<String, Object> benchmark(@RequestParam(defaultValue = "10000") int drivers,
                                                      @RequestParam(defaultValue = "1000") int queries,
                                                      @RequestParam(defaultValue = "500") double radius,
                                                      @RequestParam(defaultValue = "5") int limit) {
        int n = Math.min(Math.max(drivers, 100), 100_000);
        int q = Math.min(Math.max(queries, 100), 5_000);
        double radiusM = Math.min(Math.max(radius, 50), 5000);

        RedisGeoIndex redisBench = new RedisGeoIndex(redis, "bench:geo");
        redisBench.clear();
        try {
            List<DriverIndex> contenders = List.of(
                    new BruteForceIndex(),          // the reference, must be first
                    new GeohashIndex(5),
                    new GeohashIndex(6),
                    new GeohashIndex(7),
                    new QuadTreeIndex(16, 18),
                    new QuadTreeIndex(32, 18),
                    new QuadTreeIndex(64, 18),
                    redisBench);
            long start = System.currentTimeMillis();
            List<IndexBenchmark.Result> results = IndexBenchmark.run(contenders, n, q, radiusM, limit, 42);
            Map<String, Object> body = new LinkedHashMap<>();
            body.put("drivers", n);
            body.put("queries", q);
            body.put("radiusM", radiusM);
            body.put("limit", limit);
            body.put("totalMs", System.currentTimeMillis() - start);
            body.put("results", results);
            return body;
        } finally {
            redisBench.clear();
        }
    }

    private DriverIndex pick(String name) {
        if (name == null || name.isBlank()) return indexes.active();
        return indexes.get(name).orElseThrow(() ->
                new ResponseStatusException(HttpStatus.BAD_REQUEST, "unknown index '" + name + "'"));
    }
}
