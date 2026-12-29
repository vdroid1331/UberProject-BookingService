package com.example.uberprojectbookingservice;

import com.example.contracts.BookingStatus;
import com.example.contracts.CarDetails;
import com.example.contracts.CarType;
import com.example.contracts.DriverApprovalStatus;
import com.example.contracts.DriverProfile;
import com.example.contracts.Flag;
import com.example.contracts.GeoPoint;
import com.example.contracts.PaymentMethod;
import com.example.contracts.PaymentReason;
import com.example.contracts.PaymentRequested;
import com.example.contracts.PaymentStatus;
import com.example.contracts.PaymentStatusChanged;
import com.example.contracts.RideAnswered;
import com.example.contracts.RideCandidates;
import com.example.contracts.RideOffersChanged;
import com.example.contracts.RideRequested;
import com.example.contracts.RideStatusChanged;
import com.example.contracts.RiderProfile;
import com.example.contracts.Route;
import com.example.contracts.Topics;
import com.example.kafkasupport.EventSender;
import com.example.websupport.Flags;
import com.example.websupport.ServiceUnavailableException;
import com.jayway.jsonpath.JsonPath;
import org.apache.kafka.clients.consumer.ConsumerRecord;
import org.awaitility.Awaitility;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.test.context.TestConfiguration;
import org.springframework.boot.webmvc.test.autoconfigure.AutoConfigureMockMvc;
import org.springframework.context.annotation.Import;
import org.springframework.http.HttpStatus;
import org.springframework.http.MediaType;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.kafka.annotation.KafkaListener;
import org.springframework.kafka.config.KafkaListenerEndpointRegistry;
import org.springframework.kafka.core.KafkaTemplate;
import org.springframework.security.core.authority.AuthorityUtils;
import org.springframework.test.context.bean.override.mockito.MockitoBean;
import org.springframework.test.context.bean.override.mockito.MockitoSpyBean;
import org.springframework.test.web.servlet.assertj.MockMvcTester;
import org.springframework.test.web.servlet.assertj.MvcTestResult;
import org.springframework.test.web.servlet.request.RequestPostProcessor;
import org.springframework.web.client.HttpClientErrorException;

import java.time.Duration;
import java.time.Instant;
import java.util.Collections;
import java.util.List;
import java.util.Optional;
import java.util.concurrent.Callable;
import java.util.concurrent.CopyOnWriteArrayList;
import java.util.concurrent.Executors;
import java.util.concurrent.atomic.AtomicLong;
import java.util.function.Predicate;
import java.util.stream.Stream;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.doReturn;
import static org.mockito.Mockito.reset;
import static org.mockito.Mockito.when;
import static org.springframework.security.test.web.servlet.request.SecurityMockMvcRequestPostProcessors.jwt;

/** Uses a real MySQL and Kafka. The test plays the location and socket services. Drivers have two seconds to accept. */
@SpringBootTest
@AutoConfigureMockMvc
@Import({TestDatabase.class, BookingApiTest.Sent.class})
class BookingApiTest {

    /** Everything the service sent. */
    @TestConfiguration(proxyBeanMethods = false)
    static class Sent {

        final List<Object> events = new CopyOnWriteArrayList<>();

        @KafkaListener(topics = Topics.RIDE_REQUESTED, groupId = "test")
        void onRideRequested(RideRequested event) {
            events.add(event);
        }

        @KafkaListener(topics = Topics.RIDE_OFFERS, groupId = "test")
        void onRideOffersChanged(RideOffersChanged event) {
            events.add(event);
        }

        @KafkaListener(topics = Topics.RIDE_STATUS, groupId = "test")
        void onRideStatusChanged(RideStatusChanged event) {
            events.add(event);
        }

        @KafkaListener(topics = Topics.PAYMENT_REQUESTED, groupId = "test")
        void onPaymentRequested(PaymentRequested event) {
            events.add(event);
        }

        @KafkaListener(topics = Topics.RIDE_ACCEPTED + Topics.DEAD_LETTER, groupId = "test")
        void onDeadLetter(ConsumerRecord<String, String> message) {
            events.add(message.value());
        }

        <T> T await(Class<T> type, Predicate<T> wanted) {
            return Awaitility.await().atMost(Duration.ofSeconds(20)).pollInterval(Duration.ofMillis(50))
                    .until(() -> all(type, wanted).findFirst(), Optional::isPresent).orElseThrow();
        }

        <T> Stream<T> all(Class<T> type, Predicate<T> wanted) {
            return events.stream().filter(type::isInstance).map(type::cast).filter(wanted);
        }
    }

    private static final AtomicLong IDS = new AtomicLong(1000);

    @Autowired
    private MockMvcTester mvc;
    @Autowired
    private Sent sent;
    @Autowired
    private EventSender kafka;
    @Autowired
    private KafkaTemplate<String, String> template;
    @Autowired
    private KafkaListenerEndpointRegistry listeners;
    @Autowired
    private JdbcClient db;
    @MockitoBean
    private EntityClient entityClient;
    @MockitoBean
    private LocationClient locationClient;
    @MockitoSpyBean
    private Flags flags;

    private static RequestPostProcessor as(String subject, String... authorities) {
        return jwt().jwt(token -> token.subject(subject)).authorities(AuthorityUtils.createAuthorityList(authorities));
    }

    /** Otherwise the two seconds could be over before the first event is read. */
    @BeforeEach
    void waitForTheListeners() {
        Awaitility.await().atMost(Duration.ofSeconds(20)).until(() -> listeners.getListenerContainers().stream()
                .allMatch(listener -> listener.getAssignedPartitions() != null && !listener.getAssignedPartitions().isEmpty()));
    }

