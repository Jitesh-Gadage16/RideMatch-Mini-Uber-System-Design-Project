package com.ridematch.location;

import org.springframework.data.redis.core.StringRedisTemplate;
import org.springframework.stereotype.Component;

import java.util.Collection;
import java.util.Set;

/**
 * Tracks when each driver last pinged, in a Redis sorted set:
 *
 *   drivers:lastseen   member = driverId   score = ts of the newest ping
 *
 * Why a separate structure? Redis GEO members never expire on their own. If a driver's
 * app crashes, they would stay "available" on the map forever. With last-seen times we can
 * find drivers who went quiet (ZRANGEBYSCORE 0 <cutoff>) and remove them.
 */
@Component
public class DriverPresence {

    static final String LAST_SEEN_KEY = "drivers:lastseen";

    private final StringRedisTemplate redis;

    public DriverPresence(StringRedisTemplate redis) {
        this.redis = redis;
    }

    /**
     * Record a ping. Returns false if we already have a NEWER ping for this driver
     * (an out-of-order message), so the caller can skip it.
     *
     * Read-then-write is safe here without a lock because Kafka delivers all pings of one
     * driver (same key -> same partition) to the same consumer thread, one at a time.
     */
    public boolean markSeen(String driverId, long ts) {
        Double previous = redis.opsForZSet().score(LAST_SEEN_KEY, driverId);
        if (previous != null && previous > ts) return false;
        redis.opsForZSet().add(LAST_SEEN_KEY, driverId, ts);
        return true;
    }

    /** Drivers whose newest ping is older than cutoffTs. */
    public Set<String> staleSince(long cutoffTs) {
        Set<String> ids = redis.opsForZSet().rangeByScore(LAST_SEEN_KEY, 0, cutoffTs);
        return ids == null ? Set.of() : ids;
    }

    public void remove(Collection<String> driverIds) {
        if (driverIds.isEmpty()) return;
        redis.opsForZSet().remove(LAST_SEEN_KEY, driverIds.toArray());
    }

    public long count() {
        Long n = redis.opsForZSet().zCard(LAST_SEEN_KEY);
        return n == null ? 0 : n;
    }
}
