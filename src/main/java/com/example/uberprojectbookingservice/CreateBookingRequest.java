package com.example.uberprojectbookingservice;

import com.example.contracts.PaymentMethod;
import jakarta.validation.constraints.NotNull;

/** The places, car type and price come from the quote. */
public record CreateBookingRequest(@NotNull Long quoteId, @NotNull PaymentMethod paymentMethod) {
}
