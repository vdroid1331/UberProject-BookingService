package com.example.uberprojectbookingservice;

import com.example.contracts.BookingView;
import com.example.contracts.GeoPoint;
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

    public BookingService(BookingRepository bookings, EntityClient entityClient, RideDispatcher dispatcher) {
        this.bookings = bookings;
        this.entityClient = entityClient;
        this.dispatcher = dispatcher;
    }

    public BookingView create(CreateBookingRequest request) {
        require(() -> entityClient.rider(request.riderId()), "Rider " + request.riderId() + " not found");
        Booking booking = new Booking();
        booking.setRiderId(request.riderId());
        booking.setStartLatitude(request.startLocation().latitude());
        booking.setStartLongitude(request.startLocation().longitude());
        booking.setEndLatitude(request.endLocation().latitude());
        booking.setEndLongitude(request.endLocation().longitude());
        booking = bookings.save(booking);
        dispatcher.offerToNearbyDrivers(booking.getId(), booking.getRiderId(), request.startLocation());
        return view(booking);
    }

    public BookingView get(Long id) {
        return view(find(id));
    }

    /** The first driver to accept gets the ride. Repeating the same request is harmless. */
    public BookingView assignDriver(Long id, Long driverId) {
        find(id);
        require(() -> entityClient.driver(driverId), "Driver " + driverId + " not found");
        boolean won = bookings.assignDriver(id, driverId, Instant.now()) == 1;
        Booking booking = find(id);
        if (!won && !driverId.equals(booking.getDriverId())) {
            throw new ResponseStatusException(HttpStatus.CONFLICT, "This ride is no longer available");
        }
        return view(booking);
    }

    private Booking find(Long id) {
        return bookings.findById(id).orElseThrow(
                () -> new ResponseStatusException(HttpStatus.NOT_FOUND, "Booking " + id + " not found"));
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
