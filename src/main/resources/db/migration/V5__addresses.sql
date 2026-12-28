-- What the rider saw when they chose the places
ALTER TABLE fare_quote
    ADD start_address VARCHAR(255) NULL,
    ADD end_address   VARCHAR(255) NULL;
ALTER TABLE booking
    ADD start_address VARCHAR(255) NULL,
    ADD end_address   VARCHAR(255) NULL;
