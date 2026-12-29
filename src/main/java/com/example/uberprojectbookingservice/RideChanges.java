package com.example.uberprojectbookingservice;

import com.example.contracts.BookingStatus;
import com.example.contracts.DriverTripChanged;
import com.example.contracts.PaymentMethod;
import com.example.contracts.PaymentReason;
import com.example.contracts.PaymentRequested;
import com.example.contracts.PaymentStatus;
import com.example.contracts.RideOffersChanged;
import com.example.contracts.RideStatusChanged;
import com.example.contracts.RideUpdated;
import com.example.contracts.ServiceType;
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

    private static final List<BookingStatus> WITH_DRIVER = List.of(BookingStatus.DRIVER_ASSIGNED, BookingStatus.CAB_ARRIVED, BookingStatus.IN_RIDE);

    private final BookingRepository bookings;
    private final RideOffers offers;
    private final ActiveRides activeRides;
    private final Outbox outbox;
    private final JdbcClient db;
    private final Pools pools;
    private final Promos promos;

    RideChanges(BookingRepository bookings, RideOffers offers, ActiveRides activeRides, Outbox outbox, JdbcClient db, Pools pools, Promos promos) {
        this.bookings = bookings;
        this.offers = offers;
        this.activeRides = activeRides;
        this.outbox = outbox;
        this.db = db;
        this.pools = pools;
        this.promos = promos;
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
        Booking booking = bookings.findById(id).orElseThrow();
        if (to == BookingStatus.IN_RIDE) {
            pools.done(booking, Pools.Kind.PICKUP);
        } else if (to == BookingStatus.COMPLETED) {
            pools.done(booking, Pools.Kind.DROP);
            promos.rideCompleted(booking.getRiderId());
        } else if (to == BookingStatus.CANCELLED || to == BookingStatus.NO_DRIVER_FOUND) {
            promos.giveBack(id);
        }
        if (!to.isOpen()) {
            activeRides.releaseRider(id);
            leaveDriver(booking);
        }
        publish(id, actor, null, note);
        return true;
    }

    /** The driver is free, unless others are still in the car. */
    void leaveDriver(Booking booking) {
        pools.leave(booking);
        if (booking.getDriverId() != null) {
            pools.other(booking).ifPresentOrElse(other -> activeRides.moveDriver(booking.getDriverId(), other), () -> activeRides.releaseDriver(booking.getDriverId()));
        }
    }

    /** Also corrects what the promo cost. */
    void tripChanged(Booking booking) {
        promos.changeDiscount(booking.getId(), booking.getDiscountPaise());
        updated(booking);
    }

    /** Something else than the status is different: a stop, the destination or the price. */
    void updated(Booking booking) {
        bookings.flush();
        outbox.add(RideUpdated.of(booking.getId(), booking.getRiderId(), booking.getDriverId(), booking.getStatus(), booking.getRevision()));
        publishTrip(booking.getDriverId());
    }

    /** Tells the location service where the driver goes now, and who may follow the car. */
    void publishTrip(Long driverId) {
        if (driverId == null) {
            return;
        }
        List<Booking> rides = bookings.findByDriverIdAndStatusIn(driverId, WITH_DRIVER);
        if (rides.isEmpty()) {
            outbox.add(DriverTripChanged.free(driverId));
            return;
        }
        Booking first = rides.getFirst();
        Pools.Stop next = first.getPoolId() == null ? null : pools.next(first.getPoolId()).orElse(null);
        List<DriverTripChanged.Passenger> passengers = rides.stream()
                .map(ride -> new DriverTripChanged.Passenger(ride.getId(), ride.getRiderId(), next == null || next.bookingId().equals(ride.getId()))).toList();
        outbox.add(DriverTripChanged.of(driverId, passengers, next == null ? first.target() : next.location(),
                first.getService() == ServiceType.RENTAL && first.getStatus() == BookingStatus.IN_RIDE));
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
        publishTrip(previousDriverId);
        publishTrip(booking.getDriverId());
    }

    /** From now on the rider owes this, and cannot book again until it is paid. */
    void requestPayment(Booking booking, long amountPaise, PaymentMethod method, PaymentReason reason) {
        booking.setPaymentMethod(method);
        booking.setPaymentStatus(PaymentStatus.PENDING);
        outbox.add(PaymentRequested.of(booking.getId(), booking.getRiderId(), booking.getDriverId(), amountPaise, method, reason,
                reason == PaymentReason.RIDE ? booking.getDiscountPaise() : 0, method == PaymentMethod.BUSINESS ? booking.getBusinessId() : null, booking.getCurrency()));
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
