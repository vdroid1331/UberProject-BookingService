package com.example.uberprojectbookingservice;

import com.example.contracts.Zone;
import org.springframework.security.access.prepost.PreAuthorize;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.RestController;

import java.util.List;

/** For the location service, which keeps the queues at airports. The gateway does not route here. */
@RestController
class ZoneController {

    private final Zones zones;

    ZoneController(Zones zones) {
        this.zones = zones;
    }

    @GetMapping("/internal/zones")
    @PreAuthorize("hasRole('SERVICE')")
    List<Zone> zones() {
        return zones.active().stream().map(Zones.ZoneRow::zone).toList();
    }
}
