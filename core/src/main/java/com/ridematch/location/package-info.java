/**
 * LOCATION module (Phase 1-2).
 * Consumes driver-location pings and keeps the DriverIndex up to date
 * (RedisGeoIndex, then our own GeohashIndex and QuadTreeIndex).
 * Owns: Redis keys drivers:geo, cell:{geohash6}.
 */
package com.ridematch.location;
