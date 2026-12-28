package com.example.uberprojectbookingservice;

import com.example.contracts.BookingStatus;
import com.example.contracts.BookingView;
import com.example.websupport.Caller;
import org.springframework.http.HttpStatus;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;
import org.springframework.transaction.support.TransactionTemplate;
import org.springframework.web.client.HttpClientErrorException;
import org.springframework.web.server.ResponseStatusException;

import java.util.Arrays;
import java.util.List;
import java.util.Map;
import java.util.Optional;

@Service
public class BookingService {

    private static final List<BookingStatus> OPEN = Arrays.stream(BookingStatus.values()).filter(BookingStatus::isOpen).toList();
    /** What a driver can do next. Phase 3 adds the start code and the fare. */
    private static final Map<BookingStatus, BookingStatus> DRIVER_STEPS = Map.of(
            BookingStatus.CAB_ARRIVED, BookingStatus.DRIVER_ASSIGNED,
            BookingStatus.IN_RIDE, BookingStatus.CAB_ARRIVED,
            BookingStatus.COMPLETED, BookingStatus.IN_RIDE);

    private final BookingRepository bookings;
    private final EntityClient entityClient;
    private final RideMatching matching;
    private final RideChanges changes;
    private final TransactionTemplate transaction;

    public BookingService(BookingRepository bookings, EntityClient entityClient, RideMatching matching, RideChanges changes, TransactionTemplate transaction) {
        this.bookings = bookings;
        this.entityClient = entityClient;
        this.matching = matching;
        this.changes = changes;
        this.transaction = transaction;
    }

    public BookingView create(Long riderId, CreateBookingRequest request) {
        try {
            entityClient.rider(riderId);
        } catch (HttpClientErrorException.NotFound ex) {
            throw new ResponseStatusException(HttpStatus.UNPROCESSABLE_CONTENT, "Rider " + riderId + " not found");
        }
        Booking booking = new Booking();
        booking.setRiderId(riderId);
        booking.setStartLatitude(request.startLocation().latitude());
        booking.setStartLongitude(request.startLocation().longitude());
        booking.setEndLatitude(request.endLocation().latitude());
        booking.setEndLongitude(request.endLocation().longitude());
        booking.setCarType(request.carType());
        // Only the saving happens inside the transaction, not the call to the entity service
        return view(transaction.execute(status -> matching.start(booking)));
    }

    /** Someone else's ride looks the same as one that does not exist. */
    public BookingView get(Caller caller, Long id) {
        return view(bookings.findById(id).filter(b -> caller.has("ROLE_SERVICE") || caller.has("ride:view") || isRider(caller, b) || isDriver(caller, b))
                .orElseThrow(() -> notFound(id)));
    }

    /** The ride an app shows after it starts or reconnects. */
    public Optional<BookingView> current(Caller caller) {
        return (caller.has("ROLE_DRIVER") ? bookings.findFirstByDriverIdAndStatusInOrderByIdDesc(caller.id(), OPEN)
                : bookings.findFirstByRiderIdAndStatusInOrderByIdDesc(caller.id(), OPEN)).map(BookingService::view);
    }

    /** Drivers move a ride forward one step at a time. Riders can cancel until it starts. */
    @Transactional
    public BookingView changeStatus(Caller caller, Long id, BookingStatus to) {
        Booking booking = bookings.lock(id).filter(b -> isRider(caller, b) || isDriver(caller, b)).orElseThrow(() -> notFound(id));
        BookingStatus from = booking.getStatus();
        boolean allowed = isDriver(caller, booking) ? from == DRIVER_STEPS.get(to)
                : to == BookingStatus.CANCELLED && from.isOpen() && from != BookingStatus.IN_RIDE;
        if (!allowed || !changes.apply(id, from, to)) {
            throw new ResponseStatusException(HttpStatus.CONFLICT, "This ride cannot change to " + to + " now.");
        }
        return view(bookings.findById(id).orElseThrow());
    }

    private static boolean isRider(Caller caller, Booking booking) {
        return caller.has("ROLE_RIDER") && caller.is(booking.getRiderId());
    }

    private static boolean isDriver(Caller caller, Booking booking) {
        return caller.has("ROLE_DRIVER") && caller.is(booking.getDriverId());
    }

    private static ResponseStatusException notFound(Long id) {
        return new ResponseStatusException(HttpStatus.NOT_FOUND, "Booking " + id + " not found");
    }

    private static BookingView view(Booking b) {
        return new BookingView(b.getId(), b.getStatus(), b.getRiderId(), b.getDriverId(), b.pickup(), b.destination(), b.getCarType(), b.getRevision());
    }
}