    private static List<Long> newDrivers(int count) {
        return Stream.generate(IDS::incrementAndGet).limit(count).toList();
    }

    @BeforeEach
    void thirteenKilometresInHalfAnHour() {
        when(locationClient.route(any())).thenReturn(new Route(13_000, 1_800, false));
        when(entityClient.rider(any())).thenAnswer(call -> new RiderProfile(call.getArgument(0), "Asha Rao", "+919800000000", null, null, false));
    }

    private static RequestPostProcessor rider(long id) {
        return as(String.valueOf(id), "ROLE_RIDER");
    }

    private MvcTestResult post(RequestPostProcessor who, String path, String body) {
        return mvc.post().uri("/api/v1/booking" + path).with(who).contentType(MediaType.APPLICATION_JSON).content(body).exchange();
    }

    /** For a trip in Delhi. */
    private Integer quote(long rider, CarType carType) throws Exception {
        MvcTestResult result = post(rider(rider), "/quotes", """
                {"startLocation":{"latitude":28.6,"longitude":77.2},"endLocation":{"latitude":28.7,"longitude":77.3}}""");
        assertThat(result).hasStatusOk();
        return JsonPath.<List<Integer>>read(result.getResponse().getContentAsString(), "$[?(@.carType=='" + carType + "')].quoteId").getFirst();
    }

    private MvcTestResult book(long rider, PaymentMethod method) throws Exception {
        return post(rider(rider), "", "{\"quoteId\":" + quote(rider, CarType.SUV) + ",\"paymentMethod\":\"" + method + "\"}");
    }

    /** Every test has its own rider, because a rider can only have one ride. */
    private final long rider = IDS.incrementAndGet();

    private Long bookingId() throws Exception {
        return bookingId(rider);
    }

    private Long bookingId(long rider) throws Exception {
        MvcTestResult result = book(rider, PaymentMethod.ONLINE);
        assertThat(result).hasStatus(201).bodyJson().extractingPath("$.bookingStatus").isEqualTo("REQUESTED");
        return JsonPath.<Number>read(result.getResponse().getContentAsString(), "$.bookingId").longValue();
    }

    private Long offeredTo(List<Long> drivers) throws Exception {
        return offeredTo(rider, drivers);
    }

    private Long offeredTo(long rider, List<Long> drivers) throws Exception {
        Long id = bookingId(rider);
        kafka.send(RideCandidates.of(id, 1, drivers));
        assertThat(sent.await(RideOffersChanged.class, e -> e.bookingId().equals(id)).driverIds()).isEqualTo(drivers);
        return id;
    }

    private RideStatusChanged awaitStatus(Long id, BookingStatus status) {
        return sent.await(RideStatusChanged.class, e -> e.bookingId().equals(id) && e.status() == status);
    }

    private Long assignedTo(Long driver) throws Exception {
        Long id = offeredTo(List.of(driver));
        kafka.send(RideAnswered.of(true, id, driver));
        awaitStatus(id, BookingStatus.DRIVER_ASSIGNED);
        return id;
    }

    private MvcTestResult change(Long id, RequestPostProcessor who, BookingStatus status) {
        return mvc.put().uri("/api/v1/booking/{id}/status", id).with(who).contentType(MediaType.APPLICATION_JSON)
                .content("{\"status\":\"" + status + "\"}").exchange();
    }

    @Test
    void asksForDriversOfTheRightKindNearThePickup() throws Exception {
        Long id = bookingId();
        RideRequested request = sent.await(RideRequested.class, e -> e.bookingId().equals(id));
        assertThat(request.radiusKm()).isEqualTo(5);
        assertThat(request.carType()).isEqualTo(CarType.SUV);
        assertThat(request.pickup()).isEqualTo(new GeoPoint(28.6, 77.2));
        assertThat(awaitStatus(id, BookingStatus.REQUESTED).riderId()).isEqualTo(rider);
    }

    @Test
    void whenEightDriversAcceptAtOnceOneGetsTheRideAndTheOthersAreTold() throws Exception {
        List<Long> drivers = newDrivers(8);
        Long id = offeredTo(drivers);
        try (var pool = Executors.newFixedThreadPool(8)) {
            drivers.forEach(driver -> pool.submit(() -> kafka.send(RideAnswered.of(true, id, driver))));
        }
        Long winner = awaitStatus(id, BookingStatus.DRIVER_ASSIGNED).driverId();
        assertThat(drivers).contains(winner);
        RideOffersChanged closed = sent.await(RideOffersChanged.class, e -> e.bookingId().equals(id) && !e.open());
        assertThat(closed.driverIds()).hasSize(7).doesNotContain(winner);
        Thread.sleep(500);
        assertThat(sent.all(RideStatusChanged.class, e -> e.bookingId().equals(id) && e.status() == BookingStatus.DRIVER_ASSIGNED)).hasSize(1);
        assertThat(db.sql("select count(*) from active_driver where booking_id = ?").param(id).query(Long.class).single()).isEqualTo(1);
    }

