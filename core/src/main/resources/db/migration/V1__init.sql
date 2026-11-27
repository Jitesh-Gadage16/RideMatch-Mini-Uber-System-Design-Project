-- RideMatch schema v1. Flyway runs this once on first start.
-- Rule: only the Trip module writes trips / trip_events.

CREATE TABLE users (
    id          BIGSERIAL PRIMARY KEY,
    name        VARCHAR(100) NOT NULL,
    role        VARCHAR(10)  NOT NULL CHECK (role IN ('RIDER', 'DRIVER')),
    created_at  TIMESTAMPTZ  NOT NULL DEFAULT now()
);

CREATE TABLE drivers (
    id          BIGSERIAL PRIMARY KEY,
    user_id     BIGINT       NOT NULL UNIQUE REFERENCES users(id),
    vehicle     VARCHAR(100) NOT NULL,
    status      VARCHAR(20)  NOT NULL DEFAULT 'OFFLINE'
                CHECK (status IN ('OFFLINE', 'AVAILABLE', 'OFFERED', 'ON_TRIP'))
);

CREATE TABLE trips (
    id                BIGSERIAL PRIMARY KEY,
    rider_id          BIGINT        NOT NULL REFERENCES users(id),
    driver_id         BIGINT        REFERENCES drivers(id),
    status            VARCHAR(20)   NOT NULL
                      CHECK (status IN ('REQUESTED', 'MATCHED', 'DRIVER_ARRIVING',
                                        'IN_PROGRESS', 'COMPLETED', 'CANCELLED')),
    pickup_lat        DOUBLE PRECISION NOT NULL,
    pickup_lng        DOUBLE PRECISION NOT NULL,
    drop_lat          DOUBLE PRECISION NOT NULL,
    drop_lng          DOUBLE PRECISION NOT NULL,
    pickup_geohash    VARCHAR(12)   NOT NULL,
    eta_seconds       INTEGER,
    surge_multiplier  NUMERIC(3,2)  NOT NULL DEFAULT 1.00,
    fare_estimate     NUMERIC(8,2),
    version           BIGINT        NOT NULL DEFAULT 0,   -- optimistic locking (@Version)
    requested_at      TIMESTAMPTZ   NOT NULL DEFAULT now(),
    matched_at        TIMESTAMPTZ,
    completed_at      TIMESTAMPTZ
);

CREATE INDEX idx_trips_status ON trips(status);
CREATE INDEX idx_trips_driver ON trips(driver_id);

CREATE TABLE trip_events (
    id           BIGSERIAL PRIMARY KEY,
    trip_id      BIGINT      NOT NULL REFERENCES trips(id),
    from_status  VARCHAR(20),
    to_status    VARCHAR(20) NOT NULL,
    at           TIMESTAMPTZ NOT NULL DEFAULT now()
);

CREATE INDEX idx_trip_events_trip ON trip_events(trip_id);

-- Seed: one rider and three drivers so Phase 1 has data to work with.
INSERT INTO users (name, role) VALUES
    ('Test Rider', 'RIDER'),
    ('Driver One', 'DRIVER'),
    ('Driver Two', 'DRIVER'),
    ('Driver Three', 'DRIVER');

INSERT INTO drivers (user_id, vehicle) VALUES
    (2, 'Toyota Camry'),
    (3, 'Honda Accord'),
    (4, 'Tesla Model 3');
