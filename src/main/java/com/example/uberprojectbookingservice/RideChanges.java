package com.example.uberprojectbookingservice;

import com.example.contracts.BookingStatus;
import com.example.contracts.PaymentMethod;
import com.example.contracts.PaymentReason;
import com.example.contracts.PaymentRequested;
import com.example.contracts.PaymentStatus;
import com.example.contracts.RideOffersChanged;
import com.example.contracts.RideStatusChanged;
import com.example.kafkasupport.Outbox;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.stereotype.Component;
import org.springframework.transaction.annotation.Propagation;
import org.springframework.transaction.annotation.Transactional;

import java.time.Instant;
import java.time.LocalDateTime;
import java.time.ZoneOffset;
import java.util.List;

/** The only place where a ride's status changes. It records each change and tells everyone who needs to know, in one transaction. */
@Component
class RideChanges {

    private final BookingRepository bookings;
    private final RideOffers offers;
    private final ActiveRides activeRides;
    private final Outbox outbox;
    private final JdbcClient db;

    RideChanges(BookingRepository bookings, RideOffers offers, ActiveRides activeRides, Outbox outbox, JdbcClient db) {
        this.bookings = bookings;
        this.offers = offers;
        this.activeRides = activeRides;
        this.outbox = outbox;
        this.db = db;
    }

    /** Returns false if {@code to} cannot follow {@code from}, or the ride was no longer in {@code from}. */
    @Transactional(propagation = Propagation.MANDATORY)
    public boolean apply(Long id, BookingStatus from, BookingStatus to, Actor actor) {
        return apply(id, from, to, actor, null);
    }

    /** Staff can also cancel a ride that has started. */
    @Transactional(propagation = Propagation.MANDATORY)
    public boolean apply(Long id, BookingStatus from, BookingStatus to, Actor actor, String note) {
        boolean allowed = from.canBecome(to) || actor == Actor.STAFF && to == BookingStatus.CANCELLED && from.isOpen();
        if (!allowed || bookings.changeStatus(id, from, to, Instant.now()) == 0) {
            return false;
        }
        if (from == BookingStatus.REQUESTED) {
            closeOffers(id, offers.openFor(id));
        }
        if (!to.isOpen()) {
            activeRides.release(id);
        }
        publish(id, actor, null, note);
        return true;
    }

    void publish(Long id, Actor actor) {
        publish(id, actor, null, null);
    }

    void publish(Long id, Actor actor, Long previousDriverId, String note) {
        Booking booking = bookings.findById(id).orElseThrow();
        db.sql("insert into booking_status_history (booking_id, status, changed_by, driver_id, note, created_at) values (?, ?, ?, ?, ?, utc_timestamp(6))")
                .params(id, booking.getStatus().name(), actor.name(), booking.getDriverId(), note).update();
        outbox.add(RideStatusChanged.of(id, booking.getRiderId(), booking.getDriverId(), booking.getStatus(), booking.getRevision(),
                booking.pickup(), booking.destination(), previousDriverId));
    }

    /** From now on the rider owes this, and cannot book again until it is paid. */
    void requestPayment(Booking booking, long amountPaise, PaymentMethod method, PaymentReason reason) {
        booking.setPaymentMethod(method);
        booking.setPaymentStatus(PaymentStatus.PENDING);
        outbox.add(PaymentRequested.of(booking.getId(), booking.getRiderId(), booking.getDriverId(), amountPaise, method, reason));
    }

    List<StatusChange> history(Long id) {
        return db.sql("select status, changed_by, created_at from booking_status_history where booking_id = ? order by id")
                .param(id)
                .query((row, n) -> new StatusChange(BookingStatus.valueOf(row.getString("status")), row.getString("changed_by"),
                        row.getObject("created_at", LocalDateTime.class).toInstant(ZoneOffset.UTC))).list();
    }

    void closeOffers(Long id, List<Long> driverIds) {
        if (!driverIds.isEmpty()) {
            outbox.add(RideOffersChanged.closed(id, driverIds));
        }
    }
}
