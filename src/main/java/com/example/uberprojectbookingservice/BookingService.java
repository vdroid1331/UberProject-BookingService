package com.example.uberprojectbookingservice;

import com.example.contracts.BookingView;
import com.example.contracts.DriverApprovalStatus;
import com.example.contracts.GeoPoint;
import com.example.websupport.Caller;
import org.springframework.http.HttpStatus;
import org.springframework.stereotype.Service;
import org.springframework.web.client.HttpClientErrorException;
import org.springframework.web.server.ResponseStatusException;

import java.time.Instant;

@Service
public class BookingService {

    private final BookingRepository bookings;
    private final EntityClient entityClient;
    private final RideDispatcher dispatcher;
    private final RideOffers offers;

    public BookingService(BookingRepository bookings, EntityClient entityClient, RideDispatcher dispatcher, RideOffers offers) {
        this.bookings = bookings;
        this.entityClient = entityClient;
        this.dispatcher = dispatcher;
        this.offers = offers;
    }

    public BookingView create(Long riderId, CreateBookingRequest request) {
        require(() -> entityClient.rider(riderId), "Rider " + riderId + " not found");
        Booking booking = new Booking();
        booking.setRiderId(riderId);
        booking.setStartLatitude(request.startLocation().latitude());
        booking.setStartLongitude(request.startLocation().longitude());
        booking.setEndLatitude(request.endLocation().latitude());
        booking.setEndLongitude(request.endLocation().longitude());
        booking = bookings.save(booking);
        dispatcher.offerToNearbyDrivers(booking.getId(), booking.getRiderId(), request.startLocation());
        return view(booking);
    }

    /** Someone else's ride looks the same as one that does not exist. */
    public BookingView get(Caller caller, Long id) {
        Booking booking = bookings.findById(id).filter(b -> caller.has("ROLE_SERVICE") || caller.has("ride:view")
                || caller.has("ROLE_RIDER") && caller.is(b.getRiderId())
                || caller.has("ROLE_DRIVER") && caller.is(b.getDriverId())).orElseThrow(() -> notFound(id));
        return view(booking);
    }

    /** The first driver to accept gets the ride. Repeating the same request is harmless. */
    public BookingView assignDriver(Long id, Long driverId) {
        find(id);
        if (!offers.exists(id, driverId)) {
            throw new ResponseStatusException(HttpStatus.FORBIDDEN, "This ride was not offered to this driver");
        }
        require(() -> {
            if (entityClient.driver(driverId).approvalStatus() != DriverApprovalStatus.APPROVED) {
                throw new ResponseStatusException(HttpStatus.FORBIDDEN, "This driver is not approved");
            }
        }, "Driver " + driverId + " not found");
        boolean won = bookings.assignDriver(id, driverId, Instant.now()) == 1;
        Booking booking = find(id);
        if (!won && !driverId.equals(booking.getDriverId())) {
            throw new ResponseStatusException(HttpStatus.CONFLICT, "This ride is no longer available");
        }
        return view(booking);
    }

    private Booking find(Long id) {
        return bookings.findById(id).orElseThrow(() -> notFound(id));
    }

    private static ResponseStatusException notFound(Long id) {
        return new ResponseStatusException(HttpStatus.NOT_FOUND, "Booking " + id + " not found");
    }

    private static void require(Runnable lookup, String message) {
        try {
            lookup.run();
        } catch (HttpClientErrorException.NotFound ex) {
            throw new ResponseStatusException(HttpStatus.UNPROCESSABLE_CONTENT, message);
        }
    }

    private static BookingView view(Booking b) {
        return new BookingView(b.getId(), b.getStatus(), b.getRiderId(), b.getDriverId(),
                new GeoPoint(b.getStartLatitude(), b.getStartLongitude()),
                new GeoPoint(b.getEndLatitude(), b.getEndLongitude()));
    }
}
