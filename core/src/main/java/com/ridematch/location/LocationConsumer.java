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
 * Reads every driver ping from Kafka and keeps the DriverIndex up to date.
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
    private final DriverIndex index;
    private final DriverPresence presence;

    private final LongAdder processed = new LongAdder();
    private final LongAdder outOfOrder = new LongAdder();
    private final LongAdder malformed = new LongAdder();
    private volatile double pingsPerSec = 0;

    public LocationConsumer(ObjectMapper mapper, DriverIndex index, DriverPresence presence) {
        this.mapper = mapper;
        this.index = index;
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
        index.upsert(ping.driverId(), ping.lat(), ping.lng());
        processed.increment();
    }

    @Scheduled(fixedRate = 10_000)
    public void reportThroughput() {
        long n = processed.sumThenReset();
        pingsPerSec = n / 10.0;
        if (n > 0) {
            log.info("[location] {} pings/s -> {} | indexed drivers={} | out-of-order skipped={} malformed={}",
                    pingsPerSec, index.name(), index.size(), outOfOrder.sum(), malformed.sum());
        }
    }

    public double pingsPerSec() { return pingsPerSec; }
    public long outOfOrderSkipped() { return outOfOrder.sum(); }
    public long malformedSkipped() { return malformed.sum(); }
}
