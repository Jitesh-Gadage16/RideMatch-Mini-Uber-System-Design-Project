package com.ridematch.location;

import java.util.Collection;
import java.util.List;

/**
 * A spatial index of driver positions: "where is every driver, and who is near this point?"
 *
 * Implementations (all kept up to date at the same time, see {@link DriverIndexes}):
 *   - redis-geo    : Redis GEOADD / GEOSEARCH                         (Phase 1)
 *   - geohash      : our own geohash cells, search cell + neighbours  (Phase 2)
 *   - quadtree     : our own QuadTree, cells split where it's crowded (Phase 2)
 *   - brute-force  : check every driver; the slow but obviously-correct reference
 *
 * Matching code only ever sees this interface, so implementations can be swapped and compared.
 */
public interface DriverIndex {

    /** Insert a driver or move it to a new position. */
    void upsert(String driverId, double lat, double lng);

    /** Forget drivers (went offline / stopped sending pings). */
    void remove(Collection<String> driverIds);

    /** Drivers within radiusM metres of (lat, lng), nearest first, at most limit. */
    NearbyResult nearby(double lat, double lng, double radiusM, int limit);

    /** Number of drivers currently in the index. */
    long size();

    /** Short name used in the API and config, e.g. "quadtree". */
    String name();

    /** The index's cells, for drawing on the map. Empty if the index has no visible cells. */
    default List<IndexCell> cells() {
        return List.of();
    }
}
