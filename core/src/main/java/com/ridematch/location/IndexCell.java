package com.ridematch.location;

/**
 * One cell of an index (a geohash cell or a QuadTree leaf), for drawing it on the map.
 */
public record IndexCell(String label, double minLat, double minLng, double maxLat, double maxLng, int drivers) {}
