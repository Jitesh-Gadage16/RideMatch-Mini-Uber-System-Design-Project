package com.ridematch.location;

import com.ridematch.location.geo.GeoMath;
import com.ridematch.location.geo.TopK;

import java.util.ArrayList;
import java.util.Collection;
import java.util.List;
import java.util.Map;
import java.util.concurrent.ConcurrentHashMap;

/**
 * The simplest possible index: measure the distance to EVERY driver.
 *
 * Slow on purpose (O(n) per search), but obviously correct, so it's the reference the
 * benchmark compares the clever indexes against: same drivers in, same answer out?
 */
public class BruteForceIndex implements DriverIndex {


    private record Position(double lat, double lng) {}

    private final Map<String, Position> positions = new ConcurrentHashMap<>();

    @Override
    public void upsert(String driverId, double lat, double lng) {
        positions.put(driverId, new Position(lat, lng));
    }

    @Override
    public void remove(Collection<String> driverIds) {
        driverIds.forEach(positions::remove);
    }

    @Override
    public NearbyResult nearby(double lat, double lng, double radiusM, int limit) {
        TopK<NearbyDriver> best = new TopK<>(limit, NearbyDriver.BY_DISTANCE);
        int[] checked = {0};
        positions.forEach((id, p) -> {
            checked[0]++;
            double d = GeoMath.distanceM(lat, lng, p.lat(), p.lng());
            if (d <= radiusM) best.offer(new NearbyDriver(id, p.lat(), p.lng(), Math.round(d * 10) / 10.0));
        });
        return new NearbyResult(best.sorted(), checked[0], 1);
    }

    @Override
    public long size() {
        return positions.size();
    }

    @Override
    public String name() {
        return "brute-force";
    }
}
