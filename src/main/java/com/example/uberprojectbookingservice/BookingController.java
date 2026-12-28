package com.example.uberprojectbookingservice;

import com.example.contracts.BookingView;
import com.example.websupport.Caller;
import jakarta.validation.Valid;
import org.springframework.http.HttpStatus;
import org.springframework.http.ResponseEntity;
import org.springframework.security.access.prepost.PreAuthorize;
import org.springframework.security.core.Authentication;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.PutMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.ResponseStatus;
import org.springframework.web.bind.annotation.RestController;

@RestController
@RequestMapping("/api/v1/booking")
public class BookingController {

    private final BookingService bookingService;

    public BookingController(BookingService bookingService) {
        this.bookingService = bookingService;
    }

    @PostMapping
    @ResponseStatus(HttpStatus.CREATED)
    @PreAuthorize("hasRole('RIDER')")
    public BookingView create(Authentication caller, @Valid @RequestBody CreateBookingRequest request) {
        return bookingService.create(Caller.of(caller).id(), request);
    }

    /** The caller's open ride, or 204. Apps load it when they start or reconnect, then follow the live updates. */
    @GetMapping("/current")
    @PreAuthorize("hasRole('RIDER') or hasRole('DRIVER')")
    public ResponseEntity<BookingView> current(Authentication caller) {
        return bookingService.current(Caller.of(caller)).map(ResponseEntity::ok).orElseGet(() -> ResponseEntity.noContent().build());
    }

    @GetMapping("/{id}")
    @PreAuthorize("isAuthenticated()") // the service checks whose ride it is
    public BookingView get(Authentication caller, @PathVariable Long id) {
        return bookingService.get(Caller.of(caller), id);
    }

    /** Drivers send CAB_ARRIVED, IN_RIDE and COMPLETED. Riders send CANCELLED. */
    @PutMapping("/{id}/status")
    @PreAuthorize("hasRole('RIDER') or hasRole('DRIVER')")
    public BookingView changeStatus(Authentication caller, @PathVariable Long id, @Valid @RequestBody ChangeStatusRequest request) {
        return bookingService.changeStatus(Caller.of(caller), id, request.status());
    }
}
