package com.ridematch.location;

import java.util.List;

/**
 * What a nearby search returns.
 *
 * @param drivers           nearest first, at most the requested limit
 * @param candidatesChecked how many drivers we had to measure the distance to. This is THE
 *                          number that shows how good an index is: brute force checks every
 *                          driver; a good index checks only the ones in nearby cells.
 *                          -1 when unknown (Redis does it internally).
 * @param cellsVisited      how many cells / tree leaves the search looked at (-1 if unknown)
 */
public record NearbyResult(List<NearbyDriver> drivers, int candidatesChecked, int cellsVisited) {}
