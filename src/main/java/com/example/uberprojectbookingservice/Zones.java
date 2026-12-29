package com.example.uberprojectbookingservice;

import com.example.contracts.CurrencyCode;
import com.example.contracts.GeoPoint;
import com.example.contracts.Zone;
import com.example.kafkasupport.AuditLog;
import jakarta.validation.Valid;
import jakarta.validation.constraints.Max;
import jakarta.validation.constraints.Min;
import jakarta.validation.constraints.NotBlank;
import jakarta.validation.constraints.NotNull;
import jakarta.validation.constraints.Size;
import org.springframework.dao.DuplicateKeyException;
import org.springframework.http.HttpStatus;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;
import org.springframework.web.server.ResponseStatusException;
import tools.jackson.databind.json.JsonMapper;

import java.util.List;
import java.util.function.Predicate;

/** Areas on the map: where rides can start, and airports. */
@Service
class Zones {

    /**
     * @param pickupFeePaise only for an airport
     * @param currency       of the city it is in
     */
    record ZoneRow(Long id, String name, Zone.Type type, List<GeoPoint> area, long pickupFeePaise, CurrencyCode currency, boolean active) {

        Zone zone() {
            return new Zone(id, name, type, area);
        }
    }

    record SaveZone(@NotBlank @Size(max = 100) String name, @NotNull Zone.Type type, @NotNull @Size(min = 3, max = 100) List<@NotNull @Valid GeoPoint> area,
                    @NotNull @Min(0) @Max(100_000) Long pickupFeePaise, @NotNull Boolean active) {
    }

    private final JdbcClient db;
    private final AuditLog audit;
    private final JsonMapper json;
    private final Cities cities;

    Zones(JdbcClient db, AuditLog audit, JsonMapper json, Cities cities) {
        this.db = db;
        this.audit = audit;
        this.json = json;
        this.cities = cities;
    }

    List<ZoneRow> all() {
        List<Cities.City> all = cities.all();
        return db.sql("select * from zone order by type, name").query((row, n) -> {
            List<GeoPoint> area = List.of(json.readValue(row.getString("area"), GeoPoint[].class));
            return new ZoneRow(row.getLong("id"), row.getString("name"), Zone.Type.valueOf(row.getString("type")), area,
                    row.getLong("pickup_fee_paise"), Cities.at(all, area.getFirst()).currency(), row.getBoolean("active"));
        }).list();
    }

    List<ZoneRow> active() {
        return all().stream().filter(ZoneRow::active).toList();
    }

    /**
     * What a pickup here costs extra.
     *
     * @param inCity tells whether an area belongs to the city of the pickup. Only then its service areas count
     */
    long checkPickup(GeoPoint pickup, Predicate<GeoPoint> inCity) {
        List<ZoneRow> zones = active();
        List<ZoneRow> here = zones.stream().filter(zone -> zone.zone().contains(pickup)).toList();
        boolean limited = zones.stream().anyMatch(zone -> zone.type() == Zone.Type.SERVICE_AREA && zone.area().stream().anyMatch(inCity));
        if (here.stream().anyMatch(zone -> zone.type() == Zone.Type.NO_PICKUP) || limited && here.stream().noneMatch(zone -> zone.type() == Zone.Type.SERVICE_AREA)) {
            throw new ResponseStatusException(HttpStatus.UNPROCESSABLE_CONTENT, "We cannot pick you up here. Please choose another place.");
        }
        return here.stream().filter(zone -> zone.type() == Zone.Type.AIRPORT).mapToLong(ZoneRow::pickupFeePaise).max().orElse(0);
    }

    /** @param id empty for a new one */
    @Transactional
    public ZoneRow save(Long staffId, Long id, SaveZone request) {
        ZoneRow before = id == null ? null : find(id);
        try {
            Object[] values = {request.name().strip(), request.type().name(), json.writeValueAsString(request.area()), request.pickupFeePaise(), request.active()};
            if (id == null) {
                db.sql("insert into zone (name, type, area, pickup_fee_paise, active) values (?, ?, ?, ?, ?)").params(values).update();
            } else {
                db.sql("update zone set name = ?, type = ?, area = ?, pickup_fee_paise = ?, active = ? where id = ?").params(values).param(id).update();
            }
        } catch (DuplicateKeyException ex) {
            throw new ResponseStatusException(HttpStatus.CONFLICT, "There is an area with this name.");
        }
        ZoneRow after = all().stream().filter(zone -> zone.name().equals(request.name().strip())).findFirst().orElseThrow();
        audit.entry(staffId, id == null ? "zone.create" : "zone.change", "zone:" + after.id()).change("name", before == null ? null : before.name(), after.name())
                .change("type", before == null ? null : before.type(), after.type()).change("active", before == null ? null : before.active(), after.active())
                .change("pickupFeePaise", before == null ? null : before.pickupFeePaise(), after.pickupFeePaise())
                .change("points", before == null ? null : before.area().size(), after.area().size()).save();
        return after;
    }

    @Transactional
    public void delete(Long staffId, Long id) {
        ZoneRow zone = find(id);
        db.sql("delete from zone where id = ?").param(id).update();
        audit.entry(staffId, "zone.delete", "zone:" + id).change("name", zone.name(), null).save();
    }

    private ZoneRow find(Long id) {
        return all().stream().filter(zone -> zone.id().equals(id)).findFirst().orElseThrow(() -> new ResponseStatusException(HttpStatus.NOT_FOUND));
    }
}
