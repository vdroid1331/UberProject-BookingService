package com.example.uberprojectbookingservice;

import com.example.contracts.BookingStatus;
import com.example.contracts.BookingView;
import com.example.contracts.DriverPlace;
import com.example.contracts.GeoPoint;
import com.example.contracts.ServiceType;
import com.example.contracts.TripStop;
import com.example.websupport.Caller;
import org.springframework.http.HttpStatus;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;
import org.springframework.web.server.ResponseStatusException;

import java.time.Instant;
import java.util.ArrayList;
import java.util.List;
import java.util.Optional;
import java.util.Set;
import java.util.stream.Stream;

/** Stops, and new plans during the ride. */
@Service
class TripChanges {

    private static final Set<BookingStatus> CHANGEABLE = Set.of(BookingStatus.DRIVER_ASSIGNED, BookingStatus.CAB_ARRIVED, BookingStatus.IN_RIDE);
    private static final int MAX_STOPS = 6;

    private final BookingService rides;
    private final FareService fares;
    private final RideChanges changes;
    private final LocationClient location;

    TripChanges(BookingService rides, FareService fares, RideChanges changes, LocationClient location) {
        this.rides = rides;
        this.fares = fares;
        this.changes = changes;
        this.location = location;
    }

    /** What the ride would cost. Nothing changes until the rider confirms this price. */
    QuoteView quote(Caller rider, Long id, ChangeTripRequest request) {
        Booking booking = rides.find(rider, id);
        checkChangeable(rider, booking);
        List<TripStop> reached = booking.getStops().subList(0, booking.getNextStop());
        List<TripStop> stops = Stream.concat(reached.stream(), QuoteRequest.open(request.stops()).stream()).toList();
        if (stops.size() > MAX_STOPS) {
            throw new ResponseStatusException(HttpStatus.UNPROCESSABLE_CONTENT, "A ride can have up to " + MAX_STOPS + " stops.");
        }
        List<GeoPoint> driven = new ArrayList<>(reached.stream().map(TripStop::location).toList());
        if (booking.getStatus() == BookingStatus.IN_RIDE) {
            place(booking.getDriverId()).ifPresent(driven::add);
        }
        return fares.quoteChange(booking, driven, stops, request.endLocation(), request.endAddress());
    }

    /** Without it the new price only leaves out the way that turned out to be a detour. */
    private Optional<GeoPoint> place(Long driverId) {
        try {
            return Optional.ofNullable(location.place(driverId)).map(DriverPlace::position);
        } catch (RuntimeException ex) {
            return Optional.empty();
        }
    }

    @Transactional
    public BookingView confirm(Caller rider, Long id, Long quoteId) {
        Booking booking = rides.lock(rider, id);
        checkChangeable(rider, booking);
        FareQuote quote = fares.accept(rider.id(), quoteId, id);
        if (quote.getBookingRevision() != booking.getRevision()) {
            throw new ResponseStatusException(HttpStatus.CONFLICT, "The ride went on in the meantime. Please ask for the price again.");
        }
        booking.setQuoteId(quoteId);
        booking.setStops(quote.getStops());
        booking.setEndLatitude(quote.getEndLatitude());
        booking.setEndLongitude(quote.getEndLongitude());
        booking.setEndAddress(quote.getEndAddress());
        booking.setTotalDistance(quote.getMeters());
        booking.setFarePaise(quote.getTotalPaise());
        booking.setDiscountPaise(quote.getDiscountPaise());
        booking.setRevision(booking.getRevision() + 1);
        changes.tripChanged(booking);
        return rides.view(rider, booking);
    }

    private static void checkChangeable(Caller caller, Booking booking) {
        if (!BookingService.isRider(caller, booking)) {
            throw BookingService.notFound(booking.getId());
        }
        if (!CHANGEABLE.contains(booking.getStatus()) || booking.getService() != ServiceType.RIDE && booking.getService() != ServiceType.INTERCITY) {
            throw new ResponseStatusException(HttpStatus.CONFLICT, "This trip cannot be changed now.");
        }
    }

    /** The driver is at the next stop. From now on the app shows the way to the one after it. */
    @Transactional
    public BookingView stopReached(Caller driver, Long id) {
        Booking booking = rides.lock(driver, id);
        int next = booking.getNextStop();
        if (!BookingService.isDriver(driver, booking) || booking.getStatus() != BookingStatus.IN_RIDE || next >= booking.getStops().size()) {
            throw new ResponseStatusException(HttpStatus.CONFLICT, "There is no stop to reach now.");
        }
        List<TripStop> stops = new ArrayList<>(booking.getStops());
        stops.set(next, new TripStop(stops.get(next).location(), stops.get(next).address(), Instant.now()));
        booking.setStops(List.copyOf(stops));
        booking.setNextStop(next + 1);
        booking.setRevision(booking.getRevision() + 1);
        changes.updated(booking);
        return rides.view(driver, booking);
    }
}
