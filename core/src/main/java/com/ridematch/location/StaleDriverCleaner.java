package com.ridematch.location;

import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.scheduling.annotation.Scheduled;
import org.springframework.stereotype.Component;

import java.util.Set;

/**
 * Every 10 s, removes drivers that have not pinged for 30 s.
 * Without this, a driver whose app crashed would stay in the index and could be
 * matched to a rider even though they are gone. (Try it: stop the simulator and watch
 * the indexed driver count drop to 0 within ~40 s.)
 */
@Component
public class StaleDriverCleaner {

    private static final Logger log = LoggerFactory.getLogger(StaleDriverCleaner.class);
    static final long STALE_AFTER_MS = 30_000;

    private final DriverIndexes indexes;
    private final DriverPresence presence;

    public StaleDriverCleaner(DriverIndexes indexes, DriverPresence presence) {
        this.indexes = indexes;
        this.presence = presence;
    }

    @Scheduled(fixedRate = 10_000)
    public void removeStaleDrivers() {
        Set<String> stale = presence.staleSince(System.currentTimeMillis() - STALE_AFTER_MS);
        if (stale.isEmpty()) return;
        indexes.removeAll(stale);
        presence.remove(stale);
        log.info("[location] removed {} stale drivers (no ping for {} s)", stale.size(), STALE_AFTER_MS / 1000);
    }
}
