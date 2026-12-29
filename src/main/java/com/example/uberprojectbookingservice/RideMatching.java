package com.example.uberprojectbookingservice;

import com.example.contracts.BookingStatus;
import com.example.contracts.PaymentStatus;
import com.example.contracts.RideAnswered;
import com.example.contracts.RideCandidates;
import com.example.contracts.RideOffersChanged;
import com.example.contracts.RideRequested;
import com.example.kafkasupport.Inbox;
import com.example.kafkasupport.Outbox;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.http.HttpStatus;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Propagation;
import org.springframework.transaction.annotation.Transactional;
import org.springframework.web.server.ResponseStatusException;

import java.time.Instant;
import java.util.List;
import java.util.Optional;

/**
 * Finds a driver for a ride: asks the location service for candidates, offers them the ride and assigns the first who accepts.
 * If nobody does in time, it tries again further away.
 */
@Service
class RideMatching {

    private static final Logger log = LoggerFactory.getLogger(RideMatching.class);

    private final BookingRepository bookings;
    private final RideOffers offers;
    private final ActiveRides activeRides;
    private final RideChanges changes;
    private final Outbox outbox;
    private final Inbox inbox;
    private final MatchingSettings settings;

    RideMatching(BookingRepository bookings, RideOffers offers, ActiveRides activeRides, RideChanges changes, Outbox outbox, Inbox inbox,
                 MatchingSettings settings) {
        this.bookings = bookings;
        this.offers = offers;
        this.activeRides = activeRides;
        this.changes = changes;
        this.outbox = outbox;
        this.inbox = inbox;
        this.settings = settings;
    }

    @Transactional
    public Booking start(Booking booking) {
        booking.setMatchDeadline(Instant.now().plus(settings.offerTime()));
        booking = bookings.save(booking);
        if (!activeRides.claimRider(booking.getRiderId(), booking.getId())) {
            throw new ResponseStatusException(HttpStatus.CONFLICT, "You already have a ride.");
        }
        // Checked after the line above, which waits for a ride of this rider that is ending right now
        if (bookings.existsByRiderIdAndPaymentStatusIn(booking.getRiderId(), List.of(PaymentStatus.PENDING, PaymentStatus.FAILED))) {
            throw new ResponseStatusException(HttpStatus.CONFLICT, "Please pay for your last ride first.");
        }
        changes.publish(booking.getId(), Actor.RIDER);
        requestDrivers(booking);
        return booking;
    }

    @Transactional
    public void offer(RideCandidates event) {
        if (!inbox.isNew(event) || event.driverIds().isEmpty()) {
            return;
        }
        Booking booking = bookings.lock(event.bookingId()).orElse(null);
        if (booking == null || booking.getStatus() != BookingStatus.REQUESTED || booking.getAttempt() != event.attempt()) {
            return; // the answer came too late
        }
        offers.save(booking.getId(), event.attempt(), event.driverIds());
        outbox.add(RideOffersChanged.open(booking.getId(), event.driverIds(), booking.pickup(), booking.destination(), booking.getFarePaise(), booking.getMatchDeadline()));
        log.info("Booking {}: offered to {} drivers", booking.getId(), event.driverIds().size());
    }

    /** The first driver to accept gets the ride. The others are told that it is gone. */
    @Transactional
    public void accept(RideAnswered event) {
        Long id = event.bookingId();
        Long driverId = event.driverId();
        if (!inbox.isNew(event) || bookings.lock(id).isEmpty()) {
            return;
        }
        if (!offers.isOpen(id, driverId)) {
            log.warn("Booking {}: driver {} answered without an offer", id, driverId);
            return;
        }
        if (!activeRides.claimDriver(driverId, id)) {
            if (!activeRides.bookingOf(driverId).equals(Optional.of(id))) {
                changes.closeOffers(id, List.of(driverId)); // busy with another ride
            }
            return;
        }
        if (bookings.assignDriver(id, driverId, Instant.now()) == 0) {
            activeRides.releaseDriver(driverId);
            changes.closeOffers(id, List.of(driverId));
            return;
        }
        changes.publish(id, Actor.DRIVER);
        changes.closeOffers(id, offers.openFor(id).stream().filter(other -> !other.equals(driverId)).toList());
        log.info("Booking {}: driver {} got the ride", id, driverId);
    }

    @Transactional
    public void decline(RideAnswered event) {
        Long id = event.bookingId();
        Booking booking = inbox.isNew(event) ? bookings.lock(id).orElse(null) : null;
        if (booking == null || !offers.isOpen(id, event.driverId())) {
            return;
        }
        offers.decline(id, event.driverId());
        if (offers.allDeclined(id, booking.getAttempt())) {
            bookings.endAttempt(id, booking.getAttempt(), Instant.now());
        }
    }

    /** Safe when several copies of this service do it at once: only one of the updates finds the attempt it expects. */
    @Transactional
    public void tryAgain(Booking overdue) {
        Long id = overdue.getId();
        Instant now = Instant.now();
        if (overdue.getAttempt() - overdue.getFirstAttempt() + 1 >= settings.attempts()) {
            if (changes.apply(id, BookingStatus.REQUESTED, BookingStatus.NO_DRIVER_FOUND, Actor.SYSTEM)) {
                log.info("Booking {}: no driver found", id);
            }
        } else if (bookings.startNextAttempt(id, overdue.getAttempt(), now.plus(settings.offerTime()), now) == 1) {
            requestDrivers(bookings.findById(id).orElseThrow());
        }
    }

    /** Takes the ride away from its driver and looks for another one. Needs a lock on the ride. */
    @Transactional(propagation = Propagation.MANDATORY)
    public boolean restart(Booking booking, String note) {
        Long id = booking.getId();
        Long driverId = booking.getDriverId();
        Instant now = Instant.now();
        if (driverId == null || bookings.releaseDriver(id, booking.getStatus(), now.plus(settings.offerTime()), now) == 0) {
            return false;
        }
        activeRides.releaseDriver(driverId);
        offers.decline(id, driverId); // not asked again
        changes.publish(id, Actor.STAFF, driverId, note);
        requestDrivers(bookings.findById(id).orElseThrow());
        return true;
    }

    private void requestDrivers(Booking booking) {
        outbox.add(RideRequested.of(booking.getId(), booking.getAttempt(), booking.pickup(), settings.radiusKm().get(booking.getAttempt() - booking.getFirstAttempt()),
                booking.getCarType(), offers.declinedBy(booking.getId())));
    }
}
