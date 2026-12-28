package com.example.uberprojectbookingservice;

import com.example.contracts.BookingStatus;
import com.example.contracts.CarType;
import com.example.contracts.GeoPoint;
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

@Entity
@Getter
@Setter
public class Booking {

    @Id
    @GeneratedValue(strategy = GenerationType.IDENTITY)
    private Long id;
    @JdbcTypeCode(SqlTypes.VARCHAR)
    private BookingStatus status = BookingStatus.REQUESTED;
    /** Empty when any car will do. */
    @JdbcTypeCode(SqlTypes.VARCHAR)
    private CarType carType;
    private int attempt = 1;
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
    private Instant startTime;
    private Instant endTime;
    private Long totalDistance;
    @CreationTimestamp
    private Instant createdAt;
    @UpdateTimestamp
    private Instant updatedAt;

    public GeoPoint pickup() {
        return new GeoPoint(startLatitude, startLongitude);
    }

    public GeoPoint destination() {
        return new GeoPoint(endLatitude, endLongitude);
    }
}
