package com.example.uberprojectbookingservice;

import com.example.contracts.App;
import com.example.contracts.BookingStatus;
import com.example.contracts.BookingView;
import com.example.contracts.DriverProfile;
import com.example.contracts.Flag;
import com.example.contracts.PageOf;
import com.example.contracts.PaymentMethod;
import com.example.contracts.PaymentReason;
import com.example.contracts.RideForSupport;
import com.example.contracts.RideMeters;
import com.example.contracts.RiderProfile;
import com.example.contracts.ServiceType;
import com.example.websupport.Caller;
import com.example.websupport.Flags;
import org.springframework.dao.DataIntegrityViolationException;
import org.springframework.data.domain.PageRequest;
import org.springframework.data.domain.Pageable;
import org.springframework.data.domain.Slice;
import org.springframework.data.domain.Sort;
import org.springframework.http.HttpStatus;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;
import org.springframework.web.client.HttpClientErrorException;
import org.springframework.web.server.ResponseStatusException;

import java.security.SecureRandom;
import java.time.Duration;
import java.time.Instant;
import java.util.Arrays;
import java.util.List;
import java.util.Optional;
import java.util.Set;

@Service
public class BookingService {

    private static final List<BookingStatus> ACTIVE = Arrays.stream(BookingStatus.values()).filter(BookingStatus::isActive).toList();
    private static final Set<BookingStatus> SET_BY_DRIVER = Set.of(BookingStatus.CAB_ARRIVED, BookingStatus.IN_RIDE, BookingStatus.COMPLETED);
    private static final int MAX_SCHEDULED = 5;
    private static final int CODE_TRIES = 5;
    private static final Duration CODE_LOCK = Duration.ofMinutes(1);
    private static final SecureRandom RANDOM = new SecureRandom();

    private final BookingRepository bookings;
    private final EntityClient entityClient;
    private final FareService fares;
    private final RideMatching matching;
    private final RideChanges changes;
    private final CancellationRules cancellation;
    private final Flags flags;
    private final Pools pools;
    private final Parcels parcels;
    private final LocationClient locationClient;
    private final Companies companies;

    public BookingService(BookingRepository bookings, EntityClient entityClient, FareService fares, RideMatching matching, RideChanges changes,
                          CancellationRules cancellation, Flags flags, Pools pools, Parcels parcels, LocationClient locationClient, Companies companies) {
        this.bookings = bookings;
        this.entityClient = entityClient;
        this.fares = fares;
        this.matching = matching;
        this.changes = changes;
        this.cancellation = cancellation;
        this.flags = flags;
        this.pools = pools;
        this.parcels = parcels;
        this.locationClient = locationClient;
        this.companies = companies;
    }

    public BookingView create(Caller rider, CreateBookingRequest request) {
        fares.checkOpen();
        if (request.paymentMethod() == PaymentMethod.CASH && !flags.isOn(Flag.CASH)) {
            throw new ResponseStatusException(HttpStatus.UNPROCESSABLE_CONTENT, "Paying in cash is not possible at the moment. Please pay online.");
        }
        FareQuote quote = fares.accept(rider.id(), request.quoteId(), null);
        check(rider, request, quote);
        try {
            if (entityClient.rider(rider.id()).suspended()) {
                throw new ResponseStatusException(HttpStatus.FORBIDDEN, "Your account is suspended. Please contact support.");
            }
        } catch (HttpClientErrorException.NotFound ex) {
            throw new ResponseStatusException(HttpStatus.UNPROCESSABLE_CONTENT, "Rider " + rider.id() + " not found");
        }
        Booking booking = new Booking();
        booking.setRiderId(rider.id());
        booking.setStartLatitude(quote.getStartLatitude());
        booking.setStartLongitude(quote.getStartLongitude());
        booking.setEndLatitude(quote.getEndLatitude());
        booking.setEndLongitude(quote.getEndLongitude());
        booking.setStartAddress(quote.getStartAddress());
        booking.setEndAddress(quote.getEndAddress());
        booking.setTotalDistance(quote.getMeters());
        booking.setCarType(quote.getCarType());
        booking.setQuoteId(quote.getId());
        booking.setFarePaise(quote.getTotalPaise());
        booking.setCurrency(quote.getCurrency());
        booking.setPaymentMethod(request.paymentMethod());
        booking.setStartCode(newCode());
        booking.setService(quote.getService());
        booking.setStops(quote.getStops());
        booking.setScheduledFor(quote.getScheduledFor());
        booking.setSeats(quote.getSeats());
        booking.setRentalHours(quote.getRentalHours());
        booking.setDiscountPaise(quote.getDiscountPaise());
        booking.setSurgePercent(quote.getSurgePercent());
        if (request.paymentMethod() == PaymentMethod.BUSINESS) {
            booking.setBusinessId(companies.payer(rider.id(), quote.getTotalPaise(), quote.getCurrency()));
        }
        Booking saved;
        try {
            saved = matching.start(booking, quote.getPromoCode(), request.parcel()); // the transaction does not include the calls to other services
        } catch (DataIntegrityViolationException ex) {
            throw new ResponseStatusException(HttpStatus.CONFLICT, "This price was already used.");
        }
        return view(rider, matching.joinPool(saved) ? bookings.findById(saved.getId()).orElseThrow() : saved);
    }

