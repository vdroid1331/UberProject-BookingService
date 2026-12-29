package com.example.uberprojectbookingservice;

import com.example.contracts.Flag;
import com.example.contracts.GeoPoint;
import com.example.contracts.Route;
import com.example.contracts.RouteRequest;
import com.example.contracts.ServiceType;
import com.example.contracts.Surge;
import com.example.contracts.TripStop;
import com.example.websupport.Flags;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.http.HttpStatus;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.scheduling.annotation.Scheduled;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Propagation;
import org.springframework.transaction.annotation.Transactional;
import org.springframework.web.server.ResponseStatusException;

import java.time.Duration;
import java.time.Instant;
import java.util.Comparator;
import java.util.List;
import java.util.Objects;
import java.util.concurrent.TimeUnit;
import java.util.stream.Stream;

/** Calculates fares and remembers what each rider was shown. */
@Service
class FareService {

    private static final Logger log = LoggerFactory.getLogger(FareService.class);
    private static final Duration VALID_FOR = Duration.ofMinutes(10);
    /** The driver moves on while the rider thinks about the new price. */
    private static final Duration CHANGE_VALID_FOR = Duration.ofMinutes(2);
    private static final long MIN_METERS = 100;
    private static final long METERS_PER_RENTAL_HOUR = 10_000;
    private static final Duration SOONEST = Duration.ofMinutes(30);
    private static final Duration LATEST = Duration.ofDays(30);

    private final LocationClient locationClient;
    private final FareQuoteRepository quotes;
    private final Zones zones;
    private final Promos promos;
    private final Cities cities;
    private final JdbcClient db;
    private final Flags flags;

    FareService(LocationClient locationClient, FareQuoteRepository quotes, Zones zones, Promos promos, Cities cities, JdbcClient db, Flags flags) {
        this.locationClient = locationClient;
        this.quotes = quotes;
        this.zones = zones;
        this.promos = promos;
        this.cities = cities;
        this.db = db;
        this.flags = flags;
    }

    /** One quote per car type, cheapest first. */
    List<QuoteView> quote(Long riderId, QuoteRequest request) {
        checkOpen();
        check(request);
        ServiceType service = request.service();
        GeoPoint start = request.startLocation();
        GeoPoint end = request.endLocation() == null ? start : request.endLocation();
        Cities.City city = cities.at(start);
        long fees = zones.checkPickup(start, point -> cities.at(point).name().equals(city.name()));
        Promos.Promo promo = request.promoCode() == null ? null : promos.check(riderId, request.promoCode(), city, service);
        Route route = service == ServiceType.RENTAL ? new Route(request.rentalHours() * METERS_PER_RENTAL_HOUR, request.rentalHours() * 3600L, false)
                : route(service, start, request.stops().stream().map(QuoteRequest.Stop::location).toList(), end);
        int surge = surge(request, city);
        Instant expiresAt = Instant.now().plus(VALID_FOR);
        List<FareQuote> all = rules(city.name(), service).stream().map(rule -> {
            FareQuote quote = new FareQuote();
            rule.apply(quote, route, surge, fees);
            if (service == ServiceType.POOL && request.seats() == 2) {
                quote.setExtraPaise(city.currency().roundUp(quote.getTotalPaise() / 2)); // the second seat costs half
                quote.setTotalPaise(quote.getTotalPaise() + quote.getExtraPaise());
            }
            if (promo != null) {
                quote.setPromoCode(promo.code());
                discount(quote, promo.discount(quote.getTotalPaise()));
            }
            quote.setRiderId(riderId);
            setTrip(quote, start, request.startAddress(), end, request.endAddress(), QuoteRequest.open(request.stops()));
            quote.setScheduledFor(request.scheduledFor());
            quote.setSeats(request.seats());
            quote.setRentalHours(service == ServiceType.RENTAL ? request.rentalHours() : null);
            quote.setExpiresAt(expiresAt);
            return quote;
        }).toList();
        return quotes.saveAll(all).stream().sorted(Comparator.comparing(FareQuote::getTotalPaise)).map(FareService::view).toList();
    }

