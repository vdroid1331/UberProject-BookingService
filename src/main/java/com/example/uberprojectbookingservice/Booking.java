package com.example.uberprojectbookingservice;

import com.example.contracts.BookingStatus;
import com.example.contracts.CarType;
import com.example.contracts.CurrencyCode;
import com.example.contracts.GeoPoint;
import com.example.contracts.PaymentMethod;
import com.example.contracts.PaymentStatus;
import com.example.contracts.ServiceType;
import com.example.contracts.TripStop;
import jakarta.persistence.Convert;
import jakarta.persistence.Entity;
import jakarta.persistence.GeneratedValue;
import jakarta.persistence.GenerationType;
import jakarta.persistence.Id;
import lombok.Getter;
import lombok.Setter;
import org.hibernate.annotations.CreationTimestamp;
import org.hibernate.annotations.JdbcTypeCode;
import org.hibernate.annotations.UpdateTimestamp;
import org.hibernate.type.SqlTypes;

import java.time.Instant;
import java.util.List;

@Entity
@Getter
@Setter
public class Booking {

    @Id
    @GeneratedValue(strategy = GenerationType.IDENTITY)
    private Long id;
    @JdbcTypeCode(SqlTypes.VARCHAR)
    private BookingStatus status = BookingStatus.REQUESTED;
    @JdbcTypeCode(SqlTypes.VARCHAR)
    private CarType carType;
    private int attempt = 1;
    /** The search for a driver started with this one. Later than 1 after staff took the ride away from a driver. */
    private int firstAttempt = 1;
    /** When to look for drivers again. */
    private Instant matchDeadline;
    /** Grows with every status change. */
    private int revision = 1;
    private Long riderId;
    private Long driverId;
    private double startLatitude;
    private double startLongitude;
    private double endLatitude;
    private double endLongitude;
    private String startAddress;
    private String endAddress;
    private Instant startTime;
    private Instant endTime;
    private Long totalDistance;
    /** The price the rider agreed to. */
    private Long quoteId;
    private Long farePaise;
    @JdbcTypeCode(SqlTypes.VARCHAR)
    private CurrencyCode currency = CurrencyCode.INR;
    @JdbcTypeCode(SqlTypes.VARCHAR)
    private PaymentMethod paymentMethod;
    /** Empty while nothing has to be paid. */
    @JdbcTypeCode(SqlTypes.VARCHAR)
    private PaymentStatus paymentStatus;
    private long refundedPaise;
    @JdbcTypeCode(SqlTypes.CHAR)
    private String startCode;
    private int startCodeFailures;
    private Instant startCodeLockedUntil;
    private Instant assignedAt;
    private Instant arrivedAt;
    @JdbcTypeCode(SqlTypes.VARCHAR)
    private Actor cancelledBy;
    @JdbcTypeCode(SqlTypes.VARCHAR)
    private CancelReason cancelReason;
    private Long cancellationFeePaise;
    @JdbcTypeCode(SqlTypes.VARCHAR)
    private ServiceType service = ServiceType.RIDE;
    @Convert(converter = StopList.class)
    private List<TripStop> stops = List.of();
    /** How many of the stops the driver has reached. */
    private int nextStop;
    private Instant scheduledFor;
    private int seats = 1;
    /** The rides one car does together. */
    private Long poolId;
    private Integer rentalHours;
    private long discountPaise;
    private int surgePercent = 100;
    /** The company that pays. */
    private Long businessId;
    @CreationTimestamp
    private Instant createdAt;
    @UpdateTimestamp
    private Instant updatedAt;

    public GeoPoint pickup() {
        return new GeoPoint(startLatitude, startLongitude);
    }

    /** Where the driver goes now. */
    GeoPoint target() {
        return status != BookingStatus.IN_RIDE ? pickup() : nextStop < stops.size() ? stops.get(nextStop).location() : destination();
    }

    /** What the driver's share is taken from. The platform pays the discount. */
    Long fullFarePaise() {
        return farePaise == null ? null : farePaise + discountPaise;
    }

    public GeoPoint destination() {
        return new GeoPoint(endLatitude, endLongitude);
    }
}
