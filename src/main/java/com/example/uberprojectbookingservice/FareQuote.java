package com.example.uberprojectbookingservice;

import com.example.contracts.CarType;
import com.example.contracts.CurrencyCode;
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
import org.hibernate.type.SqlTypes;

import java.time.Instant;
import java.util.List;

@Entity
@Getter
@Setter
public class FareQuote {

    @Id
    @GeneratedValue(strategy = GenerationType.IDENTITY)
    private Long id;
    private Long riderId;
    private String city;
    @JdbcTypeCode(SqlTypes.VARCHAR)
    private ServiceType service = ServiceType.RIDE;
    @Convert(converter = StopList.class)
    private List<TripStop> stops = List.of();
    private Instant scheduledFor;
    private int seats = 1;
    private Integer rentalHours;
    @JdbcTypeCode(SqlTypes.VARCHAR)
    private CarType carType;
    private double startLatitude;
    private double startLongitude;
    private double endLatitude;
    private double endLongitude;
    private String startAddress;
    private String endAddress;
    private long meters;
    private long seconds;
    private boolean estimated;
    @JdbcTypeCode(SqlTypes.VARCHAR)
    private CurrencyCode currency = CurrencyCode.INR;
    private long basePaise;
    private long distancePaise;
    private long timePaise;
    private int surgePercent = 100;
    private long surgePaise;
    /** For example of an airport. */
    private long feesPaise;
    /** What a rental costs beyond its hours and kilometres. Known at the end. */
    private long extraPaise;
    private long discountPaise;
    private String promoCode;
    /** Up to the minimum fare and to an amount people really pay. */
    private long adjustmentPaise;
    private long totalPaise;
    /** Only for the new price of a trip that is changed. */
    private Long bookingId;
    private Integer bookingRevision;
    @CreationTimestamp
    private Instant createdAt;
    private Instant expiresAt;
}