    private void check(Caller rider, CreateBookingRequest request, FareQuote quote) {
        if (quote.getService() == ServiceType.PARCEL && request.parcel() == null) {
            throw new ResponseStatusException(HttpStatus.UNPROCESSABLE_CONTENT, "Please say what you send, and to whom.");
        }
        if (quote.getScheduledFor() != null) {
            if (quote.getScheduledFor().isBefore(Instant.now().plus(Duration.ofMinutes(15)))) {
                throw new ResponseStatusException(HttpStatus.UNPROCESSABLE_CONTENT, "This time is too soon now. Please choose it again.");
            }
            if (bookings.countByRiderIdAndStatus(rider.id(), BookingStatus.SCHEDULED) >= MAX_SCHEDULED) {
                throw new ResponseStatusException(HttpStatus.CONFLICT, "You can have " + MAX_SCHEDULED + " scheduled rides.");
            }
        }
    }

    static String newCode() {
        return "%04d".formatted(RANDOM.nextInt(10_000));
    }

    public BookingView get(Caller caller, Long id) {
        return view(caller, find(caller, id));
    }

    /** The ride an app shows after it starts or reconnects. In a pool that is the one with the next stop. */
    public Optional<BookingView> current(Caller caller) {
        Optional<Booking> found = caller.has("ROLE_DRIVER") ? bookings.findFirstByDriverIdAndStatusInOrderByIdDesc(caller.id(), ACTIVE)
                : bookings.findFirstByRiderIdAndStatusInOrderByIdDesc(caller.id(), ACTIVE);
        return found.map(booking -> caller.has("ROLE_DRIVER") && booking.getPoolId() != null
                ? pools.next(booking.getPoolId()).flatMap(stop -> bookings.findById(stop.bookingId())).orElse(booking) : booking).map(booking -> view(caller, booking));
    }

    /** Riders and drivers see their own rides, staff see all. Newest first. */
    public PageOf<BookingView> all(Caller caller, int page, int size) {
        Pageable request = PageRequest.of(page, size, Sort.by("id").descending());
        Slice<Booking> found = caller.has("ride:view") ? bookings.findAllSlices(request)
                : caller.has("ROLE_DRIVER") ? bookings.findByDriverId(caller.id(), request) : bookings.findByRiderId(caller.id(), request);
        return new PageOf<>(found.getContent().stream().map(booking -> view(caller, booking)).toList(), page, found.hasNext());
    }

    /** The driver and car are empty until someone accepted the ride. */
    public RidePeople people(Caller caller, Long id) {
        return people(find(caller, id));
    }

    RidePeople people(Booking booking) {
        RiderProfile rider = entityClient.rider(booking.getRiderId());
        DriverProfile driver = booking.getDriverId() == null ? null : entityClient.driver(booking.getDriverId());
        return new RidePeople(RidePeople.Person.of(rider.name(), rider.rating()),
                driver == null ? null : RidePeople.Person.of(driver.name(), driver.rating()), driver == null ? null : driver.car());
    }

    public Receipt receipt(Caller caller, Long id) {
        Booking b = find(caller, id);
        if (b.getStatus().isOpen()) {
            throw new ResponseStatusException(HttpStatus.CONFLICT, "The receipt is ready when the ride is over.");
        }
        boolean completed = b.getStatus() == BookingStatus.COMPLETED;
        Long due = completed ? b.getFarePaise() : b.getCancellationFeePaise();
        return new Receipt(id, b.getStatus(), b.pickup(), b.destination(), b.getStartTime(), b.getEndTime(),
                completed && b.getQuoteId() != null ? fares.details(b.getQuoteId()) : null, due == null ? 0 : due, b.getCurrency(),
                b.getPaymentMethod(), b.getPaymentStatus(), b.getRefundedPaise(), b.getCancelReason(), changes.history(id));
    }

