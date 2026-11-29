package com.ridematch.location;

/** A search result: a driver and how far they are from the search point. */
public record NearbyDriver(String driverId, double lat, double lng, double distanceM) {}
