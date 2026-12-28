package com.example.uberprojectbookingservice;

import com.example.contracts.RideOffer;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.service.annotation.PostExchange;

public interface SocketClient {

    @PostExchange("/api/socket/newride")
    void offerRide(@RequestBody RideOffer offer);
}
