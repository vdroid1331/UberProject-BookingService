package com.example.uberprojectbookingservice;

import com.example.contracts.CurrencyCode;
import com.example.contracts.ServiceType;
import com.example.kafkasupport.AuditLog;
import com.example.websupport.TableQuery;
import jakarta.validation.constraints.Max;
import jakarta.validation.constraints.Min;
import jakarta.validation.constraints.NotBlank;
import jakarta.validation.constraints.NotNull;
import jakarta.validation.constraints.Pattern;
import jakarta.validation.constraints.Size;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.boot.context.properties.ConfigurationProperties;
import org.springframework.context.MessageSource;
import org.springframework.context.i18n.LocaleContextHolder;
import org.springframework.dao.DuplicateKeyException;
import org.springframework.http.HttpStatus;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Propagation;
import org.springframework.transaction.annotation.Transactional;
import org.springframework.web.server.ResponseStatusException;

import java.security.SecureRandom;
import java.time.Instant;
import java.time.LocalDateTime;
import java.time.ZoneOffset;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Optional;
import java.util.stream.Collectors;

/** Discount codes, and the rewards for inviting friends. The platform pays them, so drivers earn the same. */
@Service
class Promos {

    private static final Logger log = LoggerFactory.getLogger(Promos.class);
    /** The least a rider pays. */
    private static final long LEFT_TO_PAY = 100;
    private static final int MAX_REWARDS = 20;
    private static final String LETTERS = "ABCDEFGHJKLMNPQRSTUVWXYZ23456789";
    private static final SecureRandom RANDOM = new SecureRandom();

    record Promo(Long id, String code, String description, int percent, long flatPaise, long maxDiscountPaise, long minFarePaise, String city, ServiceType service,
                 boolean firstRideOnly, Integer maxUses, int usesPerRider, Instant startsAt, Instant endsAt, boolean active, Long riderId,
                 CurrencyCode currency) {

        /** The reward of a rider has no currency of its own, only a percentage or not. How much it is worth depends on the ride. */
        Promo in(CurrencyCode ride, long rewardPaise) {
            return currency != null ? this : new Promo(id, code, description, percent, percent > 0 ? 0 : rewardPaise, rewardPaise, minFarePaise, city, service,
                    firstRideOnly, maxUses, usesPerRider, startsAt, endsAt, active, riderId, ride);
        }

        long discount(long farePaise) {
            long discount = currency.roundDown(Math.min(farePaise * percent / 100 + flatPaise, maxDiscountPaise));
            return farePaise < minFarePaise ? 0 : Math.clamp(farePaise - LEFT_TO_PAY, 0, discount);
        }
    }

    /** @param rewardPaise for inviting a friend, and the most that the friend saves */
    @ConfigurationProperties("referral")
    record Rewards(Map<CurrencyCode, Long> rewardPaise) {
    }

    /** What a rider sees. */
    record Voucher(String code, String description, Instant endsAt, boolean personal) {
    }

    record PromoRow(Long id, String code, String description, int percent, long flatPaise, long maxDiscountPaise, long minFarePaise, String city, ServiceType service,
                    boolean firstRideOnly, Integer maxUses, int usesPerRider, Instant startsAt, Instant endsAt, boolean active, long uses, long discountPaise,
                    CurrencyCode currency) {
    }

    record SavePromo(@NotNull @Pattern(regexp = "[A-Z0-9]{3,20}") String code, @NotBlank @Size(max = 255) String description, @NotNull @Min(0) @Max(100) Integer percent,
                     @NotNull @Min(0) @Max(1_000_000) Long flatPaise, @NotNull @Min(100) @Max(1_000_000) Long maxDiscountPaise, @NotNull @Min(0) Long minFarePaise,
                     @Size(max = 64) String city, ServiceType service, @NotNull Boolean firstRideOnly, @Min(1) Integer maxUses, @NotNull @Min(1) @Max(1000) Integer usesPerRider,
                     @NotNull Instant startsAt, @NotNull Instant endsAt, @NotNull CurrencyCode currency) {
    }

    /** @param canEnterCode only before the first ride */
    record Referral(String code, long invited, long rewarded, boolean canEnterCode) {
    }

    private final JdbcClient db;
    private final AuditLog audit;
    private final Cities cities;
    private final MessageSource messages;
    private final Rewards rewards;

    Promos(JdbcClient db, AuditLog audit, Cities cities, MessageSource messages, Rewards rewards) {
        this.db = db;
        this.audit = audit;
        this.cities = cities;
        this.messages = messages;
        this.rewards = rewards;
    }

