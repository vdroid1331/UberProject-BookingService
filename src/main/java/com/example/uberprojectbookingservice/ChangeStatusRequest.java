package com.example.uberprojectbookingservice;

import com.example.contracts.BookingStatus;
import jakarta.validation.constraints.NotNull;

public record ChangeStatusRequest(@NotNull BookingStatus status) {
}
