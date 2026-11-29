package com.ridematch.location;

import java.util.Collection;
import java.util.List;

/**
 * A spatial index of driver positions: "where is every driver, and who is near this point?"
 *
 * Phase 1 has one implementation, {@link RedisGeoIndex} (Redis does the geo math).
 * Phase 2 adds two hand-built ones behind this same interface:
 *   - GeohashIndex  (fixed grid of cells, search the cell + 8 neighbours)
 *   - QuadTreeIndex (cells that split where drivers are dense)
 * Matching code only ever sees this interface, so we can swap and benchmark them.
 */
public interface DriverIndex {

    /** Insert a driver or move it to a new position. */
    void upsert(String driverId, double lat, double lng);

    /** Forget drivers (went offline / stopped sending pings). */
    void remove(Collection<String> driverIds);

    /** Drivers within radiusM metres of (lat, lng), nearest first, at most limit. */
    List<NearbyDriver> nearby(double lat, double lng, double radiusM, int limit);

    /** Number of drivers currently in the index. */
    long size();

    /** Short name shown in the API, e.g. "redis-geo". */
    String name();
}
