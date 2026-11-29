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
import org.springframework.stereotype.Component;

import java.util.ArrayList;
import java.util.Collection;
import java.util.List;

/**
 * Baseline index: Redis GEO commands.
 *
 * Under the hood, GEOADD turns (lng, lat) into a 52-bit GEOHASH and stores it as the
 * score of a member in a sorted set. Nearby points share long hash prefixes, so they sit
 * next to each other in the sorted set, and GEOSEARCH scans the few score ranges that
 * cover the search circle. In Phase 2 we build that same idea ourselves.
 *
 *   GEOADD    drivers:geo <lng> <lat> d-042
 *   GEOSEARCH drivers:geo FROMLONLAT <lng> <lat> BYRADIUS 1000 m ASC COUNT 5 WITHDIST WITHCOORD
 */
@Component
public class RedisGeoIndex implements DriverIndex {

    static final String GEO_KEY = "drivers:geo";

    private final StringRedisTemplate redis;

    public RedisGeoIndex(StringRedisTemplate redis) {
        this.redis = redis;
    }

    @Override
    public void upsert(String driverId, double lat, double lng) {
        // Note the order: Redis GEO takes LONGITUDE first (x), then latitude (y).
        redis.opsForGeo().add(GEO_KEY, new Point(lng, lat), driverId);
    }

    @Override
    public void remove(Collection<String> driverIds) {
        if (driverIds.isEmpty()) return;
        redis.opsForGeo().remove(GEO_KEY, driverIds.toArray(String[]::new));
    }

    @Override
    public List<NearbyDriver> nearby(double lat, double lng, double radiusM, int limit) {
        GeoResults<GeoLocation<String>> results = redis.opsForGeo().search(
                GEO_KEY,
                GeoReference.fromCoordinate(lng, lat),
                new Distance(radiusM, RedisGeoCommands.DistanceUnit.METERS),
                GeoSearchCommandArgs.newGeoSearchArgs()
                        .includeDistance()
                        .includeCoordinates()
                        .sortAscending()
                        .limit(limit));

        List<NearbyDriver> drivers = new ArrayList<>();
        if (results == null) return drivers;
        for (GeoResult<GeoLocation<String>> r : results) {
            Point p = r.getContent().getPoint();
            drivers.add(new NearbyDriver(
                    r.getContent().getName(),
                    p.getY(), // latitude
                    p.getX(), // longitude
                    Math.round(r.getDistance().getValue() * 10) / 10.0));
        }
        return drivers;
    }

    @Override
    public long size() {
        Long n = redis.opsForZSet().zCard(GEO_KEY); // a GEO key IS a sorted set
        return n == null ? 0 : n;
    }

    @Override
    public String name() {
        return "redis-geo";
    }
}
