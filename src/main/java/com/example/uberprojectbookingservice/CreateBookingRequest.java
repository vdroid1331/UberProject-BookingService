package com.example.uberprojectbookingservice;

import com.example.contracts.CarType;
import com.example.contracts.GeoPoint;
import jakarta.validation.Valid;
import jakarta.validation.constraints.NotNull;

/** {@code carType} is optional. */
public record CreateBookingRequest(
        @NotNull @Valid GeoPoint startLocation,
        @NotNull @Valid GeoPoint endLocation,
        CarType carType) {
}
