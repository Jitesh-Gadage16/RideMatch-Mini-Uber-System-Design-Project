package com.ridematch.location;

import com.fasterxml.jackson.databind.ObjectMapper;
import com.ridematch.common.Topics;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.kafka.annotation.KafkaListener;
import org.springframework.scheduling.annotation.Scheduled;
import org.springframework.stereotype.Component;

import java.util.concurrent.atomic.LongAdder;

/**
 * Reads every driver ping from Kafka and keeps every DriverIndex up to date.
 *
 * groupId "location": every instance of the core joins this ONE group, so Kafka splits the
 * 12 partitions of driver-location between them (that is how this scales out).
 * concurrency = 3: three consumer threads in this instance -> 4 partitions each.
 * Open Kafka UI -> Consumers -> "location" to see the partition assignment.
 */
@Component
public class LocationConsumer {

    private static final Logger log = LoggerFactory.getLogger(LocationConsumer.class);

    private final ObjectMapper mapper;
    private final DriverIndexes indexes;
    private final DriverPresence presence;

    private final LongAdder processed = new LongAdder();
    private final LongAdder outOfOrder = new LongAdder();
    private final LongAdder malformed = new LongAdder();
    private volatile double pingsPerSec = 0;

    public LocationConsumer(ObjectMapper mapper, DriverIndexes indexes, DriverPresence presence) {
        this.mapper = mapper;
        this.indexes = indexes;
        this.presence = presence;
    }

    @KafkaListener(topics = Topics.DRIVER_LOCATION, groupId = "location", concurrency = "3")
    public void onPing(String payload) {
        LocationPing ping;
        try {
            ping = mapper.readValue(payload, LocationPing.class);
        } catch (Exception e) {
            // Never let one bad message block the partition: log it and move on.
            malformed.increment();
            log.warn("[location] skipping malformed ping: {}", payload);
            return;
        }
        if (!presence.markSeen(ping.driverId(), ping.ts())) {
            outOfOrder.increment();
            return;
        }
        indexes.upsertAll(ping.driverId(), ping.lat(), ping.lng()); // every index, so they can be compared
        processed.increment();
    }

    @Scheduled(fixedRate = 10_000)
    public void reportThroughput() {
        long n = processed.sumThenReset();
        pingsPerSec = n / 10.0;
        if (n > 0) {
            log.info("[location] {} pings/s | active index={} drivers={} | out-of-order skipped={} malformed={}",
                    pingsPerSec, indexes.active().name(), indexes.active().size(), outOfOrder.sum(), malformed.sum());
        }
    }

    public double pingsPerSec() { return pingsPerSec; }
    public long outOfOrderSkipped() { return outOfOrder.sum(); }
    public long malformedSkipped() { return malformed.sum(); }
}
