package com.ridematch.location.geo;

/**
 * Small geo helpers. Plain Java, no Spring, so the algorithms can be unit-tested alone.
 */
public final class GeoMath {
    private GeoMath() {}

    /** Mean Earth radius in metres. */
    public static final double EARTH_RADIUS_M = 6_371_008.8;
    /** Metres per degree of latitude (roughly constant everywhere). */
    public static final double M_PER_DEG_LAT = 111_320.0;

    /**
     * Great-circle distance in metres between two points (haversine formula).
     * Accurate to well under a metre at city scale.
     */
    public static double distanceM(double lat1, double lng1, double lat2, double lng2) {
        double dLat = Math.toRadians(lat2 - lat1);
        double dLng = Math.toRadians(lng2 - lng1);
        double a = Math.sin(dLat / 2) * Math.sin(dLat / 2)
                + Math.cos(Math.toRadians(lat1)) * Math.cos(Math.toRadians(lat2))
                * Math.sin(dLng / 2) * Math.sin(dLng / 2);
        return 2 * EARTH_RADIUS_M * Math.asin(Math.min(1, Math.sqrt(a)));
    }

    /**
     * Bounding box around a circle: {minLat, minLng, maxLat, maxLng}.
     * A degree of longitude shrinks as you move away from the equator (times cos(lat)),
     * so the box is wider in degrees of longitude than in latitude.
     */
    public static double[] boundingBox(double lat, double lng, double radiusM) {
        double dLat = radiusM / M_PER_DEG_LAT;
        double dLng = radiusM / (M_PER_DEG_LAT * Math.cos(Math.toRadians(lat)));
        return new double[] {lat - dLat, lng - dLng, lat + dLat, lng + dLng};
    }
}
