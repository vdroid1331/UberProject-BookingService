package com.example.uberprojectbookingservice;

import com.example.contracts.DriverPlace;
import com.example.contracts.GeoPoint;
import com.example.websupport.TableQuery;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.stereotype.Component;
import org.springframework.transaction.annotation.Propagation;
import org.springframework.transaction.annotation.Transactional;

import java.time.Duration;
import java.time.Instant;
import java.time.LocalDateTime;
import java.time.ZoneOffset;
import java.util.ArrayList;
import java.util.List;
import java.util.Optional;

/**
 * Rides that share a car. A pool begins when a driver takes a shared ride. Others join it while it is under way,
 * without asking the driver, if nobody arrives too late because of it.
 */
@Component
class Pools {

    enum Kind {
        PICKUP,
        DROP
    }

    /** @param latestAt promised when the ride joined, so later changes cannot delay it more and more */
    record Stop(Long bookingId, Kind kind, double latitude, double longitude, Instant latestAt, int seats, boolean done) {

        GeoPoint location() {
            return new GeoPoint(latitude, longitude);
        }
    }

    /** Where a ride fits in. Only valid for this version of the pool. */
    record Plan(Long poolId, Long driverId, int version, List<Stop> stops) {
    }

    private record Pool(Long id, Long driverId, int version) {
    }

    static final int SEATS = 3;
    private static final int LOOK_AT = 5;
    private static final Duration PICKUP_WAIT = Duration.ofMinutes(12);
    private static final Duration DETOUR = Duration.ofMinutes(10);
    private static final double METERS_PER_SECOND = 25 / 3.6;

    private final JdbcClient db;
    private final LocationClient location;

    Pools(JdbcClient db, LocationClient location) {
        this.db = db;
        this.location = location;
    }

    /** The first ride of a new pool. */
    void open(Booking booking) {
        db.sql("insert into pool (driver_id, car_type, created_at) values (?, ?, utc_timestamp(6))").params(booking.getDriverId(), booking.getCarType().name()).update();
        Long id = db.sql("select last_insert_id()").query(Long.class).single();
        Instant now = Instant.now();
        booking.setPoolId(id);
        save(id, List.of(stop(booking, Kind.PICKUP, now.plus(PICKUP_WAIT)), stop(booking, Kind.DROP, now.plus(PICKUP_WAIT).plus(ride(booking)).plus(DETOUR))));
    }

    private static Stop stop(Booking b, Kind kind, Instant latestAt) {
        GeoPoint at = kind == Kind.PICKUP ? b.pickup() : b.destination();
        return new Stop(b.getId(), kind, at.latitude(), at.longitude(), latestAt, b.getSeats(), false);
    }

    private static Duration ride(Booking b) {
        return Duration.ofSeconds(seconds(b.pickup(), b.destination()));
    }

    /** Asks where the cars are, so it runs outside of a transaction. */
    Optional<Plan> find(Booking booking) {
        List<Pool> pools = db.sql("""
                select p.id, p.driver_id, p.version from pool p join pool_stop s on s.pool_id = p.id and s.done = 0
                where p.open = 1 and p.car_type = ? group by p.id, p.driver_id, p.version
                having min(abs(s.latitude - ?) + abs(s.longitude - ?)) < 0.1 order by min(abs(s.latitude - ?) + abs(s.longitude - ?)) limit ?""")
                .params(booking.getCarType().name(), booking.getStartLatitude(), booking.getStartLongitude(), booking.getStartLatitude(), booking.getStartLongitude(), LOOK_AT)
                .query(Pool.class).list();
        for (Pool pool : pools) {
            GeoPoint car = place(pool.driverId());
            Optional<List<Stop>> stops = car == null ? Optional.empty() : insert(car, stops(pool.id()), booking, Instant.now());
            if (stops.isPresent()) {
                return Optional.of(new Plan(pool.id(), pool.driverId(), pool.version(), stops.get()));
            }
        }
        return Optional.empty();
    }

    private GeoPoint place(Long driverId) {
        try {
            DriverPlace place = location.place(driverId);
            return place == null ? null : place.position();
        } catch (RuntimeException ex) {
            return null; // without a position nobody can say how long it takes
        }
    }

