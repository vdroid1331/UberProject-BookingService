package com.example.uberprojectbookingservice;

import com.example.contracts.CarType;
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
    private long basePaise;
    private long distancePaise;
    private long timePaise;
    /** Up to the minimum fare and to whole rupees. */
    private long adjustmentPaise;
    private long totalPaise;
    @CreationTimestamp
    private Instant createdAt;
    private Instant expiresAt;
}
