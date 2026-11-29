package com.ridematch.location;

import com.fasterxml.jackson.annotation.JsonIgnoreProperties;

/**
 * One GPS update from a driver, as it travels through Kafka topic "driver-location".
 * Sent by the simulator, forwarded unchanged by the gateway.
 */
@JsonIgnoreProperties(ignoreUnknown = true)
public record LocationPing(
        String driverId,
        double lat,
        double lng,
        double heading,
        double speedMps,
        long ts // epoch millis, set by the driver's device
) {}
