-- What is booked, and what belongs to the special kinds
ALTER TABLE booking
    ADD service        VARCHAR(16)   NOT NULL DEFAULT 'RIDE',
    ADD stops          VARCHAR(4000) NULL,
    ADD next_stop      INT           NOT NULL DEFAULT 0,
    ADD scheduled_for  DATETIME(6)   NULL,
    ADD seats          INT           NOT NULL DEFAULT 1,
    ADD pool_id        BIGINT        NULL,
    ADD rental_hours   INT           NULL,
    ADD discount_paise BIGINT        NOT NULL DEFAULT 0,
    ADD surge_percent  INT           NOT NULL DEFAULT 100,
    ADD business_id    BIGINT        NULL,
    ADD INDEX idx_booking_pool (pool_id),
    ADD INDEX idx_booking_business (business_id, rider_id, created_at);

CREATE TABLE parcel
(
    booking_id      BIGINT       NOT NULL PRIMARY KEY,
    recipient_name  VARCHAR(100) NOT NULL,
    recipient_phone VARCHAR(20)  NOT NULL,
    description     VARCHAR(255) NOT NULL,
    delivery_code   CHAR(4)      NOT NULL,
    CONSTRAINT fk_parcel_booking FOREIGN KEY (booking_id) REFERENCES booking (id)
);

-- Every service has its own price list
ALTER TABLE fare_rule
    ADD service VARCHAR(16) NOT NULL DEFAULT 'RIDE' AFTER city,
    DROP PRIMARY KEY,
    ADD PRIMARY KEY (city, service, car_type);
ALTER TABLE fare_rule_history
    ADD service VARCHAR(16) NOT NULL DEFAULT 'RIDE' AFTER city,
    DROP PRIMARY KEY,
    ADD PRIMARY KEY (city, service, car_type, version);
INSERT INTO fare_rule (city, service, car_type, base_paise, per_km_paise, per_minute_paise, minimum_paise)
SELECT city, 'POOL', car_type, base_paise * 70 DIV 100, per_km_paise * 70 DIV 100, per_minute_paise * 70 DIV 100, minimum_paise * 70 DIV 100
FROM fare_rule WHERE service = 'RIDE' AND car_type IN ('HATCHBACK', 'SEDAN');
INSERT INTO fare_rule (city, service, car_type, base_paise, per_km_paise, per_minute_paise, minimum_paise)
SELECT city, 'PARCEL', car_type, base_paise * 90 DIV 100, per_km_paise * 90 DIV 100, per_minute_paise * 90 DIV 100, minimum_paise * 90 DIV 100
FROM fare_rule WHERE service = 'RIDE' AND car_type IN ('HATCHBACK', 'SUV');
INSERT INTO fare_rule (city, service, car_type, base_paise, per_km_paise, per_minute_paise, minimum_paise)
SELECT city, 'INTERCITY', car_type, base_paise * 5, per_km_paise * 95 DIV 100, per_minute_paise * 50 DIV 100, minimum_paise * 8
FROM fare_rule WHERE service = 'RIDE';
-- An hour of a rental includes ten kilometres
INSERT INTO fare_rule (city, service, car_type, base_paise, per_km_paise, per_minute_paise, minimum_paise)
SELECT city, 'RENTAL', car_type, base_paise, per_km_paise, per_minute_paise, minimum_paise
FROM fare_rule WHERE service = 'RIDE';
INSERT INTO fare_rule_history (city, service, car_type, version, base_paise, per_km_paise, per_minute_paise, minimum_paise, note, created_at)
SELECT city, service, car_type, version, base_paise, per_km_paise, per_minute_paise, minimum_paise, 'First prices', UTC_TIMESTAMP(6)
FROM fare_rule WHERE service <> 'RIDE';

ALTER TABLE city ADD max_surge_percent INT NOT NULL DEFAULT 200;

