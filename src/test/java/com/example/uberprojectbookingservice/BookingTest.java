package com.example.uberprojectbookingservice;

import com.example.contracts.BookingStatus;
import com.example.contracts.Candidate;
import com.example.contracts.CarType;
import com.example.contracts.CurrencyCode;
import com.example.contracts.DriverTripChanged;
import com.example.contracts.PaymentMethod;
import com.example.contracts.PaymentRequested;
import com.example.contracts.PaymentStatus;
import com.example.contracts.PaymentStatusChanged;
import com.example.contracts.RideAnswered;
import com.example.contracts.RideCandidates;
import com.example.contracts.RideMessageSent;
import com.example.contracts.RideOffersChanged;
import com.example.contracts.RideRequested;
import com.example.contracts.RideStatusChanged;
import com.example.contracts.RideUpdated;
import com.example.contracts.RiderProfile;
import com.example.contracts.Route;
import com.example.contracts.Topics;
import com.example.kafkasupport.EventSender;
import com.example.websupport.Flags;
import com.jayway.jsonpath.JsonPath;
import org.apache.kafka.clients.consumer.ConsumerRecord;
import org.awaitility.Awaitility;
import org.junit.jupiter.api.BeforeEach;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.test.context.TestConfiguration;
import org.springframework.boot.webmvc.test.autoconfigure.AutoConfigureMockMvc;
import org.springframework.context.annotation.Import;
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

import java.time.Duration;
import java.util.List;
import java.util.Optional;
import java.util.concurrent.CopyOnWriteArrayList;
import java.util.concurrent.atomic.AtomicLong;
import java.util.function.Predicate;
import java.util.stream.Stream;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.when;
import static org.springframework.security.test.web.servlet.request.SecurityMockMvcRequestPostProcessors.jwt;

/** Uses a real MySQL and Kafka. The test plays the location and socket services. Drivers have two seconds to accept. */
@SpringBootTest
@AutoConfigureMockMvc
@Import({TestDatabase.class, BookingTest.Sent.class})
abstract class BookingTest {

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

        @KafkaListener(topics = Topics.RIDE_UPDATED, groupId = "test")
        void onRideUpdated(RideUpdated event) {
            events.add(event);
        }

        @KafkaListener(topics = Topics.DRIVER_TRIP, groupId = "test")
        void onDriverTrip(DriverTripChanged event) {
            events.add(event);
        }

