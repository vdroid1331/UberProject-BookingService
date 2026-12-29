package com.example.uberprojectbookingservice;

import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.stereotype.Component;

import java.util.List;

/**
 * How likely a driver says yes. It decides together with the way to the pickup who is asked first.
 * The value moves a tenth of the way with every answer, so bad days are forgotten.
 */
@Component
class DriverScores {

    static final double NEW_DRIVER = 0.8;

    /** @param offers how many answers it is made from */
    record Score(double acceptance, int offers) {
    }

    private final JdbcClient db;

    DriverScores(JdbcClient db) {
        this.db = db;
    }

    /** Not answering counts like a no. */
    void answered(List<Long> driverIds, boolean yes) {
        for (Long id : driverIds) {
            db.sql("""
                    insert into driver_score (driver_id, acceptance, offers) values (?, ? * 0.9 + ?, 1)
                    on duplicate key update acceptance = acceptance * 0.9 + ?, offers = offers + 1""").params(id, NEW_DRIVER, yes ? 0.1 : 0, yes ? 0.1 : 0).update();
        }
    }

    Score of(Long driverId) {
        return db.sql("select acceptance, offers from driver_score where driver_id = ?").param(driverId).query(Score.class).optional().orElse(new Score(NEW_DRIVER, 0));
    }
}
