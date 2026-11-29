package com.ridematch.location;

import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.stereotype.Component;

import java.util.Collection;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Optional;

/**
 * Holds every live DriverIndex and knows which one is ACTIVE (answers searches).
 *
 * Writes go to ALL indexes, reads go to the active one. That costs a little extra work
 * per ping, but it means:
 *   - switching the active index is instant (the new one already has every driver)
 *   - you can query any index by name and compare answers on identical data
 *
 * Spring passes in every bean that implements DriverIndex (the three from IndexConfig).
 */
@Component
public class DriverIndexes {

    private static final Logger log = LoggerFactory.getLogger(DriverIndexes.class);

    private final Map<String, DriverIndex> byName = new LinkedHashMap<>();
    private volatile DriverIndex active;

    public DriverIndexes(List<DriverIndex> indexes,
                         @Value("${ridematch.index.active:redis-geo}") String activeName) {
        indexes.forEach(ix -> byName.put(ix.name(), ix));
        this.active = get(activeName).orElseThrow(() -> new IllegalStateException(
                "ridematch.index.active=" + activeName + " is not one of " + byName.keySet()));
        log.info("[location] driver indexes {} - active: {}", byName.keySet(), active.name());
    }

    public void upsertAll(String driverId, double lat, double lng) {
        for (DriverIndex ix : byName.values()) ix.upsert(driverId, lat, lng);
    }

    public void removeAll(Collection<String> driverIds) {
        for (DriverIndex ix : byName.values()) ix.remove(driverIds);
    }

    public DriverIndex active() {
        return active;
    }

    public Optional<DriverIndex> get(String name) {
        return Optional.ofNullable(byName.get(name));
    }

    /** Switch which index answers searches. Not saved: a restart goes back to the config value. */
    public DriverIndex setActive(String name) {
        DriverIndex next = get(name).orElseThrow(() -> new IllegalArgumentException(
                "unknown index '" + name + "', choose one of " + byName.keySet()));
        log.info("[location] active index: {} -> {}", active.name(), next.name());
        active = next;
        return next;
    }

    public Collection<DriverIndex> all() {
        return byName.values();
    }
}
