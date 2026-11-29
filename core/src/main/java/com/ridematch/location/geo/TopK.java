package com.ridematch.location.geo;

import java.util.ArrayList;
import java.util.Comparator;
import java.util.List;
import java.util.PriorityQueue;

/**
 * Keeps only the k smallest items seen so far, using a max-heap of size k.
 *
 * Why: a search may find 2,000 drivers inside the radius, but we only want the nearest 5.
 * Sorting all 2,000 costs O(m log m). With a heap of size 5:
 *   - the heap's top is the WORST of the current best 5
 *   - a new item that beats it replaces it; anything else is thrown away in O(1)
 * Total O(m log k), and only k items are kept. (Classic "k closest points" interview problem.)
 */
public final class TopK<T> {
    private final int k;
    private final Comparator<T> order;
    private final PriorityQueue<T> heap; // reversed order = max-heap: worst of the best on top

    public TopK(int k, Comparator<T> order) {
        this.k = k;
        this.order = order;
        this.heap = new PriorityQueue<>(Math.max(1, k + 1), order.reversed());
    }

    public void offer(T item) {
        if (k <= 0) return;
        if (heap.size() < k) {
            heap.add(item);
        } else if (order.compare(item, heap.peek()) < 0) {
            heap.poll();
            heap.add(item);
        }
    }

    /** The kept items, best first. */
    public List<T> sorted() {
        List<T> out = new ArrayList<>(heap);
        out.sort(order);
        return out;
    }
}
