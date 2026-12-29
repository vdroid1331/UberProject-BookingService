package com.example.uberprojectbookingservice;

import com.example.contracts.BookingStatus;
import com.example.contracts.Candidate;
import com.example.contracts.PaymentStatus;
import com.example.contracts.RideAnswered;
import com.example.contracts.RideCandidates;
import com.example.contracts.RideOffersChanged;
import com.example.contracts.RideRequested;
import com.example.contracts.ServiceType;
import com.example.contracts.TripStop;
import com.example.kafkasupport.Inbox;
import com.example.kafkasupport.Outbox;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.http.HttpStatus;
import org.springframework.stereotype.Service;
import org.springframework.transaction.PlatformTransactionManager;
import org.springframework.transaction.annotation.Propagation;
import org.springframework.transaction.annotation.Transactional;
import org.springframework.transaction.support.TransactionTemplate;
import org.springframework.web.server.ResponseStatusException;

import java.time.Duration;
import java.time.Instant;
import java.util.Comparator;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.function.Function;
import java.util.stream.Collectors;

/**
 * Finds a driver for a ride: asks the location service for candidates, offers them the ride and assigns the first who accepts.
 * If nobody does in time, it tries again further away.
 */
@Service
class RideMatching {

    private static final Logger log = LoggerFactory.getLogger(RideMatching.class);

    /** How long after its time a scheduled ride is still tried. */
    private static final Duration LATE = Duration.ofMinutes(10);
    private static final int QUEUE_OFFERS = 3;

    private final BookingRepository bookings;
    private final RideOffers offers;
    private final ActiveRides activeRides;
    private final RideChanges changes;
    private final Outbox outbox;
    private final Inbox inbox;
    private final MatchingSettings settings;
    private final DriverScores scores;
    private final Pools pools;
    private final Promos promos;
    private final Parcels parcels;
    private final TransactionTemplate transaction;

    RideMatching(BookingRepository bookings, RideOffers offers, ActiveRides activeRides, RideChanges changes, Outbox outbox, Inbox inbox,
                 MatchingSettings settings, DriverScores scores, Pools pools, Promos promos, Parcels parcels, PlatformTransactionManager transactions) {
        this.bookings = bookings;
        this.offers = offers;
        this.activeRides = activeRides;
        this.changes = changes;
        this.outbox = outbox;
        this.inbox = inbox;
        this.settings = settings;
        this.scores = scores;
        this.pools = pools;
        this.promos = promos;
        this.parcels = parcels;
        this.transaction = new TransactionTemplate(transactions);
    }

    /**
     * @param promoCode counts as used from now on. Can be empty
     * @param parcel    only for a parcel
     */
    @Transactional
    public Booking start(Booking booking, String promoCode, CreateBookingRequest.Parcel parcel) {
        boolean later = booking.getScheduledFor() != null;
        Instant now = Instant.now();
        booking.setStatus(later ? BookingStatus.SCHEDULED : BookingStatus.REQUESTED);
        booking.setMatchDeadline(later ? booking.getScheduledFor().minus(settings.scheduledLead()) : now.plus(settings.offerTime()));
        booking = bookings.save(booking);
        if (!later && !activeRides.claimRider(booking.getRiderId(), booking.getId())) {
            throw new ResponseStatusException(HttpStatus.CONFLICT, "You already have a ride.");
        }
        // Checked after the line above, which waits for a ride of this rider that is ending right now
        if (hasUnpaid(booking.getRiderId())) {
            throw new ResponseStatusException(HttpStatus.CONFLICT, "Please pay for your last ride first.");
        }
        if (promoCode != null) {
            promos.use(booking, promoCode);
        }
        if (booking.getService() == ServiceType.PARCEL) {
            parcels.save(booking.getId(), parcel);
        }
        changes.publish(booking.getId(), Actor.RIDER);
        if (!later) {
            requestDrivers(booking);
        }
        return booking;
    }

    private boolean hasUnpaid(Long riderId) {
        return bookings.existsByRiderIdAndPaymentStatusIn(riderId, List.of(PaymentStatus.PENDING, PaymentStatus.FAILED));
    }

    /** It is almost time for a scheduled ride. While the rider is still on another one, this waits. */
    @Transactional
    public void begin(Long id) {
        Instant now = Instant.now();
        Booking booking = bookings.lock(id).orElseThrow();
        if (booking.getStatus() != BookingStatus.SCHEDULED || booking.getMatchDeadline().isAfter(now)) {
            return; // another copy of this service was faster
        }
        if (hasUnpaid(booking.getRiderId()) || !activeRides.claimRider(booking.getRiderId(), id)) {
            if (now.isBefore(booking.getScheduledFor().plus(LATE))) {
                booking.setMatchDeadline(now.plusSeconds(20));
            } else {
                changes.apply(id, BookingStatus.SCHEDULED, BookingStatus.CANCELLED, Actor.SYSTEM, "The rider had another ride or an unpaid one");
            }
            return;
        }
        changes.apply(id, BookingStatus.SCHEDULED, BookingStatus.REQUESTED, Actor.SYSTEM);
        booking = bookings.findById(id).orElseThrow();
        booking.setMatchDeadline(now.plus(settings.offerTime()));
        requestDrivers(booking);
    }

