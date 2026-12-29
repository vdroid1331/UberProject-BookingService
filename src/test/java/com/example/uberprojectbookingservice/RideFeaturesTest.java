package com.example.uberprojectbookingservice;

import com.example.contracts.App;
import com.example.contracts.BookingStatus;
import com.example.contracts.BusinessMembership;
import com.example.contracts.Candidate;
import com.example.contracts.CarDetails;
import com.example.contracts.CarType;
import com.example.contracts.CurrencyCode;
import com.example.contracts.DriverApprovalStatus;
import com.example.contracts.DriverPlace;
import com.example.contracts.DriverProfile;
import com.example.contracts.DriverTripChanged;
import com.example.contracts.Flag;
import com.example.contracts.GeoPoint;
import com.example.contracts.PaymentMethod;
import com.example.contracts.PaymentRequested;
import com.example.contracts.PaymentStatus;
import com.example.contracts.RideAnswered;
import com.example.contracts.RideCandidates;
import com.example.contracts.RideMessageSent;
import com.example.contracts.RideMeters;
import com.example.contracts.RideOffersChanged;
import com.example.contracts.RideRequested;
import com.example.contracts.RideUpdated;
import com.example.contracts.Route;
import com.example.contracts.RouteRequest;
import com.example.contracts.Surge;
import com.example.websupport.ServiceUnavailableException;
import com.jayway.jsonpath.JsonPath;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.http.HttpStatus;
import org.springframework.http.MediaType;
import org.springframework.test.web.servlet.assertj.MvcTestResult;
import org.springframework.test.web.servlet.request.RequestPostProcessor;
import org.springframework.transaction.support.TransactionTemplate;
import org.springframework.web.client.HttpClientErrorException;

import java.time.Instant;
import java.util.ArrayList;
import java.util.List;
import java.util.Locale;
import java.util.Set;
import java.util.concurrent.Callable;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;
import java.util.stream.IntStream;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyDouble;
import static org.mockito.Mockito.doReturn;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

/** Areas, surge, stops, other services, promos, pools, safety and contact. */
class RideFeaturesTest extends BookingTest {

    @Autowired
    private Pools pools;
    @Autowired
    private BookingRepository bookings;
    @Autowired
    private TransactionTemplate transaction;

    private static final String TRIP = "\"startLocation\":{\"latitude\":28.6,\"longitude\":77.2},\"endLocation\":{\"latitude\":28.7,\"longitude\":77.3}";

    private MvcTestResult quotes(long rider, String more) {
        return post(rider(rider), "/quotes", "{" + TRIP + more + "}");
    }

    private static <T> T read(MvcTestResult result, String path) throws Exception {
        return JsonPath.read(result.getResponse().getContentAsString(), path);
    }

    private MvcTestResult bookQuote(long rider, Object quoteId, String more) {
        return post(rider(rider), "", "{\"quoteId\":" + quoteId + ",\"paymentMethod\":\"ONLINE\"" + more + "}");
    }

    private Long booked(long rider, String quoteMore, String car, String more) throws Exception {
        MvcTestResult quotes = quotes(rider, quoteMore);
        assertThat(quotes).hasStatusOk();
        MvcTestResult booked = bookQuote(rider, RideFeaturesTest.<List<Integer>>read(quotes, "$[?(@.carType=='" + car + "')].quoteId").getFirst(), more);
        assertThat(booked).hasStatus(201);
        return RideFeaturesTest.<Integer>read(booked, "$.bookingId").longValue();
    }

    private void acceptedBy(Long id, Long driver) {
        kafka.send(candidates(id, 1, List.of(driver)));
        sent.await(RideOffersChanged.class, e -> e.bookingId().equals(id) && e.open());
        kafka.send(RideAnswered.of(true, id, driver));
        awaitStatus(id, BookingStatus.DRIVER_ASSIGNED);
    }

    private static RequestPostProcessor driver(Long id) {
        return as(id.toString(), "ROLE_DRIVER");
    }

    private String codeOf(Long id, long rider) throws Exception {
        return read(read(id, String.valueOf(rider), "ROLE_RIDER"), "$.startCode");
    }

    private void started(Long id, Long driver, long rider) throws Exception {
        assertThat(change(id, driver(driver), BookingStatus.CAB_ARRIVED)).hasStatusOk();
        assertThat(start(id, driver, codeOf(id, rider))).hasStatusOk();
    }

    private static String at(double latitude, double longitude) {
        return "{\"latitude\":" + latitude + ",\"longitude\":" + longitude + "}";
    }

    private MvcTestResult put(RequestPostProcessor who, String path, String body) {
        return mvc.put().uri("/api/v1/booking" + path).with(who).contentType(MediaType.APPLICATION_JSON).content(body).exchange();
    }

    private MvcTestResult get(RequestPostProcessor who, String path) {
        return mvc.get().uri("/api/v1/booking" + path).with(who).exchange();
    }

    // ---- areas and surge

