package com.example.uberprojectbookingservice;

import com.example.contracts.BookingStatus;
import com.example.contracts.CurrencyCode;
import org.springframework.boot.context.properties.ConfigurationProperties;

import java.time.Duration;
import java.time.Instant;
import java.util.Map;

/**
 * What cancelling costs the rider.
 *
 * @param freeTime   after a driver was assigned
 * @param fees       in every currency
 * @param noShowTime how long a driver waits there before the rider counts as not coming
 */
@ConfigurationProperties("cancellation")
record CancellationRules(Duration freeTime, Map<CurrencyCode, Fees> fees, Duration noShowTime) {

    /**
     * @param latePaise    after the free time
     * @param arrivedPaise once the driver is at the pickup
     */
    record Fees(long latePaise, long arrivedPaise) {
    }

    CancellationRules {
        for (CurrencyCode currency : CurrencyCode.values()) {
            if (!fees.containsKey(currency)) {
                throw new IllegalArgumentException("cancellation.fees has nothing for " + currency);
            }
        }
    }

    long fee(Booking booking, Actor actor, CancelReason reason, Instant now) {
        Fees fees = this.fees.get(booking.getCurrency());
        long fee = switch (actor) {
            case RIDER -> switch (booking.getStatus()) {
                case CAB_ARRIVED -> fees.arrivedPaise();
                case DRIVER_ASSIGNED -> isOver(booking.getAssignedAt(), freeTime, now) ? fees.latePaise() : 0;
                default -> 0;
            };
            case DRIVER -> reason == CancelReason.RIDER_NO_SHOW ? fees.arrivedPaise() : 0;
            case STAFF, SYSTEM -> 0;
        };
        return booking.getFarePaise() == null ? 0 : Math.min(fee, booking.getFarePaise());
    }

    boolean isNoShow(Booking booking, Instant now) {
        return booking.getStatus() == BookingStatus.CAB_ARRIVED && isOver(waitingSince(booking), noShowTime, now);
    }

    /** A driver who is early for a scheduled ride waits until its time first. */
    private static Instant waitingSince(Booking booking) {
        Instant arrived = booking.getArrivedAt();
        return arrived != null && booking.getScheduledFor() != null && booking.getScheduledFor().isAfter(arrived) ? booking.getScheduledFor() : arrived;
    }

    private static boolean isOver(Instant start, Duration time, Instant now) {
        return start != null && !now.isBefore(start.plus(time));
    }
}
