/**
 * LOCATION module (Phase 1-2).
 * Consumes driver-location pings and keeps every DriverIndex up to date:
 * RedisGeoIndex (Redis), GeohashIndex and QuadTreeIndex (our own, in memory).
 * DriverIndexes picks the ACTIVE one that answers searches.
 * Algorithms live in the geo sub-package (plain Java, no Spring).
 * Owns: Redis keys drivers:geo, drivers:lastseen, bench:geo (benchmark only).
 */
package com.ridematch.location;