    @Test
    void aDriverWhoAcceptsTwoRidesAtOnceGetsOne() throws Exception {
        Long driver = newDrivers(1).getFirst();
        Long first = offeredTo(List.of(driver));
        Long second = offeredTo(IDS.incrementAndGet(), List.of(driver));
        kafka.send(RideAnswered.of(true, first, driver));
        kafka.send(RideAnswered.of(true, second, driver));
        Long got = sent.await(RideStatusChanged.class, e -> driver.equals(e.driverId())).bookingId();
        Long other = got.equals(first) ? second : first;
        assertThat(sent.await(RideOffersChanged.class, e -> e.bookingId().equals(other) && !e.open()).driverIds()).containsExactly(driver);
        assertThat(sent.all(RideStatusChanged.class, e -> driver.equals(e.driverId()))).hasSize(1);
    }

    @Test
    void aRepeatedEventIsHandledOnce() throws Exception {
        Long driver = newDrivers(1).getFirst();
        Long id = bookingId();
        kafka.send(RideCandidates.of(id, 1, List.of(driver)));
        kafka.send(RideCandidates.of(id, 1, List.of(driver)));
        RideAnswered accepted = RideAnswered.of(true, id, driver);
        sent.await(RideOffersChanged.class, e -> e.bookingId().equals(id));
        kafka.send(accepted);
        kafka.send(accepted);
        awaitStatus(id, BookingStatus.DRIVER_ASSIGNED);
        Thread.sleep(500);
        assertThat(sent.all(RideOffersChanged.class, e -> e.bookingId().equals(id))).hasSize(1);
        assertThat(sent.all(RideStatusChanged.class, e -> e.bookingId().equals(id))).hasSize(2);
    }

    @Test
    void searchesFurtherAwayAndThenGivesUp() throws Exception {
        Long id = bookingId();
        RideStatusChanged end = awaitStatus(id, BookingStatus.NO_DRIVER_FOUND);
        assertThat(sent.all(RideRequested.class, e -> e.bookingId().equals(id)).map(RideRequested::radiusKm)).containsExactly(5.0, 10.0, 15.0);
        assertThat(end.revision()).isEqualTo(2);
    }

    @Test
    void whenEveryoneDeclinesItAsksOthersRightAway() throws Exception {
        Long driver = newDrivers(1).getFirst();
        Long id = offeredTo(List.of(driver));
        kafka.send(RideAnswered.of(false, id, driver));
        assertThat(sent.await(RideRequested.class, e -> e.bookingId().equals(id) && e.attempt() == 2).excludedDriverIds()).containsExactly(driver);
        kafka.send(RideAnswered.of(true, id, driver)); // changed their mind: too late
        awaitStatus(id, BookingStatus.NO_DRIVER_FOUND);
    }

    @Test
    void anAnswerWithoutAnOfferIsIgnored() throws Exception {
        List<Long> drivers = newDrivers(2);
        Long id = offeredTo(List.of(drivers.get(0)));
        kafka.send(RideAnswered.of(true, id, drivers.get(1)));
        kafka.send(RideAnswered.of(true, id, drivers.get(0)));
        assertThat(awaitStatus(id, BookingStatus.DRIVER_ASSIGNED).driverId()).isEqualTo(drivers.get(0));
    }

    @Test
    void eventsSentWhileTheServiceWasDownAreHandledAfterwards() throws Exception {
        Long driver = newDrivers(1).getFirst();
        Long id = offeredTo(List.of(driver));
        listeners.stop();
        try {
            kafka.send(RideAnswered.of(true, id, driver));
        } finally {
            listeners.start();
        }
        assertThat(awaitStatus(id, BookingStatus.DRIVER_ASSIGNED).driverId()).isEqualTo(driver);
    }

    @Test
    void aBrokenMessageGoesToTheDeadLetterTopicAndTheNextOneIsHandled() throws Exception {
        Long driver = newDrivers(1).getFirst();
        Long id = offeredTo(List.of(driver));
        template.send(Topics.RIDE_ACCEPTED, id.toString(), "{broken").get();
        kafka.send(RideAnswered.of(true, id, driver));
        awaitStatus(id, BookingStatus.DRIVER_ASSIGNED);
        assertThat(sent.await(String.class, "{broken"::equals)).isNotNull();
    }

    private MvcTestResult start(Long id, Long driver, String code) {
        return mvc.put().uri("/api/v1/booking/{id}/status", id).with(as(driver.toString(), "ROLE_DRIVER")).contentType(MediaType.APPLICATION_JSON)
                .content("{\"status\":\"IN_RIDE\",\"startCode\":\"" + code + "\"}").exchange();
    }

    private String startCode(Long id) throws Exception {
        return JsonPath.read(read(id, String.valueOf(rider), "ROLE_RIDER").getResponse().getContentAsString(), "$.startCode");
    }

    private MvcTestResult cancel(Long id, RequestPostProcessor who, CancelReason reason) {
        return post(who, "/" + id + "/cancel", "{\"reason\":\"" + reason + "\"}");
    }

    private void paid(Long id, Long driver, PaymentStatus status) {
        kafka.send(PaymentStatusChanged.of(id, rider, driver, status, 100, 0));
        Awaitility.await().until(() -> db.sql("select payment_status from booking where id = ?").param(id).query(String.class).single().equals(status.name()));
    }

