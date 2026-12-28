-- Which drivers a ride was offered to. Only they can accept it.
CREATE TABLE ride_offer
(
    booking_id BIGINT      NOT NULL,
    driver_id  BIGINT      NOT NULL,
    created_at DATETIME(6) NOT NULL,
    PRIMARY KEY (booking_id, driver_id),
    CONSTRAINT fk_ride_offer_booking FOREIGN KEY (booking_id) REFERENCES booking (id)
);