    @Test
    void anAirportCostsAFeeAndSomeAreasHaveNoPickup() throws Exception {
        String airport = "{\"startLocation\":" + at(28.556, 77.1) + ",\"endLocation\":" + at(28.7, 77.3) + "}";
        assertThat(post(rider(rider), "/quotes", airport)).bodyJson().extractingPath("$[0].fare.feesPaise").isEqualTo(10_000);
        String area = "[" + at(12.0, 77.0) + "," + at(12.0, 77.1) + "," + at(12.1, 77.1) + "," + at(12.1, 77.0) + "]";
        String zone = "{\"name\":\"Parade\",\"type\":\"NO_PICKUP\",\"area\":" + area + ",\"pickupFeePaise\":0,\"active\":true}";
        assertThat(post(OPS, "/zones", zone)).hasStatus(403);
        MvcTestResult created = post(FINANCE, "/zones", zone);
        assertThat(created).hasStatus(201);
        assertThat(post(FINANCE, "/zones", zone)).hasStatus(409);
        String inside = "{\"startLocation\":" + at(12.05, 77.05) + ",\"endLocation\":" + at(12.2, 77.3) + "}";
        assertThat(post(rider(rider), "/quotes", inside)).hasStatus(422);
        Integer id = read(created, "$.id");
        assertThat(put(FINANCE, "/zones/" + id, zone.replace("\"active\":true", "\"active\":false"))).hasStatusOk();
        assertThat(post(rider(rider), "/quotes", inside)).hasStatusOk();
        assertThat(mvc.get().uri("/internal/zones").with(as("service:x", "ROLE_SERVICE"))).hasStatusOk().bodyText().contains("Delhi Airport").doesNotContain("Parade");
        assertThat(mvc.delete().uri("/api/v1/booking/zones/" + id).with(FINANCE)).hasStatus(204);
        assertThat(audited("zone:" + id)).hasSize(3);
    }

    @Test
    void whereACityHasServiceAreasRidesStartInsideOfThem() throws Exception {
        String zone = "{\"name\":\"Bengaluru centre\",\"type\":\"SERVICE_AREA\",\"area\":[" + at(12.9, 77.5) + "," + at(12.9, 77.7) + "," + at(13.05, 77.7) + "," + at(13.05, 77.5) + "],\"pickupFeePaise\":0,\"active\":true}";
        Integer id = read(post(FINANCE, "/zones", zone), "$.id");
        try {
            assertThat(post(rider(rider), "/quotes", "{\"startLocation\":" + at(12.97, 77.6) + ",\"endLocation\":" + at(13.1, 77.6) + "}")).hasStatusOk();
            assertThat(post(rider(rider), "/quotes", "{\"startLocation\":" + at(13.1, 77.6) + ",\"endLocation\":" + at(12.97, 77.6) + "}")).hasStatus(422);
            assertThat(quotes(rider, "")).hasStatusOk(); // Delhi has none
        } finally {
            mvc.delete().uri("/api/v1/booking/zones/" + id).with(FINANCE).exchange();
        }
    }

    @Test
    void demandRaisesThePriceUpToTheLimitOfTheCity() throws Exception {
        when(locationClient.surge(anyDouble(), anyDouble())).thenReturn(new Surge(150));
        // SUV: 365.20 and half of it more
        assertThat(quotes(rider, "")).bodyJson().extractingPath("$[?(@.carType=='SUV')].fare.totalPaise").asArray().containsExactly(54_800);
        assertThat(quotes(rider, ",\"scheduledFor\":\"" + Instant.now().plusSeconds(7200) + "\"")).bodyJson().extractingPath("$[0].fare.surgePercent").isEqualTo(100);
        assertThat(put(FINANCE, "/cities/Delhi/max-surge", "{\"percent\":120}")).hasStatus(204);
        try {
            assertThat(quotes(rider, "")).bodyJson().extractingPath("$[0].fare.surgePercent").isEqualTo(120);
        } finally {
            put(FINANCE, "/cities/Delhi/max-surge", "{\"percent\":200}");
        }
        doReturn(false).when(flags).isOn(Flag.SURGE);
        assertThat(quotes(rider, "")).bodyJson().extractingPath("$[0].fare.surgePercent").isEqualTo(100);
        doReturn(true).when(flags).isOn(Flag.SURGE);
        when(locationClient.surge(anyDouble(), anyDouble())).thenThrow(new ServiceUnavailableException("location", null));
        assertThat(quotes(rider, "")).hasStatusOk();
    }

    // ---- matching

    @Test
    void aDriverWhoOftenRefusesIsAskedLater() throws Exception {
        List<Long> drivers = newDrivers(3);
        db.sql("insert into driver_score (driver_id, acceptance, offers) values (?, 0.1, 30), (?, 1, 30)").params(drivers.get(0), drivers.get(1)).update();
        Long id = bookingId();
        kafka.send(RideCandidates.of(id, 1, List.of(new Candidate(drivers.get(0), 60, null), new Candidate(drivers.get(1), 200, null), new Candidate(drivers.get(2), 600, null))));
        RideOffersChanged offer = sent.await(RideOffersChanged.class, e -> e.bookingId().equals(id));
        assertThat(offer.driverIds()).containsExactly(drivers.get(1), drivers.get(0), drivers.get(2));
        kafka.send(RideAnswered.of(false, id, drivers.get(1)));
        kafka.send(RideAnswered.of(true, id, drivers.get(2)));
        awaitStatus(id, BookingStatus.DRIVER_ASSIGNED);
        assertThat(get(driver(drivers.get(1)), "/acceptance")).bodyJson().extractingPath("$.acceptance").isEqualTo(0.9);
        assertThat(get(driver(drivers.get(2)), "/acceptance")).bodyJson().isLenientlyEqualTo("{\"offers\":1}");
    }

