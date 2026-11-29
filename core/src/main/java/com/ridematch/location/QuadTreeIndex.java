package com.ridematch.location;

import com.ridematch.location.geo.GeoMath;
import com.ridematch.location.geo.TopK;
import com.ridematch.location.geo.QuadTree;

import java.util.ArrayList;
import java.util.Collection;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.concurrent.locks.ReentrantReadWriteLock;

/**
 * Our own QuadTree index (in memory).
 *
 * upsert: remove the driver's old point from the tree, insert the new one. The tree splits
 *         crowded leaves and merges emptied ones by itself.
 * nearby: ask the tree for points inside the circle's bounding box (whole branches that
 *         don't touch the box are skipped), then measure exact distances and sort.
 *
 * Thread safety: a tree that splits and merges can't be safely changed by two threads at
 * once, so we use a read-write lock: many searches can run together, but a write (upsert /
 * remove) gets the tree to itself. Writes are tiny, so this is fine at our scale.
 */
public class QuadTreeIndex implements DriverIndex {


    // Roughly the five boroughs of New York City. Points outside are clamped to the edge.
    public static final double NYC_MIN_LAT = 40.49, NYC_MIN_LNG = -74.27;
    public static final double NYC_MAX_LAT = 40.92, NYC_MAX_LNG = -73.68;

    private final int capacity;
    private final QuadTree tree;
    private final Map<String, QuadTree.Point> positions = new HashMap<>();
    private final ReentrantReadWriteLock lock = new ReentrantReadWriteLock();

    public QuadTreeIndex(int capacity, int maxDepth) {
        this.capacity = capacity;
        this.tree = new QuadTree(NYC_MIN_LAT, NYC_MIN_LNG, NYC_MAX_LAT, NYC_MAX_LNG, capacity, maxDepth);
    }

    @Override
    public void upsert(String driverId, double lat, double lng) {
        QuadTree.Point next = new QuadTree.Point(driverId, lat, lng);
        lock.writeLock().lock();
        try {
            QuadTree.Point old = positions.put(driverId, next);
            if (old != null) tree.remove(old);
            tree.insert(next);
        } finally {
            lock.writeLock().unlock();
        }
    }

    @Override
    public void remove(Collection<String> driverIds) {
        lock.writeLock().lock();
        try {
            for (String id : driverIds) {
                QuadTree.Point old = positions.remove(id);
                if (old != null) tree.remove(old);
            }
        } finally {
            lock.writeLock().unlock();
        }
    }

    @Override
    public NearbyResult nearby(double lat, double lng, double radiusM, int limit) {
        double[] box = GeoMath.boundingBox(lat, lng, radiusM);
        TopK<NearbyDriver> best = new TopK<>(limit, NearbyDriver.BY_DISTANCE);
        int[] checked = {0};
        int leaves;
        lock.readLock().lock();
        try {
            leaves = tree.query(box[0], box[1], box[2], box[3], p -> {
                checked[0]++;
                double d = GeoMath.distanceM(lat, lng, p.lat(), p.lng());
                if (d <= radiusM) best.offer(new NearbyDriver(p.id(), p.lat(), p.lng(), Math.round(d * 10) / 10.0));
            });
        } finally {
            lock.readLock().unlock();
        }
        return new NearbyResult(best.sorted(), checked[0], leaves);
    }

    @Override
    public long size() {
        lock.readLock().lock();
        try {
            return positions.size();
        } finally {
            lock.readLock().unlock();
        }
    }

    @Override
    public String name() {
        return "quadtree-" + capacity;
    }

    @Override
    public List<IndexCell> cells() {
        lock.readLock().lock();
        try {
            List<IndexCell> out = new ArrayList<>();
            for (QuadTree.Leaf l : tree.leaves()) {
                out.add(new IndexCell("depth " + l.depth(), l.minLat(), l.minLng(), l.maxLat(), l.maxLng(), l.points()));
            }
            return out;
        } finally {
            lock.readLock().unlock();
        }
    }

    public int depth() {
        lock.readLock().lock();
        try {
            return tree.depth();
        } finally {
            lock.readLock().unlock();
        }
    }
}
