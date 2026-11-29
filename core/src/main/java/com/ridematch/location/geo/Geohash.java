package com.ridematch.location.geo;

import java.util.LinkedHashSet;
import java.util.Set;

/**
 * Geohash, written from scratch.
 *
 * THE IDEA: turn a 2D point into a short string, where nearby points share a prefix.
 *
 *   1. Start with the whole world: longitude -180..180, latitude -90..90.
 *   2. Is the point's longitude in the right half? Write 1, else 0. Keep that half.
 *   3. Same for latitude. Then longitude again, latitude again... (bits alternate).
 *   4. Every 5 bits become one base-32 character.
 *
 * Each character makes the box 32x smaller. Precision 6 (30 bits) = a box of roughly
 * 1.2 km x 0.6 km at the equator (about 0.9 km x 0.6 km in New York).
 *
 * Example: Times Square (40.758, -73.9855) -> "dr5ru7" at precision 6.
 *
 * THE GOTCHA: two points 5 metres apart can sit on either side of a cell border and
 * share NO prefix. That's why a search never looks at one cell only: it looks at every
 * cell that touches the search circle (the cell + its 8 neighbours for a small radius).
 */
public final class Geohash {
    private Geohash() {}

    private static final String BASE32 = "0123456789bcdefghjkmnpqrstuvwxyz";

    /** Encode a point into a geohash with the given number of characters (1..12). */
    public static String encode(double lat, double lng, int precision) {
        if (precision < 1 || precision > 12) throw new IllegalArgumentException("precision 1..12");
        double minLat = -90, maxLat = 90, minLng = -180, maxLng = 180;
        StringBuilder hash = new StringBuilder(precision);
        boolean lngTurn = true; // geohash starts with a longitude bit
        int bit = 0, ch = 0;

        while (hash.length() < precision) {
            if (lngTurn) {
                double mid = (minLng + maxLng) / 2;
                if (lng >= mid) { ch = (ch << 1) | 1; minLng = mid; } else { ch = ch << 1; maxLng = mid; }
            } else {
                double mid = (minLat + maxLat) / 2;
                if (lat >= mid) { ch = (ch << 1) | 1; minLat = mid; } else { ch = ch << 1; maxLat = mid; }
            }
            lngTurn = !lngTurn;
            if (++bit == 5) { // 5 bits collected -> one character
                hash.append(BASE32.charAt(ch));
                bit = 0;
                ch = 0;
            }
        }
        return hash.toString();
    }

    /** The box a geohash stands for: {minLat, minLng, maxLat, maxLng}. */
    public static double[] bounds(String hash) {
        double minLat = -90, maxLat = 90, minLng = -180, maxLng = 180;
        boolean lngTurn = true;
        for (char c : hash.toCharArray()) {
            int value = BASE32.indexOf(c);
            if (value < 0) throw new IllegalArgumentException("not a geohash: " + hash);
            for (int i = 4; i >= 0; i--) { // read the 5 bits, most significant first
                int b = (value >> i) & 1;
                if (lngTurn) {
                    double mid = (minLng + maxLng) / 2;
                    if (b == 1) minLng = mid; else maxLng = mid;
                } else {
                    double mid = (minLat + maxLat) / 2;
                    if (b == 1) minLat = mid; else maxLat = mid;
                }
                lngTurn = !lngTurn;
            }
        }
        return new double[] {minLat, minLng, maxLat, maxLng};
    }

    /** Cell size in degrees at a precision: {heightDegLat, widthDegLng}. */
    public static double[] cellSizeDeg(int precision) {
        int bits = 5 * precision;
        int lngBits = (bits + 1) / 2; // longitude gets the extra bit when the count is odd
        int latBits = bits / 2;
        return new double[] {180.0 / (1L << latBits), 360.0 / (1L << lngBits)};
    }

    /**
     * The 8 cells around a geohash (N, NE, E, SE, S, SW, W, NW), same precision.
     * Method: take the centre of our cell, step one cell height/width in each direction,
     * and encode that point.
     */
    public static Set<String> neighbours(String hash) {
        double[] b = bounds(hash);
        double h = b[2] - b[0], w = b[3] - b[1];
        double cLat = (b[0] + b[2]) / 2, cLng = (b[1] + b[3]) / 2;
        Set<String> result = new LinkedHashSet<>();
        for (int dy = 1; dy >= -1; dy--) {
            for (int dx = -1; dx <= 1; dx++) {
                if (dx == 0 && dy == 0) continue;
                double lat = cLat + dy * h;
                if (lat > 90 || lat < -90) continue; // nothing north of the North Pole
                double lng = wrapLng(cLng + dx * w);
                result.add(encode(lat, lng, hash.length()));
            }
        }
        return result;
    }

    /**
     * Every cell that touches the bounding box of a search circle.
     * For a radius smaller than one cell this is at most the 3x3 block (cell + 8 neighbours);
     * for a bigger radius it's a bigger block, so the search is always complete.
     */
    public static Set<String> coveringCells(double lat, double lng, double radiusM, int precision) {
        double[] box = GeoMath.boundingBox(lat, lng, radiusM);
        double[] size = cellSizeDeg(precision);
        double h = size[0], w = size[1];
        Set<String> cells = new LinkedHashSet<>();
        // Walk the box in steps of one cell. Steps of exactly one cell can't skip a row or
        // column; the last step is clamped to the box edge so the far row/column is included.
        for (double la = box[0]; ; la += h) {
            double y = Math.min(la, box[2]);
            for (double lo = box[1]; ; lo += w) {
                double x = Math.min(lo, box[3]);
                cells.add(encode(clampLat(y), wrapLng(x), precision));
                if (x >= box[3]) break;
            }
            if (y >= box[2]) break;
        }
        return cells;
    }

    private static double wrapLng(double lng) {
        if (lng >= 180) return lng - 360;
        if (lng < -180) return lng + 360;
        return lng;
    }

    private static double clampLat(double lat) {
        return Math.max(-90, Math.min(90, lat));
    }
}
