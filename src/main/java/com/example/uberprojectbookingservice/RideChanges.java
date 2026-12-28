package com.example.uberprojectbookingservice;

import com.example.contracts.BookingStatus;
import com.example.contracts.RideOffersChanged;
import com.example.contracts.RideStatusChanged;
import com.example.kafkasupport.Outbox;
import org.springframework.stereotype.Component;
import org.springframework.transaction.annotation.Propagation;
import org.springframework.transaction.annotation.Transactional;

import java.time.Instant;
import java.util.List;

/** Changes a ride's status and tells everyone who needs to know, in one transaction. */
@Component
class RideChanges {

    private final BookingRepository bookings;
    private final RideOffers offers;
    private final ActiveDrivers activeDrivers;
    private final Outbox outbox;

    RideChanges(BookingRepository bookings, RideOffers offers, ActiveDrivers activeDrivers, Outbox outbox) {
        this.bookings = bookings;
        this.offers = offers;
        this.activeDrivers = activeDrivers;
        this.outbox = outbox;
    }

    /** Returns false if the ride was no longer in {@code from}. */
    @Transactional(propagation = Propagation.MANDATORY)
    public boolean apply(Long id, BookingStatus from, BookingStatus to) {
        if (bookings.changeStatus(id, from, to, Instant.now()) == 0) {
            return false;
        }
        if (from == BookingStatus.REQUESTED) {
            closeOffers(id, offers.openFor(id));
        }
        if (!to.isOpen()) {
            activeDrivers.release(id);
        }
        publish(id);
        return true;
    }

    void publish(Long id) {
        Booking booking = bookings.findById(id).orElseThrow();
        outbox.add(RideStatusChanged.of(id, booking.getRiderId(), booking.getDriverId(), booking.getStatus(), booking.getRevision()));
    }

    void closeOffers(Long id, List<Long> driverIds) {
        if (!driverIds.isEmpty()) {
            outbox.add(RideOffersChanged.closed(id, driverIds));
        }
    }
}
