package com.example.uberprojectbookingservice;

import com.example.contracts.App;
import com.example.contracts.RideForSupport;
import jakarta.validation.constraints.Max;
import jakarta.validation.constraints.Min;
import org.springframework.security.access.prepost.PreAuthorize;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.RestController;

import java.util.List;

/** For other services. The gateway does not route here. */
@RestController
@RequestMapping("/internal/support/{app}/{userId}/rides")
@PreAuthorize("hasRole('SERVICE')")
class InternalController {

    private final BookingService bookings;

    InternalController(BookingService bookings) {
        this.bookings = bookings;
    }

    @GetMapping
    List<RideForSupport> rides(@PathVariable App app, @PathVariable Long userId, @RequestParam(defaultValue = "5") @Min(1) @Max(10) int count) {
        return bookings.ridesForSupport(app, userId, count);
    }

    @GetMapping("/{id}")
    RideForSupport ride(@PathVariable App app, @PathVariable Long userId, @PathVariable Long id) {
        return bookings.rideForSupport(app, userId, id);
    }
}