        @KafkaListener(topics = Topics.RIDE_CHAT, groupId = "test")
        void onRideMessage(RideMessageSent event) {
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

    static final AtomicLong IDS = new AtomicLong(1000);

    @Autowired
    MockMvcTester mvc;
    @Autowired
    Sent sent;
    @Autowired
    EventSender kafka;
    @Autowired
    KafkaTemplate<String, String> template;
    @Autowired
    KafkaListenerEndpointRegistry listeners;
    @Autowired
    JdbcClient db;
    @MockitoBean
    EntityClient entityClient;
    @MockitoBean
    LocationClient locationClient;
    @MockitoSpyBean
    Flags flags;

    static RequestPostProcessor as(String subject, String... authorities) {
        return jwt().jwt(token -> token.subject(subject)).authorities(AuthorityUtils.createAuthorityList(authorities));
    }

    /** Otherwise the two seconds could be over before the first event is read. */
    @BeforeEach
    void waitForTheListeners() {
        Awaitility.await().atMost(Duration.ofSeconds(20)).until(() -> listeners.getListenerContainers().stream()
                .allMatch(listener -> listener.getAssignedPartitions() != null && !listener.getAssignedPartitions().isEmpty()));
    }

    static List<Long> newDrivers(int count) {
        return Stream.generate(IDS::incrementAndGet).limit(count).toList();
    }

    @BeforeEach
    void thirteenKilometresInHalfAnHour() {
        when(locationClient.route(any())).thenReturn(new Route(13_000, 1_800, false));
        when(entityClient.rider(any())).thenAnswer(call -> new RiderProfile(call.getArgument(0), "Asha Rao", "+919800000000", null, null, false));
    }

    static RequestPostProcessor rider(long id) {
        return as(String.valueOf(id), "ROLE_RIDER");
    }

    MvcTestResult post(RequestPostProcessor who, String path, String body) {
        return mvc.post().uri("/api/v1/booking" + path).with(who).contentType(MediaType.APPLICATION_JSON).content(body).exchange();
    }

    /** For a trip in Delhi. */
    Integer quote(long rider, CarType carType) throws Exception {
        MvcTestResult result = post(rider(rider), "/quotes", """
                {"startLocation":{"latitude":28.6,"longitude":77.2},"endLocation":{"latitude":28.7,"longitude":77.3}}""");
        assertThat(result).hasStatusOk();
        return JsonPath.<List<Integer>>read(result.getResponse().getContentAsString(), "$[?(@.carType=='" + carType + "')].quoteId").getFirst();
    }

    MvcTestResult book(long rider, PaymentMethod method) throws Exception {
        return post(rider(rider), "", "{\"quoteId\":" + quote(rider, CarType.SUV) + ",\"paymentMethod\":\"" + method + "\"}");
    }

    /** Every test has its own rider, because a rider can only have one ride. */
    final long rider = IDS.incrementAndGet();

    Long bookingId() throws Exception {
        return bookingId(rider);
    }

    Long bookingId(long rider) throws Exception {
        MvcTestResult result = book(rider, PaymentMethod.ONLINE);
        assertThat(result).hasStatus(201).bodyJson().extractingPath("$.bookingStatus").isEqualTo("REQUESTED");
        return JsonPath.<Number>read(result.getResponse().getContentAsString(), "$.bookingId").longValue();
    }

    /** All of them equally far away. */
    static RideCandidates candidates(Long id, int attempt, List<Long> drivers) {
        return RideCandidates.of(id, attempt, drivers.stream().map(driver -> new Candidate(driver, 60, null)).toList());
    }

    Long offeredTo(List<Long> drivers) throws Exception {
        return offeredTo(rider, drivers);
    }

    Long offeredTo(long rider, List<Long> drivers) throws Exception {
        Long id = bookingId(rider);
        kafka.send(candidates(id, 1, drivers));
        assertThat(sent.await(RideOffersChanged.class, e -> e.bookingId().equals(id)).driverIds()).isEqualTo(drivers);
        return id;
    }

    RideStatusChanged awaitStatus(Long id, BookingStatus status) {
        return sent.await(RideStatusChanged.class, e -> e.bookingId().equals(id) && e.status() == status);
    }

    Long assignedTo(Long driver) throws Exception {
        Long id = offeredTo(List.of(driver));
        kafka.send(RideAnswered.of(true, id, driver));
        awaitStatus(id, BookingStatus.DRIVER_ASSIGNED);
        return id;
    }

    MvcTestResult change(Long id, RequestPostProcessor who, BookingStatus status) {
        return mvc.put().uri("/api/v1/booking/{id}/status", id).with(who).contentType(MediaType.APPLICATION_JSON)
                .content("{\"status\":\"" + status + "\"}").exchange();
    }

    MvcTestResult start(Long id, Long driver, String code) {
        return mvc.put().uri("/api/v1/booking/{id}/status", id).with(as(driver.toString(), "ROLE_DRIVER")).contentType(MediaType.APPLICATION_JSON)
                .content("{\"status\":\"IN_RIDE\",\"startCode\":\"" + code + "\"}").exchange();
    }

    String startCode(Long id) throws Exception {
        return JsonPath.read(read(id, String.valueOf(rider), "ROLE_RIDER").getResponse().getContentAsString(), "$.startCode");
    }

    MvcTestResult cancel(Long id, RequestPostProcessor who, CancelReason reason) {
        return post(who, "/" + id + "/cancel", "{\"reason\":\"" + reason + "\"}");
    }

    void paid(Long id, Long driver, PaymentStatus status) {
        kafka.send(PaymentStatusChanged.of(id, rider, driver, status, 100, 0, CurrencyCode.INR));
        Awaitility.await().until(() -> db.sql("select payment_status from booking where id = ?").param(id).query(String.class).single().equals(status.name()));
    }

    MvcTestResult read(Long id, String subject, String... authorities) {
        return mvc.get().uri("/api/v1/booking/{id}", id).with(as(subject, authorities)).exchange();
    }

    static final RequestPostProcessor OPS = as("900", "ride:view", "ride:manage");

    static final RequestPostProcessor FINANCE = as("901", "pricing:manage");

    List<String> audited(String target) {
        return db.sql("select payload from outbox where topic = 'admin.action' and event_key = ? order by id").param(target).query(String.class).list();
    }
}
