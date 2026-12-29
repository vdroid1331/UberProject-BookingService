package com.example.uberprojectbookingservice;

import jakarta.validation.Valid;
import jakarta.validation.constraints.Max;
import jakarta.validation.constraints.Min;
import jakarta.validation.constraints.NotBlank;
import jakarta.validation.constraints.NotNull;
import jakarta.validation.constraints.Size;

/** What staff send. The notes go into the audit log. */
final class StaffRequests {

    private StaffRequests() {
    }

    record ForceCancel(@NotNull CancelReason reason, @NotBlank @Size(max = 500) String note) {
    }

    record Reassign(@NotBlank @Size(max = 500) String note) {
    }

    record Prices(@NotNull @Min(0) @Max(1_000_000) Long basePaise, @NotNull @Min(0) @Max(100_000) Long perKmPaise,
                  @NotNull @Min(0) @Max(100_000) Long perMinutePaise, @NotNull @Min(100) @Max(1_000_000) Long minimumPaise) {
    }

    /** @param version the one the person was looking at, so that nobody overwrites a change they have not seen */
    record PublishPrices(@NotNull Integer version, @NotNull @Valid Prices prices, @NotBlank @Size(max = 500) String note) {
    }

    record PreviewPrices(@NotNull @Valid Prices prices, @NotNull @Min(100) @Max(200_000) Long meters, @NotNull @Min(0) @Max(86_400) Long seconds) {
    }
}
