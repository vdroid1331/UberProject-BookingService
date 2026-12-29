package com.example.uberprojectbookingservice;

import com.example.contracts.Candidate;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.stereotype.Component;

import java.util.List;

/** Remembers which drivers a ride was offered to, and what they said. */
@Component
class RideOffers {

    /** Offers from before staff took the ride away from a driver no longer count. */
    private static final String THIS_SEARCH = " and attempt >= (select first_attempt from booking where id = booking_id)";

    private final JdbcClient db;

    RideOffers(JdbcClient db) {
        this.db = db;
    }

    void save(Long bookingId, int attempt, List<Candidate> drivers) {
        for (Candidate driver : drivers) {
            db.sql("""
                    insert into ride_offer (booking_id, driver_id, attempt, eta_seconds, created_at) values (?, ?, ?, ?, utc_timestamp(6))
                    on duplicate key update attempt = values(attempt), eta_seconds = values(eta_seconds), created_at = values(created_at)""").params(bookingId, driver.driverId(), attempt, driver.etaSeconds()).update();
        }
    }

    boolean isOpen(Long bookingId, Long driverId) {
        return db.sql("select count(*) from ride_offer where booking_id = ? and driver_id = ? and declined = 0" + THIS_SEARCH)
                .params(bookingId, driverId).query(Long.class).single() > 0;
    }

    void decline(Long bookingId, Long driverId) {
        db.sql("update ride_offer set declined = 1 where booking_id = ? and driver_id = ?").params(bookingId, driverId).update();
    }

    boolean allDeclined(Long bookingId, int attempt) {
        return db.sql("select count(*) from ride_offer where booking_id = ? and attempt = ? and declined = 0")
                .params(bookingId, attempt).query(Long.class).single() == 0;
    }

    /** Drivers who were asked in this attempt and said nothing. */
    List<Long> silent(Long bookingId, int attempt) {
        return db.sql("select driver_id from ride_offer where booking_id = ? and attempt = ? and declined = 0 order by driver_id").params(bookingId, attempt).query(Long.class).list();
    }

    /** Drivers who said no are not asked again. */
    List<Long> declinedBy(Long bookingId) {
        return drivers("booking_id = ? and declined = 1", bookingId);
    }

    List<Long> openFor(Long bookingId) {
        return drivers("booking_id = ? and declined = 0" + THIS_SEARCH, bookingId);
    }

    private List<Long> drivers(String condition, Long bookingId) {
        return db.sql("select driver_id from ride_offer where " + condition + " order by driver_id").param(bookingId).query(Long.class).list();
    }
}
