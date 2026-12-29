package com.example.uberprojectbookingservice;

import com.example.contracts.BookingStatus;
import com.example.contracts.BookingView;
import com.example.contracts.CarType;
import com.example.contracts.CurrencyCode;
import com.example.contracts.PageOf;
import com.example.contracts.PaymentMethod;
import com.example.contracts.PaymentStatus;
import com.example.contracts.ServiceType;
import com.example.kafkasupport.AuditLog;
import com.example.websupport.Caller;
import com.example.websupport.TableQuery;
import com.example.websupport.TableRequest;
import org.springframework.http.HttpStatus;
import org.springframework.http.ResponseEntity;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;
import org.springframework.web.server.ResponseStatusException;

import java.time.Instant;
import java.time.LocalDateTime;
import java.time.ZoneOffset;
import java.util.List;

/** Finding rides, and helping when one goes wrong. */
@Service
class StaffRides {

    record RideFilter(String q, BookingStatus status, PaymentStatus paymentStatus, String city, Long riderId, Long driverId, ServiceType service, Instant from, Instant to) {
    }

    record RideRow(Long bookingId, BookingStatus status, Long riderId, Long driverId, String city, ServiceType service, CarType carType, String startAddress, String endAddress,
                   Long farePaise, CurrencyCode currency, PaymentMethod paymentMethod, PaymentStatus paymentStatus, Instant createdAt, Instant endTime) {
    }

    /** @param driverId who had the ride then */
    record TimelineEntry(BookingStatus status, String changedBy, Long driverId, String note, Instant createdAt) {
    }

    record Offer(Long driverId, int attempt, boolean declined, Long etaSeconds, Instant createdAt) {
    }

    record Timeline(List<TimelineEntry> history, List<Offer> offers, CancelReason cancelReason, Instant startedAt, Instant endedAt, long refundedPaise) {
    }

    /** For the live map. */
    record OpenRide(Long bookingId, BookingStatus status, Long riderId, Long driverId, double startLatitude, double startLongitude,
                    double endLatitude, double endLongitude, String startAddress, String endAddress, Instant createdAt) {
    }

    private final JdbcClient db;
    private final BookingService rides;
    private final BookingRepository bookings;
    private final RideChanges changes;
    private final RideMatching matching;
    private final AuditLog audit;

    StaffRides(JdbcClient db, BookingService rides, BookingRepository bookings, RideChanges changes, RideMatching matching, AuditLog audit) {
        this.db = db;
        this.rides = rides;
        this.bookings = bookings;
        this.changes = changes;
        this.matching = matching;
        this.audit = audit;
    }

    PageOf<RideRow> search(RideFilter filter, TableRequest table) {
        return query(filter).page(db, table);
    }

    @Transactional
    public ResponseEntity<byte[]> export(Long staffId, RideFilter filter, TableRequest table) {
        audit.entry(staffId, "ride.export", "rides").save();
        return query(filter).csv(db, table, "rides");
    }

    private static TableQuery<RideRow> query(RideFilter filter) {
        return TableQuery.of(RideRow.class, """
                        select b.id as booking_id, b.status, b.rider_id, b.driver_id, q.city, b.service, b.car_type, b.start_address, b.end_address,
                               b.fare_paise, b.currency, b.payment_method, b.payment_status, b.created_at, b.end_time
                        from booking b left join fare_quote q on q.id = b.quote_id""", "b.id")
                .where("b.id = ? or b.start_address like ? or b.end_address like ?", TableQuery.id(filter.q()), TableQuery.contains(filter.q()), TableQuery.contains(filter.q()))
                .where("b.status = ?", filter.status()).where("b.payment_status = ?", filter.paymentStatus()).where("q.city = ?", filter.city()).where("b.service = ?", filter.service())
                .where("b.rider_id = ?", filter.riderId()).where("b.driver_id = ?", filter.driverId())
                .where("b.created_at >= ?", utc(filter.from())).where("b.created_at < ?", utc(filter.to()))
                .sortable("bookingId", "b.id").sortable("farePaise", "b.fare_paise").sortable("createdAt", "b.created_at");
    }

    private static LocalDateTime utc(Instant time) {
        return time == null ? null : LocalDateTime.ofInstant(time, ZoneOffset.UTC);
    }

    Timeline timeline(Long id) {
        Booking booking = bookings.findById(id).orElseThrow(() -> notFound(id));
        return new Timeline(
                db.sql("select status, changed_by, driver_id, note, created_at from booking_status_history where booking_id = ? order by id").param(id)
                        .query(TableQuery.rows(TimelineEntry.class)).list(),
                db.sql("select driver_id, attempt, declined, eta_seconds, created_at from ride_offer where booking_id = ? order by attempt, driver_id").param(id)
                        .query(TableQuery.rows(Offer.class)).list(),
                booking.getCancelReason(), booking.getStartTime(), booking.getEndTime(), booking.getRefundedPaise());
    }

    List<OpenRide> open() {
        return db.sql("""
                select b.*, b.id as booking_id from booking b
                where b.status in ('REQUESTED', 'DRIVER_ASSIGNED', 'CAB_ARRIVED', 'IN_RIDE') order by b.id desc limit 2000""").query(TableQuery.rows(OpenRide.class)).list();
    }

    /** Works in every open state, also during the ride. Nobody pays anything. */
    @Transactional
    public BookingView cancel(Caller staff, Long id, StaffRequests.ForceCancel request) {
        if (!request.reason().isFor(Actor.STAFF)) {
            throw new ResponseStatusException(HttpStatus.UNPROCESSABLE_CONTENT, "This is not a reason for staff.");
        }
        Booking booking = bookings.lock(id).orElseThrow(() -> notFound(id));
        BookingStatus before = booking.getStatus();
        if (!changes.apply(id, before, BookingStatus.CANCELLED, Actor.STAFF, request.note())) {
            throw new ResponseStatusException(HttpStatus.CONFLICT, "This ride is over already.");
        }
        booking = bookings.findById(id).orElseThrow();
        booking.setCancelledBy(Actor.STAFF);
        booking.setCancelReason(request.reason());
        booking.setCancellationFeePaise(0L);
        audit.entry(staff.id(), "ride.cancel", "ride:" + id).change("status", before, BookingStatus.CANCELLED).change("reason", null, request.reason()).note(request.note()).save();
        return rides.view(staff, booking);
    }

    /** Before the ride starts. Afterwards the rider is in the car, and only cancelling is left. */
    @Transactional
    public BookingView reassign(Caller staff, Long id, StaffRequests.Reassign request) {
        Booking booking = bookings.lock(id).orElseThrow(() -> notFound(id));
        BookingStatus status = booking.getStatus();
        Long driverId = booking.getDriverId();
        if (status != BookingStatus.DRIVER_ASSIGNED && status != BookingStatus.CAB_ARRIVED || !matching.restart(booking, request.note())) {
            throw new ResponseStatusException(HttpStatus.CONFLICT, "Only a ride whose driver is still on the way can get another driver.");
        }
        audit.entry(staff.id(), "ride.reassign", "ride:" + id).change("driverId", driverId, null).note(request.note()).save();
        return rides.view(staff, bookings.findById(id).orElseThrow());
    }

    private static ResponseStatusException notFound(Long id) {
        return new ResponseStatusException(HttpStatus.NOT_FOUND, "Booking " + id + " not found");
    }
}
