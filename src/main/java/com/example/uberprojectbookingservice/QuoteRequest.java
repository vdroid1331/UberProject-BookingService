package com.example.uberprojectbookingservice;

import com.example.contracts.GeoPoint;
import com.example.contracts.ServiceType;
import com.example.contracts.TripStop;
import jakarta.validation.Valid;
import jakarta.validation.constraints.Max;
import jakarta.validation.constraints.Min;
import jakarta.validation.constraints.NotNull;
import jakarta.validation.constraints.Size;

import java.time.Instant;
import java.util.List;
import java.util.Locale;

/**
 * The addresses are only shown again later. The places count.
 *
 * @param endLocation  can be empty for a rental, which ends where it began
 * @param service      a normal ride if empty
 * @param scheduledFor empty for now
 */
public record QuoteRequest(@NotNull @Valid GeoPoint startLocation, @Valid GeoPoint endLocation,
                           @Size(max = 255) String startAddress, @Size(max = 255) String endAddress,
                           ServiceType service, @Size(max = 3) List<@NotNull @Valid Stop> stops, Instant scheduledFor,
                           @Min(1) @Max(2) Integer seats, @Min(1) @Max(12) Integer rentalHours, @Size(max = 20) String promoCode) {

    public record Stop(@NotNull @Valid GeoPoint location, @Size(max = 255) String address) {
    }

    public QuoteRequest {
        service = service == null ? ServiceType.RIDE : service;
        stops = stops == null ? List.of() : stops;
        seats = seats == null ? Integer.valueOf(1) : seats;
        promoCode = promoCode == null || promoCode.isBlank() ? null : promoCode.strip().toUpperCase(Locale.ROOT);
    }

    static List<TripStop> open(List<Stop> stops) {
        return stops.stream().map(stop -> new TripStop(stop.location(), stop.address(), null)).toList();
    }
}
