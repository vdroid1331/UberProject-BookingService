package com.example.uberprojectbookingservice;

import com.example.contracts.RiderProfile;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.service.annotation.GetExchange;

public interface EntityClient {

    @GetExchange("/api/v1/riders/{id}")
    RiderProfile rider(@PathVariable Long id);
}
