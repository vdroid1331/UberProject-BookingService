package com.example.uberprojectbookingservice;

import com.example.contracts.GeoPoint;
import jakarta.validation.Valid;
import jakarta.validation.constraints.NotNull;

public record QuoteRequest(@NotNull @Valid GeoPoint startLocation, @NotNull @Valid GeoPoint endLocation) {
}
