package com.example.uberprojectbookingservice;

import com.example.contracts.PaymentMethod;
import jakarta.validation.Valid;
import jakarta.validation.constraints.NotBlank;
import jakarta.validation.constraints.NotNull;
import jakarta.validation.constraints.Pattern;
import jakarta.validation.constraints.Size;

/** The places, service, car type and price come from the quote. */
public record CreateBookingRequest(@NotNull Long quoteId, @NotNull PaymentMethod paymentMethod, @Valid Parcel parcel) {

    public record Parcel(@NotBlank @Size(max = 100) String recipientName, @NotNull @Pattern(regexp = "\\+[1-9][0-9]{7,14}") String recipientPhone,
                         @NotBlank @Size(max = 255) String description) {
    }
}
