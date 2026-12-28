package com.example.uberprojectbookingservice;

import com.example.contracts.DriverLocation;
import com.example.contracts.GeoPoint;
import com.example.contracts.RideOffer;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.scheduling.annotation.Async;
import org.springframework.stereotype.Component;

import java.util.List;

/** Offers a new booking to nearby drivers in the background. Phase 2 replaces this with Kafka events. */
@Component
public class RideDispatcher {

    private static final Logger log = LoggerFactory.getLogger(RideDispatcher.class);

    private final LocationClient locationClient;
    private final SocketClient socketClient;
    private final RideOffers offers;

    public RideDispatcher(LocationClient locationClient, SocketClient socketClient, RideOffers offers) {
        this.locationClient = locationClient;
        this.socketClient = socketClient;
        this.offers = offers;
    }

    @Async
    public void offerToNearbyDrivers(Long bookingId, Long riderId, GeoPoint start) {
        try {
            List<Long> drivers = locationClient.nearbyDrivers(start).stream().map(DriverLocation::driverId).toList();
            if (drivers.isEmpty()) {
                log.info("Booking {}: no drivers nearby", bookingId);
                return;
            }
            offers.save(bookingId, drivers); // first, so a quick answer is accepted
            socketClient.offerRide(new RideOffer(bookingId, riderId, drivers));
            log.info("Booking {}: offered to {} drivers", bookingId, drivers.size());
        } catch (RuntimeException ex) {
            log.error("Booking {}: could not be offered to drivers", bookingId, ex);
        }
    }
}
