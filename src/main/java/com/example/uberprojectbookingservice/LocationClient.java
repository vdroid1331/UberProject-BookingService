package com.example.uberprojectbookingservice;

import com.example.contracts.Route;
import com.example.contracts.RouteRequest;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.service.annotation.PostExchange;

public interface LocationClient {

    @PostExchange("/api/location/routes")
    Route route(@RequestBody RouteRequest request);
}
