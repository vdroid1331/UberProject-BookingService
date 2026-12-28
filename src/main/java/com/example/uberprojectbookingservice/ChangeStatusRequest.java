package com.example.uberprojectbookingservice;

import com.example.contracts.BookingStatus;
import jakarta.validation.constraints.NotNull;

/** {@code startCode} is needed for IN_RIDE only. The rider tells it to the driver. */
public record ChangeStatusRequest(@NotNull BookingStatus status, String startCode) {
}
