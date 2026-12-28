package com.example.uberprojectbookingservice;

import com.example.contracts.BookingStatus;

import java.time.Instant;

public record StatusChange(BookingStatus status, String changedBy, Instant createdAt) {
}