ALTER TABLE fare_quote
    ADD service          VARCHAR(16)   NOT NULL DEFAULT 'RIDE',
    ADD stops            VARCHAR(4000) NULL,
    ADD scheduled_for    DATETIME(6)   NULL,
    ADD seats            INT           NOT NULL DEFAULT 1,
    ADD rental_hours     INT           NULL,
    ADD surge_percent    INT           NOT NULL DEFAULT 100,
    ADD surge_paise      BIGINT        NOT NULL DEFAULT 0,
    ADD fees_paise       BIGINT        NOT NULL DEFAULT 0,
    ADD extra_paise      BIGINT        NOT NULL DEFAULT 0,
    ADD discount_paise   BIGINT        NOT NULL DEFAULT 0,
    ADD promo_code       VARCHAR(20)   NULL,
    -- Only for the new price of a trip that is changed. It counts for that version of the ride.
    ADD booking_id       BIGINT        NULL,
    ADD booking_revision INT           NULL;

-- Areas with their own rules. The area is a JSON list of points.
CREATE TABLE zone
(
    id               BIGINT        NOT NULL AUTO_INCREMENT PRIMARY KEY,
    name             VARCHAR(100)  NOT NULL,
    type             VARCHAR(16)   NOT NULL,
    area             VARCHAR(8000) NOT NULL,
    pickup_fee_paise BIGINT        NOT NULL DEFAULT 0,
    active           BIT(1)        NOT NULL DEFAULT 1,
    CONSTRAINT uc_zone_name UNIQUE (name)
);
INSERT INTO zone (name, type, area, pickup_fee_paise) VALUES
    ('Delhi Airport', 'AIRPORT', '[{"latitude":28.575,"longitude":77.075},{"latitude":28.575,"longitude":77.13},{"latitude":28.54,"longitude":77.13},{"latitude":28.54,"longitude":77.075}]', 10000),
    ('Mumbai Airport', 'AIRPORT', '[{"latitude":19.105,"longitude":72.845},{"latitude":19.105,"longitude":72.885},{"latitude":19.078,"longitude":72.885},{"latitude":19.078,"longitude":72.845}]', 10000),
    ('Bengaluru Airport', 'AIRPORT', '[{"latitude":13.22,"longitude":77.67},{"latitude":13.22,"longitude":77.735},{"latitude":13.18,"longitude":77.735},{"latitude":13.18,"longitude":77.67}]', 10000);

-- How often a driver says yes, between 0 and 1. New answers count more than old ones.
CREATE TABLE driver_score
(
    driver_id  BIGINT NOT NULL PRIMARY KEY,
    acceptance DOUBLE NOT NULL,
    offers     INT    NOT NULL
);
ALTER TABLE ride_offer ADD eta_seconds BIGINT NULL;

-- Rides that one car does together. The version changes with every stop, so a plan made for an old one is refused.
CREATE TABLE pool
(
    id         BIGINT      NOT NULL AUTO_INCREMENT PRIMARY KEY,
    driver_id  BIGINT      NOT NULL,
    car_type   VARCHAR(32) NOT NULL,
    open       BIT(1)      NOT NULL DEFAULT 1,
    version    INT         NOT NULL DEFAULT 1,
    created_at DATETIME(6) NOT NULL,
    INDEX idx_pool_open (open, car_type)
);
CREATE TABLE pool_stop
(
    pool_id    BIGINT      NOT NULL,
    booking_id BIGINT      NOT NULL,
    kind       VARCHAR(16) NOT NULL,
    position   INT         NOT NULL,
    latitude   DOUBLE      NOT NULL,
    longitude  DOUBLE      NOT NULL,
    latest_at  DATETIME(6) NOT NULL,
    done       BIT(1)      NOT NULL DEFAULT 0,
    PRIMARY KEY (booking_id, kind),
    CONSTRAINT fk_pool_stop_pool FOREIGN KEY (pool_id) REFERENCES pool (id),
    INDEX idx_pool_stop_pool (pool_id, position)
);