    /** Puts a shared ride into a car that is on its way already. Returns false if none fits. */
    boolean joinPool(Booking booking) {
        return booking.getService() == ServiceType.POOL && pools.find(booking).map(plan -> transaction.execute(status -> join(booking.getId(), plan))).orElse(false);
    }

    private boolean join(Long id, Pools.Plan plan) {
        Booking booking = bookings.lock(id).orElseThrow();
        if (booking.getStatus() != BookingStatus.REQUESTED || !pools.join(plan)) {
            return false;
        }
        booking.setPoolId(plan.poolId());
        bookings.assignDriver(id, plan.driverId(), Instant.now());
        changes.publish(id, Actor.SYSTEM);
        changes.closeOffers(id, offers.openFor(id));
        log.info("Booking {}: joined pool {}", id, plan.poolId());
        return true;
    }

    @Transactional
    public void offer(RideCandidates event) {
        if (!inbox.isNew(event) || event.drivers().isEmpty()) {
            return;
        }
        Booking booking = bookings.lock(event.bookingId()).orElse(null);
        if (booking == null || booking.getStatus() != BookingStatus.REQUESTED || booking.getAttempt() != event.attempt()) {
            return; // the answer came too late
        }
        List<Candidate> best = best(booking, event.drivers());
        List<Long> driverIds = best.stream().map(Candidate::driverId).toList();
        offers.save(booking.getId(), event.attempt(), best);
        outbox.add(RideOffersChanged.open(booking.getId(), driverIds, booking.pickup(), booking.destination(), booking.fullFarePaise(), booking.getMatchDeadline(),
                new RideOffersChanged.Details(booking.getService(), booking.getStops().stream().map(TripStop::location).toList(), booking.getSurgePercent(),
                        booking.getRentalHours(), booking.getScheduledFor(), booking.getCurrency())));
        log.info("Booking {}: offered to {} drivers", booking.getId(), driverIds.size());
    }

    /**
     * Who is asked: the drivers who can be there soonest, where one who often refuses counts as further away, and one who was silent
     * before comes last. In the queue of an airport only the order counts, and fewer are asked at once.
     */
    private List<Candidate> best(Booking booking, List<Candidate> drivers) {
        List<Candidate> queue = drivers.stream().filter(driver -> driver.queuePlace() != null).sorted(Comparator.comparing(Candidate::queuePlace)).limit(QUEUE_OFFERS).toList();
        if (!queue.isEmpty()) {
            return queue;
        }
        List<Long> silent = offers.openFor(booking.getId());
        Map<Candidate, Double> seconds = drivers.stream().collect(Collectors.toMap(Function.identity(), driver -> driver.etaSeconds()
                + (1 - scores.of(driver.driverId()).acceptance()) * settings.refusalPenalty().toSeconds() + (silent.contains(driver.driverId()) ? 3600 : 0), (a, b) -> a));
        return drivers.stream().sorted(Comparator.comparing(seconds::get)).limit(settings.offers()).toList();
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
        scores.answered(List.of(driverId), true);
        Booking booking = bookings.findById(id).orElseThrow();
        if (booking.getService() == ServiceType.POOL) {
            pools.open(booking);
            bookings.flush();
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
        scores.answered(List.of(event.driverId()), false);
        if (offers.allDeclined(id, booking.getAttempt())) {
            bookings.endAttempt(id, booking.getAttempt(), Instant.now());
        }
    }

    /** Safe when several copies of this service do it at once: only one of the updates finds the attempt it expects. */
    @Transactional
    public void tryAgain(Booking overdue) {
        Long id = overdue.getId();
        Instant now = Instant.now();
        List<Long> silent = offers.silent(id, overdue.getAttempt());
        boolean lastAttempt = overdue.getAttempt() - overdue.getFirstAttempt() + 1 >= settings.attempts();
        boolean early = overdue.getScheduledFor() != null && now.isBefore(overdue.getScheduledFor().plus(LATE)); // then there is time to go on
        if (lastAttempt && !early) {
            if (changes.apply(id, BookingStatus.REQUESTED, BookingStatus.NO_DRIVER_FOUND, Actor.SYSTEM)) {
                scores.answered(silent, false);
                log.info("Booking {}: no driver found", id);
            }
        } else if (bookings.startNextAttempt(id, overdue.getAttempt(), now.plus(settings.offerTime()), now) == 1) {
            scores.answered(silent, false);
            requestDrivers(bookings.findById(id).orElseThrow());
        }
    }

    /** Takes the ride away from its driver and looks for another one. Needs a lock on the ride. */
    @Transactional(propagation = Propagation.MANDATORY)
    public boolean restart(Booking booking, String note) {
        Long id = booking.getId();
        Long driverId = booking.getDriverId();
        Instant now = Instant.now();
        if (driverId == null) {
            return false;
        }
        changes.leaveDriver(booking);
        if (bookings.releaseDriver(id, booking.getStatus(), now.plus(settings.offerTime()), now) == 0) {
            return false;
        }
        offers.decline(id, driverId); // not asked again
        changes.publish(id, Actor.STAFF, driverId, note);
        requestDrivers(bookings.findById(id).orElseThrow());
        return true;
    }

    private void requestDrivers(Booking booking) {
        outbox.add(RideRequested.of(booking.getId(), booking.getAttempt(), booking.pickup(), settings.radius(booking.getAttempt() - booking.getFirstAttempt()),
                booking.getCarType(), booking.getService(), offers.declinedBy(booking.getId())));
    }
}
