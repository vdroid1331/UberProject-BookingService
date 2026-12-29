package com.example.uberprojectbookingservice;

import com.example.contracts.BookingView;
import com.example.contracts.CarType;
import com.example.contracts.PageOf;
import com.example.contracts.ServiceType;
import com.example.websupport.Caller;
import com.example.websupport.TableRequest;
import jakarta.validation.Valid;
import jakarta.validation.constraints.Max;
import jakarta.validation.constraints.Min;
import jakarta.validation.constraints.NotNull;
import org.springframework.http.HttpStatus;
import org.springframework.http.ResponseEntity;
import org.springframework.security.access.prepost.PreAuthorize;
import org.springframework.security.core.Authentication;
import org.springframework.web.bind.annotation.DeleteMapping;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.PutMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.ResponseStatus;
import org.springframework.web.bind.annotation.RestController;

import java.util.List;

/** For the admin app. */
@RestController
@RequestMapping("/api/v1/booking")
class StaffController {

    private final StaffRides rides;
    private final Pricing pricing;
    private final Zones zones;
    private final Promos promos;
    private final Safety safety;
    private final Cities cities;

    StaffController(StaffRides rides, Pricing pricing, Zones zones, Promos promos, Safety safety, Cities cities) {
        this.rides = rides;
        this.pricing = pricing;
        this.zones = zones;
        this.promos = promos;
        this.safety = safety;
        this.cities = cities;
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
    List<Cities.City> cities() {
        return cities.all();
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

    @GetMapping("/pricing/{city}/{service}/{carType}/history")
    @PreAuthorize("hasAuthority('pricing:manage')")
    List<Pricing.PriceVersion> priceHistory(@PathVariable String city, @PathVariable ServiceType service, @PathVariable CarType carType) {
        return pricing.history(city, service, carType);
    }

    /** What a trip costs now, and what it would cost. */
    @PostMapping("/pricing/{city}/{service}/{carType}/preview")
    @PreAuthorize("hasAuthority('pricing:manage')")
    Pricing.Preview previewPrices(@PathVariable String city, @PathVariable ServiceType service, @PathVariable CarType carType, @Valid @RequestBody StaffRequests.PreviewPrices request) {
        return pricing.preview(city, service, carType, request);
    }

    @PutMapping("/pricing/{city}/{service}/{carType}")
    @PreAuthorize("hasAuthority('pricing:manage')")
    Pricing.PriceList publishPrices(Authentication authentication, @PathVariable String city, @PathVariable ServiceType service, @PathVariable CarType carType,
                                    @Valid @RequestBody StaffRequests.PublishPrices request) {
        return pricing.publish(Caller.of(authentication).id(), city, service, carType, request);
    }

    record MaxSurge(@NotNull @Min(100) @Max(300) Integer percent) {
    }

    @PutMapping("/cities/{name}/max-surge")
    @ResponseStatus(HttpStatus.NO_CONTENT)
    @PreAuthorize("hasAuthority('pricing:manage')")
    void maxSurge(Authentication authentication, @PathVariable String name, @Valid @RequestBody MaxSurge request) {
        pricing.setMaxSurge(Caller.of(authentication).id(), name, request.percent());
    }

    @GetMapping("/zones")
    @PreAuthorize("hasAuthority('pricing:manage') or hasAuthority('ride:view')")
    List<Zones.ZoneRow> zones() {
        return zones.all();
    }

    @PostMapping("/zones")
    @ResponseStatus(HttpStatus.CREATED)
    @PreAuthorize("hasAuthority('pricing:manage')")
    Zones.ZoneRow createZone(Authentication authentication, @Valid @RequestBody Zones.SaveZone request) {
        return zones.save(Caller.of(authentication).id(), null, request);
    }

    @PutMapping("/zones/{id}")
    @PreAuthorize("hasAuthority('pricing:manage')")
    Zones.ZoneRow changeZone(Authentication authentication, @PathVariable Long id, @Valid @RequestBody Zones.SaveZone request) {
        return zones.save(Caller.of(authentication).id(), id, request);
    }

    @DeleteMapping("/zones/{id}")
    @ResponseStatus(HttpStatus.NO_CONTENT)
    @PreAuthorize("hasAuthority('pricing:manage')")
    void deleteZone(Authentication authentication, @PathVariable Long id) {
        zones.delete(Caller.of(authentication).id(), id);
    }

    @GetMapping("/promos/all")
    @PreAuthorize("hasAuthority('pricing:manage')")
    List<Promos.PromoRow> allPromos() {
        return promos.all();
    }

    @PostMapping("/promos")
    @ResponseStatus(HttpStatus.CREATED)
    @PreAuthorize("hasAuthority('pricing:manage')")
    void createPromo(Authentication authentication, @Valid @RequestBody Promos.SavePromo request) {
        promos.create(Caller.of(authentication).id(), request);
    }

    record Active(@NotNull Boolean active) {
    }

    @PutMapping("/promos/{id}/active")
    @ResponseStatus(HttpStatus.NO_CONTENT)
    @PreAuthorize("hasAuthority('pricing:manage')")
    void activatePromo(Authentication authentication, @PathVariable Long id, @Valid @RequestBody Active request) {
        promos.setActive(Caller.of(authentication).id(), id, request.active());
    }

    @GetMapping("/sos")
    @PreAuthorize("hasAuthority('ride:manage')")
    List<Safety.Alert> alerts() {
        return safety.alerts();
    }

    @PostMapping("/sos/{id}/handle")
    @ResponseStatus(HttpStatus.NO_CONTENT)
    @PreAuthorize("hasAuthority('ride:manage')")
    void handle(Authentication authentication, @PathVariable Long id, @Valid @RequestBody Safety.Handle request) {
        safety.handle(Caller.of(authentication).id(), id, request.note());
    }
}