    @Test
    void aRideGoesStepByStepToAReceipt() throws Exception {
        Long driver = newDrivers(1).getFirst();
        Long id = assignedTo(driver);
        RequestPostProcessor asDriver = as(driver.toString(), "ROLE_DRIVER");
        assertThat(mvc.get().uri("/api/v1/booking/current").with(asDriver)).hasStatusOk().bodyJson().extractingPath("$.bookingId").isEqualTo(id.intValue());
        assertThat(change(id, asDriver, BookingStatus.COMPLETED)).hasStatus(409);
        assertThat(change(id, asDriver, BookingStatus.CANCELLED)).hasStatus(409); // needs a reason
        assertThat(change(id, rider(rider), BookingStatus.CAB_ARRIVED)).hasStatus(409);
        assertThat(change(id, rider(8), BookingStatus.CAB_ARRIVED)).hasStatus(404);
        assertThat(mvc.get().uri("/api/v1/booking/{id}/receipt", id).with(asDriver)).hasStatus(409);
        assertThat(change(id, asDriver, BookingStatus.CAB_ARRIVED)).hasStatusOk();
        assertThat(start(id, driver, startCode(id))).hasStatusOk();
        assertThat(cancel(id, rider(rider), CancelReason.CHANGED_PLANS)).hasStatus(409);
        assertThat(change(id, asDriver, BookingStatus.COMPLETED)).hasStatusOk().bodyJson().extractingPath("$.revision").isEqualTo(5);
        assertThat(mvc.get().uri("/api/v1/booking/current").with(asDriver)).hasStatus(204);
        awaitStatus(id, BookingStatus.COMPLETED);
        assertThat(sent.all(RideStatusChanged.class, e -> e.bookingId().equals(id)).map(RideStatusChanged::revision)).containsExactly(1, 2, 3, 4, 5);

        // Delhi, SUV: 66.00 + 13 km x 18.70 + 30 min x 1.87 = 365.20, rounded up to whole rupees
        PaymentRequested payment = sent.await(PaymentRequested.class, e -> e.bookingId().equals(id));
        assertThat(payment.amountPaise()).isEqualTo(36_600);
        assertThat(payment.reason()).isEqualTo(PaymentReason.RIDE);
        assertThat(mvc.get().uri("/api/v1/booking/{id}/receipt", id).with(rider(rider))).hasStatusOk().bodyJson().isLenientlyEqualTo("""
                {"duePaise":36600,"paymentStatus":"PENDING","fare":{"city":"Delhi","basePaise":6600,"distancePaise":24310,"timePaise":5610,
                 "adjustmentPaise":80,"totalPaise":36600},"history":[{"status":"REQUESTED","changedBy":"RIDER"},{"status":"DRIVER_ASSIGNED","changedBy":"DRIVER"},
                 {"status":"CAB_ARRIVED"},{"status":"IN_RIDE"},{"status":"COMPLETED"}]}""");
        assertThat(mvc.get().uri("/api/v1/booking/{id}/receipt", id).with(rider(8))).hasStatus(404);
        String receipt = mvc.get().uri("/api/v1/booking/{id}/receipt", id).with(rider(rider)).exchange().getResponse().getContentAsString();
        for (String time : List.of("$.startedAt", "$.endedAt", "$.history[4].createdAt")) {
            assertThat(Instant.parse(JsonPath.<String>read(receipt, time))).as(time).isBetween(Instant.now().minusSeconds(60), Instant.now());
        }
    }

    @Test
    void onlyTheRiderSeesTheStartCodeAndItCannotBeGuessed() throws Exception {
        Long driver = newDrivers(1).getFirst();
        Long id = assignedTo(driver);
        assertThat(startCode(id)).matches("\\d{4}");
        for (MvcTestResult other : List.of(read(id, driver.toString(), "ROLE_DRIVER"), read(id, "900", "ride:view"), read(id, "service:x", "ROLE_SERVICE"))) {
            assertThat(other).hasStatusOk().bodyJson().extractingPath("$.startCode").isNull();
        }
        change(id, as(driver.toString(), "ROLE_DRIVER"), BookingStatus.CAB_ARRIVED);
        String code = startCode(id);
        String wrong = code.equals("0000") ? "1111" : "0000";
        for (int i = 0; i < 5; i++) {
            assertThat(start(id, driver, wrong)).hasStatus(422);
        }
        assertThat(start(id, driver, code)).hasStatus(429); // even the right one has to wait now
        db.sql("update booking set start_code_locked_until = utc_timestamp(6) where id = ?").param(id).update();
        assertThat(start(id, driver, code)).hasStatusOk();
    }

    @Test
    void aRiderHasOneRideAndPaysBeforeTheNext() throws Exception {
        Long driver = newDrivers(1).getFirst();
        Long id = assignedTo(driver);
        assertThat(book(rider, PaymentMethod.CASH)).hasStatus(409);
        change(id, as(driver.toString(), "ROLE_DRIVER"), BookingStatus.CAB_ARRIVED);
        start(id, driver, startCode(id));
        change(id, as(driver.toString(), "ROLE_DRIVER"), BookingStatus.COMPLETED);
        assertThat(book(rider, PaymentMethod.CASH)).hasStatus(409).bodyJson().extractingPath("$.detail").asString().contains("pay");
        paid(id, driver, PaymentStatus.FAILED);
        assertThat(book(rider, PaymentMethod.CASH)).hasStatus(409);
        paid(id, driver, PaymentStatus.PAID);
        assertThat(book(rider, PaymentMethod.CASH)).hasStatus(201);
        assertThat(mvc.get().uri("/api/v1/booking?size=1").with(rider(rider))).hasStatusOk().bodyJson().isLenientlyEqualTo("{\"items\":[{\"bookingStatus\":\"REQUESTED\"}],\"page\":0,\"more\":true}");
        assertThat(mvc.get().uri("/api/v1/booking?size=1&page=1").with(rider(rider))).bodyJson().isLenientlyEqualTo("{\"items\":[{\"bookingId\":" + id + "}],\"more\":false}");
        assertThat(mvc.get().uri("/api/v1/booking").with(as(driver.toString(), "ROLE_DRIVER"))).bodyJson().extractingPath("$.items.length()").isEqualTo(1);
        assertThat(mvc.get().uri("/api/v1/booking?size=1000").with(rider(rider))).hasStatus(400);
    }

