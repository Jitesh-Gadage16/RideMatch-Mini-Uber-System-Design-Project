package com.ridematch.location;

import java.util.ArrayList;
import java.util.Arrays;
import java.util.HashSet;
import java.util.List;
import java.util.Random;
import java.util.Set;
import java.util.stream.Collectors;

/**
 * Benchmarks indexes on the SAME synthetic data and the SAME queries.
 *
 * Data: N drivers in Midtown. 70 % spread evenly, 30 % bunched around Times Square
 * (cities are lumpy, and that's exactly where a fixed grid and a QuadTree behave differently).
 *
 * For each index: time to insert all drivers, then `queries` random searches.
 * Reported: average / p50 / p99 query time, average drivers checked, average cells visited,
 * and how many answers differ from the brute-force reference (should be 0 for our indexes).
 *
 * Plain Java, so it runs the same from the API or from a unit test.
 */
public final class IndexBenchmark {
    private IndexBenchmark() {}

    // Midtown box, the same area the simulator drives in.
    static final double MIN_LAT = 40.740, MAX_LAT = 40.775, MIN_LNG = -74.005, MAX_LNG = -73.960;
    static final double HOT_LAT = 40.758, HOT_LNG = -73.9855; // Times Square
    static final double HOT_SIGMA_DEG = 0.0015;                // ~150 m

    public record Result(String index, long drivers, double insertMs, double avgQueryUs, double p50Us,
                         double p99Us, double avgCandidatesChecked, double avgCellsVisited,
                         int mismatchesVsBruteForce) {}

    /**
     * @param indexes fresh, empty indexes. If one is named "brute-force" it's used as the reference.
     */
    public static List<Result> run(List<DriverIndex> indexes, int drivers, int queries,
                                   double radiusM, int limit, long seed) {
        Random rnd = new Random(seed);
        double[][] pts = new double[drivers][];
        for (int i = 0; i < drivers; i++) {
            if (rnd.nextDouble() < 0.3) {
                pts[i] = new double[] {HOT_LAT + rnd.nextGaussian() * HOT_SIGMA_DEG,
                        HOT_LNG + rnd.nextGaussian() * HOT_SIGMA_DEG};
            } else {
                pts[i] = new double[] {MIN_LAT + rnd.nextDouble() * (MAX_LAT - MIN_LAT),
                        MIN_LNG + rnd.nextDouble() * (MAX_LNG - MIN_LNG)};
            }
        }
        double[][] qs = new double[queries][];
        for (int i = 0; i < queries; i++) {
            qs[i] = new double[] {MIN_LAT + rnd.nextDouble() * (MAX_LAT - MIN_LAT),
                    MIN_LNG + rnd.nextDouble() * (MAX_LNG - MIN_LNG)};
        }

        // Reference answers from brute force, if present.
        DriverIndex reference = indexes.stream().filter(ix -> ix.name().equals("brute-force")).findFirst().orElse(null);
        if (reference != null && indexes.get(0) != reference) {
            throw new IllegalArgumentException("put brute-force first so the others can be compared to it");
        }
        List<Set<String>> expected = null;

        List<Result> results = new ArrayList<>();
        for (DriverIndex index : indexes) {
            long t0 = System.nanoTime();
            for (int i = 0; i < drivers; i++) index.upsert(String.format("b-%05d", i), pts[i][0], pts[i][1]);
            double insertMs = (System.nanoTime() - t0) / 1e6;

            // Warm up: let the JIT compile the hot code before we measure.
            for (int i = 0; i < Math.min(200, queries); i++) index.nearby(qs[i][0], qs[i][1], radiusM, limit);

            long[] nanos = new long[queries];
            long candidates = 0, cells = 0;
            List<Set<String>> answers = new ArrayList<>(queries);
            for (int i = 0; i < queries; i++) {
                long s = System.nanoTime();
                NearbyResult r = index.nearby(qs[i][0], qs[i][1], radiusM, limit);
                nanos[i] = System.nanoTime() - s;
                candidates += Math.max(r.candidatesChecked(), 0);
                cells += Math.max(r.cellsVisited(), 0);
                answers.add(r.drivers().stream().map(NearbyDriver::driverId).collect(Collectors.toSet()));
            }
            if (index == reference) expected = answers;

            Arrays.sort(nanos);
            double avgUs = Arrays.stream(nanos).average().orElse(0) / 1e3;
            boolean known = index.nearby(qs[0][0], qs[0][1], radiusM, limit).candidatesChecked() >= 0;
            results.add(new Result(index.name(), index.size(), round(insertMs), round(avgUs),
                    round(nanos[queries / 2] / 1e3), round(nanos[(int) (queries * 0.99)] / 1e3),
                    known ? round((double) candidates / queries) : -1,
                    known ? round((double) cells / queries) : -1,
                    expected == null || index == reference ? 0 : countMismatches(expected, answers)));
        }
        return results;
    }

    private static int countMismatches(List<Set<String>> expected, List<Set<String>> actual) {
        int n = 0;
        for (int i = 0; i < expected.size(); i++) if (!new HashSet<>(expected.get(i)).equals(actual.get(i))) n++;
        return n;
    }

    private static double round(double v) {
        return Math.round(v * 100) / 100.0;
    }
}
