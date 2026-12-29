package com.example.uberprojectbookingservice;

import com.example.contracts.DriverPlace;
import com.example.contracts.RideMeters;
import com.example.contracts.Route;
import com.example.contracts.RouteRequest;
import com.example.contracts.Surge;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.service.annotation.GetExchange;
import org.springframework.web.service.annotation.PostExchange;

public interface LocationClient {

    @PostExchange("/api/location/routes")
    Route route(@RequestBody RouteRequest request);

    @GetExchange("/api/location/surge")
    Surge surge(@RequestParam double latitude, @RequestParam double longitude);

    /** 404 when nobody knows. */
    @GetExchange("/api/location/places/{driverId}")
    DriverPlace place(@PathVariable Long driverId);

    @GetExchange("/api/location/rides/{bookingId}/meters")
    RideMeters meters(@PathVariable Long bookingId);
}
