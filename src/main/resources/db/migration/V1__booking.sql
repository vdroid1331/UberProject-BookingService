-- rider_id and driver_id point to records in the entity service, so there are no foreign keys.
CREATE TABLE booking
(
    id              BIGINT      NOT NULL AUTO_INCREMENT PRIMARY KEY,
    status          VARCHAR(32) NOT NULL,
    rider_id        BIGINT      NOT NULL,
    driver_id       BIGINT      NULL,
    start_latitude  DOUBLE      NOT NULL,
    start_longitude DOUBLE      NOT NULL,
    end_latitude    DOUBLE      NOT NULL,
    end_longitude   DOUBLE      NOT NULL,
    start_time      DATETIME(6) NULL,
    end_time        DATETIME(6) NULL,
    total_distance  BIGINT      NULL,
    created_at      DATETIME(6) NOT NULL,
    updated_at      DATETIME(6) NOT NULL,
    INDEX idx_booking_rider (rider_id),
    INDEX idx_booking_driver (driver_id)
);