    @Test
    void doubleTappingBookGivesOneRide() throws Exception {
        String body = "{\"quoteId\":" + quote(rider, CarType.SUV) + ",\"paymentMethod\":\"CASH\"}";
        try (var pool = Executors.newFixedThreadPool(4)) {
            List<Integer> statuses = pool.invokeAll(Collections.<Callable<Integer>>nCopies(4, () -> post(rider(rider), "", body).getResponse().getStatus()))
                    .stream().map(f -> f.resultNow()).toList();
            assertThat(statuses).containsOnlyOnce(201).filteredOn(s -> s == 409).hasSize(3);
        }
    }

    @Test
    void aPriceBelongsToOneRiderAndExpires() throws Exception {
        Integer quote = quote(rider, CarType.HATCHBACK);
        String body = "{\"quoteId\":" + quote + ",\"paymentMethod\":\"ONLINE\",\"farePaise\":1}";
        assertThat(post(rider(IDS.incrementAndGet()), "", body)).hasStatus(422);
        db.sql("update fare_quote set expires_at = utc_timestamp(6) - interval 1 minute where id = ?").param(quote).update();
        assertThat(post(rider(rider), "", body)).hasStatus(422);
        when(locationClient.route(any())).thenReturn(new Route(900_000, 40_000, false));
        assertThat(post(rider(rider), "/quotes", """
                {"startLocation":{"latitude":28.6,"longitude":77.2},"endLocation":{"latitude":28.7,"longitude":77.3}}""")).hasStatus(422);
    }

    @Test
    void shortTripsCostTheMinimumAndTheCitySetsThePrice() throws Exception {
        when(locationClient.route(any())).thenReturn(new Route(500, 60, true));
        assertThat(post(rider(rider), "/quotes", """
                {"startLocation":{"latitude":19.07,"longitude":72.87},"endLocation":{"latitude":19.075,"longitude":72.87}}""")).bodyJson()
                .isLenientlyEqualTo("[{\"carType\":\"HATCHBACK\",\"fare\":{\"city\":\"Mumbai\",\"totalPaise\":7500}},{\"carType\":\"SEDAN\"},{\"carType\":\"COMPACT_SUV\"},{\"carType\":\"SUV\"},{\"carType\":\"XL\"}]");
        assertThat(post(rider(rider), "/quotes", """
                {"startLocation":{"latitude":50.0,"longitude":10.0},"endLocation":{"latitude":50.01,"longitude":10.0}}""")).bodyJson()
                .extractingPath("$[0].fare.city").isEqualTo("Elsewhere");
    }

    @Test
    void cancellingEarlyIsFreeAndClosesTheOffers() throws Exception {
        List<Long> drivers = newDrivers(2);
        Long id = offeredTo(drivers);
        assertThat(cancel(id, rider(rider), CancelReason.CAR_PROBLEM)).hasStatus(422); // a driver's reason
        assertThat(cancel(id, rider(8), CancelReason.CHANGED_PLANS)).hasStatus(404);
        assertThat(cancel(id, rider(rider), CancelReason.CHANGED_PLANS)).hasStatusOk().bodyJson().extractingPath("$.cancellationFeePaise").isEqualTo(0);
        assertThat(sent.await(RideOffersChanged.class, e -> e.bookingId().equals(id) && !e.open()).driverIds()).isEqualTo(drivers);
        kafka.send(RideAnswered.of(true, id, drivers.getFirst()));
        assertThat(sent.await(RideOffersChanged.class, e -> e.bookingId().equals(id) && e.driverIds().size() == 1).open()).isFalse();
        assertThat(cancel(id, rider(rider), CancelReason.CHANGED_PLANS)).hasStatus(409);
        assertThat(book(rider, PaymentMethod.ONLINE)).hasStatus(201); // free to book again
    }

    @Test
    void cancellingLateCostsAFee() throws Exception {
        Long id = assignedTo(newDrivers(1).getFirst());
        Thread.sleep(1100); // the free time in tests is one second
        assertThat(mvc.get().uri("/api/v1/booking/{id}/cancellation-fee", id).with(rider(rider))).bodyJson().extractingPath("$.feePaise").isEqualTo(3000);
        assertThat(cancel(id, rider(rider), CancelReason.WAIT_TOO_LONG)).hasStatusOk().bodyJson().extractingPath("$.paymentStatus").isEqualTo("PENDING");
        PaymentRequested payment = sent.await(PaymentRequested.class, e -> e.bookingId().equals(id));
        assertThat(payment.amountPaise()).isEqualTo(3000);
        assertThat(payment.reason()).isEqualTo(PaymentReason.CANCELLATION_FEE);
    }

    @Test
    void aDriverCancelsForFreeUnlessTheRiderDoesNotCome() throws Exception {
        Long driver = newDrivers(1).getFirst();
        RequestPostProcessor asDriver = as(driver.toString(), "ROLE_DRIVER");
        Long first = assignedTo(driver);
        assertThat(cancel(first, asDriver, CancelReason.RIDER_NO_SHOW)).hasStatus(422); // not even there yet
        assertThat(cancel(first, asDriver, CancelReason.CAR_PROBLEM)).hasStatusOk().bodyJson().extractingPath("$.cancellationFeePaise").isEqualTo(0);
        Long second = assignedTo(driver);
        change(second, asDriver, BookingStatus.CAB_ARRIVED);
        assertThat(cancel(second, asDriver, CancelReason.RIDER_NO_SHOW)).hasStatus(422);
        Thread.sleep(1100);
        assertThat(cancel(second, asDriver, CancelReason.RIDER_NO_SHOW)).hasStatusOk().bodyJson().extractingPath("$.cancellationFeePaise").isEqualTo(5000);
    }