    @Test
    void theQueueOfAnAirportGoesInOrder() throws Exception {
        List<Long> drivers = newDrivers(5);
        Long id = bookingId();
        kafka.send(RideCandidates.of(id, 1, IntStream.range(0, 5).mapToObj(i -> new Candidate(drivers.get(i), 0, 5 - i)).toList()));
        assertThat(sent.await(RideOffersChanged.class, e -> e.bookingId().equals(id)).driverIds()).containsExactly(drivers.get(4), drivers.get(3), drivers.get(2));
    }

    // ---- stops

    @Test
    void aRideWithAStopCanBeChangedOnTheWay() throws Exception {
        Long driver = newDrivers(1).getFirst();
        Long id = booked(rider, ",\"stops\":[{\"location\":" + at(28.65, 77.25) + ",\"address\":\"Bakery\"}]", "SUV", "");
        verify(locationClient).route(new RouteRequest(new GeoPoint(28.6, 77.2), new GeoPoint(28.7, 77.3), List.of(new GeoPoint(28.65, 77.25))));
        acceptedBy(id, driver);
        started(id, driver, rider);
        assertThat(sent.await(DriverTripChanged.class, e -> e.driverId().equals(driver) && !new GeoPoint(28.6, 77.2).equals(e.target())).target()).isEqualTo(new GeoPoint(28.65, 77.25));
        assertThat(change(id, driver(driver), BookingStatus.COMPLETED)).hasStatus(409); // the stop is missing

        String change = "{\"endLocation\":" + at(28.8, 77.4) + ",\"endAddress\":\"Party\",\"stops\":[]}";
        MvcTestResult stale = post(rider(rider), "/" + id + "/trip/quote", change);
        assertThat(post(driver(driver), "/" + id + "/stops/reached", "")).hasStatusOk().bodyJson().extractingPath("$.stops[0].reachedAt").isNotNull();
        assertThat(post(driver(driver), "/" + id + "/stops/reached", "")).hasStatus(409);
        assertThat(put(rider(rider), "/" + id + "/trip", "{\"quoteId\":" + read(stale, "$.quoteId") + "}")).hasStatus(409);

        when(locationClient.place(driver)).thenReturn(new DriverPlace(new GeoPoint(28.66, 77.26), Instant.now()));
        when(locationClient.route(any())).thenReturn(new Route(20_000, 2_400, false));
        MvcTestResult quote = post(rider(rider), "/" + id + "/trip/quote", change);
        verify(locationClient).route(new RouteRequest(new GeoPoint(28.6, 77.2), new GeoPoint(28.8, 77.4), List.of(new GeoPoint(28.65, 77.25), new GeoPoint(28.66, 77.26))));
        Integer newQuote = read(quote, "$.quoteId");
        assertThat(put(rider(8), "/" + id + "/trip", "{\"quoteId\":" + newQuote + "}")).hasStatus(404);
        assertThat(bookQuote(rider, newQuote, "")).hasStatus(422); // only for this ride
        // 66 + 20 x 18.70 + 40 x 1.87 = 514.80
        assertThat(put(rider(rider), "/" + id + "/trip", "{\"quoteId\":" + newQuote + "}")).hasStatusOk().bodyJson().isLenientlyEqualTo("{\"farePaise\":51500,\"endAddress\":\"Party\"}");
        sent.await(DriverTripChanged.class, e -> e.driverId().equals(driver) && new GeoPoint(28.8, 77.4).equals(e.target()));
        assertThat(sent.all(RideUpdated.class, e -> e.bookingId().equals(id))).hasSize(2);
        assertThat(change(id, driver(driver), BookingStatus.COMPLETED)).hasStatusOk();
        assertThat(sent.await(PaymentRequested.class, e -> e.bookingId().equals(id)).amountPaise()).isEqualTo(51_500);
        assertThat(sent.await(DriverTripChanged.class, e -> e.driverId().equals(driver) && e.passengers().isEmpty()).target()).isNull();
        assertThat(post(rider(rider), "/" + id + "/trip/quote", change)).hasStatus(409);
    }

    // ---- scheduled rides, rentals, intercity, parcels

