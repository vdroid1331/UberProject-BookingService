package com.example.uberprojectbookingservice;

import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.stereotype.Component;

import java.util.Optional;

/** Riders and drivers who are on a ride. The primary keys allow each of them only one. */
@Component
class ActiveRides {

    private final JdbcClient db;

    ActiveRides(JdbcClient db) {
        this.db = db;
    }

    /** Returns false if the rider already has a ride. */
    boolean claimRider(Long riderId, Long bookingId) {
        return db.sql("insert ignore into active_rider (rider_id, booking_id) values (?, ?)").params(riderId, bookingId).update() == 1;
    }

    /** Returns false if the driver already has a ride. */
    boolean claimDriver(Long driverId, Long bookingId) {
        return db.sql("insert ignore into active_driver (driver_id, booking_id) values (?, ?)").params(driverId, bookingId).update() == 1;
    }

    Optional<Long> bookingOf(Long driverId) {
        return db.sql("select booking_id from active_driver where driver_id = ?").param(driverId).query(Long.class).optional();
    }

    void releaseDriver(Long driverId) {
        db.sql("delete from active_driver where driver_id = ?").param(driverId).update();
    }

    /** To another ride of the same pool. */
    void moveDriver(Long driverId, Long bookingId) {
        db.sql("update active_driver set booking_id = ? where driver_id = ?").params(bookingId, driverId).update();
    }

    void releaseRider(Long bookingId) {
        db.sql("delete from active_rider where booking_id = ?").param(bookingId).update();
    }
}
