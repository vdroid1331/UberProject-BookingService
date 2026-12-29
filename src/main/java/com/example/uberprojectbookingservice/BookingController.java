package com.example.uberprojectbookingservice;

import com.example.contracts.BookingView;
import com.example.contracts.PageOf;
import com.example.websupport.Caller;
import jakarta.validation.Valid;
import jakarta.validation.constraints.Max;
import jakarta.validation.constraints.Min;
import jakarta.validation.constraints.NotBlank;
import jakarta.validation.constraints.NotNull;
import jakarta.validation.constraints.Size;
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
    private final TripChanges trips;
    private final Safety safety;
    private final RideContact contact;
    private final Promos promos;
    private final DriverScores scores;
    private final PoolViews pools;

    BookingController(BookingService bookingService, FareService fares, TripChanges trips, Safety safety, RideContact contact, Promos promos, DriverScores scores,
                      PoolViews pools) {
        this.bookingService = bookingService;
        this.fares = fares;
        this.trips = trips;
        this.safety = safety;
        this.contact = contact;
        this.promos = promos;
        this.scores = scores;
        this.pools = pools;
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

    /** What another destination or other stops would cost. */
    @PostMapping("/{id}/trip/quote")
    @PreAuthorize("hasRole('RIDER')")
    public QuoteView quoteTrip(Authentication caller, @PathVariable Long id, @Valid @RequestBody ChangeTripRequest request) {
        return trips.quote(Caller.of(caller), id, request);
    }

    public record ConfirmTrip(@NotNull Long quoteId) {
    }

    @PutMapping("/{id}/trip")
    @PreAuthorize("hasRole('RIDER')")
    public BookingView changeTrip(Authentication caller, @PathVariable Long id, @Valid @RequestBody ConfirmTrip request) {
        return trips.confirm(Caller.of(caller), id, request.quoteId());
    }

    @PostMapping("/{id}/stops/reached")
    @PreAuthorize("hasRole('DRIVER')")
    public BookingView stopReached(Authentication caller, @PathVariable Long id) {
        return trips.stopReached(Caller.of(caller), id);
    }

    /** Who shares the car. The driver sees all stops, a rider only how many come first. */
    @GetMapping("/{id}/pool")
    @PreAuthorize("hasRole('RIDER') or hasRole('DRIVER')")
    PoolViews.PoolView pool(Authentication caller, @PathVariable Long id) {
        return pools.of(Caller.of(caller), id);
    }

    /** A link for friends, who need no account. */
    @PostMapping("/{id}/share")
    @PreAuthorize("hasRole('RIDER')")
    Safety.Share share(Authentication caller, @PathVariable Long id) {
        return safety.share(Caller.of(caller), id);
    }

    /** Open to everyone who has the link. */
    @GetMapping("/shared/{token}")
    Safety.SharedRide shared(@PathVariable String token) {
        return safety.shared(token);
    }

    @PostMapping("/{id}/sos")
    @ResponseStatus(HttpStatus.NO_CONTENT)
    @PreAuthorize("hasRole('RIDER') or hasRole('DRIVER')")
    void sos(Authentication caller, @PathVariable Long id, @Valid @RequestBody Safety.SosRequest request) {
        safety.help(Caller.of(caller), id, request.position());
    }

    @GetMapping("/{id}/messages")
    @PreAuthorize("isAuthenticated()") // the service checks whose ride it is
    List<RideContact.Message> messages(Authentication caller, @PathVariable Long id) {
        return contact.messages(Caller.of(caller), id);
    }

    @PostMapping("/{id}/messages")
    @PreAuthorize("hasRole('RIDER') or hasRole('DRIVER')")
    RideContact.Message send(Authentication caller, @PathVariable Long id, @Valid @RequestBody RideContact.Send request) {
        return contact.send(Caller.of(caller), id, request.body());
    }

    /** A number that connects both without showing either of theirs. */
    @PostMapping("/{id}/call")
    @PreAuthorize("hasRole('RIDER') or hasRole('DRIVER')")
    RideContact.Call call(Authentication caller, @PathVariable Long id) {
        return contact.call(Caller.of(caller), id);
    }

    @GetMapping("/promos")
    @PreAuthorize("hasRole('RIDER')")
    List<Promos.Voucher> promos(Authentication caller) {
        return promos.forRider(Caller.of(caller).id());
    }

    @GetMapping("/referral")
    @PreAuthorize("hasRole('RIDER')")
    Promos.Referral referral(Authentication caller) {
        return promos.referral(Caller.of(caller).id());
    }

    public record EnterCode(@NotBlank @Size(max = 20) String code) {
    }

    @PostMapping("/referral")
    @PreAuthorize("hasRole('RIDER')")
    Promos.Referral enterCode(Authentication caller, @Valid @RequestBody EnterCode request) {
        return promos.enterCode(Caller.of(caller).id(), request.code());
    }

    /** How often this driver says yes. It counts when a driver is chosen. */
    @GetMapping("/acceptance")
    @PreAuthorize("hasRole('DRIVER')")
    DriverScores.Score acceptance(Authentication caller) {
        return scores.of(Caller.of(caller).id());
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