    @Test
    void aScheduledRideStartsItsSearchInTime() throws Exception {
        assertThat(quotes(rider, ",\"scheduledFor\":\"" + Instant.now().plusSeconds(60) + "\"")).hasStatus(422);
        Long id = booked(rider, ",\"scheduledFor\":\"" + Instant.now().plusSeconds(7200) + "\"", "SUV", "");
        assertThat(get(rider(rider), "/current")).hasStatus(204);
        Long now = bookingId(); // another ride in the meantime
        db.sql("update booking set match_deadline = utc_timestamp(6), scheduled_for = utc_timestamp(6) + interval 15 minute where id = ?").param(id).update();
        Thread.sleep(1500);
        assertThat(sent.all(RideRequested.class, e -> e.bookingId().equals(id))).isEmpty(); // waits for the other one
        cancel(now, rider(rider), CancelReason.CHANGED_PLANS);
        db.sql("update booking set match_deadline = utc_timestamp(6) where id = ?").param(id).update();
        sent.await(RideRequested.class, e -> e.bookingId().equals(id));
        // Three attempts are not the end, because there is still time
        assertThat(sent.await(RideRequested.class, e -> e.bookingId().equals(id) && e.attempt() == 4).radiusKm()).isEqualTo(15);
        assertThat(get(rider(rider), "/current")).bodyJson().extractingPath("$.bookingId").isEqualTo(id.intValue());
        assertThat(cancel(id, rider(rider), CancelReason.CHANGED_PLANS)).hasStatusOk();
    }

    @Test
    void aScheduledRideCanBeCancelledForFree() throws Exception {
        Long id = booked(rider, ",\"scheduledFor\":\"" + Instant.now().plusSeconds(7200) + "\"", "SUV", "");
        assertThat(read(id, String.valueOf(rider), "ROLE_RIDER")).bodyJson().extractingPath("$.bookingStatus").isEqualTo("SCHEDULED");
        assertThat(cancel(id, rider(rider), CancelReason.CHANGED_PLANS)).hasStatusOk().bodyJson().isLenientlyEqualTo("{\"bookingStatus\":\"CANCELLED\",\"cancellationFeePaise\":0}");
    }

    @Test
    void aRentalCostsMoreWhenItGoesFurther() throws Exception {
        String start = "{\"startLocation\":" + at(28.6, 77.2) + ",\"service\":\"RENTAL\"";
        assertThat(post(rider(rider), "/quotes", start + "}")).hasStatus(422);
        MvcTestResult quotes = post(rider(rider), "/quotes", start + ",\"rentalHours\":2}");
        // 66 + 20 km x 18.70 + 120 min x 1.87 = 664.40
        List<Integer> suv = read(quotes, "$[?(@.carType=='SUV' && @.fare.totalPaise==66500)].quoteId");
        Long id = RideFeaturesTest.<Integer>read(bookQuote(rider, suv.getFirst(), ""), "$.bookingId").longValue();
        Long driver = newDrivers(1).getFirst();
        acceptedBy(id, driver);
        started(id, driver, rider);
        assertThat(sent.await(DriverTripChanged.class, e -> e.driverId().equals(driver) && e.metered()).passengers()).hasSize(1);
        when(locationClient.meters(id)).thenReturn(new RideMeters(30_000));
        db.sql("update booking set start_time = utc_timestamp(6) - interval 3 hour where id = ?").param(id).update();
        // 10 km and one hour more: 187 + 112.20, in whole rupees
        assertThat(change(id, driver(driver), BookingStatus.COMPLETED)).hasStatusOk().bodyJson().extractingPath("$.farePaise").isEqualTo(66_500 + 30_000);
        assertThat(get(rider(rider), "/" + id + "/receipt")).bodyJson().isLenientlyEqualTo("{\"duePaise\":96500,\"fare\":{\"extraPaise\":30000,\"totalPaise\":96500}}");
    }

    @Test
    void anIntercityTripIsLong() throws Exception {
        assertThat(quotes(rider, ",\"service\":\"INTERCITY\"")).hasStatus(422);
        when(locationClient.route(any())).thenReturn(new Route(230_000, 14_400, false));
        assertThat(quotes(rider, ",\"service\":\"INTERCITY\"")).hasStatusOk().bodyJson().extractingPath("$.length()").isEqualTo(5);
        assertThat(quotes(rider, "")).hasStatus(422);
    }

    @Test
    void aParcelIsHandedOverWithACode() throws Exception {
        List<Integer> quote = read(quotes(rider, ",\"service\":\"PARCEL\""), "$[?(@.carType=='SUV')].quoteId");
        assertThat(bookQuote(rider, quote.getFirst(), "")).hasStatus(422);
        assertThat(bookQuote(rider, quote.getFirst(), ",\"parcel\":{\"recipientName\":\"Meera\",\"recipientPhone\":\"12\",\"description\":\"Books\"}")).hasStatus(400);
        MvcTestResult booked = bookQuote(rider, quote.getFirst(), ",\"parcel\":{\"recipientName\":\"Meera\",\"recipientPhone\":\"+919812345678\",\"description\":\"Books\"}");
        String code = read(booked, "$.parcel.deliveryCode");
        Long id = RideFeaturesTest.<Integer>read(booked, "$.bookingId").longValue();
        Long driver = newDrivers(1).getFirst();
        acceptedBy(id, driver);
        started(id, driver, rider);
        assertThat(read(id, driver.toString(), "ROLE_DRIVER")).bodyJson().isLenientlyEqualTo("{\"parcel\":{\"recipientName\":\"Meera\",\"deliveryCode\":null}}");
        assertThat(change(id, driver(driver), BookingStatus.COMPLETED)).hasStatus(422);
        assertThat(put(driver(driver), "/" + id + "/status", "{\"status\":\"COMPLETED\",\"startCode\":\"" + code + "\"}")).hasStatusOk();
    }

