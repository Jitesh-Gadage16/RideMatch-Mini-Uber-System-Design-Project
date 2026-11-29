package com.ridematch.location.geo;

import org.junit.jupiter.api.Test;

import java.util.HashSet;
import java.util.Set;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

/** Run with: cd core && mvn test */
class GeohashTest {

    @Test
    void encodesTheClassicWikipediaExample() {
        assertEquals("u4pruydqqvj", Geohash.encode(57.64911, 10.40744, 11));
    }

    @Test
    void encodesTimesSquare() {
        assertEquals("dr5ru7", Geohash.encode(40.758, -73.9855, 6));
    }

    @Test
    void longerHashIsInsideShorterOne() {
        // A prefix is a bigger box that contains the smaller one: that's why prefixes = nearby.
        String p6 = Geohash.encode(40.758, -73.9855, 6);
        String p8 = Geohash.encode(40.758, -73.9855, 8);
        assertTrue(p8.startsWith(p6));
    }

    @Test
    void boundsContainThePoint() {
        double[] b = Geohash.bounds(Geohash.encode(40.758, -73.9855, 7));
        assertTrue(b[0] <= 40.758 && 40.758 <= b[2]);
        assertTrue(b[1] <= -73.9855 && -73.9855 <= b[3]);
    }

    @Test
    void hasEightDistinctNeighbours() {
        String h = Geohash.encode(40.758, -73.9855, 6);
        Set<String> n = Geohash.neighbours(h);
        assertEquals(8, n.size());
        assertFalse(n.contains(h));
    }

    @Test
    void smallRadiusSearchStaysInsideTheThreeByThreeBlock() {
        String h = Geohash.encode(40.758, -73.9855, 6);
        Set<String> block = new HashSet<>(Geohash.neighbours(h));
        block.add(h);
        Set<String> covering = Geohash.coveringCells(40.758, -73.9855, 200, 6);
        assertTrue(block.containsAll(covering), "200 m is smaller than a cell, so cell + 8 neighbours is enough");
    }

    @Test
    void cellSizeMatchesBounds() {
        double[] b = Geohash.bounds("dr5ru7");
        double[] size = Geohash.cellSizeDeg(6);
        assertEquals(size[0], b[2] - b[0], 1e-12);
        assertEquals(size[1], b[3] - b[1], 1e-12);
    }
}
