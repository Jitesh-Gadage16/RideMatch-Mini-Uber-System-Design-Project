package com.ridematch.location;

import org.springframework.web.bind.annotation.CrossOrigin;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.RestController;

import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

/**
 * Read-only API over the driver index.
 *
 *   GET /api/drivers/nearby?lat=40.758&lng=-73.9855&radius=800&limit=5
 *   GET /api/drivers/stats
 */
@RestController
@RequestMapping("/api/drivers")
@CrossOrigin(origins = "http://localhost:5173") // dev only
public class LocationController {

    private final DriverIndex index;
    private final DriverPresence presence;
    private final LocationConsumer consumer;

    public LocationController(DriverIndex index, DriverPresence presence, LocationConsumer consumer) {
        this.index = index;
        this.presence = presence;
        this.consumer = consumer;
    }

    @GetMapping("/nearby")
    public Map<String, Object> nearby(@RequestParam double lat,
                                      @RequestParam double lng,
                                      @RequestParam(defaultValue = "1000") double radius,
                                      @RequestParam(defaultValue = "5") int limit) {
        double radiusM = Math.min(Math.max(radius, 50), 5000); // keep queries sane
        int max = Math.min(Math.max(limit, 1), 50);

        long start = System.nanoTime();
        List<NearbyDriver> drivers = index.nearby(lat, lng, radiusM, max);
        double tookMs = Math.round((System.nanoTime() - start) / 10_000.0) / 100.0;

        Map<String, Object> body = new LinkedHashMap<>();
        body.put("index", index.name());
        body.put("tookMs", tookMs);
        body.put("query", Map.of("lat", lat, "lng", lng, "radiusM", radiusM, "limit", max));
        body.put("count", drivers.size());
        body.put("drivers", drivers);
        return body;
    }

    @GetMapping("/stats")
    public Map<String, Object> stats() {
        Map<String, Object> body = new LinkedHashMap<>();
        body.put("index", index.name());
        body.put("indexedDrivers", index.size());
        body.put("activeDrivers", presence.count());
        body.put("pingsPerSec", consumer.pingsPerSec());
        body.put("outOfOrderSkipped", consumer.outOfOrderSkipped());
        body.put("malformedSkipped", consumer.malformedSkipped());
        return body;
    }
}
