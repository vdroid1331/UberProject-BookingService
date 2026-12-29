-- A city has one currency. Amounts are whole numbers of its smallest unit: paise, fils or pence.
ALTER TABLE city ADD currency VARCHAR(3) NOT NULL DEFAULT 'INR';
ALTER TABLE fare_quote ADD currency VARCHAR(3) NOT NULL DEFAULT 'INR';
ALTER TABLE booking ADD currency VARCHAR(3) NOT NULL DEFAULT 'INR';

-- Empty for the reward of a rider, which is worth something in every currency
ALTER TABLE promo ADD currency VARCHAR(3) NULL;
UPDATE promo SET currency = 'INR';

INSERT INTO city (name, latitude, longitude, radius_km, currency) VALUES
    ('Dubai', 25.2048, 55.2708, 50, 'AED'),
    ('London', 51.5074, -0.1278, 35, 'GBP');

INSERT INTO fare_rule (city, service, car_type, base_paise, per_km_paise, per_minute_paise, minimum_paise) VALUES
    ('Dubai', 'RIDE', 'HATCHBACK', 500, 180, 40, 1200),
    ('Dubai', 'RIDE', 'SEDAN', 700, 210, 50, 1500),
    ('Dubai', 'RIDE', 'COMPACT_SUV', 800, 240, 55, 1800),
    ('Dubai', 'RIDE', 'SUV', 1000, 300, 70, 2200),
    ('Dubai', 'RIDE', 'XL', 1300, 360, 85, 2800),
    ('London', 'RIDE', 'HATCHBACK', 250, 110, 15, 500),
    ('London', 'RIDE', 'SEDAN', 300, 130, 18, 650),
    ('London', 'RIDE', 'COMPACT_SUV', 350, 150, 20, 750),
    ('London', 'RIDE', 'SUV', 450, 180, 25, 950),
    ('London', 'RIDE', 'XL', 550, 220, 30, 1200);

-- The other services cost the same part of a ride as in the other cities
INSERT INTO fare_rule (city, service, car_type, base_paise, per_km_paise, per_minute_paise, minimum_paise)
SELECT r.city, s.service, r.car_type, r.base_paise * s.base DIV 100, r.per_km_paise * s.per_km DIV 100, r.per_minute_paise * s.per_minute DIV 100, r.minimum_paise * s.minimum DIV 100
FROM fare_rule r
         JOIN (SELECT 'POOL' AS service, 'HATCHBACK,SEDAN' AS cars, 70 AS base, 70 AS per_km, 70 AS per_minute, 70 AS minimum
               UNION SELECT 'PARCEL', 'HATCHBACK,SUV', 90, 90, 90, 90
               UNION SELECT 'INTERCITY', 'HATCHBACK,SEDAN,COMPACT_SUV,SUV,XL', 500, 95, 50, 800
               UNION SELECT 'RENTAL', 'HATCHBACK,SEDAN,COMPACT_SUV,SUV,XL', 100, 100, 100, 100) s ON FIND_IN_SET(r.car_type, s.cars)
WHERE r.city IN ('Dubai', 'London') AND r.service = 'RIDE';

INSERT INTO fare_rule_history (city, service, car_type, version, base_paise, per_km_paise, per_minute_paise, minimum_paise, note, created_at)
SELECT city, service, car_type, version, base_paise, per_km_paise, per_minute_paise, minimum_paise, 'First prices', UTC_TIMESTAMP(6)
FROM fare_rule WHERE city IN ('Dubai', 'London');

INSERT INTO zone (name, type, area, pickup_fee_paise) VALUES
    ('Dubai Airport', 'AIRPORT', '[{"latitude":25.268,"longitude":55.335},{"latitude":25.268,"longitude":55.395},{"latitude":25.235,"longitude":55.395},{"latitude":25.235,"longitude":55.335}]', 2000),
    ('Heathrow Airport', 'AIRPORT', '[{"latitude":51.482,"longitude":-0.49},{"latitude":51.482,"longitude":-0.42},{"latitude":51.455,"longitude":-0.42},{"latitude":51.455,"longitude":-0.49}]', 500);
