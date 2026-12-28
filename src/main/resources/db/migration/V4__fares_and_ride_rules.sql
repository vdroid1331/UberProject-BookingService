-- All amounts are whole paise.
CREATE TABLE city
(
    name      VARCHAR(64) NOT NULL PRIMARY KEY,
    latitude  DOUBLE      NULL,
    longitude DOUBLE      NULL,
    radius_km DOUBLE      NULL
);

INSERT INTO city VALUES
    ('Delhi', 28.6139, 77.2090, 50),
    ('Mumbai', 19.0760, 72.8777, 45),
    ('Bengaluru', 12.9716, 77.5946, 40),
    ('Elsewhere', NULL, NULL, NULL);

CREATE TABLE fare_rule
(
    city             VARCHAR(64) NOT NULL,
    car_type         VARCHAR(32) NOT NULL,
    base_paise       BIGINT      NOT NULL,
    per_km_paise     BIGINT      NOT NULL,
    per_minute_paise BIGINT      NOT NULL,
    minimum_paise    BIGINT      NOT NULL,
    PRIMARY KEY (city, car_type),
    CONSTRAINT fk_fare_rule_city FOREIGN KEY (city) REFERENCES city (name)
);

INSERT INTO fare_rule VALUES
    ('Elsewhere', 'HATCHBACK', 3000, 1000, 100, 6000),
    ('Elsewhere', 'SEDAN', 4000, 1200, 120, 8000),
    ('Elsewhere', 'COMPACT_SUV', 5000, 1400, 140, 10000),
    ('Elsewhere', 'SUV', 6000, 1700, 170, 12000),
    ('Elsewhere', 'XL', 8000, 2000, 200, 15000);
INSERT INTO fare_rule
SELECT c.name, r.car_type, r.base_paise * c.factor DIV 100, r.per_km_paise * c.factor DIV 100,
       r.per_minute_paise * c.factor DIV 100, r.minimum_paise * c.factor DIV 100
FROM fare_rule r
         JOIN (SELECT 'Delhi' AS name, 110 AS factor UNION SELECT 'Mumbai', 125 UNION SELECT 'Bengaluru', 120) c;

-- The price a rider was shown. It cannot change after booking.
CREATE TABLE fare_quote
(
    id               BIGINT      NOT NULL AUTO_INCREMENT PRIMARY KEY,
    rider_id         BIGINT      NOT NULL,
    city             VARCHAR(64) NOT NULL,
    car_type         VARCHAR(32) NOT NULL,
    start_latitude   DOUBLE      NOT NULL,
    start_longitude  DOUBLE      NOT NULL,
    end_latitude     DOUBLE      NOT NULL,
    end_longitude    DOUBLE      NOT NULL,
    meters           BIGINT      NOT NULL,
    seconds          BIGINT      NOT NULL,
    estimated        BIT(1)      NOT NULL,
    base_paise       BIGINT      NOT NULL,
    distance_paise   BIGINT      NOT NULL,
    time_paise       BIGINT      NOT NULL,
    adjustment_paise BIGINT      NOT NULL,
    total_paise      BIGINT      NOT NULL,
    created_at       DATETIME(6) NOT NULL,
    expires_at       DATETIME(6) NOT NULL,
    INDEX idx_fare_quote_expiry (expires_at)
);

ALTER TABLE booking
    ADD quote_id                BIGINT      NULL,
    ADD fare_paise              BIGINT      NULL,
    ADD payment_method          VARCHAR(32) NULL,
    ADD payment_status          VARCHAR(32) NULL,
    ADD refunded_paise          BIGINT      NOT NULL DEFAULT 0,
    ADD start_code              CHAR(4)     NULL,
    ADD start_code_failures     INT         NOT NULL DEFAULT 0,
    ADD start_code_locked_until DATETIME(6) NULL,
    ADD assigned_at             DATETIME(6) NULL,
    ADD arrived_at              DATETIME(6) NULL,
    ADD cancelled_by            VARCHAR(32) NULL,
    ADD cancel_reason           VARCHAR(32) NULL,
    ADD cancellation_fee_paise  BIGINT      NULL,
    ADD CONSTRAINT uc_booking_quote UNIQUE (quote_id),
    ADD CONSTRAINT fk_booking_quote FOREIGN KEY (quote_id) REFERENCES fare_quote (id);

CREATE TABLE booking_status_history
(
    id         BIGINT      NOT NULL AUTO_INCREMENT PRIMARY KEY,
    booking_id BIGINT      NOT NULL,
    status     VARCHAR(32) NOT NULL,
    changed_by VARCHAR(32) NOT NULL,
    created_at DATETIME(6) NOT NULL,
    CONSTRAINT fk_booking_status_history FOREIGN KEY (booking_id) REFERENCES booking (id)
);

-- A rider can have one open ride at a time, like a driver.
CREATE TABLE active_rider
(
    rider_id   BIGINT NOT NULL PRIMARY KEY,
    booking_id BIGINT NOT NULL,
    INDEX idx_active_rider_booking (booking_id),
    CONSTRAINT fk_active_rider_booking FOREIGN KEY (booking_id) REFERENCES booking (id)
);
INSERT INTO active_rider
SELECT rider_id, MAX(id) FROM booking WHERE status IN ('REQUESTED', 'DRIVER_ASSIGNED', 'CAB_ARRIVED', 'IN_RIDE') GROUP BY rider_id;