    // ---- promos

    private String promo(String code, int maxUses) {
        return """
                {"code":"%s","description":"A fifth off","percent":20,"flatPaise":0,"maxDiscountPaise":5000,"minFarePaise":0,"firstRideOnly":false,"maxUses":%d,"usesPerRider":1,
                 "startsAt":"2020-01-01T00:00:00Z","endsAt":"2099-01-01T00:00:00Z","currency":"INR"}""".formatted(code, maxUses);
    }

    @Test
    void aPromoIsPaidByThePlatformAndComesBackWhenTheRideDoesNotHappen() throws Exception {
        assertThat(post(OPS, "/promos", promo("FIFTH", 1))).hasStatus(403);
        assertThat(post(FINANCE, "/promos", promo("FIFTH", 1))).hasStatus(201);
        assertThat(quotes(rider, ",\"promoCode\":\"nope\"")).hasStatus(422);
        Long id = booked(rider, ",\"promoCode\":\"fifth\"", "SUV", "");
        assertThat(read(id, String.valueOf(rider), "ROLE_RIDER")).bodyJson().isLenientlyEqualTo("{\"farePaise\":31600,\"discountPaise\":5000}"); // 366 - 50
        long other = IDS.incrementAndGet();
        assertThat(quotes(other, ",\"promoCode\":\"FIFTH\"")).hasStatus(422); // used up
        cancel(id, rider(rider), CancelReason.CHANGED_PLANS);
        Long second = booked(other, ",\"promoCode\":\"FIFTH\"", "SUV", "");
        Long driver = newDrivers(1).getFirst();
        kafka.send(candidates(second, 1, List.of(driver)));
        assertThat(sent.await(RideOffersChanged.class, e -> e.bookingId().equals(second)).farePaise()).isEqualTo(36_600); // the driver earns from the full price
        kafka.send(RideAnswered.of(true, second, driver));
        awaitStatus(second, BookingStatus.DRIVER_ASSIGNED);
        started(second, driver, other);
        change(second, driver(driver), BookingStatus.COMPLETED);
        PaymentRequested payment = sent.await(PaymentRequested.class, e -> e.bookingId().equals(second));
        assertThat(payment.amountPaise()).isEqualTo(31_600);
        assertThat(payment.discountPaise()).isEqualTo(5_000);
        assertThat(get(FINANCE, "/promos/all")).bodyJson().extractingPath("$[?(@.code=='FIFTH')].uses").asArray().containsExactly(1);
    }

    @Test
    void theLastUseOfAPromoCannotBeTakenTwice() throws Exception {
        post(FINANCE, "/promos", promo("LASTONE", 1));
        List<Callable<Integer>> all = new ArrayList<>();
        for (int i = 0; i < 6; i++) {
            long someone = IDS.incrementAndGet();
            Integer quote = read(quotes(someone, ",\"promoCode\":\"LASTONE\""), "$[0].quoteId");
            all.add(() -> bookQuote(someone, quote, "").getResponse().getStatus());
        }
        try (var pool = Executors.newFixedThreadPool(6)) {
            assertThat(pool.invokeAll(all).stream().map(Future::resultNow)).containsOnlyOnce(201).filteredOn(status -> status == 422).hasSize(5);
        }
    }

    @Test
    void bothGetADiscountForAnInvitation() throws Exception {
        long friend = IDS.incrementAndGet();
        String code = read(get(rider(rider), "/referral"), "$.code");
        assertThat(post(rider(rider), "/referral", "{\"code\":\"" + code + "\"}")).hasStatus(422);
        assertThat(post(rider(friend), "/referral", "{\"code\":\"" + code.toLowerCase(Locale.ROOT) + "\"}")).hasStatusOk().bodyJson().extractingPath("$.canEnterCode").isEqualTo(false);
        assertThat(post(rider(friend), "/referral", "{\"code\":\"" + code + "\"}")).hasStatus(409);
        List<String> hello = read(get(rider(friend), "/promos"), "$[?(@.personal==true)].code");
        assertThat(quotes(rider, ",\"promoCode\":\"" + hello.getFirst() + "\"")).hasStatus(422); // someone else's
        assertThat(quotes(friend, ",\"promoCode\":\"" + hello.getFirst() + "\"")).bodyJson().extractingPath("$[?(@.carType=='SUV')].fare.discountPaise").asArray().containsExactly(10_000);
        assertThat(get(rider(rider), "/promos")).bodyJson().extractingPath("$[?(@.personal==true)]").asArray().isEmpty();
        Long id = booked(friend, "", "SUV", "");
        Long driver = newDrivers(1).getFirst();
        acceptedBy(id, driver);
        started(id, driver, friend);
        change(id, driver(driver), BookingStatus.COMPLETED);
        assertThat(get(rider(rider), "/referral")).bodyJson().isLenientlyEqualTo("{\"invited\":1,\"rewarded\":1}");
        assertThat(get(rider(rider), "/promos")).bodyJson().extractingPath("$[?(@.personal==true)]").asArray().hasSize(1);
    }