    private void check(QuoteRequest request) {
        ServiceType service = request.service();
        if (service == ServiceType.RENTAL ? request.rentalHours() == null : request.endLocation() == null) {
            throw refused(service == ServiceType.RENTAL ? "Please choose how many hours you need the car." : "Please choose a destination.");
        }
        if (!request.stops().isEmpty() && service != ServiceType.RIDE && service != ServiceType.INTERCITY) {
            throw refused("Stops are not possible here.");
        }
        if (service == ServiceType.POOL && !flags.isOn(Flag.POOLING)) {
            throw refused("Shared rides are not possible at the moment.");
        }
        if (service != ServiceType.POOL && request.seats() != 1) {
            throw refused("Seats are only chosen for shared rides.");
        }
        if (request.scheduledFor() != null) {
            Duration ahead = Duration.between(Instant.now(), request.scheduledFor());
            if (service == ServiceType.POOL) {
                throw refused("Shared rides start right away.");
            }
            if (ahead.compareTo(SOONEST) < 0 || ahead.compareTo(LATEST) > 0) {
                throw refused("Rides can be scheduled from 30 minutes to 30 days ahead.");
            }
        }
    }

    private Route route(ServiceType service, GeoPoint start, List<GeoPoint> via, GeoPoint end) {
        Route route = locationClient.route(new RouteRequest(start, end, via));
        long min = service == ServiceType.INTERCITY ? 30_000 : MIN_METERS;
        long max = service == ServiceType.INTERCITY ? 1_000_000 : service == ServiceType.POOL ? 60_000 : 200_000;
        if (route.meters() < min || route.meters() > max) {
            throw refused(service == ServiceType.INTERCITY ? "Intercity trips are between 30 and 1000 km long." : service == ServiceType.POOL
                    ? "Shared rides are between 100 metres and 60 km long." : "Rides are between 100 metres and 200 km long.");
        }
        return route;
    }

    /** A price is never held up by this: without an answer it is the normal one. Later rides have a fixed price too. */
    private int surge(QuoteRequest request, Cities.City city) {
        boolean possible = request.service() == ServiceType.RIDE || request.service() == ServiceType.POOL;
        if (!possible || request.scheduledFor() != null || !flags.isOn(Flag.SURGE)) {
            return 100;
        }
        try {
            Surge surge = locationClient.surge(request.startLocation().latitude(), request.startLocation().longitude());
            return surge == null ? 100 : Math.clamp(surge.percent(), 100, Math.max(100, city.maxSurgePercent()));
        } catch (RuntimeException ex) {
            log.warn("No demand prices: {}", ex.toString());
            return 100;
        }
    }

    /**
     * The new price of a ride whose trip changes: the way the car really takes, with the price list, surge and discount of the first price.
     *
     * @param driven where the car has been, up to where it is now
     */
    QuoteView quoteChange(Booking booking, List<GeoPoint> driven, List<TripStop> stops, GeoPoint end, String endAddress) {
        FareQuote before = quotes.findById(booking.getQuoteId()).orElseThrow();
        List<GeoPoint> via = Stream.concat(driven.stream(), stops.stream().filter(stop -> stop.reachedAt() == null).map(TripStop::location)).toList();
        Route route = route(booking.getService(), booking.pickup(), via, end);
        FareRule rule = rules(before.getCity(), booking.getService()).stream().filter(r -> r.carType() == booking.getCarType()).findFirst()
                .orElseThrow(() -> refused("This trip cannot be changed."));
        FareQuote quote = new FareQuote();
        rule.apply(quote, route, before.getSurgePercent(), before.getFeesPaise());
        quote.setPromoCode(before.getPromoCode());
        discount(quote, promos.discountAgain(before.getPromoCode(), quote.getTotalPaise(), quote.getCurrency()));
        quote.setRiderId(booking.getRiderId());
        setTrip(quote, booking.pickup(), booking.getStartAddress(), end, endAddress, stops);
        quote.setScheduledFor(booking.getScheduledFor());
        quote.setBookingId(booking.getId());
        quote.setBookingRevision(booking.getRevision());
        quote.setExpiresAt(Instant.now().plus(CHANGE_VALID_FOR));
        return view(quotes.save(quote));
    }

