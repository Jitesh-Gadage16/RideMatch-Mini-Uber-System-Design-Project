package com.ridematch.location.geo;

import java.util.ArrayDeque;
import java.util.ArrayList;
import java.util.Deque;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.function.Consumer;

/**
 * A point QuadTree, written from scratch. NOT thread-safe on its own (QuadTreeIndex locks it).
 *
 * THE IDEA: start with one box covering the city. When a box holds more than `capacity`
 * points, split it into 4 equal children (SW, SE, NW, NE) and push its points down.
 * When drivers leave and 4 sibling leaves hold few points again, merge them back.
 *
 *   empty suburb  -> one big box with 3 drivers   (no wasted splitting)
 *   busy Midtown  -> many tiny boxes, each <= capacity drivers
 *
 * Compared with geohash (same cell size everywhere), every leaf stays small no matter
 * how crowded the area is, so a search never has to scan one overloaded cell.
 *
 * Child order, by index: 0 = SW, 1 = SE, 2 = NW, 3 = NE
 *   index = (lat >= midLat ? 2 : 0) + (lng >= midLng ? 1 : 0)
 */
public final class QuadTree {

    public record Point(String id, double lat, double lng) {}

    /** A leaf box, for drawing. */
    public record Leaf(double minLat, double minLng, double maxLat, double maxLng, int depth, int points) {}

    private static final class Node {
        final double minLat, minLng, maxLat, maxLng;
        final int depth;
        Map<String, Point> points = new HashMap<>(); // only used while this node is a leaf
        Node[] children;                              // null while this node is a leaf

        Node(double minLat, double minLng, double maxLat, double maxLng, int depth) {
            this.minLat = minLat; this.minLng = minLng; this.maxLat = maxLat; this.maxLng = maxLng;
            this.depth = depth;
        }

        boolean isLeaf() { return children == null; }
        double midLat() { return (minLat + maxLat) / 2; }
        double midLng() { return (minLng + maxLng) / 2; }

        int childIndex(double lat, double lng) {
            return (lat >= midLat() ? 2 : 0) + (lng >= midLng() ? 1 : 0);
        }

        boolean intersects(double qMinLat, double qMinLng, double qMaxLat, double qMaxLng) {
            return qMinLat <= maxLat && qMaxLat >= minLat && qMinLng <= maxLng && qMaxLng >= minLng;
        }
    }

    private final Node root;
    private final int capacity;
    private final int maxDepth;
    private int size = 0;

    /**
     * @param capacity a leaf splits when it holds more than this many points
     * @param maxDepth stop splitting at this depth (protects against many drivers at the exact same spot)
     */
    public QuadTree(double minLat, double minLng, double maxLat, double maxLng, int capacity, int maxDepth) {
        this.root = new Node(minLat, minLng, maxLat, maxLng, 0);
        this.capacity = capacity;
        this.maxDepth = maxDepth;
    }

    /** Insert a point. Its id must not already be in the tree (remove it first to move it). */
    public void insert(Point p) {
        double lat = clampLat(p.lat()), lng = clampLng(p.lng());
        Node node = root;
        while (!node.isLeaf()) node = node.children[node.childIndex(lat, lng)];
        node.points.put(p.id(), p);
        size++;
        if (node.points.size() > capacity && node.depth < maxDepth) split(node);
    }

    /** Remove a point that was inserted at exactly this position. Returns false if not found. */
    public boolean remove(Point p) {
        double lat = clampLat(p.lat()), lng = clampLng(p.lng());
        Deque<Node> path = new ArrayDeque<>(); // remember the way down, to merge on the way up
        Node node = root;
        while (!node.isLeaf()) {
            path.push(node);
            node = node.children[node.childIndex(lat, lng)];
        }
        if (node.points.remove(p.id()) == null) return false;
        size--;
        // Walk back up: if all 4 children of a parent are leaves and together hold few
        // points, collapse them into the parent. Half the capacity leaves some room so a
        // driver crossing a border doesn't cause split/merge/split/merge flapping.
        while (!path.isEmpty()) {
            Node parent = path.pop();
            if (!tryMerge(parent)) break;
        }
        return true;
    }

    /**
     * Visit every point inside the box. Returns the number of leaves visited.
     * Whole branches whose box doesn't touch the query box are skipped: that's the speed-up.
     */
    public int query(double minLat, double minLng, double maxLat, double maxLng, Consumer<Point> visitor) {
        int[] leaves = {0};
        query(root, minLat, minLng, maxLat, maxLng, visitor, leaves);
        return leaves[0];
    }

    private void query(Node node, double minLat, double minLng, double maxLat, double maxLng,
                       Consumer<Point> visitor, int[] leaves) {
        if (!node.intersects(minLat, minLng, maxLat, maxLng)) return;
        if (node.isLeaf()) {
            leaves[0]++;
            node.points.values().forEach(visitor);
            return;
        }
        for (Node child : node.children) query(child, minLat, minLng, maxLat, maxLng, visitor, leaves);
    }

    /** All leaves, for drawing the tree on the map. Empty leaves are included. */
    public List<Leaf> leaves() {
        List<Leaf> out = new ArrayList<>();
        collectLeaves(root, out);
        return out;
    }

    private void collectLeaves(Node node, List<Leaf> out) {
        if (node.isLeaf()) {
            out.add(new Leaf(node.minLat, node.minLng, node.maxLat, node.maxLng, node.depth, node.points.size()));
            return;
        }
        for (Node child : node.children) collectLeaves(child, out);
    }

    public int size() {
        return size;
    }

    public int depth() {
        return depth(root);
    }

    private int depth(Node node) {
        if (node.isLeaf()) return node.depth;
        int max = 0;
        for (Node c : node.children) max = Math.max(max, depth(c));
        return max;
    }

    // --- split & merge -------------------------------------------------------------

    private void split(Node node) {
        double midLat = node.midLat(), midLng = node.midLng();
        int d = node.depth + 1;
        node.children = new Node[] {
                new Node(node.minLat, node.minLng, midLat, midLng, d),     // 0 SW
                new Node(node.minLat, midLng, midLat, node.maxLng, d),     // 1 SE
                new Node(midLat, node.minLng, node.maxLat, midLng, d),     // 2 NW
                new Node(midLat, midLng, node.maxLat, node.maxLng, d),     // 3 NE
        };
        Map<String, Point> old = node.points;
        node.points = null;
        for (Point p : old.values()) {
            Node child = node.children[node.childIndex(clampLat(p.lat()), clampLng(p.lng()))];
            child.points.put(p.id(), p);
        }
        // If every point landed in the same child, that child may need to split too.
        for (Node child : node.children) {
            if (child.points.size() > capacity && child.depth < maxDepth) split(child);
        }
    }

    private boolean tryMerge(Node parent) {
        int total = 0;
        for (Node c : parent.children) {
            if (!c.isLeaf()) return false;
            total += c.points.size();
        }
        if (total > capacity / 2) return false;
        Map<String, Point> merged = new HashMap<>();
        for (Node c : parent.children) merged.putAll(c.points);
        parent.children = null;
        parent.points = merged;
        return true;
    }

    private double clampLat(double lat) {
        return Math.max(root.minLat, Math.min(root.maxLat, lat));
    }

    private double clampLng(double lng) {
        return Math.max(root.minLng, Math.min(root.maxLng, lng));
    }
}
