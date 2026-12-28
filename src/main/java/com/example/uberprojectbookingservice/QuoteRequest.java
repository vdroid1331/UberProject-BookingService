package com.example.uberprojectbookingservice;

import com.example.contracts.GeoPoint;
import jakarta.validation.Valid;
import jakarta.validation.constraints.NotNull;
import jakarta.validation.constraints.Size;

/** The addresses are only shown again later. The places count. */
public record QuoteRequest(@NotNull @Valid GeoPoint startLocation, @NotNull @Valid GeoPoint endLocation,
                           @Size(max = 255) String startAddress, @Size(max = 255) String endAddress) {
}
