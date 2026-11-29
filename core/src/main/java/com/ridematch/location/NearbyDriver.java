package com.ridematch.location;

import java.util.Comparator;

/** A search result: a driver and how far they are from the search point. */
public record NearbyDriver(String driverId, double lat, double lng, double distanceM) {

    /** Nearest first; ties broken by id, so every index returns exactly the same order. */
    public static final Comparator<NearbyDriver> BY_DISTANCE =
            Comparator.comparingDouble(NearbyDriver::distanceM).thenComparing(NearbyDriver::driverId);
}
