package com.example.uberprojectbookingservice;

import com.example.contracts.CarType;
import com.example.contracts.Route;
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

    record PriceList(String city, CarType carType, int version, long basePaise, long perKmPaise, long perMinutePaise, long minimumPaise) {

        FareRule rule() {
            return new FareRule(city, carType, basePaise, perKmPaise, perMinutePaise, minimumPaise);
        }
    }

    /** @param changedBy empty for the prices the project started with */
    record PriceVersion(int version, long basePaise, long perKmPaise, long perMinutePaise, long minimumPaise, Long changedBy, String note, Instant createdAt) {
    }

    record Preview(FareDetails now, FareDetails then) {
    }

    private static final String ONE = " where city = ? and car_type = ?";

    private final JdbcClient db;
    private final AuditLog audit;

    Pricing(JdbcClient db, AuditLog audit) {
        this.db = db;
        this.audit = audit;
    }

    List<PriceList> all() {
        return db.sql("select * from fare_rule order by city, base_paise").query(TableQuery.rows(PriceList.class)).list();
    }

    List<PriceVersion> history(String city, CarType carType) {
        return db.sql("select * from fare_rule_history" + ONE + " order by version desc").params(city, carType.name()).query(TableQuery.rows(PriceVersion.class)).list();
    }

    Preview preview(String city, CarType carType, StaffRequests.PreviewPrices request) {
        Route route = new Route(request.meters(), request.seconds(), false);
        return new Preview(price(find(city, carType).rule(), route), price(rule(city, carType, request.prices()), route));
    }

    private static FareDetails price(FareRule rule, Route route) {
        FareQuote quote = new FareQuote();
        rule.apply(quote, route);
        return FareDetails.of(quote);
    }

    private static FareRule rule(String city, CarType carType, StaffRequests.Prices p) {
        return new FareRule(city, carType, p.basePaise(), p.perKmPaise(), p.perMinutePaise(), p.minimumPaise());
    }

    @Transactional
    public PriceList publish(Long staffId, String city, CarType carType, StaffRequests.PublishPrices request) {
        PriceList before = find(city, carType);
        StaffRequests.Prices p = request.prices();
        int changed = db.sql("update fare_rule set base_paise = ?, per_km_paise = ?, per_minute_paise = ?, minimum_paise = ?, version = version + 1" + ONE + " and version = ?")
                .params(p.basePaise(), p.perKmPaise(), p.perMinutePaise(), p.minimumPaise(), city, carType.name(), request.version()).update();
        if (changed == 0) {
            throw new ResponseStatusException(HttpStatus.CONFLICT, "Someone else changed these prices in the meantime. Please look at them again.");
        }
        PriceList after = find(city, carType);
        db.sql("""
                insert into fare_rule_history (city, car_type, version, base_paise, per_km_paise, per_minute_paise, minimum_paise, changed_by, note, created_at)
                values (?, ?, ?, ?, ?, ?, ?, ?, ?, utc_timestamp(6))""")
                .params(city, carType.name(), after.version(), p.basePaise(), p.perKmPaise(), p.perMinutePaise(), p.minimumPaise(), staffId, request.note()).update();
        audit.entry(staffId, "pricing.change", "pricing:" + city + "/" + carType)
                .change("basePaise", before.basePaise(), after.basePaise()).change("perKmPaise", before.perKmPaise(), after.perKmPaise())
                .change("perMinutePaise", before.perMinutePaise(), after.perMinutePaise()).change("minimumPaise", before.minimumPaise(), after.minimumPaise())
                .change("version", before.version(), after.version()).note(request.note()).save();
        return after;
    }

    private PriceList find(String city, CarType carType) {
        return db.sql("select * from fare_rule" + ONE).params(city, carType.name()).query(TableQuery.rows(PriceList.class)).optional()
                .orElseThrow(() -> new ResponseStatusException(HttpStatus.NOT_FOUND));
    }
}
