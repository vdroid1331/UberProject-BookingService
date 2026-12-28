package com.example.uberprojectbookingservice;

import com.example.contracts.CarType;

import java.time.Instant;

public record QuoteView(Long quoteId, CarType carType, FareDetails fare, Instant expiresAt) {
}