    // ---- pools

    private Long pooled(long rider, double fromLatitude, double toLatitude) throws Exception {
        MvcTestResult quotes = post(rider(rider), "/quotes", "{\"service\":\"POOL\",\"startLocation\":" + at(fromLatitude, 77.6) + ",\"endLocation\":" + at(toLatitude, 77.6) + "}");
        List<Integer> quote = read(quotes, "$[?(@.carType=='SEDAN')].quoteId");
        MvcTestResult booked = bookQuote(rider, quote.getFirst(), "");
        assertThat(booked).hasStatus(201);
        return RideFeaturesTest.<Integer>read(booked, "$.bookingId").longValue();
    }

    @Test
    void ridersWhoGoTheSameWayShareACar() throws Exception {
        long second = IDS.incrementAndGet();
        long third = IDS.incrementAndGet();
        Long driver = newDrivers(1).getFirst();
        Long a = pooled(rider, 12.90, 13.00);
        acceptedBy(a, driver);
        when(locationClient.place(driver)).thenReturn(new DriverPlace(new GeoPoint(12.90, 77.6), Instant.now()));
        started(a, driver, rider);
        Long b = pooled(second, 12.91, 12.98); // on the way
        assertThat(read(b, String.valueOf(second), "ROLE_RIDER")).bodyJson().isLenientlyEqualTo("{\"bookingStatus\":\"DRIVER_ASSIGNED\",\"driverId\":" + driver + "}");
        Long c = pooled(third, 12.99, 12.80); // the other way
        assertThat(read(c, String.valueOf(third), "ROLE_RIDER")).bodyJson().extractingPath("$.bookingStatus").isEqualTo("REQUESTED");
        cancel(c, rider(third), CancelReason.CHANGED_PLANS);

        assertThat(get(driver(driver), "/" + a + "/pool")).bodyJson().extractingPath("$.stops[?(@.done==false)].bookingId").asArray().containsExactly(b.intValue(), b.intValue(), a.intValue());
        assertThat(get(rider(rider), "/" + a + "/pool")).bodyJson().isLenientlyEqualTo("{\"others\":1,\"stopsBefore\":2,\"stops\":[]}");
        assertThat(get(driver(driver), "/current")).bodyJson().extractingPath("$.bookingId").isEqualTo(b.intValue());
        DriverTripChanged trip = sent.await(DriverTripChanged.class, e -> e.driverId().equals(driver) && e.passengers().size() == 2);
        assertThat(trip.target()).isEqualTo(new GeoPoint(12.91, 77.6));
        assertThat(trip.passengers()).filteredOn(DriverTripChanged.Passenger::next).extracting(DriverTripChanged.Passenger::bookingId).containsExactly(b);

        started(b, driver, second);
        change(b, driver(driver), BookingStatus.COMPLETED);
        assertThat(db.sql("select booking_id from active_driver where driver_id = ?").param(driver).query(Long.class).single()).isEqualTo(a); // not free yet
        change(a, driver(driver), BookingStatus.COMPLETED);
        assertThat(db.sql("select count(*) from active_driver where driver_id = ?").param(driver).query(Long.class).single()).isZero();
        assertThat(db.sql("select count(*) from pool where driver_id = ? and open = 1").param(driver).query(Long.class).single()).isZero();
        sent.await(DriverTripChanged.class, e -> e.driverId().equals(driver) && e.passengers().isEmpty());
    }

    @Test
    void aPoolRefusesAPlanThatIsOutOfDate() throws Exception {
        long second = IDS.incrementAndGet();
        Long driver = newDrivers(1).getFirst();
        Long a = pooled(rider, 13.40, 13.50);
        acceptedBy(a, driver);
        Long b = pooled(second, 13.41, 13.48); // nobody knows where the car is, so it does not fit in
        when(locationClient.place(driver)).thenReturn(new DriverPlace(new GeoPoint(13.40, 77.6), Instant.now()));
        Pools.Plan plan = pools.find(bookings.findById(b).orElseThrow()).orElseThrow();
        db.sql("update pool set version = version + 1 where id = ?").param(plan.poolId()).update();
        assertThat(transaction.<Boolean>execute(status -> pools.join(plan))).isFalse();
        awaitStatus(b, BookingStatus.DRIVER_ASSIGNED); // the next attempt makes a new plan
        assertThat(post(OPS, "/" + b + "/reassign", "{\"note\":\"x\"}")).hasStatusOk().bodyJson().extractingPath("$.poolId").isNull();
        assertThat(db.sql("select booking_id from active_driver where driver_id = ?").param(driver).query(Long.class).single()).isEqualTo(a);
    }

    // ---- safety and contact

