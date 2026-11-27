/**
 * MATCHING module (Phase 3).
 * Consumes ride-requests, asks the DriverIndex for nearby drivers, ranks by ETA,
 * locks one driver (SET NX EX) and sends an offer; on timeout tries the next.
 * Owns: Redis keys driver:lock:{id}, driver:{id}:status.
 */
package com.ridematch.matching;
