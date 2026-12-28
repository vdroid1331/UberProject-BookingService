package com.example.uberprojectbookingservice;

import com.example.contracts.BookingView;
import com.example.contracts.PageOf;
import com.example.websupport.Caller;
import jakarta.validation.Valid;
import jakarta.validation.constraints.Max;
import jakarta.validation.constraints.Min;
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
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.ResponseStatus;
import org.springframework.web.bind.annotation.RestController;

import java.util.List;
import java.util.Map;

@RestController
@RequestMapping("/api/v1/booking")
public class BookingController {

    private final BookingService bookingService;
    private final FareService fares;

    BookingController(BookingService bookingService, FareService fares) {
        this.bookingService = bookingService;
        this.fares = fares;
    }

    /** One price per car type. Book with one of them within ten minutes. */
    @PostMapping("/quotes")
    @PreAuthorize("hasRole('RIDER')")
    public List<QuoteView> quote(Authentication caller, @Valid @RequestBody QuoteRequest request) {
        return fares.quote(Caller.of(caller).id(), request);
    }

    @PostMapping
    @ResponseStatus(HttpStatus.CREATED)
    @PreAuthorize("hasRole('RIDER')")
    public BookingView create(Authentication caller, @Valid @RequestBody CreateBookingRequest request) {
        return bookingService.create(Caller.of(caller), request);
    }

    @GetMapping
    @PreAuthorize("hasRole('RIDER') or hasRole('DRIVER') or hasAuthority('ride:view')")
    public PageOf<BookingView> all(Authentication caller, @RequestParam(defaultValue = "0") @Min(0) int page,
                                   @RequestParam(defaultValue = "20") @Min(1) @Max(100) int size) {
        return bookingService.all(Caller.of(caller), page, size);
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

    /** Who is coming, and with which car. */
    @GetMapping("/{id}/people")
    @PreAuthorize("isAuthenticated()")
    public RidePeople people(Authentication caller, @PathVariable Long id) {
        return bookingService.people(Caller.of(caller), id);
    }

    @GetMapping("/{id}/receipt")
    @PreAuthorize("isAuthenticated()")
    public Receipt receipt(Authentication caller, @PathVariable Long id) {
        return bookingService.receipt(Caller.of(caller), id);
    }

    /** Drivers send CAB_ARRIVED, IN_RIDE and COMPLETED. */
    @PutMapping("/{id}/status")
    @PreAuthorize("hasRole('RIDER') or hasRole('DRIVER')")
    public BookingView changeStatus(Authentication caller, @PathVariable Long id, @Valid @RequestBody ChangeStatusRequest request) {
        return bookingService.changeStatus(Caller.of(caller), id, request);
    }

    @GetMapping("/{id}/cancellation-fee")
    @PreAuthorize("hasRole('RIDER')")
    public Map<String, Long> cancellationFee(Authentication caller, @PathVariable Long id) {
        return Map.of("feePaise", bookingService.cancellationFee(Caller.of(caller), id));
    }

    @PostMapping("/{id}/cancel")
    @PreAuthorize("hasRole('RIDER') or hasRole('DRIVER')")
    public BookingView cancel(Authentication caller, @PathVariable Long id, @Valid @RequestBody CancelRequest request) {
        return bookingService.cancel(Caller.of(caller), id, request.reason());
    }
}