    /** What support may know. Someone else's ride looks the same as one that does not exist. */
    public List<RideForSupport> ridesForSupport(App app, Long userId, int count) {
        Pageable newest = PageRequest.of(0, count, Sort.by("id").descending());
        return (app == App.DRIVER ? bookings.findByDriverId(userId, newest) : bookings.findByRiderId(userId, newest)).stream().map(this::forSupport).toList();
    }

    public RideForSupport rideForSupport(App app, Long userId, Long id) {
        return bookings.findById(id).filter(b -> userId.equals(app == App.DRIVER ? b.getDriverId() : b.getRiderId())).map(this::forSupport).orElseThrow(() -> notFound(id));
    }

    private RideForSupport forSupport(Booking b) {
        FareDetails fare = b.getQuoteId() == null ? null : fares.details(b.getQuoteId());
        return new RideForSupport(b.getId(), b.getStatus(), b.getCreatedAt(), b.getStartTime(), b.getEndTime(), b.getService(), b.getCarType(), fare == null ? null : fare.city(),
                b.getFarePaise(), fare == null ? null : new RideForSupport.Fare(fare.meters(), fare.seconds(), fare.basePaise(), fare.distancePaise(), fare.timePaise(),
                        fare.surgePaise(), fare.feesPaise(), fare.extraPaise(), fare.discountPaise(), fare.adjustmentPaise()),
                b.getCancellationFeePaise(), b.getCancelReason() == null ? null : b.getCancelReason().name(), b.getPaymentMethod(), b.getPaymentStatus(), b.getRefundedPaise(), b.getCurrency());
    }

    /** Drivers move a ride forward one step at a time. A wrong start code is counted, so that error must not undo the transaction. */
    @Transactional(noRollbackFor = ResponseStatusException.class)
    public BookingView changeStatus(Caller caller, Long id, ChangeStatusRequest request) {
        Booking booking = lock(caller, id);
        BookingStatus from = booking.getStatus();
        BookingStatus to = request.status();
        if (!isDriver(caller, booking) || !SET_BY_DRIVER.contains(to) || !from.canBecome(to)) {
            throw new ResponseStatusException(HttpStatus.CONFLICT, "This ride cannot change to " + to + " now.");
        }
        if (to == BookingStatus.IN_RIDE) {
            checkCode(booking, booking.getStartCode(), request.startCode(), "This is not the rider's code.");
        }
        if (to == BookingStatus.COMPLETED) {
            if (booking.getNextStop() < booking.getStops().size()) {
                throw new ResponseStatusException(HttpStatus.CONFLICT, "There is still a stop on the way.");
            }
            if (booking.getService() == ServiceType.PARCEL) {
                checkCode(booking, parcels.deliveryCode(id), request.startCode(), "This is not the recipient's code.");
            }
        }
        changes.apply(id, from, to, Actor.DRIVER);
        booking = bookings.findById(id).orElseThrow();
        Instant now = Instant.now();
        switch (to) {
            case CAB_ARRIVED -> booking.setArrivedAt(now);
            case IN_RIDE -> {
                booking.setStartTime(now);
                booking.setStartCodeFailures(0);
            }
            default -> {
                booking.setEndTime(now);
                if (booking.getService() == ServiceType.RENTAL) {
                    long meters = metersDriven(booking);
                    long extra = fares.addExtra(booking, meters, Duration.between(booking.getStartTime(), now).toSeconds());
                    booking.setFarePaise(booking.getFarePaise() + extra);
                    booking.setTotalDistance(Math.max(meters, booking.getTotalDistance()));
                }
                if (booking.getFarePaise() != null) {
                    changes.requestPayment(booking, booking.getFarePaise(), booking.getPaymentMethod(), PaymentReason.RIDE);
                }
            }
        }
        return view(caller, booking);
    }

    /** If nobody knows, the rider does not pay for more. */
    private long metersDriven(Booking booking) {
        try {
            RideMeters driven = locationClient.meters(booking.getId());
            return driven == null ? 0 : driven.meters();
        } catch (RuntimeException ex) {
            return 0;
        }
    }

