package com.example.uberprojectbookingservice;

import com.example.contracts.Flag;
import com.example.contracts.GeoPoint;
import com.example.contracts.Route;
import com.example.contracts.RouteRequest;
import com.example.websupport.Flags;
import org.springframework.http.HttpStatus;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.scheduling.annotation.Scheduled;
import org.springframework.stereotype.Service;
import org.springframework.web.server.ResponseStatusException;

import java.time.Duration;
import java.time.Instant;
import java.util.Comparator;
import java.util.List;
import java.util.Optional;
import java.util.concurrent.TimeUnit;

/** Calculates fares and remembers what each rider was shown. */
@Service
class FareService {

    private static final Duration VALID_FOR = Duration.ofMinutes(10);
    private static final long MIN_METERS = 100;
    private static final long MAX_METERS = 200_000;

    private record City(String name, Double latitude, Double longitude, Double radiusKm) {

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

    private final LocationClient locationClient;
    private final FareQuoteRepository quotes;
    private final JdbcClient db;
    private final Flags flags;

    FareService(LocationClient locationClient, FareQuoteRepository quotes, JdbcClient db, Flags flags) {
        this.locationClient = locationClient;
        this.quotes = quotes;
        this.db = db;
        this.flags = flags;
    }

    /** One quote per car type, cheapest first. */
    List<QuoteView> quote(Long riderId, QuoteRequest request) {
        checkOpen();
        Route route = locationClient.route(new RouteRequest(request.startLocation(), request.endLocation()));
        if (route.meters() < MIN_METERS || route.meters() > MAX_METERS) {
            throw new ResponseStatusException(HttpStatus.UNPROCESSABLE_CONTENT, "Rides are between 100 metres and 200 km long.");
        }
        Instant expiresAt = Instant.now().plus(VALID_FOR);
        List<FareQuote> all = rules(request.startLocation()).stream().map(rule -> {
            FareQuote quote = new FareQuote();
            rule.apply(quote, route);
            quote.setRiderId(riderId);
            quote.setStartLatitude(request.startLocation().latitude());
            quote.setStartLongitude(request.startLocation().longitude());
            quote.setEndLatitude(request.endLocation().latitude());
            quote.setEndLongitude(request.endLocation().longitude());
            quote.setStartAddress(request.startAddress());
            quote.setEndAddress(request.endAddress());
            quote.setExpiresAt(expiresAt);
            return quote;
        }).toList();
        return quotes.saveAll(all).stream().sorted(Comparator.comparing(FareQuote::getTotalPaise))
                .map(q -> new QuoteView(q.getId(), q.getCarType(), FareDetails.of(q), q.getExpiresAt())).toList();
    }

    void checkOpen() {
        if (!flags.isOn(Flag.BOOKINGS)) {
            throw new ResponseStatusException(HttpStatus.SERVICE_UNAVAILABLE, "New rides are paused at the moment. Please try again later.");
        }
    }

    /** Someone else's quote looks the same as one that does not exist. */
    FareQuote accept(Long riderId, Long quoteId) {
        FareQuote quote = quotes.findById(quoteId).filter(q -> q.getRiderId().equals(riderId))
                .orElseThrow(() -> new ResponseStatusException(HttpStatus.UNPROCESSABLE_CONTENT, "This price was not found."));
        if (quote.getExpiresAt().isBefore(Instant.now())) {
            throw new ResponseStatusException(HttpStatus.UNPROCESSABLE_CONTENT, "This price has expired. Please ask for a new one.");
        }
        return quote;
    }

    FareDetails details(Long quoteId) {
        return quotes.findById(quoteId).map(FareDetails::of).orElse(null);
    }

    private List<FareRule> rules(GeoPoint start) {
        String city = db.sql("select name, latitude, longitude, radius_km from city").query(City.class).list().stream()
                .filter(c -> c.kmTo(start).isPresent()).min(Comparator.comparing(c -> c.kmTo(start).orElseThrow())).map(City::name).orElse("Elsewhere");
        return db.sql("select * from fare_rule where city = ?").param(city).query(FareRule.class).list();
    }

    /** Prices nobody used are not needed after they expire. */
    @Scheduled(fixedDelay = 1, timeUnit = TimeUnit.HOURS)
    void removeUnused() {
        db.sql("""
                delete from fare_quote where expires_at < utc_timestamp(6) - interval 1 day
                and not exists (select 1 from booking where booking.quote_id = fare_quote.id) limit 10000""").update();
    }
}
