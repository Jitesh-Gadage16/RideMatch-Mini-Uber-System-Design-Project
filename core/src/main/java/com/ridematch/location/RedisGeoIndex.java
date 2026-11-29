package com.ridematch.location;

import org.springframework.data.geo.Distance;
import org.springframework.data.geo.GeoResult;
import org.springframework.data.geo.GeoResults;
import org.springframework.data.geo.Point;
import org.springframework.data.redis.connection.RedisGeoCommands;
import org.springframework.data.redis.connection.RedisGeoCommands.GeoLocation;
import org.springframework.data.redis.connection.RedisGeoCommands.GeoSearchCommandArgs;
import org.springframework.data.redis.core.StringRedisTemplate;
import org.springframework.data.redis.domain.geo.GeoReference;

import java.util.ArrayList;
import java.util.Collection;
import java.util.List;

/**
 * Baseline index: Redis GEO commands. Created as a bean in {@link IndexConfig}.
 *
 * Under the hood, GEOADD turns (lng, lat) into a 52-bit GEOHASH and stores it as the
 * score of a member in a sorted set. Nearby points share long hash prefixes, so they sit
 * next to each other in the sorted set, and GEOSEARCH scans the few score ranges that
 * cover the search circle. Our GeohashIndex does the same thing with strings.
 *
 *   GEOADD    drivers:geo <lng> <lat> d-042
 *   GEOSEARCH drivers:geo FROMLONLAT <lng> <lat> BYRADIUS 1000 m ASC COUNT 5 WITHDIST WITHCOORD
 *
 * Unlike our in-memory indexes, this one lives OUTSIDE the Java process: every core
 * instance sees the same data, and it survives a core restart. The price is a network
 * round trip on every call.
 */
public class RedisGeoIndex implements DriverIndex {

    public static final String LIVE_KEY = "drivers:geo";

    private final StringRedisTemplate redis;
    private final String key;

    public RedisGeoIndex(StringRedisTemplate redis, String key) {
        this.redis = redis;
        this.key = key;
    }

    @Override
    public void upsert(String driverId, double lat, double lng) {
        // Note the order: Redis GEO takes LONGITUDE first (x), then latitude (y).
        redis.opsForGeo().add(key, new Point(lng, lat), driverId);
    }

    @Override
    public void remove(Collection<String> driverIds) {
        if (driverIds.isEmpty()) return;
        redis.opsForGeo().remove(key, driverIds.toArray(String[]::new));
    }

    @Override
    public NearbyResult nearby(double lat, double lng, double radiusM, int limit) {
        GeoResults<GeoLocation<String>> results = redis.opsForGeo().search(
                key,
                GeoReference.fromCoordinate(lng, lat),
                new Distance(radiusM, RedisGeoCommands.DistanceUnit.METERS),
                GeoSearchCommandArgs.newGeoSearchArgs()
                        .includeDistance()
                        .includeCoordinates()
                        .sortAscending()
                        .limit(limit));

        List<NearbyDriver> drivers = new ArrayList<>();
        if (results != null) {
            for (GeoResult<GeoLocation<String>> r : results) {
                Point p = r.getContent().getPoint();
                drivers.add(new NearbyDriver(
                        r.getContent().getName(),
                        p.getY(), // latitude
                        p.getX(), // longitude
                        Math.round(r.getDistance().getValue() * 10) / 10.0));
            }
        }
        // Redis does the candidate filtering internally, so we can't count it: -1 = unknown.
        return new NearbyResult(drivers, -1, -1);
    }

    @Override
    public long size() {
        Long n = redis.opsForZSet().zCard(key); // a GEO key IS a sorted set
        return n == null ? 0 : n;
    }

    @Override
    public String name() {
        return "redis-geo";
    }

    /** Delete the whole key (used by the benchmark to clean up its own key). */
    public void clear() {
        redis.delete(key);
    }
}