    @Test
    void friendsFollowTheRideWithALink() throws Exception {
        Long driver = newDrivers(1).getFirst();
        Long id = assignedTo(driver);
        when(entityClient.driver(driver)).thenReturn(new DriverProfile(driver, "Ravi Kumar", "+919800000001", "L1", DriverApprovalStatus.APPROVED, null,
                new CarDetails("DL1", "Tata", "Nexon", CarType.SUV, "Blue"), null, false, Set.of()));
        when(locationClient.place(driver)).thenReturn(new DriverPlace(new GeoPoint(28.61, 77.21), Instant.now()));
        assertThat(post(rider(8), "/" + id + "/share", "")).hasStatus(404);
        String token = read(post(rider(rider), "/" + id + "/share", ""), "$.token");
        MvcTestResult shared = mvc.get().uri("/api/v1/booking/shared/" + token).exchange(); // without signing in
        assertThat(shared).hasStatusOk().bodyJson().isLenientlyEqualTo("{\"driver\":\"Ravi\",\"rider\":\"Asha\",\"car\":{\"plateNumber\":\"DL1\"},\"carPlace\":{\"position\":{\"latitude\":28.61}}}");
        assertThat(shared).bodyText().doesNotContain("startCode", "farePaise", "+91", "Kumar");
        assertThat(mvc.get().uri("/api/v1/booking/shared/wrong")).hasStatus(404);
        assertThat(db.sql("select count(*) from ride_share where token_hash = ?").param(token).query(Long.class).single()).isZero();
        cancel(id, rider(rider), CancelReason.CHANGED_PLANS);
        db.sql("update booking set updated_at = utc_timestamp(6) - interval 31 minute where id = ?").param(id).update();
        assertThat(mvc.get().uri("/api/v1/booking/shared/" + token)).hasStatus(404);
    }

    @Test
    void aCallForHelpReachesStaffOnce() throws Exception {
        Long driver = newDrivers(1).getFirst();
        Long id = assignedTo(driver);
        assertThat(post(rider(8), "/" + id + "/sos", "{}")).hasStatus(404);
        assertThat(post(rider(rider), "/" + id + "/sos", "{}")).hasStatus(204);
        assertThat(post(rider(rider), "/" + id + "/sos", "{\"position\":" + at(28.61, 77.2) + "}")).hasStatus(204);
        assertThat(get(as("902", "ride:view"), "/sos")).hasStatus(403);
        List<Integer> alerts = read(get(OPS, "/sos"), "$[?(@.bookingId==" + id + " && @.latitude==28.61 && @.raisedBy=='RIDER')].id");
        assertThat(alerts).hasSize(1);
        String path = "/sos/" + alerts.getFirst() + "/handle";
        assertThat(post(OPS, path, "{\"note\":\"Called the rider, all is well\"}")).hasStatus(204);
        assertThat(post(OPS, path, "{\"note\":\"x\"}")).hasStatus(409);
        assertThat(audited("sos:" + alerts.getFirst())).hasSize(1);
    }

    @Test
    void theTwoWriteToEachOtherWhileTheyRideTogether() throws Exception {
        Long id = bookingId();
        assertThat(post(rider(rider), "/" + id + "/messages", "{\"body\":\"Hi\"}")).hasStatus(409); // nobody there yet
        Long driver = newDrivers(1).getFirst();
        acceptedBy(id, driver);
        assertThat(post(rider(rider), "/" + id + "/messages", "{\"body\":\" At the gate \"}")).hasStatusOk().bodyJson().isLenientlyEqualTo("{\"sender\":\"RIDER\",\"body\":\"At the gate\"}");
        assertThat(post(driver(driver), "/" + id + "/messages", "{\"body\":\"Coming\"}")).hasStatusOk();
        assertThat(post(rider(8), "/" + id + "/messages", "{\"body\":\"Hi\"}")).hasStatus(404);
        assertThat(sent.await(RideMessageSent.class, e -> e.bookingId().equals(id) && e.sender() == App.DRIVER).riderId()).isEqualTo(rider);
        assertThat(get(driver(driver), "/" + id + "/messages")).bodyJson().extractingPath("$[*].body").asArray().containsExactly("At the gate", "Coming");
        assertThat(get(OPS, "/" + id + "/messages")).hasStatusOk();
        assertThat(get(as("902", "ride:view"), "/" + id + "/messages")).hasStatus(404);
        when(entityClient.driver(driver)).thenReturn(new DriverProfile(driver, "Ravi", "+919800000001", "L1", DriverApprovalStatus.APPROVED, null, null, null, false, Set.of()));
        assertThat(post(rider(rider), "/" + id + "/call", "")).hasStatusOk().bodyText().contains("+9100000").doesNotContain("98000");
        for (int i = 0; i < 19; i++) {
            post(rider(rider), "/" + id + "/messages", "{\"body\":\"" + i + "\"}");
        }
        assertThat(post(rider(rider), "/" + id + "/messages", "{\"body\":\"more\"}")).hasStatus(429);
        cancel(id, rider(rider), CancelReason.CHANGED_PLANS);
        assertThat(post(rider(rider), "/" + id + "/messages", "{\"body\":\"Sorry\"}")).hasStatus(409);
    }

    // ---- business

