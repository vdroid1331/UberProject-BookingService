package com.example.uberprojectbookingservice;

import com.example.contracts.BookingStatus;
import com.example.contracts.CurrencyCode;
import com.example.contracts.GeoPoint;
import com.example.contracts.PaymentMethod;
import com.example.contracts.PaymentStatus;

import java.time.Instant;
import java.util.List;

/**
 * @param fare     empty for a cancelled ride
 * @param duePaise the fare, or the fee for a late cancellation
 */
public record Receipt(Long bookingId, BookingStatus status, GeoPoint startLocation, GeoPoint endLocation, Instant startedAt, Instant endedAt,
                      FareDetails fare, long duePaise, CurrencyCode currency, PaymentMethod paymentMethod, PaymentStatus paymentStatus, long refundedPaise,
                      CancelReason cancelReason, List<StatusChange> history) {
}
