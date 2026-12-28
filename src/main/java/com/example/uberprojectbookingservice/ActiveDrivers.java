package com.example.uberprojectbookingservice;

import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.stereotype.Component;

import java.util.Optional;

/** Drivers who are on a ride. The primary key allows each driver only one. */
@Component
class ActiveDrivers {

    private final JdbcClient db;

    ActiveDrivers(JdbcClient db) {
        this.db = db;
    }

    /** Returns false if the driver already has a ride. */
    boolean claim(Long driverId, Long bookingId) {
        return db.sql("insert ignore into active_driver (driver_id, booking_id) values (?, ?)").params(driverId, bookingId).update() == 1;
    }

    Optional<Long> bookingOf(Long driverId) {
        return db.sql("select booking_id from active_driver where driver_id = ?").param(driverId).query(Long.class).optional();
    }

    void releaseDriver(Long driverId) {
        db.sql("delete from active_driver where driver_id = ?").param(driverId).update();
    }

    void release(Long bookingId) {
        db.sql("delete from active_driver where booking_id = ?").param(bookingId).update();
    }
}
