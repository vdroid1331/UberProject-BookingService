package com.example.uberprojectbookingservice;

import com.example.contracts.BookingStatus;
import org.springframework.boot.context.properties.ConfigurationProperties;

import java.time.Duration;
import java.time.Instant;

/**
 * What cancelling costs the rider.
 *
 * @param freeTime        after a driver was assigned
 * @param feePaise        after that time
 * @param arrivedFeePaise once the driver is at the pickup
 * @param noShowTime      how long a driver waits there before the rider counts as not coming
 */
@ConfigurationProperties("cancellation")
record CancellationRules(Duration freeTime, long feePaise, long arrivedFeePaise, Duration noShowTime) {

    long fee(Booking booking, Actor actor, CancelReason reason, Instant now) {
        long fee = switch (actor) {
            case RIDER -> switch (booking.getStatus()) {
                case CAB_ARRIVED -> arrivedFeePaise;
                case DRIVER_ASSIGNED -> isOver(booking.getAssignedAt(), freeTime, now) ? feePaise : 0;
                default -> 0;
            };
            case DRIVER -> reason == CancelReason.RIDER_NO_SHOW ? arrivedFeePaise : 0;
            case STAFF, SYSTEM -> 0;
        };
        return booking.getFarePaise() == null ? 0 : Math.min(fee, booking.getFarePaise());
    }

    boolean isNoShow(Booking booking, Instant now) {
        return booking.getStatus() == BookingStatus.CAB_ARRIVED && isOver(booking.getArrivedAt(), noShowTime, now);
    }

    private static boolean isOver(Instant start, Duration time, Instant now) {
        return start != null && !now.isBefore(start.plus(time));
    }
}
