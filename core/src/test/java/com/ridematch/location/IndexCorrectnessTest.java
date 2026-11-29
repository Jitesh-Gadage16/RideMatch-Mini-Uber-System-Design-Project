package com.ridematch.location;

import org.junit.jupiter.api.Test;

import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.Random;

import static org.junit.jupiter.api.Assertions.assertEquals;

/**
 * The most important test in Phase 2: our clever indexes must give EXACTLY the same
 * answers as brute force, after lots of random moves and removals (which exercises the
 * QuadTree's split and merge and the geohash cell moves).
 *
 * Run with: cd core && mvn test
 */
class IndexCorrectnessTest {

    @Test
    void geohashAndQuadTreeMatchBruteForce() {
        Random rnd = new Random(7);
        BruteForceIndex reference = new BruteForceIndex();
        List<DriverIndex> clever = List.of(new GeohashIndex(6), new GeohashIndex(7), new QuadTreeIndex(8, 18));
        List<DriverIndex> all = new ArrayList<>(clever);
        all.add(reference);
        Map<String, double[]> live = new HashMap<>();

        for (int step = 0; step < 20_000; step++) {
            String id = "d" + rnd.nextInt(2_000);
            if (rnd.nextDouble() < 0.05) {
                all.forEach(ix -> ix.remove(List.of(id)));
                live.remove(id);
                continue;
            }
            double lat, lng;
            if (rnd.nextDouble() < 0.4) { // a crowded hotspot, forces deep QuadTree splits
                lat = 40.758 + rnd.nextGaussian() * 0.001;
                lng = -73.9855 + rnd.nextGaussian() * 0.001;
            } else {
                lat = 40.74 + rnd.nextDouble() * 0.035;
                lng = -74.005 + rnd.nextDouble() * 0.045;
            }
            for (DriverIndex ix : all) ix.upsert(id, lat, lng);
            live.put(id, new double[] {lat, lng});
        }

        for (DriverIndex ix : all) assertEquals(live.size(), ix.size(), ix.name() + " size");

        for (int q = 0; q < 2_000; q++) {
            double lat = 40.74 + rnd.nextDouble() * 0.035;
            double lng = -74.005 + rnd.nextDouble() * 0.045;
            double radius = 100 + rnd.nextDouble() * 1_500;
            List<NearbyDriver> expected = reference.nearby(lat, lng, radius, 10).drivers();
            for (DriverIndex ix : clever) {
                assertEquals(expected, ix.nearby(lat, lng, radius, 10).drivers(), ix.name() + " query " + q);
            }
        }
    }

    @Test
    void quadTreeMergesBackToOneLeafWhenEmpty() {
        QuadTreeIndex qt = new QuadTreeIndex(4, 18);
        List<String> ids = new ArrayList<>();
        Random rnd = new Random(1);
        for (int i = 0; i < 500; i++) {
            String id = "d" + i;
            ids.add(id);
            qt.upsert(id, 40.758 + rnd.nextGaussian() * 0.002, -73.9855 + rnd.nextGaussian() * 0.002);
        }
        qt.remove(ids);
        assertEquals(0, qt.size());
        assertEquals(1, qt.cells().size(), "all leaves merged back into the root");
    }
}
