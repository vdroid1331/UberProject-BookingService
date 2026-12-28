package com.example.uberprojectbookingservice;

import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.stereotype.Component;
import org.springframework.transaction.annotation.Transactional;

import java.util.List;

/** Remembers which drivers a ride was offered to. */
@Component
class RideOffers {

    private final JdbcClient db;

    RideOffers(JdbcClient db) {
        this.db = db;
    }

    @Transactional
    public void save(Long bookingId, List<Long> driverIds) {
        for (Long driverId : driverIds) {
            db.sql("insert ignore into ride_offer (booking_id, driver_id, created_at) values (?, ?, utc_timestamp(6))").params(bookingId, driverId).update();
        }
    }

    public boolean exists(Long bookingId, Long driverId) {
        return db.sql("select count(*) from ride_offer where booking_id = ? and driver_id = ?").params(bookingId, driverId).query(Long.class).single() > 0;
    }
}
