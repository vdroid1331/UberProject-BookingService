-- Events are saved with the change they describe and sent to Kafka afterwards.
CREATE TABLE outbox
(
    id         BIGINT       NOT NULL AUTO_INCREMENT PRIMARY KEY,
    topic      VARCHAR(128) NOT NULL,
    event_key  VARCHAR(128) NOT NULL,
    payload    TEXT         NOT NULL,
    created_at DATETIME(6)  NOT NULL,
    sent_at    DATETIME(6)  NULL,
    INDEX idx_outbox_sent (sent_at, id)
);

-- Events that were already handled, because Kafka can deliver one twice.
CREATE TABLE processed_event
(
    event_id     VARCHAR(64) NOT NULL PRIMARY KEY,
    processed_at DATETIME(6) NOT NULL,
    INDEX idx_processed_event_time (processed_at)
);

-- A driver can have one ride at a time. The primary key guarantees it.
CREATE TABLE active_driver
(
    driver_id  BIGINT NOT NULL PRIMARY KEY,
    booking_id BIGINT NOT NULL,
    INDEX idx_active_driver_booking (booking_id),
    CONSTRAINT fk_active_driver_booking FOREIGN KEY (booking_id) REFERENCES booking (id)
);

ALTER TABLE booking
    ADD car_type       VARCHAR(32) NULL,
    ADD attempt        INT         NOT NULL DEFAULT 1,
    ADD match_deadline DATETIME(6) NULL,
    ADD revision       INT         NOT NULL DEFAULT 1,
    ADD INDEX idx_booking_matching (status, match_deadline);

ALTER TABLE ride_offer
    ADD attempt  INT    NOT NULL DEFAULT 1,
    ADD declined BIT(1) NOT NULL DEFAULT 0;

-- Rides from before matching used events
UPDATE booking SET status = 'NO_DRIVER_FOUND' WHERE status = 'ASSIGNING_DRIVER';
UPDATE booking SET status = 'DRIVER_ASSIGNED' WHERE status = 'SCHEDULED';
