package com.ridematch.location;

import com.ridematch.location.geo.GeoMath;
import com.ridematch.location.geo.TopK;
import com.ridematch.location.geo.Geohash;

import java.util.ArrayList;
import java.util.Collection;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.concurrent.ConcurrentHashMap;

/**
 * Our own geohash index (in memory).
 *
 * Two maps:
 *   cells     : "dr5ru7" -> {d-001, d-042, ...}   which drivers are in each cell
 *   positions : "d-042"  -> (lat, lng, "dr5ru7")  where each driver is, and its cell
 *
 * upsert: compute the driver's cell; if it changed, move the id from the old cell's set
 *         to the new one. O(1).
 * nearby: list the cells touching the search circle (Geohash.coveringCells), collect the
 *         drivers in them, measure exact distances, keep those inside the radius, sort.
 *         We only ever look at drivers in a handful of cells, never all drivers.
 *
 * Thread safety: 3 Kafka consumer threads write at once (different drivers), HTTP threads
 * read. ConcurrentHashMap + compute() makes each cell update atomic.
 */
public class GeohashIndex implements DriverIndex {


    private record Position(double lat, double lng, String cell) {}

    private final int precision;
    private final Map<String, Set<String>> cells = new ConcurrentHashMap<>();
    private final Map<String, Position> positions = new ConcurrentHashMap<>();

    public GeohashIndex(int precision) {
        this.precision = precision;
    }

    @Override
    public void upsert(String driverId, double lat, double lng) {
        String cell = Geohash.encode(lat, lng, precision);
        Position old = positions.put(driverId, new Position(lat, lng, cell));
        if (old != null && old.cell().equals(cell)) return; // moved inside the same cell
        if (old != null) removeFromCell(old.cell(), driverId);
        cells.compute(cell, (k, set) -> {
            if (set == null) set = ConcurrentHashMap.newKeySet();
            set.add(driverId);
            return set;
        });
    }

    @Override
    public void remove(Collection<String> driverIds) {
        for (String id : driverIds) {
            Position old = positions.remove(id);
            if (old != null) removeFromCell(old.cell(), id);
        }
    }

    private void removeFromCell(String cell, String driverId) {
        // compute() is atomic per key: drop the set when it becomes empty so the map
        // doesn't fill up with empty cells as drivers move around the city.
        cells.computeIfPresent(cell, (k, set) -> {
            set.remove(driverId);
            return set.isEmpty() ? null : set;
        });
    }

    @Override
    public NearbyResult nearby(double lat, double lng, double radiusM, int limit) {
        Set<String> searchCells = Geohash.coveringCells(lat, lng, radiusM, precision);
        TopK<NearbyDriver> best = new TopK<>(limit, NearbyDriver.BY_DISTANCE);
        int checked = 0;
        for (String cell : searchCells) {
            Set<String> ids = cells.get(cell);
            if (ids == null) continue;
            for (String id : ids) {
                Position p = positions.get(id);
                if (p == null) continue; // removed while we were looking
                checked++;
                double d = GeoMath.distanceM(lat, lng, p.lat(), p.lng());
                if (d <= radiusM) best.offer(new NearbyDriver(id, p.lat(), p.lng(), Math.round(d * 10) / 10.0));
            }
        }
        return new NearbyResult(best.sorted(), checked, searchCells.size());
    }

    @Override
    public long size() {
        return positions.size();
    }

    @Override
    public String name() {
        return "geohash-" + precision;
    }

    @Override
    public List<IndexCell> cells() {
        List<IndexCell> out = new ArrayList<>();
        cells.forEach((hash, ids) -> {
            double[] b = Geohash.bounds(hash);
            out.add(new IndexCell(hash, b[0], b[1], b[2], b[3], ids.size()));
        });
        return out;
    }

    public int precision() {
        return precision;
    }
}
