package com.example.uberprojectbookingservice;

import com.example.contracts.CarType;
import com.example.contracts.CurrencyCode;
import com.example.contracts.Route;
import com.example.contracts.ServiceType;
import com.example.kafkasupport.AuditLog;
import com.example.websupport.TableQuery;
import org.springframework.http.HttpStatus;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;
import org.springframework.web.server.ResponseStatusException;

import java.time.Instant;
import java.util.List;

/** The price lists. A change makes a new version. Prices that riders were already shown stay as they are. */
@Service
class Pricing {

    record PriceList(String city, ServiceType service, CarType carType, int version, long basePaise, long perKmPaise, long perMinutePaise, long minimumPaise,
                     CurrencyCode currency) {

        FareRule rule() {
            return new FareRule(city, service, carType, basePaise, perKmPaise, perMinutePaise, minimumPaise, currency);
        }
    }

    /** @param changedBy empty for the prices the project started with */
    record PriceVersion(int version, long basePaise, long perKmPaise, long perMinutePaise, long minimumPaise, Long changedBy, String note, Instant createdAt) {
    }

    record Preview(FareDetails now, FareDetails then) {
    }

    private static final String CURRENT = "select r.*, c.currency from fare_rule r join city c on c.name = r.city";
    private static final String ONE = " where city = ? and service = ? and car_type = ?";

    private final JdbcClient db;
    private final AuditLog audit;

    Pricing(JdbcClient db, AuditLog audit) {
        this.db = db;
        this.audit = audit;
    }

    List<PriceList> all() {
        return db.sql(CURRENT + " order by r.city, r.service, r.base_paise").query(TableQuery.rows(PriceList.class)).list();
    }

    List<PriceVersion> history(String city, ServiceType service, CarType carType) {
        return db.sql("select * from fare_rule_history" + ONE + " order by version desc").params(city, service.name(), carType.name()).query(TableQuery.rows(PriceVersion.class)).list();
    }

    Preview preview(String city, ServiceType service, CarType carType, StaffRequests.PreviewPrices request) {
        Route route = new Route(request.meters(), request.seconds(), false);
        PriceList now = find(city, service, carType);
        StaffRequests.Prices p = request.prices();
        FareRule then = new FareRule(city, service, carType, p.basePaise(), p.perKmPaise(), p.perMinutePaise(), p.minimumPaise(), now.currency());
        return new Preview(price(now.rule(), route), price(then, route));
    }

    private static FareDetails price(FareRule rule, Route route) {
        FareQuote quote = new FareQuote();
        rule.apply(quote, route, 100, 0);
        return FareDetails.of(quote);
    }

    @Transactional
    public PriceList publish(Long staffId, String city, ServiceType service, CarType carType, StaffRequests.PublishPrices request) {
        PriceList before = find(city, service, carType);
        StaffRequests.Prices p = request.prices();
        int changed = db.sql("update fare_rule set base_paise = ?, per_km_paise = ?, per_minute_paise = ?, minimum_paise = ?, version = version + 1" + ONE + " and version = ?")
                .params(p.basePaise(), p.perKmPaise(), p.perMinutePaise(), p.minimumPaise(), city, service.name(), carType.name(), request.version()).update();
        if (changed == 0) {
            throw new ResponseStatusException(HttpStatus.CONFLICT, "Someone else changed these prices in the meantime. Please look at them again.");
        }
        PriceList after = find(city, service, carType);
        db.sql("""
                insert into fare_rule_history (city, service, car_type, version, base_paise, per_km_paise, per_minute_paise, minimum_paise, changed_by, note, created_at)
                values (?, ?, ?, ?, ?, ?, ?, ?, ?, ?, utc_timestamp(6))""")
                .params(city, service.name(), carType.name(), after.version(), p.basePaise(), p.perKmPaise(), p.perMinutePaise(), p.minimumPaise(), staffId, request.note()).update();
        audit.entry(staffId, "pricing.change", "pricing:" + city + "/" + service + "/" + carType)
                .change("basePaise", before.basePaise(), after.basePaise()).change("perKmPaise", before.perKmPaise(), after.perKmPaise())
                .change("perMinutePaise", before.perMinutePaise(), after.perMinutePaise()).change("minimumPaise", before.minimumPaise(), after.minimumPaise())
                .change("version", before.version(), after.version()).note(request.note()).save();
        return after;
    }

    private PriceList find(String city, ServiceType service, CarType carType) {
        return db.sql(CURRENT + " where r.city = ? and r.service = ? and r.car_type = ?").params(city, service.name(), carType.name()).query(TableQuery.rows(PriceList.class)).optional()
                .orElseThrow(() -> new ResponseStatusException(HttpStatus.NOT_FOUND));
    }

    @Transactional
    public void setMaxSurge(Long staffId, String city, int percent) {
        Integer before = db.sql("select max_surge_percent from city where name = ?").param(city).query(Integer.class).optional()
                .orElseThrow(() -> new ResponseStatusException(HttpStatus.NOT_FOUND));
        db.sql("update city set max_surge_percent = ? where name = ?").params(percent, city).update();
        audit.entry(staffId, "pricing.max-surge", "city:" + city).change("maxSurgePercent", before, percent).save();
    }
}