    /** Says why a code cannot be used. */
    Promo check(Long riderId, String code, Cities.City city, ServiceType service) {
        Promo promo = find(code, city.currency()).filter(p -> p.riderId() == null || p.riderId().equals(riderId)).orElseThrow(() -> refused("This code does not exist."));
        Instant now = Instant.now();
        if (!promo.active() || now.isBefore(promo.startsAt()) || !now.isBefore(promo.endsAt())) {
            throw refused("This code is not valid at the moment.");
        }
        if (promo.city() != null && !promo.city().equals(city.name()) || promo.service() != null && promo.service() != service || promo.currency() != city.currency()) {
            throw refused("This code is for other trips.");
        }
        if (promo.firstRideOnly() && hasRidden(riderId)) {
            throw refused("This code is only for the first ride.");
        }
        checkUses(promo, riderId);
        return promo;
    }

    /** The changed price of a ride keeps its discount, even if the code has ended since. */
    long discountAgain(String code, long farePaise, CurrencyCode currency) {
        return code == null ? 0 : find(code, currency).map(promo -> promo.discount(farePaise)).orElse(0L);
    }

    /** Counts under a lock on the promo, so the last use cannot be taken twice. */
    @Transactional(propagation = Propagation.MANDATORY)
    public void use(Booking booking, String code) {
        db.sql("select id from promo where code = ? for update").param(code).query(Long.class).single();
        Promo promo = find(code, booking.getCurrency()).orElseThrow();
        checkUses(promo, booking.getRiderId());
        db.sql("insert into promo_use (booking_id, promo_id, rider_id, discount_paise, created_at) values (?, ?, ?, ?, utc_timestamp(6))")
                .params(booking.getId(), promo.id(), booking.getRiderId(), booking.getDiscountPaise()).update();
    }

    /** For a ride that does not take place, and for a changed price. */
    void giveBack(Long bookingId) {
        db.sql("delete from promo_use where booking_id = ?").param(bookingId).update();
    }

    void changeDiscount(Long bookingId, long discountPaise) {
        db.sql("update promo_use set discount_paise = ? where booking_id = ?").params(discountPaise, bookingId).update();
    }

    private void checkUses(Promo promo, Long riderId) {
        record Uses(long everyone, long rider) {
        }
        // "for share" reads what others just saved, not what this transaction saw at its start
        Uses uses = db.sql("select count(*) as everyone, coalesce(sum(rider_id = ?), 0) as rider from promo_use where promo_id = ? for share")
                .params(riderId, promo.id()).query(Uses.class).single();
        if (uses.rider() >= promo.usesPerRider()) {
            throw refused("You have used this code already.");
        }
        if (promo.maxUses() != null && uses.everyone() >= promo.maxUses()) {
            throw refused("This code was used up.");
        }
    }

    private Optional<Promo> find(String code, CurrencyCode ride) {
        return db.sql("select * from promo where code = ?").param(code).query(TableQuery.rows(Promo.class)).optional().map(promo -> promo.in(ride, rewards.rewardPaise().get(ride)));
    }

    private boolean hasRidden(Long riderId) {
        return db.sql("select exists(select 1 from booking where rider_id = ? and status = 'COMPLETED')").param(riderId).query(Boolean.class).single();
    }

    List<Voucher> forRider(Long riderId) {
        boolean hasRidden = hasRidden(riderId);
        return db.sql("""
                select code, description, ends_at, rider_id is not null as personal from promo p
                where active = 1 and utc_timestamp(6) between starts_at and ends_at and (rider_id is null or rider_id = ?) and (first_ride_only = 0 or ?)
                and (max_uses is null or max_uses > (select count(*) from promo_use u where u.promo_id = p.id))
                and uses_per_rider > (select count(*) from promo_use u where u.promo_id = p.id and u.rider_id = ?)
                order by personal desc, ends_at limit 20""").params(riderId, !hasRidden, riderId).query(TableQuery.rows(Voucher.class)).list().stream()
                .map(v -> new Voucher(v.code(), messages.getMessage(v.description(), null, v.description(), LocaleContextHolder.getLocale()), v.endsAt(), v.personal())).toList();
    }

    Referral referral(Long riderId) {
        for (int tries = 0; tries < 5 && ownCode(riderId).isEmpty(); tries++) {
            db.sql("insert ignore into referral_code (rider_id, code) values (?, ?)").params(riderId, random(8)).update();
        }
        record Counts(long invited, long rewarded) {
        }
        Counts counts = db.sql("select count(*) as invited, count(rewarded_at) as rewarded from referral where referrer_id = ?").param(riderId).query(Counts.class).single();
        boolean used = db.sql("select exists(select 1 from referral where rider_id = ?)").param(riderId).query(Boolean.class).single();
        return new Referral(ownCode(riderId).orElseThrow(), counts.invited(), counts.rewarded(), !used && !hasRidden(riderId));
    }

    private Optional<String> ownCode(Long riderId) {
        return db.sql("select code from referral_code where rider_id = ?").param(riderId).query(String.class).optional();
    }

