package com.ridematch.common;

/**
 * Kafka topic names, shared by every module. Created by infra/create-topics.sh.
 * Modules talk to each other ONLY through these topics (or a small interface),
 * which is what lets us split them into services in Phase 5.
 */
public final class Topics {
    private Topics() {}

    /** key = driverId. Driver GPS pings. */
    public static final String DRIVER_LOCATION = "driver-location";
    /** key = riderId. New ride requests. */
    public static final String RIDE_REQUESTS = "ride-requests";
    /** key = tripId. Every trip state change. */
    public static final String TRIP_EVENTS = "trip-events";
    /** key = geohash5. Latest surge multiplier per zone. */
    public static final String SURGE_UPDATES = "surge-updates";
}
