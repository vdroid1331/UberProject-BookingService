package com.example.uberprojectbookingservice;

import com.example.contracts.GeoPoint;
import com.example.websupport.Caller;
import org.springframework.stereotype.Service;

import java.util.List;
import java.util.Map;
import java.util.function.Function;
import java.util.stream.Collectors;

/** What the two apps show about a shared car. */
@Service
class PoolViews {

    /** @param you this stop belongs to the ride that was asked for */
    record PoolStop(Long bookingId, Pools.Kind kind, GeoPoint location, String address, int seats, boolean done, boolean you) {
    }

    /**
     * @param others      how many other rides are in the car now or still to come
     * @param stopsBefore how many stops come before this rider's next one
     * @param stops       only for the driver
     */
    record PoolView(int others, int stopsBefore, List<PoolStop> stops) {
    }

    private final Pools pools;
    private final BookingService rides;
    private final BookingRepository bookings;

    PoolViews(Pools pools, BookingService rides, BookingRepository bookings) {
        this.pools = pools;
        this.rides = rides;
        this.bookings = bookings;
    }

    PoolView of(Caller caller, Long id) {
        Booking booking = rides.find(caller, id);
        if (booking.getPoolId() == null) {
            return new PoolView(0, 0, List.of());
        }
        List<Pools.Stop> stops = pools.stops(booking.getPoolId());
        List<Pools.Stop> open = stops.stream().filter(stop -> !stop.done()).toList();
        int others = (int) open.stream().map(Pools.Stop::bookingId).filter(other -> !other.equals(id)).distinct().count();
        int before = (int) open.stream().takeWhile(stop -> !stop.bookingId().equals(id)).count();
        if (!BookingService.isDriver(caller, booking)) {
            return new PoolView(others, open.stream().anyMatch(stop -> stop.bookingId().equals(id)) ? before : 0, List.of());
        }
        Map<Long, Booking> all = bookings.findAllById(stops.stream().map(Pools.Stop::bookingId).distinct().toList()).stream().collect(Collectors.toMap(Booking::getId, Function.identity()));
        return new PoolView(others, before, stops.stream().map(stop -> new PoolStop(stop.bookingId(), stop.kind(), stop.location(),
                stop.kind() == Pools.Kind.PICKUP ? all.get(stop.bookingId()).getStartAddress() : all.get(stop.bookingId()).getEndAddress(),
                stop.seats(), stop.done(), stop.bookingId().equals(id))).toList());
    }
}
