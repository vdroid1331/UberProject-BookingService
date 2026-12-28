package com.example.uberprojectbookingservice;

import com.example.contracts.DriverLocation;
import com.example.contracts.GeoPoint;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.service.annotation.PostExchange;

import java.util.List;

public interface LocationClient {

    @PostExchange("/api/location/nearby/drivers")
    List<DriverLocation> nearbyDrivers(@RequestBody GeoPoint centre);
}
