package com.example.uberprojectbookingservice;

import com.example.contracts.App;
import com.example.contracts.BookingStatus;
import com.example.contracts.RideMessageSent;
import com.example.kafkasupport.Outbox;
import com.example.websupport.Caller;
import com.example.websupport.TableQuery;
import jakarta.validation.constraints.NotBlank;
import jakarta.validation.constraints.Size;
import org.springframework.http.HttpStatus;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.scheduling.annotation.Scheduled;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;
import org.springframework.web.server.ResponseStatusException;

import java.time.Instant;
import java.util.List;
import java.util.Set;
import java.util.concurrent.TimeUnit;

/** The rider and the driver reach each other without knowing each other's number. */
@Service
class RideContact {

    private static final Set<BookingStatus> TOGETHER = Set.of(BookingStatus.DRIVER_ASSIGNED, BookingStatus.CAB_ARRIVED, BookingStatus.IN_RIDE);
    private static final int PER_MINUTE = 20;

    record Message(Long id, App sender, String body, Instant createdAt) {
    }

    record Send(@NotBlank @Size(max = 500) String body) {
    }

    /** @param test nobody answers this number, because no phone provider is connected */
    record Call(String number, boolean test) {
    }

    private final JdbcClient db;
    private final BookingService rides;
    private final EntityClient entityClient;
    private final CallProvider calls;
    private final Outbox outbox;

    RideContact(JdbcClient db, BookingService rides, EntityClient entityClient, CallProvider calls, Outbox outbox) {
        this.db = db;
        this.rides = rides;
        this.entityClient = entityClient;
        this.calls = calls;
        this.outbox = outbox;
    }

    /** Staff who manage rides can read it too, for complaints. */
    List<Message> messages(Caller caller, Long id) {
        Booking booking = rides.find(caller, id);
        if (!BookingService.isRider(caller, booking) && !BookingService.isDriver(caller, booking) && !caller.has("ride:manage")) {
            throw BookingService.notFound(id);
        }
        return db.sql("select id, sender, body, created_at from ride_message where booking_id = ? order by id limit 500").param(id).query(TableQuery.rows(Message.class)).list();
    }

    @Transactional
    public Message send(Caller caller, Long id, String body) {
        Booking booking = checked(rides.lock(caller, id));
        App sender = BookingService.isDriver(caller, booking) ? App.DRIVER : App.RIDER;
        long lately = db.sql("select count(*) from ride_message where booking_id = ? and sender = ? and created_at > utc_timestamp(6) - interval 1 minute")
                .params(id, sender.name()).query(Long.class).single();
        if (lately >= PER_MINUTE) {
            throw new ResponseStatusException(HttpStatus.TOO_MANY_REQUESTS, "Too many messages. Please wait a moment.");
        }
        db.sql("insert into ride_message (booking_id, sender, body, created_at) values (?, ?, ?, utc_timestamp(6))").params(id, sender.name(), body.strip()).update();
        Message message = db.sql("select id, sender, body, created_at from ride_message where id = last_insert_id()").query(TableQuery.rows(Message.class)).single();
        outbox.add(RideMessageSent.of(id, booking.getRiderId(), booking.getDriverId(), message.id(), sender, message.body()));
        return message;
    }

    Call call(Caller caller, Long id) {
        Booking booking = checked(rides.find(caller, id));
        if (!BookingService.isRider(caller, booking) && !BookingService.isDriver(caller, booking)) {
            throw BookingService.notFound(id);
        }
        return calls.connect(id, entityClient.rider(booking.getRiderId()).phoneNumber(), entityClient.driver(booking.getDriverId()).phoneNumber());
    }

    private static Booking checked(Booking booking) {
        if (!TOGETHER.contains(booking.getStatus())) {
            throw new ResponseStatusException(HttpStatus.CONFLICT, "This is only possible while you ride together.");
        }
        return booking;
    }

    @Scheduled(fixedDelay = 6, timeUnit = TimeUnit.HOURS)
    void forgetOldMessages() {
        db.sql("delete from ride_message where created_at < utc_timestamp(6) - interval 90 day limit 10000").update();
    }
}
