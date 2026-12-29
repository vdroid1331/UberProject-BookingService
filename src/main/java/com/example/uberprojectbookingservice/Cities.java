package com.example.uberprojectbookingservice;

import com.example.contracts.CurrencyCode;
import com.example.contracts.GeoPoint;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.stereotype.Component;

import java.util.Comparator;
import java.util.List;
import java.util.Optional;

/** Where which prices and which currency count. */
@Component
class Cities {

    record City(String name, Double latitude, Double longitude, Double radiusKm, int maxSurgePercent, CurrencyCode currency) {

        /** Accurate enough at the size of a city. Empty for the entry that covers everywhere else. */
        Optional<Double> kmTo(GeoPoint point) {
            if (latitude == null) {
                return Optional.empty();
            }
            double north = (point.latitude() - latitude) * 111.2;
            double east = (point.longitude() - longitude) * 111.2 * Math.cos(Math.toRadians(latitude));
            return Optional.of(Math.hypot(north, east)).filter(km -> km <= radiusKm);
        }
    }

    private final JdbcClient db;

    Cities(JdbcClient db) {
        this.db = db;
    }

    /** The entry for everywhere else comes last. */
    List<City> all() {
        return db.sql("select name, latitude, longitude, radius_km, max_surge_percent, currency from city order by latitude is null, name").query(City.class).list();
    }

    City at(GeoPoint point) {
        return at(all(), point);
    }

    static City at(List<City> cities, GeoPoint point) {
        return cities.stream().filter(c -> c.kmTo(point).isPresent()).min(Comparator.comparing(c -> c.kmTo(point).orElseThrow())).orElseGet(cities::getLast);
    }
}
