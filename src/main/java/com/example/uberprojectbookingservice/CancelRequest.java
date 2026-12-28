package com.example.uberprojectbookingservice;

import jakarta.validation.constraints.NotNull;

public record CancelRequest(@NotNull CancelReason reason) {
}
