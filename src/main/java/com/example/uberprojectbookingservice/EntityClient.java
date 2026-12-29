package com.example.uberprojectbookingservice;

import com.example.contracts.BusinessMembership;
import com.example.contracts.DriverProfile;
import com.example.contracts.RiderProfile;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.service.annotation.GetExchange;

public interface EntityClient {

    @GetExchange("/api/v1/riders/{id}")
    RiderProfile rider(@PathVariable Long id);

    @GetExchange("/api/v1/drivers/{id}")
    DriverProfile driver(@PathVariable Long id);

    /** 404 for a rider without a company. */
    @GetExchange("/internal/riders/{id}/business")
    BusinessMembership business(@PathVariable Long id);
}