    @Test
    void aCompanyPaysUpToItsLimit() throws Exception {
        String business = ",\"paymentMethod\":\"BUSINESS\"";
        Integer quote = quote(rider, CarType.SUV);
        String body = "{\"quoteId\":" + quote + business + "}";
        when(entityClient.business(rider)).thenThrow(HttpClientErrorException.create(HttpStatus.NOT_FOUND, "", null, null, null));
        assertThat(post(rider(rider), "", body)).hasStatus(422);
        doReturn(new BusinessMembership(5L, "Acme", true, 40_000L, CurrencyCode.INR)).when(entityClient).business(rider);
        MvcTestResult booked = post(rider(rider), "", body);
        assertThat(booked).hasStatus(201).bodyJson().extractingPath("$.businessId").isEqualTo(5);
        Long id = RideFeaturesTest.<Integer>read(booked, "$.bookingId").longValue();
        Long driver = newDrivers(1).getFirst();
        acceptedBy(id, driver);
        started(id, driver, rider);
        change(id, driver(driver), BookingStatus.COMPLETED);
        PaymentRequested payment = sent.await(PaymentRequested.class, e -> e.bookingId().equals(id));
        assertThat(payment.method()).isEqualTo(PaymentMethod.BUSINESS);
        assertThat(payment.businessId()).isEqualTo(5L);
        paid(id, driver, PaymentStatus.PAID);
        assertThat(post(rider(rider), "", "{\"quoteId\":" + quote(rider, CarType.SUV) + business + "}")).hasStatus(422).bodyJson().extractingPath("$.detail").asString().contains("this month");
    }

    // ---- currencies

    private static final String IN_LONDON = "{\"startLocation\":" + at(51.507, -0.128) + ",\"endLocation\":" + at(51.53, -0.12);

    @Test
    void aCityHasItsOwnMoney() throws Exception {
        MvcTestResult quotes = post(rider(rider), "/quotes", IN_LONDON + "}");
        assertThat(quotes).hasStatusOk().bodyJson().extractingPath("$[*].fare.currency").asArray().containsOnly("GBP");
        List<Integer> totals = read(quotes, "$[*].fare.totalPaise");
        assertThat(totals).allMatch(total -> total % 10 == 0).anyMatch(total -> total % 100 != 0); // to ten pence, not to pounds
        Integer quote = read(quotes, "$[0].quoteId");

        doReturn(new BusinessMembership(5L, "Acme", true, null, CurrencyCode.INR)).when(entityClient).business(rider);
        assertThat(post(rider(rider), "", "{\"quoteId\":" + quote + ",\"paymentMethod\":\"BUSINESS\"}")).hasStatus(422);
        MvcTestResult booked = bookQuote(rider, quote, "");
        assertThat(booked).hasStatus(201).bodyJson().extractingPath("$.currency").isEqualTo("GBP");
        Long id = RideFeaturesTest.<Integer>read(booked, "$.bookingId").longValue();
        Long driver = newDrivers(1).getFirst();
        acceptedBy(id, driver);
        change(id, driver(driver), BookingStatus.CAB_ARRIVED);
        assertThat(cancel(id, rider(rider), CancelReason.CHANGED_PLANS)).bodyJson().extractingPath("$.cancellationFeePaise").isEqualTo(400);
        assertThat(sent.await(PaymentRequested.class, e -> e.bookingId().equals(id)).currency()).isEqualTo(CurrencyCode.GBP);
    }

    @Test
    void aCodeWorksInItsCurrencyAndARewardInAll() throws Exception {
        String code = promo("POUNDS", 5).replace("INR", "GBP");
        assertThat(post(FINANCE, "/promos", code.replace("{\"code\"", "{\"city\":\"Delhi\",\"code\""))).hasStatus(422);
        assertThat(post(FINANCE, "/promos", code)).hasStatus(201);
        assertThat(quotes(rider, ",\"promoCode\":\"POUNDS\"")).hasStatus(422);
        assertThat(post(rider(rider), "/quotes", IN_LONDON + ",\"promoCode\":\"POUNDS\"}")).hasStatusOk();

        long friend = rider + 900_000;
        String invitation = read(get(rider(rider), "/referral"), "$.code");
        assertThat(post(rider(friend), "/referral", "{\"code\":\"" + invitation + "\"}")).hasStatusOk();
        assertThat(mvc.get().uri("/api/v1/booking/promos").with(rider(friend)).header("Accept-Language", "hi")).bodyJson()
                .extractingPath("$[?(@.personal==true)].description").asArray().containsExactly("दोस्त के आमंत्रण पर एक राइड आधे किराए में");
        List<String> hello = read(get(rider(friend), "/promos"), "$[?(@.personal==true)].code");
        String use = ",\"promoCode\":\"" + hello.getFirst() + "\"}";
        assertThat(post(rider(friend), "/quotes", IN_LONDON + use)).bodyJson().extractingPath("$[?(@.carType=='XL')].fare.discountPaise").asArray().containsExactly(500);
        assertThat(post(rider(friend), "/quotes", "{" + TRIP + use)).bodyJson().extractingPath("$[?(@.carType=='XL')].fare.discountPaise").asArray().containsExactly(10_000);
    }
}