    private static void discount(FareQuote quote, long paise) {
        quote.setDiscountPaise(paise);
        quote.setTotalPaise(quote.getTotalPaise() - paise);
    }

    private static void setTrip(FareQuote quote, GeoPoint start, String startAddress, GeoPoint end, String endAddress, List<TripStop> stops) {
        quote.setStartLatitude(start.latitude());
        quote.setStartLongitude(start.longitude());
        quote.setEndLatitude(end.latitude());
        quote.setEndLongitude(end.longitude());
        quote.setStartAddress(startAddress);
        quote.setEndAddress(endAddress);
        quote.setStops(stops);
    }

    static QuoteView view(FareQuote q) {
        return new QuoteView(q.getId(), q.getCarType(), FareDetails.of(q), q.getExpiresAt());
    }

    /** What a rental costs beyond its package. Ten minutes and one kilometre more are free. */
    @Transactional(propagation = Propagation.MANDATORY)
    public long addExtra(Booking booking, long meters, long seconds) {
        FareQuote quote = quotes.findById(booking.getQuoteId()).orElseThrow();
        long moreMeters = meters - quote.getMeters() <= 1000 ? 0 : meters - quote.getMeters();
        long moreSeconds = seconds - quote.getSeconds() <= 600 ? 0 : seconds - quote.getSeconds();
        long extra = rules(quote.getCity(), ServiceType.RENTAL).stream().filter(r -> r.carType() == quote.getCarType()).findFirst()
                .map(rule -> rule.extra(moreMeters, moreSeconds)).orElse(0L);
        quote.setExtraPaise(extra);
        quote.setTotalPaise(quote.getTotalPaise() + extra);
        return extra;
    }

    void checkOpen() {
        if (!flags.isOn(Flag.BOOKINGS)) {
            throw new ResponseStatusException(HttpStatus.SERVICE_UNAVAILABLE, "New rides are paused at the moment. Please try again later.");
        }
    }

    /**
     * Someone else's quote looks the same as one that does not exist.
     *
     * @param bookingId only for the new price of a ride
     */
    FareQuote accept(Long riderId, Long quoteId, Long bookingId) {
        FareQuote quote = quotes.findById(quoteId).filter(q -> q.getRiderId().equals(riderId) && Objects.equals(q.getBookingId(), bookingId))
                .orElseThrow(() -> refused("This price was not found."));
        if (quote.getExpiresAt().isBefore(Instant.now())) {
            throw refused("This price has expired. Please ask for a new one.");
        }
        return quote;
    }

    FareDetails details(Long quoteId) {
        return quotes.findById(quoteId).map(FareDetails::of).orElse(null);
    }

    private List<FareRule> rules(String city, ServiceType service) {
        return db.sql("select r.*, c.currency from fare_rule r join city c on c.name = r.city where r.city = ? and r.service = ?").params(city, service.name()).query(FareRule.class).list();
    }

    private static ResponseStatusException refused(String why) {
        return new ResponseStatusException(HttpStatus.UNPROCESSABLE_CONTENT, why);
    }

    /** Prices nobody used are not needed after they expire. */
    @Scheduled(fixedDelay = 1, timeUnit = TimeUnit.HOURS)
    void removeUnused() {
        db.sql("""
                delete from fare_quote where expires_at < utc_timestamp(6) - interval 1 day
                and not exists (select 1 from booking where booking.quote_id = fare_quote.id) limit 10000""").update();
    }
}
