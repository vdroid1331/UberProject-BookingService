package com.example.uberprojectbookingservice;

import com.example.contracts.BookingStatus;
import com.example.contracts.CarDetails;
import com.example.contracts.DriverPlace;
import com.example.contracts.GeoPoint;
import com.example.contracts.TripStop;
import com.example.kafkasupport.AuditLog;
import com.example.websupport.Caller;
import com.example.websupport.TableQuery;
import jakarta.validation.Valid;
import jakarta.validation.constraints.NotBlank;
import jakarta.validation.constraints.Size;
import org.springframework.http.HttpStatus;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;
import org.springframework.web.server.ResponseStatusException;

import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.security.SecureRandom;
import java.time.Duration;
import java.time.Instant;
import java.util.Base64;
import java.util.HexFormat;
import java.util.List;

/** Links with which friends follow a ride, and calls for help. */
@Service
class Safety {

    /** How long a link works after the ride. */
    private static final Duration LINK_AFTER_RIDE = Duration.ofMinutes(30);
    private static final SecureRandom RANDOM = new SecureRandom();

    record Share(String token) {
    }

    /** What someone with the link sees. Whoever gets it from others sees it too, so there are no last names, codes or prices. */
    record SharedRide(BookingStatus status, String rider, String driver, CarDetails car, GeoPoint pickup, GeoPoint destination, String startAddress, String endAddress,
                      List<TripStop> stops, DriverPlace carPlace) {
    }

    record SosRequest(@Valid GeoPoint position) {
    }

    /** @param raisedBy RIDER or DRIVER */
    record Alert(Long id, Long bookingId, String raisedBy, Long riderId, Long driverId, BookingStatus status, Double latitude, Double longitude,
                 Instant createdAt, Instant handledAt, Long handledBy, String note) {
    }

    record Handle(@NotBlank @Size(max = 500) String note) {
    }

    private final JdbcClient db;
    private final BookingService rides;
    private final BookingRepository bookings;
    private final LocationClient location;
    private final AuditLog audit;

    Safety(JdbcClient db, BookingService rides, BookingRepository bookings, LocationClient location, AuditLog audit) {
        this.db = db;
        this.rides = rides;
        this.bookings = bookings;
        this.location = location;
        this.audit = audit;
    }

    Share share(Caller rider, Long id) {
        Booking booking = rides.find(rider, id);
        if (!BookingService.isRider(rider, booking) || !booking.getStatus().isOpen()) {
            throw new ResponseStatusException(HttpStatus.CONFLICT, "Only a ride that is not over can be shared.");
        }
        byte[] bytes = new byte[24];
        RANDOM.nextBytes(bytes);
        String token = Base64.getUrlEncoder().withoutPadding().encodeToString(bytes);
        db.sql("insert into ride_share (token_hash, booking_id, created_at) values (?, ?, utc_timestamp(6))").params(hash(token), id).update();
        return new Share(token);
    }

    SharedRide shared(String token) {
        Booking booking = db.sql("select booking_id from ride_share where token_hash = ?").param(hash(token)).query(Long.class).optional().flatMap(bookings::findById)
                .filter(b -> b.getStatus().isOpen() || b.getUpdatedAt().isAfter(Instant.now().minus(LINK_AFTER_RIDE)))
                .orElseThrow(() -> new ResponseStatusException(HttpStatus.NOT_FOUND, "This link has ended."));
        RidePeople people = rides.people(booking);
        return new SharedRide(booking.getStatus(), people.rider().firstName(), people.driver() == null ? null : people.driver().firstName(), people.car(),
                booking.pickup(), booking.destination(), booking.getStartAddress(), booking.getEndAddress(), booking.getStops(),
                booking.getDriverId() != null && booking.getStatus().isActive() ? place(booking.getDriverId()) : null);
    }

    private DriverPlace place(Long driverId) {
        try {
            return location.place(driverId);
        } catch (RuntimeException ex) {
            return null;
        }
    }

    private static String hash(String token) {
        try {
            return HexFormat.of().formatHex(MessageDigest.getInstance("SHA-256").digest(token.getBytes(StandardCharsets.UTF_8)));
        } catch (NoSuchAlgorithmException ex) {
            throw new IllegalStateException(ex);
        }
    }

    /** Pressing it again only adds the newer position. */
    @Transactional
    public void help(Caller caller, Long id, GeoPoint position) {
        Booking booking = rides.lock(caller, id);
        if (booking.getStatus() == BookingStatus.SCHEDULED) {
            throw new ResponseStatusException(HttpStatus.CONFLICT, "This ride has not begun.");
        }
        String by = BookingService.isDriver(caller, booking) ? "DRIVER" : "RIDER";
        Double latitude = position == null ? null : position.latitude();
        Double longitude = position == null ? null : position.longitude();
        int known = db.sql("""
                update sos_alert set latitude = coalesce(?, latitude), longitude = coalesce(?, longitude)
                where booking_id = ? and raised_by = ? and handled_at is null""").params(latitude, longitude, id, by).update();
        if (known == 0 && db.sql("select count(*) from sos_alert where booking_id = ? and raised_by = ? and handled_at is null").params(id, by).query(Long.class).single() == 0) {
            db.sql("insert into sos_alert (booking_id, raised_by, latitude, longitude, created_at) values (?, ?, ?, ?, utc_timestamp(6))").params(id, by, latitude, longitude).update();
        }
    }

    /** Open ones first, and the oldest of them on top. */
    List<Alert> alerts() {
        return db.sql("""
                select a.*, b.rider_id, b.driver_id, b.status from sos_alert a join booking b on b.id = a.booking_id
                order by a.handled_at is not null, if(a.handled_at is null, a.id, -a.id) limit 100""").query(TableQuery.rows(Alert.class)).list();
    }

    @Transactional
    public void handle(Long staffId, Long id, String note) {
        if (db.sql("update sos_alert set handled_at = utc_timestamp(6), handled_by = ?, note = ? where id = ? and handled_at is null").params(staffId, note, id).update() == 0) {
            throw new ResponseStatusException(HttpStatus.CONFLICT, "Someone has taken care of this already.");
        }
        audit.entry(staffId, "sos.handle", "sos:" + id).note(note).save();
    }
}
