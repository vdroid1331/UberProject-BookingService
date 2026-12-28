package com.example.uberprojectbookingservice;

import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.stereotype.Component;

import java.util.List;

/** Remembers which drivers a ride was offered to, and what they said. */
@Component
class RideOffers {

    private final JdbcClient db;

    RideOffers(JdbcClient db) {
        this.db = db;
    }

    void save(Long bookingId, int attempt, List<Long> driverIds) {
        for (Long driverId : driverIds) {
            db.sql("""
                    insert into ride_offer (booking_id, driver_id, attempt, created_at) values (?, ?, ?, utc_timestamp(6))
                    on duplicate key update attempt = values(attempt)""").params(bookingId, driverId, attempt).update();
        }
    }

    boolean isOpen(Long bookingId, Long driverId) {
        return db.sql("select count(*) from ride_offer where booking_id = ? and driver_id = ? and declined = 0")
                .params(bookingId, driverId).query(Long.class).single() > 0;
    }

    void decline(Long bookingId, Long driverId) {
        db.sql("update ride_offer set declined = 1 where booking_id = ? and driver_id = ?").params(bookingId, driverId).update();
    }

    boolean allDeclined(Long bookingId, int attempt) {
        return db.sql("select count(*) from ride_offer where booking_id = ? and attempt = ? and declined = 0")
                .params(bookingId, attempt).query(Long.class).single() == 0;
    }

    /** Drivers who said no are not asked again. */
    List<Long> declinedBy(Long bookingId) {
        return drivers(bookingId, true);
    }

    List<Long> openFor(Long bookingId) {
        return drivers(bookingId, false);
    }

    private List<Long> drivers(Long bookingId, boolean declined) {
        return db.sql("select driver_id from ride_offer where booking_id = ? and declined = ? order by driver_id")
                .params(bookingId, declined).query(Long.class).list();
    }
}
