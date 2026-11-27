/**
 * TRIP module (Phase 3).
 * The trip state machine: REQUESTED -> MATCHED -> DRIVER_ARRIVING -> IN_PROGRESS -> COMPLETED
 * (CANCELLED before IN_PROGRESS). Every transition is saved and published to trip-events.
 * Owns: Postgres tables trips, trip_events.
 */
package com.ridematch.trip;