    /** Four digits are only safe if they cannot be tried out. */
    private static void checkCode(Booking booking, String expected, String code, String wrong) {
        Instant now = Instant.now();
        if (booking.getStartCodeLockedUntil() != null && now.isBefore(booking.getStartCodeLockedUntil())) {
            throw new ResponseStatusException(HttpStatus.TOO_MANY_REQUESTS, "Too many wrong codes. Please wait a minute.");
        }
        if (expected == null || expected.equals(code)) {
            return;
        }
        booking.setStartCodeFailures(booking.getStartCodeFailures() + 1);
        if (booking.getStartCodeFailures() % CODE_TRIES == 0) {
            booking.setStartCodeLockedUntil(now.plus(CODE_LOCK));
        }
        throw new ResponseStatusException(HttpStatus.UNPROCESSABLE_CONTENT, wrong);
    }

    /** What cancelling would cost the rider right now, to show before they confirm. */
    public long cancellationFee(Caller caller, Long id) {
        Booking booking = bookings.findById(id).filter(b -> isRider(caller, b)).orElseThrow(() -> notFound(id));
        return cancellation.fee(booking, Actor.RIDER, CancelReason.RIDER_OTHER, Instant.now());
    }

    @Transactional
    public BookingView cancel(Caller caller, Long id, CancelReason reason) {
        Booking booking = lock(caller, id);
        Actor actor = isDriver(caller, booking) ? Actor.DRIVER : Actor.RIDER;
        Instant now = Instant.now();
        if (!reason.isFor(actor) || reason == CancelReason.RIDER_NO_SHOW && !cancellation.isNoShow(booking, now)) {
            throw new ResponseStatusException(HttpStatus.UNPROCESSABLE_CONTENT, "This reason cannot be used now.");
        }
        long fee = cancellation.fee(booking, actor, reason, now);
        if (!changes.apply(id, booking.getStatus(), BookingStatus.CANCELLED, actor)) {
            throw new ResponseStatusException(HttpStatus.CONFLICT, "This ride can no longer be cancelled.");
        }
        booking = bookings.findById(id).orElseThrow();
        booking.setCancelledBy(actor);
        booking.setCancelReason(reason);
        booking.setCancellationFeePaise(fee);
        if (fee > 0) {
            // The driver is not there to take cash
            changes.requestPayment(booking, fee, booking.getBusinessId() == null ? PaymentMethod.ONLINE : PaymentMethod.BUSINESS, PaymentReason.CANCELLATION_FEE);
        }
        return view(caller, booking);
    }

    Booking lock(Caller caller, Long id) {
        return bookings.lock(id).filter(b -> isRider(caller, b) || isDriver(caller, b)).orElseThrow(() -> notFound(id));
    }

    /** Someone else's ride looks the same as one that does not exist. */
    Booking find(Caller caller, Long id) {
        return bookings.findById(id).filter(b -> caller.has("ROLE_SERVICE") || caller.has("ride:view") || isRider(caller, b) || isDriver(caller, b))
                .orElseThrow(() -> notFound(id));
    }

    static boolean isRider(Caller caller, Booking booking) {
        return caller.has("ROLE_RIDER") && caller.is(booking.getRiderId());
    }

    static boolean isDriver(Caller caller, Booking booking) {
        return caller.has("ROLE_DRIVER") && caller.is(booking.getDriverId());
    }

    static ResponseStatusException notFound(Long id) {
        return new ResponseStatusException(HttpStatus.NOT_FOUND, "Booking " + id + " not found");
    }

    BookingView view(Caller caller, Booking b) {
        boolean codeNeeded = b.getStatus() == BookingStatus.DRIVER_ASSIGNED || b.getStatus() == BookingStatus.CAB_ARRIVED;
        return new BookingView(b.getId(), b.getStatus(), b.getRiderId(), b.getDriverId(), b.pickup(), b.destination(), b.getCarType(), b.getRevision(),
                b.getFarePaise(), b.getPaymentMethod(), b.getPaymentStatus(), b.getCancellationFeePaise(),
                codeNeeded && isRider(caller, b) ? b.getStartCode() : null, b.getCreatedAt(), b.getStartAddress(), b.getEndAddress(),
                b.getService(), b.getStops(), b.getScheduledFor(), b.getSeats(), b.getPoolId(), b.getRentalHours(), b.getDiscountPaise(), b.getSurgePercent(), b.getBusinessId(),
                b.getService() == ServiceType.PARCEL ? parcels.of(b.getId(), isRider(caller, b)) : null, b.getCurrency());
    }
}
