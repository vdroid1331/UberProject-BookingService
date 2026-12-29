package com.example.uberprojectbookingservice;

import com.example.contracts.BookingView;
import com.example.contracts.CarType;
import com.example.contracts.PageOf;
import com.example.websupport.Caller;
import com.example.websupport.TableRequest;
import jakarta.validation.Valid;
import org.springframework.http.ResponseEntity;
import org.springframework.security.access.prepost.PreAuthorize;
import org.springframework.security.core.Authentication;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.PutMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RestController;

import java.util.List;

/** For the admin app. */
@RestController
@RequestMapping("/api/v1/booking")
class StaffController {

    private final StaffRides rides;
    private final Pricing pricing;

    StaffController(StaffRides rides, Pricing pricing) {
        this.rides = rides;
        this.pricing = pricing;
    }

    @GetMapping("/search")
    @PreAuthorize("hasAuthority('ride:view')")
    PageOf<StaffRides.RideRow> search(StaffRides.RideFilter filter, @Valid TableRequest table) {
        return rides.search(filter, table);
    }

    @GetMapping("/export")
    @PreAuthorize("hasAuthority('ride:view')")
    ResponseEntity<byte[]> export(Authentication authentication, StaffRides.RideFilter filter, @Valid TableRequest table) {
        Caller caller = Caller.of(authentication);
        caller.requireSecondFactor();
        return rides.export(caller.id(), filter, table);
    }

    /** All rides that are not over. */
    @GetMapping("/open")
    @PreAuthorize("hasAuthority('ride:view')")
    List<StaffRides.OpenRide> open() {
        return rides.open();
    }

    @GetMapping("/cities")
    @PreAuthorize("hasAuthority('ride:view') or hasAuthority('pricing:manage')")
    List<StaffRides.City> cities() {
        return rides.cities();
    }

    /** Every change, and every driver who was asked. */
    @GetMapping("/{id}/timeline")
    @PreAuthorize("hasAuthority('ride:view')")
    StaffRides.Timeline timeline(@PathVariable Long id) {
        return rides.timeline(id);
    }

    @PostMapping("/{id}/force-cancel")
    @PreAuthorize("hasAuthority('ride:manage')")
    BookingView cancel(Authentication authentication, @PathVariable Long id, @Valid @RequestBody StaffRequests.ForceCancel request) {
        return rides.cancel(Caller.of(authentication), id, request);
    }

    @PostMapping("/{id}/reassign")
    @PreAuthorize("hasAuthority('ride:manage')")
    BookingView reassign(Authentication authentication, @PathVariable Long id, @Valid @RequestBody StaffRequests.Reassign request) {
        return rides.reassign(Caller.of(authentication), id, request);
    }

    @GetMapping("/pricing")
    @PreAuthorize("hasAuthority('pricing:manage')")
    List<Pricing.PriceList> prices() {
        return pricing.all();
    }

    @GetMapping("/pricing/{city}/{carType}/history")
    @PreAuthorize("hasAuthority('pricing:manage')")
    List<Pricing.PriceVersion> priceHistory(@PathVariable String city, @PathVariable CarType carType) {
        return pricing.history(city, carType);
    }

    /** What a trip costs now, and what it would cost. */
    @PostMapping("/pricing/{city}/{carType}/preview")
    @PreAuthorize("hasAuthority('pricing:manage')")
    Pricing.Preview previewPrices(@PathVariable String city, @PathVariable CarType carType, @Valid @RequestBody StaffRequests.PreviewPrices request) {
        return pricing.preview(city, carType, request);
    }

    @PutMapping("/pricing/{city}/{carType}")
    @PreAuthorize("hasAuthority('pricing:manage')")
    Pricing.PriceList publishPrices(Authentication authentication, @PathVariable String city, @PathVariable CarType carType,
                                    @Valid @RequestBody StaffRequests.PublishPrices request) {
        return pricing.publish(Caller.of(authentication).id(), city, carType, request);
    }
}