    @Test
    void rejectsAnUnknownRiderAndSaysSoWhenAnotherServiceIsDown() throws Exception {
        when(entityClient.rider(rider)).thenThrow(HttpClientErrorException.create(HttpStatus.NOT_FOUND, "", null, null, null));
        assertThat(book(rider, PaymentMethod.ONLINE)).hasStatus(422);
        reset(entityClient);
        when(entityClient.rider(rider)).thenThrow(new ServiceUnavailableException("entity", null));
        assertThat(book(rider, PaymentMethod.ONLINE)).hasStatus(503);
        when(locationClient.route(any())).thenThrow(new ServiceUnavailableException("location", null));
        assertThat(post(rider(rider), "/quotes", """
                {"startLocation":{"latitude":28.6,"longitude":77.2},"endLocation":{"latitude":28.7,"longitude":77.3}}""")).hasStatus(503);
    }

    private MvcTestResult read(Long id, String subject, String... authorities) {
        return mvc.get().uri("/api/v1/booking/{id}", id).with(as(subject, authorities)).exchange();
    }

    @Test
    void aRideIsOnlyVisibleToItsRiderItsDriverAndStaff() throws Exception {
        List<Long> drivers = newDrivers(2);
        Long id = offeredTo(drivers);
        String driver = drivers.getFirst().toString();
        assertThat(read(id, String.valueOf(rider), "ROLE_RIDER")).hasStatusOk();
        assertThat(read(id, "8", "ROLE_RIDER")).hasStatus(404);
        assertThat(read(id, String.valueOf(rider), "ROLE_DRIVER")).hasStatus(404);
        assertThat(read(id, driver, "ROLE_DRIVER")).hasStatus(404);
        kafka.send(RideAnswered.of(true, id, drivers.getFirst()));
        awaitStatus(id, BookingStatus.DRIVER_ASSIGNED);
        assertThat(read(id, driver, "ROLE_DRIVER")).hasStatusOk();
        assertThat(read(id, "900", "ride:view")).hasStatusOk();
        assertThat(read(id, "900", "payment:view")).hasStatus(404);
        assertThat(mvc.get().uri("/api/v1/booking/{id}", id)).hasStatus(401);
    }

    @Test
    void bothSidesSeeWhoIsComing() throws Exception {
        Long driver = newDrivers(1).getFirst();
        Long id = assignedTo(driver);
        when(entityClient.rider(rider)).thenReturn(new RiderProfile(rider, "Asha Rao", "+919800000000", 4.8, null, false));
        when(entityClient.driver(driver)).thenReturn(new DriverProfile(driver, "Ravi Kumar", "+919800000001", "L1", DriverApprovalStatus.APPROVED, null,
                new CarDetails("DL1", "Tata", "Nexon", CarType.SUV, "Blue"), null, false));
        MvcTestResult people = mvc.get().uri("/api/v1/booking/{id}/people", id).with(rider(rider)).exchange();
        assertThat(people).hasStatusOk().bodyJson().isLenientlyEqualTo("""
                {"rider":{"firstName":"Asha","rating":4.8},"driver":{"firstName":"Ravi","rating":null},"car":{"plateNumber":"DL1"}}""");
        assertThat(people).bodyText().doesNotContain("+91", "Kumar", "license");
        assertThat(mvc.get().uri("/api/v1/booking/{id}/people", id).with(rider(8))).hasStatus(404);
    }

    @Test
    void theAddressesStayWithTheRide() throws Exception {
        MvcTestResult quotes = post(rider(rider), "/quotes", """
                {"startLocation":{"latitude":28.6,"longitude":77.2},"endLocation":{"latitude":28.7,"longitude":77.3},"startAddress":"Home","endAddress":"Work"}""");
        Integer quote = JsonPath.read(quotes.getResponse().getContentAsString(), "$[0].quoteId");
        assertThat(post(rider(rider), "", "{\"quoteId\":" + quote + ",\"paymentMethod\":\"CASH\"}")).hasStatus(201).bodyJson()
                .isLenientlyEqualTo("{\"startAddress\":\"Home\",\"endAddress\":\"Work\"}");
    }

    @Test
    void onlyRidersBook() {
        assertThat(post(as("5", "ROLE_DRIVER"), "", "{\"quoteId\":1,\"paymentMethod\":\"CASH\"}")).hasStatus(403);
        assertThat(post(as("5", "ROLE_DRIVER"), "/quotes", """
                {"startLocation":{"latitude":28.6,"longitude":77.2},"endLocation":{"latitude":28.7,"longitude":77.3}}""")).hasStatus(403);
        assertThat(mvc.get().uri("/api/v1/booking").with(as("900", "payment:view"))).hasStatus(403);
        assertThat(mvc.get().uri("/api/v1/booking").with(as("900", "ride:view"))).hasStatusOk();
    }

    private static final RequestPostProcessor OPS = as("900", "ride:view", "ride:manage");
    private static final RequestPostProcessor FINANCE = as("901", "pricing:manage");

    private List<String> audited(String target) {
        return db.sql("select payload from outbox where topic = 'admin.action' and event_key = ? order by id").param(target).query(String.class).list();
    }