-- With a rider_id only that rider can use it
CREATE TABLE promo
(
    id                 BIGINT       NOT NULL AUTO_INCREMENT PRIMARY KEY,
    code               VARCHAR(20)  NOT NULL,
    description        VARCHAR(255) NOT NULL,
    percent            INT          NOT NULL DEFAULT 0,
    flat_paise         BIGINT       NOT NULL DEFAULT 0,
    max_discount_paise BIGINT       NOT NULL,
    min_fare_paise     BIGINT       NOT NULL DEFAULT 0,
    city               VARCHAR(64)  NULL,
    service            VARCHAR(16)  NULL,
    first_ride_only    BIT(1)       NOT NULL DEFAULT 0,
    max_uses           INT          NULL,
    uses_per_rider     INT          NOT NULL DEFAULT 1,
    starts_at          DATETIME(6)  NOT NULL,
    ends_at            DATETIME(6)  NOT NULL,
    active             BIT(1)       NOT NULL DEFAULT 1,
    rider_id           BIGINT       NULL,
    created_at         DATETIME(6)  NOT NULL,
    CONSTRAINT uc_promo_code UNIQUE (code),
    CONSTRAINT ck_promo_value CHECK (percent BETWEEN 0 AND 100 AND flat_paise >= 0 AND percent + flat_paise > 0),
    INDEX idx_promo_rider (rider_id)
);
CREATE TABLE promo_use
(
    booking_id     BIGINT      NOT NULL PRIMARY KEY,
    promo_id       BIGINT      NOT NULL,
    rider_id       BIGINT      NOT NULL,
    discount_paise BIGINT      NOT NULL,
    created_at     DATETIME(6) NOT NULL,
    CONSTRAINT fk_promo_use_booking FOREIGN KEY (booking_id) REFERENCES booking (id),
    CONSTRAINT fk_promo_use_promo FOREIGN KEY (promo_id) REFERENCES promo (id),
    INDEX idx_promo_use_rider (promo_id, rider_id)
);
CREATE TABLE referral_code
(
    rider_id BIGINT      NOT NULL PRIMARY KEY,
    code     VARCHAR(20) NOT NULL,
    CONSTRAINT uc_referral_code UNIQUE (code)
);
CREATE TABLE referral
(
    rider_id    BIGINT      NOT NULL PRIMARY KEY,
    referrer_id BIGINT      NOT NULL,
    created_at  DATETIME(6) NOT NULL,
    rewarded_at DATETIME(6) NULL,
    INDEX idx_referral_referrer (referrer_id)
);

-- Links to follow a ride. Only a hash is kept, so nobody can take a working link from here.
CREATE TABLE ride_share
(
    token_hash CHAR(64)    NOT NULL PRIMARY KEY,
    booking_id BIGINT      NOT NULL,
    created_at DATETIME(6) NOT NULL,
    CONSTRAINT fk_ride_share_booking FOREIGN KEY (booking_id) REFERENCES booking (id)
);
CREATE TABLE sos_alert
(
    id         BIGINT       NOT NULL AUTO_INCREMENT PRIMARY KEY,
    booking_id BIGINT       NOT NULL,
    raised_by  VARCHAR(16)  NOT NULL,
    latitude   DOUBLE       NULL,
    longitude  DOUBLE       NULL,
    created_at DATETIME(6)  NOT NULL,
    handled_at DATETIME(6)  NULL,
    handled_by BIGINT       NULL,
    note       VARCHAR(500) NULL,
    CONSTRAINT fk_sos_alert_booking FOREIGN KEY (booking_id) REFERENCES booking (id),
    INDEX idx_sos_alert_handled (handled_at)
);
CREATE TABLE ride_message
(
    id         BIGINT       NOT NULL AUTO_INCREMENT PRIMARY KEY,
    booking_id BIGINT       NOT NULL,
    sender     VARCHAR(16)  NOT NULL,
    body       VARCHAR(500) NOT NULL,
    created_at DATETIME(6)  NOT NULL,
    CONSTRAINT fk_ride_message_booking FOREIGN KEY (booking_id) REFERENCES booking (id),
    INDEX idx_ride_message_created (created_at)
);