    /** The friend gets a discount at once. Who invited them gets one after the first ride. */
    @Transactional
    public Referral enterCode(Long riderId, String code) {
        Long referrer = db.sql("select rider_id from referral_code where code = ?").param(code.strip().toUpperCase(Locale.ROOT)).query(Long.class).optional()
                .orElseThrow(() -> refused("This code does not exist."));
        if (referrer.equals(riderId)) {
            throw refused("You cannot invite yourself.");
        }
        if (hasRidden(riderId)) {
            throw refused("This is only possible before your first ride.");
        }
        if (db.sql("insert ignore into referral (rider_id, referrer_id, created_at) values (?, ?, utc_timestamp(6))").params(riderId, referrer).update() == 0) {
            throw new ResponseStatusException(HttpStatus.CONFLICT, "You have entered a code already.");
        }
        voucher(riderId, "HELLO", "Half price for a ride, because a friend invited you", 50);
        return referral(riderId);
    }

    @Transactional(propagation = Propagation.MANDATORY)
    public void rideCompleted(Long riderId) {
        Long referrer = db.sql("select referrer_id from referral where rider_id = ? and rewarded_at is null").param(riderId).query(Long.class).optional().orElse(null);
        if (referrer == null || db.sql("update referral set rewarded_at = utc_timestamp(6) where rider_id = ? and rewarded_at is null").param(riderId).update() == 0) {
            return;
        }
        if (db.sql("select count(*) from referral where referrer_id = ? and rewarded_at is not null").param(referrer).query(Long.class).single() > MAX_REWARDS) {
            log.info("Rider {} has the most rewards possible", referrer);
            return;
        }
        voucher(referrer, "THANKS", "Money off a ride, because your friend took one", 0);
    }

    /** What it is worth is decided in {@link Promo#in}. */
    private void voucher(Long riderId, String prefix, String description, int percent) {
        db.sql("""
                insert into promo (code, description, percent, flat_paise, max_discount_paise, starts_at, ends_at, rider_id, created_at)
                values (?, ?, ?, ?, 0, utc_timestamp(6), utc_timestamp(6) + interval 30 day, ?, utc_timestamp(6))""")
                .params(prefix + random(10), description, percent, percent > 0 ? 0 : 1, riderId).update();
    }

    /** Without the vouchers of single riders. */
    List<PromoRow> all() {
        return db.sql("""
                select p.*, (select count(*) from promo_use u where u.promo_id = p.id) as uses,
                       (select coalesce(sum(u.discount_paise), 0) from promo_use u where u.promo_id = p.id) as discount_paise
                from promo p where rider_id is null order by id desc limit 200""").query(TableQuery.rows(PromoRow.class)).list();
    }

    @Transactional
    public void create(Long staffId, SavePromo p) {
        if (!p.endsAt().isAfter(p.startsAt()) || p.percent() == 0 && p.flatPaise() == 0) {
            throw refused("A code needs a discount, and an end after its start.");
        }
        if (cities.all().stream().anyMatch(city -> city.name().equals(p.city()) && city.currency() != p.currency())) {
            throw refused("This city has another currency.");
        }
        try {
            db.sql("""
                    insert into promo (code, description, percent, flat_paise, max_discount_paise, min_fare_paise, city, service, first_ride_only, max_uses, uses_per_rider,
                                       starts_at, ends_at, currency, created_at) values (?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, utc_timestamp(6))""")
                    .params(p.code(), p.description(), p.percent(), p.flatPaise(), p.maxDiscountPaise(), p.minFarePaise(), p.city() == null || p.city().isBlank() ? null : p.city(),
                            p.service() == null ? null : p.service().name(), p.firstRideOnly(), p.maxUses(), p.usesPerRider(), utc(p.startsAt()), utc(p.endsAt()), p.currency().name()).update();
        } catch (DuplicateKeyException ex) {
            throw new ResponseStatusException(HttpStatus.CONFLICT, "This code exists already.");
        }
        audit.entry(staffId, "promo.create", "promo:" + p.code()).change("percent", null, p.percent()).change("flatPaise", null, p.flatPaise())
                .change("maxDiscountPaise", null, p.maxDiscountPaise()).change("currency", null, p.currency()).change("maxUses", null, p.maxUses()).save();
    }

    /** Rides that already use it keep their price. */
    @Transactional
    public void setActive(Long staffId, Long id, boolean active) {
        String code = db.sql("select code from promo where id = ? and rider_id is null").param(id).query(String.class).optional()
                .orElseThrow(() -> new ResponseStatusException(HttpStatus.NOT_FOUND));
        if (db.sql("update promo set active = ? where id = ? and active <> ?").params(active, id, active).update() == 1) {
            audit.entry(staffId, "promo.change", "promo:" + code).change("active", !active, active).save();
        }
    }

    private static LocalDateTime utc(Instant time) {
        return LocalDateTime.ofInstant(time, ZoneOffset.UTC);
    }

    private static String random(int length) {
        return RANDOM.ints(length, 0, LETTERS.length()).mapToObj(i -> LETTERS.substring(i, i + 1)).collect(Collectors.joining());
    }

    private static ResponseStatusException refused(String why) {
        return new ResponseStatusException(HttpStatus.UNPROCESSABLE_CONTENT, why);
    }
}
