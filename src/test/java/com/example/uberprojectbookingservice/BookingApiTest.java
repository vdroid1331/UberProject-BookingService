package com.example.uberprojectbookingservice;

import com.example.contracts.BookingStatus;
import com.example.contracts.CarType;
import com.example.contracts.GeoPoint;
import com.example.contracts.RideAnswered;
import com.example.contracts.RideCandidates;
import com.example.contracts.RideOffersChanged;
import com.example.contracts.RideRequested;
import com.example.contracts.RideStatusChanged;
import com.example.contracts.Topics;
import com.example.kafkasupport.EventSender;
import com.example.websupport.ServiceUnavailableException;
import com.jayway.jsonpath.JsonPath;
import org.awaitility.Awaitility;
import org.apache.kafka.clients.consumer.ConsumerRecord;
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
import org.springframework.test.web.servlet.assertj.MockMvcTester;
import org.springframework.test.web.servlet.assertj.MvcTestResult;
import org.springframework.test.web.servlet.request.RequestPostProcessor;
import org.springframework.web.client.HttpClientErrorException;

import java.time.Duration;
import java.util.List;
import java.util.Optional;
import java.util.concurrent.CopyOnWriteArrayList;
import java.util.concurrent.Executors;
import java.util.concurrent.atomic.AtomicLong;
import java.util.function.Predicate;
import java.util.stream.Stream;

import static org.assertj.core.api.Assertions.assertThat;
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

    private static final AtomicLong DRIVERS = new AtomicLong(1000);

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
        return Stream.generate(DRIVERS::incrementAndGet).limit(count).toList();
    }

    private MvcTestResult book() {
        return mvc.post().uri("/api/v1/booking").with(as("7", "ROLE_RIDER")).contentType(MediaType.APPLICATION_JSON).content("""
                {"startLocation":{"latitude":28.6,"longitude":77.2},"carType":"SUV",
                 "endLocation":{"latitude":28.7,"longitude":77.3}}""").exchange();
    }

    private Long bookingId() throws Exception {
        MvcTestResult result = book();
        assertThat(result).hasStatus(201).bodyJson().extractingPath("$.bookingStatus").isEqualTo("REQUESTED");
        return JsonPath.<Number>read(result.getResponse().getContentAsString(), "$.bookingId").longValue();
    }

    private Long offeredTo(List<Long> drivers) throws Exception {
        Long id = bookingId();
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
        assertThat(awaitStatus(id, BookingStatus.REQUESTED).riderId()).isEqualTo(7L);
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
        Long second = offeredTo(List.of(driver));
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

    @Test
    void aRideGoesStepByStepAndThenFreesTheDriver() throws Exception {
        Long driver = newDrivers(1).getFirst();
        Long id = assignedTo(driver);
        RequestPostProcessor asDriver = as(driver.toString(), "ROLE_DRIVER");
        assertThat(mvc.get().uri("/api/v1/booking/current").with(asDriver)).hasStatusOk().bodyJson().extractingPath("$.bookingId").isEqualTo(id.intValue());
        assertThat(change(id, asDriver, BookingStatus.COMPLETED)).hasStatus(409);
        assertThat(change(id, as("7", "ROLE_RIDER"), BookingStatus.CAB_ARRIVED)).hasStatus(409);
        assertThat(change(id, as("8", "ROLE_RIDER"), BookingStatus.CANCELLED)).hasStatus(404);
        assertThat(change(id, asDriver, BookingStatus.CAB_ARRIVED)).hasStatusOk();
        assertThat(change(id, asDriver, BookingStatus.IN_RIDE)).hasStatusOk();
        assertThat(change(id, as("7", "ROLE_RIDER"), BookingStatus.CANCELLED)).hasStatus(409);
        assertThat(change(id, asDriver, BookingStatus.COMPLETED)).hasStatusOk().bodyJson().extractingPath("$.revision").isEqualTo(5);
        assertThat(mvc.get().uri("/api/v1/booking/current").with(asDriver)).hasStatus(204);
        awaitStatus(id, BookingStatus.COMPLETED);
        assertThat(sent.all(RideStatusChanged.class, e -> e.bookingId().equals(id)).map(RideStatusChanged::revision)).containsExactly(1, 2, 3, 4, 5);
        assignedTo(driver); // free for the next ride
    }

    @Test
    void cancellingClosesTheOffers() throws Exception {
        List<Long> drivers = newDrivers(2);
        Long id = offeredTo(drivers);
        assertThat(change(id, as("7", "ROLE_RIDER"), BookingStatus.CANCELLED)).hasStatusOk();
        assertThat(sent.await(RideOffersChanged.class, e -> e.bookingId().equals(id) && !e.open()).driverIds()).isEqualTo(drivers);
        kafka.send(RideAnswered.of(true, id, drivers.getFirst()));
        assertThat(sent.await(RideOffersChanged.class, e -> e.bookingId().equals(id) && e.driverIds().size() == 1).open()).isFalse();
        assertThat(change(id, as("7", "ROLE_RIDER"), BookingStatus.CANCELLED)).hasStatus(409);
    }

    @Test
    void rejectsAnUnknownRiderAndSaysSoWhenTheEntityServiceIsDown() {
        when(entityClient.rider(7L)).thenThrow(HttpClientErrorException.create(HttpStatus.NOT_FOUND, "", null, null, null));
        assertThat(book()).hasStatus(422);
        reset(entityClient);
        when(entityClient.rider(7L)).thenThrow(new ServiceUnavailableException("entity", null));
        assertThat(book()).hasStatus(503);
    }

    private MvcTestResult read(Long id, String subject, String... authorities) {
        return mvc.get().uri("/api/v1/booking/{id}", id).with(as(subject, authorities)).exchange();
    }

    @Test
    void aRideIsOnlyVisibleToItsRiderItsDriverAndStaff() throws Exception {
        List<Long> drivers = newDrivers(2);
        Long id = offeredTo(drivers);
        String driver = drivers.getFirst().toString();
        assertThat(read(id, "7", "ROLE_RIDER")).hasStatusOk();
        assertThat(read(id, "8", "ROLE_RIDER")).hasStatus(404);
        assertThat(read(id, "7", "ROLE_DRIVER")).hasStatus(404);
        assertThat(read(id, driver, "ROLE_DRIVER")).hasStatus(404);
        kafka.send(RideAnswered.of(true, id, drivers.getFirst()));
        awaitStatus(id, BookingStatus.DRIVER_ASSIGNED);
        assertThat(read(id, driver, "ROLE_DRIVER")).hasStatusOk();
        assertThat(read(id, "900", "ride:view")).hasStatusOk();
        assertThat(read(id, "900", "payment:view")).hasStatus(404);
        assertThat(mvc.get().uri("/api/v1/booking/{id}", id)).hasStatus(401);
    }

    @Test
    void onlyRidersBook() {
        assertThat(mvc.post().uri("/api/v1/booking").with(as("5", "ROLE_DRIVER")).contentType(MediaType.APPLICATION_JSON).content("""
                {"startLocation":{"latitude":28.6,"longitude":77.2},"endLocation":{"latitude":28.7,"longitude":77.3}}""")).hasStatus(403);
    }
}
