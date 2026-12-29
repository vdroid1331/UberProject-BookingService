package com.example.uberprojectbookingservice;

import com.example.contracts.GeoPoint;
import jakarta.validation.Valid;
import jakarta.validation.constraints.NotNull;
import jakarta.validation.constraints.Size;

import java.util.List;

/** The rest of the trip: what the driver already reached stays. */
public record ChangeTripRequest(@NotNull @Valid GeoPoint endLocation, @Size(max = 255) String endAddress, @Size(max = 3) List<QuoteRequest.@NotNull @Valid Stop> stops) {

    public ChangeTripRequest {
        stops = stops == null ? List.of() : stops;
    }
}
