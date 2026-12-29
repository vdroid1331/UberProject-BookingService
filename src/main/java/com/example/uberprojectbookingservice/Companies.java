package com.example.uberprojectbookingservice;

import com.example.contracts.BusinessMembership;
import com.example.contracts.CurrencyCode;
import org.springframework.http.HttpStatus;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.stereotype.Component;
import org.springframework.web.client.HttpClientErrorException;
import org.springframework.web.server.ResponseStatusException;

import java.time.LocalDate;
import java.time.LocalDateTime;
import java.time.ZoneId;
import java.time.ZoneOffset;

/** Decides whether a company pays for a ride. The accounts themselves are in the entity service. */
@Component
class Companies {

    private static final ZoneId INDIA = ZoneId.of("Asia/Kolkata");

    private final EntityClient entityClient;
    private final JdbcClient db;

    Companies(EntityClient entityClient, JdbcClient db) {
        this.entityClient = entityClient;
        this.db = db;
    }

    Long payer(Long riderId, long farePaise, CurrencyCode currency) {
        BusinessMembership company;
        try {
            company = entityClient.business(riderId);
        } catch (HttpClientErrorException.NotFound ex) {
            company = null;
        }
        if (company == null || !company.active()) {
            throw new ResponseStatusException(HttpStatus.UNPROCESSABLE_CONTENT, "You cannot use a business account at the moment.");
        }
        if (company.currency() != currency) {
            throw new ResponseStatusException(HttpStatus.UNPROCESSABLE_CONTENT, "Your company does not pay for rides in this currency.");
        }
        if (company.monthlyLimitPaise() != null && spentThisMonth(company.businessId(), riderId) + farePaise > company.monthlyLimitPaise()) {
            throw new ResponseStatusException(HttpStatus.UNPROCESSABLE_CONTENT, "This is more than what your company allows you this month.");
        }
        return company.businessId();
    }

    private long spentThisMonth(Long businessId, Long riderId) {
        LocalDateTime start = LocalDateTime.ofInstant(LocalDate.now(INDIA).withDayOfMonth(1).atStartOfDay(INDIA).toInstant(), ZoneOffset.UTC);
        return db.sql("""
                select coalesce(sum(case status when 'CANCELLED' then coalesce(cancellation_fee_paise, 0) when 'NO_DRIVER_FOUND' then 0 else fare_paise end), 0)
                from booking where business_id = ? and rider_id = ? and created_at >= ?""").params(businessId, riderId, start).query(Long.class).single();
    }
}