    @Test
    void staffGiveARideToAnotherDriver() throws Exception {
        List<Long> drivers = newDrivers(3);
        Long id = offeredTo(drivers);
        Long first = drivers.getFirst();
        kafka.send(RideAnswered.of(true, id, first));
        awaitStatus(id, BookingStatus.DRIVER_ASSIGNED);
        String path = "/" + id + "/reassign";
        assertThat(post(as("902", "ride:view"), path, "{\"note\":\"x\"}")).hasStatus(403);
        assertThat(post(OPS, path, "{}")).hasStatus(400);
        assertThat(post(OPS, path, "{\"note\":\"Flat tyre\"}")).hasStatusOk().bodyJson().isLenientlyEqualTo("{\"bookingStatus\":\"REQUESTED\",\"driverId\":null}");
        assertThat(post(OPS, path, "{\"note\":\"Flat tyre\"}")).hasStatus(409);

        RideStatusChanged told = sent.await(RideStatusChanged.class, e -> e.bookingId().equals(id) && first.equals(e.previousDriverId()));
        assertThat(told.status()).isEqualTo(BookingStatus.REQUESTED);
        RideRequested search = sent.await(RideRequested.class, e -> e.bookingId().equals(id) && e.attempt() == 2);
        assertThat(search.radiusKm()).isEqualTo(5); // starts close to the rider again
        assertThat(search.excludedDriverIds()).containsExactly(first);
        kafka.send(RideAnswered.of(true, id, drivers.get(1))); // from the first search, long closed
        Long second = drivers.get(2);
        kafka.send(RideCandidates.of(id, 2, List.of(second)));
        sent.await(RideOffersChanged.class, e -> e.bookingId().equals(id) && e.open() && e.driverIds().equals(List.of(second)));
        kafka.send(RideAnswered.of(true, id, second));
        sent.await(RideStatusChanged.class, e -> e.bookingId().equals(id) && second.equals(e.driverId()));
        assertThat(db.sql("select driver_id from active_driver where booking_id = ?").param(id).query(Long.class).list()).containsExactly(second);

        assertThat(mvc.get().uri("/api/v1/booking/{id}/timeline", id).with(OPS)).hasStatusOk().bodyJson().isLenientlyEqualTo("""
                {"history":[{"status":"REQUESTED","changedBy":"RIDER"},{"status":"DRIVER_ASSIGNED","driverId":%d},
                 {"status":"REQUESTED","changedBy":"STAFF","note":"Flat tyre"},{"status":"DRIVER_ASSIGNED","driverId":%d}]}""".formatted(first, second));
        assertThat(mvc.get().uri("/api/v1/booking/{id}/timeline", id).with(rider(rider))).hasStatus(403);
        assertThat(audited("ride:" + id)).singleElement().asString().contains("ride.reassign", "\"before\":" + first, "Flat tyre");
    }

    @Test
    void aReassignedRideStillGivesUpInTheEnd() throws Exception {
        Long id = assignedTo(newDrivers(1).getFirst());
        post(OPS, "/" + id + "/reassign", "{\"note\":\"x\"}");
        awaitStatus(id, BookingStatus.NO_DRIVER_FOUND);
        assertThat(sent.all(RideRequested.class, e -> e.bookingId().equals(id)).map(RideRequested::radiusKm)).containsExactly(5.0, 5.0, 10.0, 15.0);
    }

    @Test
    void staffCancelARideThatHasStarted() throws Exception {
        Long driver = newDrivers(1).getFirst();
        Long id = assignedTo(driver);
        change(id, as(driver.toString(), "ROLE_DRIVER"), BookingStatus.CAB_ARRIVED);
        start(id, driver, startCode(id));
        String path = "/" + id + "/force-cancel";
        assertThat(cancel(id, rider(rider), CancelReason.CHANGED_PLANS)).hasStatus(409);
        assertThat(post(OPS, path, "{\"reason\":\"CHANGED_PLANS\",\"note\":\"x\"}")).hasStatus(422);
        assertThat(post(OPS, path, "{\"reason\":\"SAFETY\",\"note\":\"Accident\"}")).hasStatusOk().bodyJson().isLenientlyEqualTo("{\"bookingStatus\":\"CANCELLED\",\"cancellationFeePaise\":0,\"paymentStatus\":null}");
        assertThat(post(OPS, path, "{\"reason\":\"SAFETY\",\"note\":\"Accident\"}")).hasStatus(409);
        assertThat(cancel(id, rider(rider), CancelReason.SAFETY)).hasStatus(422); // not for riders
        assertThat(audited("ride:" + id)).singleElement().asString().contains("\"before\":\"IN_RIDE\"", "Accident");
        assertThat(book(rider, PaymentMethod.ONLINE)).hasStatus(201); // both are free again
        assertThat(db.sql("select count(*) from active_driver where driver_id = ?").param(driver).query(Long.class).single()).isZero();
    }