    /** Tries every place for the pickup and the destination, and takes the shortest way on which everyone is in time and has a seat. */
    static Optional<List<Stop>> insert(GeoPoint car, List<Stop> all, Booking booking, Instant now) {
        List<Stop> open = all.stream().filter(stop -> !stop.done()).toList();
        int onBoard = all.stream().filter(stop -> stop.done() && stop.kind() == Kind.PICKUP
                && open.stream().anyMatch(other -> other.bookingId().equals(stop.bookingId()))).mapToInt(Stop::seats).sum();
        Stop pickup = stop(booking, Kind.PICKUP, now.plus(PICKUP_WAIT));
        Stop drop = stop(booking, Kind.DROP, now.plus(PICKUP_WAIT).plus(ride(booking)).plus(DETOUR));
        List<Stop> best = null;
        long shortest = Long.MAX_VALUE;
        for (int i = 0; i <= open.size(); i++) {
            for (int j = i; j <= open.size(); j++) {
                List<Stop> way = new ArrayList<>(open);
                way.add(j, drop);
                way.add(i, pickup);
                long seconds = check(car, way, onBoard, now);
                if (seconds >= 0 && seconds < shortest) {
                    shortest = seconds;
                    best = way;
                }
            }
        }
        return Optional.ofNullable(best);
    }

    /** How long the whole way takes, or -1 if it is not possible. */
    private static long check(GeoPoint car, List<Stop> way, int onBoard, Instant now) {
        GeoPoint at = car;
        long seconds = 0;
        for (Stop stop : way) {
            seconds += seconds(at, stop.location());
            onBoard += stop.kind() == Kind.PICKUP ? stop.seats() : -stop.seats();
            if (onBoard > SEATS || now.plusSeconds(seconds).isAfter(stop.latestAt())) {
                return -1;
            }
            at = stop.location();
        }
        return seconds;
    }

    /** An estimate from the straight line. The map service is too slow to ask for every order. */
    private static long seconds(GeoPoint from, GeoPoint to) {
        double north = (to.latitude() - from.latitude()) * 111_200;
        double east = (to.longitude() - from.longitude()) * 111_200 * Math.cos(Math.toRadians(from.latitude()));
        return Math.round(Math.hypot(north, east) * 1.3 / METERS_PER_SECOND);
    }

    /** Returns false if the pool changed since the plan was made. */
    @Transactional(propagation = Propagation.MANDATORY)
    public boolean join(Plan plan) {
        if (db.sql("update pool set version = version + 1 where id = ? and version = ? and open = 1").params(plan.poolId(), plan.version()).update() == 0) {
            return false;
        }
        save(plan.poolId(), plan.stops());
        return true;
    }

    private void save(Long poolId, List<Stop> stops) {
        int first = db.sql("select coalesce(max(position), 0) from pool_stop where pool_id = ? and done = 1").param(poolId).query(Integer.class).single() + 1;
        for (int i = 0; i < stops.size(); i++) {
            Stop s = stops.get(i);
            db.sql("""
                    insert into pool_stop (pool_id, booking_id, kind, position, latitude, longitude, latest_at) values (?, ?, ?, ?, ?, ?, ?)
                    on duplicate key update position = values(position)""")
                    .params(poolId, s.bookingId(), s.kind().name(), first + i, s.latitude(), s.longitude(), LocalDateTime.ofInstant(s.latestAt(), ZoneOffset.UTC)).update();
        }
    }

    void done(Booking booking, Kind kind) {
        if (booking.getPoolId() != null) {
            db.sql("update pool_stop set done = 1 where booking_id = ? and kind = ?").params(booking.getId(), kind.name()).update();
            db.sql("update pool set version = version + 1 where id = ?").param(booking.getPoolId()).update();
        }
    }

    /** For a ride that is over or gets another driver. The pool ends with its last ride. */
    void leave(Booking booking) {
        if (booking.getPoolId() == null) {
            return;
        }
        Long id = booking.getPoolId();
        db.sql("update pool set version = version + 1 where id = ?").param(id).update(); // also a lock
        db.sql("delete from pool_stop where booking_id = ? and done = 0").param(booking.getId()).update();
        db.sql("update pool set open = 0 where id = ? and not exists (select 1 from pool_stop s where s.pool_id = pool.id and s.done = 0)").param(id).update();
    }

    /** Another ride of this pool that still goes on. */
    Optional<Long> other(Booking booking) {
        return booking.getPoolId() == null ? Optional.empty()
                : db.sql("select booking_id from pool_stop where pool_id = ? and done = 0 and booking_id <> ? order by position limit 1 for share").params(booking.getPoolId(), booking.getId()).query(Long.class).optional();
    }

    List<Stop> stops(Long poolId) {
        return db.sql("""
                select s.booking_id, s.kind, s.latitude, s.longitude, s.latest_at, b.seats, s.done from pool_stop s join booking b on b.id = s.booking_id
                where s.pool_id = ? order by s.position""").param(poolId).query(TableQuery.rows(Stop.class)).list();
    }

    Optional<Stop> next(Long poolId) {
        return stops(poolId).stream().filter(stop -> !stop.done()).findFirst();
    }
}
