-- Every price list that ever counted. fare_rule has the current one.
ALTER TABLE fare_rule ADD version INT NOT NULL DEFAULT 1;
CREATE TABLE fare_rule_history
(
    city             VARCHAR(64)  NOT NULL,
    car_type         VARCHAR(32)  NOT NULL,
    version          INT          NOT NULL,
    base_paise       BIGINT       NOT NULL,
    per_km_paise     BIGINT       NOT NULL,
    per_minute_paise BIGINT       NOT NULL,
    minimum_paise    BIGINT       NOT NULL,
    changed_by       BIGINT       NULL,
    note             VARCHAR(500) NULL,
    created_at       DATETIME(6)  NOT NULL,
    PRIMARY KEY (city, car_type, version)
);
INSERT INTO fare_rule_history
SELECT city, car_type, version, base_paise, per_km_paise, per_minute_paise, minimum_paise, NULL, 'First prices', UTC_TIMESTAMP(6) FROM fare_rule;

-- When staff take a ride away from its driver, the search starts again with this attempt
ALTER TABLE booking
    ADD first_attempt INT NOT NULL DEFAULT 1,
    ADD INDEX idx_booking_created (created_at);

ALTER TABLE booking_status_history
    ADD driver_id BIGINT       NULL,
    ADD note      VARCHAR(500) NULL;