    @Test
    void staffFindRides() throws Exception {
        Long id = bookingId();
        String path = "/api/v1/booking/search?riderId=" + rider;
        assertThat(mvc.get().uri(path + "&city=Delhi&from=2020-01-01T00:00:00Z").with(OPS)).hasStatusOk().bodyJson()
                .isLenientlyEqualTo("{\"items\":[{\"bookingId\":" + id + ",\"city\":\"Delhi\",\"farePaise\":36600}],\"more\":false}");
        assertThat(mvc.get().uri("/api/v1/booking/search").param("q", "#" + id).with(OPS)).bodyJson().extractingPath("$.items.length()").isEqualTo(1);
        assertThat(mvc.get().uri("/api/v1/booking/open").with(OPS)).hasStatusOk().bodyJson().extractingPath("$[?(@.bookingId==" + id + ")].status").asArray().containsExactly("REQUESTED");
        for (String none : List.of("&city=Mumbai", "&status=COMPLETED", "&to=2020-01-01T00:00:00Z")) {
            assertThat(mvc.get().uri(path + none).with(OPS)).as(none).bodyJson().extractingPath("$.items.length()").isEqualTo(0);
        }
        assertThat(mvc.get().uri(path + "&status=NOPE").with(OPS)).hasStatus(400);
        assertThat(mvc.get().uri(path).with(rider(rider))).hasStatus(403);
        assertThat(mvc.get().uri("/api/v1/booking/export").with(OPS)).hasStatus(403);
        assertThat(mvc.get().uri("/api/v1/booking/export?riderId=" + rider).with(as("900", "ride:view", "SECOND_FACTOR"))).hasStatusOk().bodyText().contains("Delhi");
    }

    @Test
    void newPricesCountForNewQuotesOnly() throws Exception {
        Integer old = quote(rider, CarType.XL);
        String path = "/api/v1/booking/pricing/Delhi/XL";
        String prices = "\"prices\":{\"basePaise\":10000,\"perKmPaise\":3000,\"perMinutePaise\":300,\"minimumPaise\":20000}";
        assertThat(post(FINANCE, "/pricing/Delhi/XL/preview", "{" + prices + ",\"meters\":10000,\"seconds\":600}")).hasStatusOk().bodyJson()
                .isLenientlyEqualTo("{\"now\":{\"totalPaise\":33000},\"then\":{\"totalPaise\":43000}}");
        String body = "{\"version\":1," + prices + ",\"note\":\"Diesel is up\"}";
        assertThat(mvc.put().uri(path).with(OPS).contentType(MediaType.APPLICATION_JSON).content(body)).hasStatus(403);
        assertThat(mvc.put().uri(path).with(FINANCE).contentType(MediaType.APPLICATION_JSON).content(body.replace("20000", "-1"))).hasStatus(400);
        assertThat(mvc.put().uri(path).with(FINANCE).contentType(MediaType.APPLICATION_JSON).content(body)).hasStatusOk().bodyJson().extractingPath("$.version").isEqualTo(2);
        assertThat(mvc.put().uri(path).with(FINANCE).contentType(MediaType.APPLICATION_JSON).content(body)).hasStatus(409);
        assertThat(mvc.get().uri(path + "/history").with(FINANCE)).bodyJson().isLenientlyEqualTo("[{\"version\":2,\"changedBy\":901,\"note\":\"Diesel is up\"},{\"version\":1,\"changedBy\":null}]");
        assertThat(audited("pricing:Delhi/XL")).hasSize(1);
        // 100 + 13 x 30 + 30 x 3 = 580 rupees
        assertThat(db.sql("select total_paise from fare_quote where id = ?").param(quote(rider, CarType.XL)).query(Long.class).single()).isEqualTo(58_000);
        assertThat(post(rider(rider), "", "{\"quoteId\":" + old + ",\"paymentMethod\":\"CASH\"}")).hasStatus(201).bodyJson().extractingPath("$.farePaise").isEqualTo(44_000);
    }

    @Test
    void switchesAndSuspensionsStopNewRides() throws Exception {
        Integer quote = quote(rider, CarType.SUV);
        String cash = "{\"quoteId\":" + quote + ",\"paymentMethod\":\"CASH\"}";
        doReturn(false).when(flags).isOn(Flag.BOOKINGS);
        assertThat(post(rider(rider), "", cash)).hasStatus(503);
        doReturn(true).when(flags).isOn(Flag.BOOKINGS);
        doReturn(false).when(flags).isOn(Flag.CASH);
        assertThat(post(rider(rider), "", cash)).hasStatus(422);
        when(entityClient.rider(rider)).thenReturn(new RiderProfile(rider, "Asha Rao", "+919800000000", null, null, true));
        assertThat(post(rider(rider), "", cash.replace("CASH", "ONLINE"))).hasStatus(403);
    }

    @Test
    void supportOnlyGetsWhatItNeedsAboutTheRidesOfOnePerson() throws Exception {
        Long id = bookingId();
        RequestPostProcessor service = as("service:support", "ROLE_SERVICE");
        String path = "/internal/support/RIDER/" + rider + "/rides";
        MvcTestResult list = mvc.get().uri(path).with(service).exchange();
        assertThat(list).hasStatusOk().bodyJson().isLenientlyEqualTo("[{\"bookingId\":" + id + ",\"status\":\"REQUESTED\",\"city\":\"Delhi\",\"farePaise\":36600,\"fare\":{\"basePaise\":6600}}]");
        assertThat(list).bodyText().doesNotContain("ddress", "riderId", "driverId", "latitude", "startCode");
        assertThat(mvc.get().uri(path + "/" + id).with(service)).hasStatusOk();
        assertThat(mvc.get().uri("/internal/support/RIDER/" + (rider + 100_000) + "/rides/" + id).with(service)).hasStatus(404);
        assertThat(mvc.get().uri("/internal/support/DRIVER/" + rider + "/rides/" + id).with(service)).hasStatus(404);
        assertThat(mvc.get().uri(path).with(rider(rider))).hasStatus(403);
        assertThat(mvc.get().uri(path).with(OPS)).hasStatus(403);
    }
}
