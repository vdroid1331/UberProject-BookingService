package com.example.uberprojectbookingservice;

import com.example.contracts.DriverApprovalStatus;
import com.example.contracts.DriverLocation;
import com.example.contracts.DriverProfile;
import com.example.contracts.RideOffer;
import com.example.websupport.ServiceUnavailableException;
import com.jayway.jsonpath.JsonPath;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.webmvc.test.autoconfigure.AutoConfigureMockMvc;
import org.springframework.context.annotation.Import;
import org.springframework.http.HttpStatus;
import org.springframework.http.MediaType;
import org.springframework.security.core.authority.AuthorityUtils;
import org.springframework.test.context.bean.override.mockito.MockitoBean;
import org.springframework.test.web.servlet.assertj.MockMvcTester;
import org.springframework.test.web.servlet.assertj.MvcTestResult;
import org.springframework.test.web.servlet.request.RequestPostProcessor;
import org.springframework.web.client.HttpClientErrorException;

import java.util.List;
import java.util.concurrent.Callable;
import java.util.concurrent.Executors;
import java.util.stream.LongStream;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.after;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.timeout;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;
import static org.springframework.security.test.web.servlet.request.SecurityMockMvcRequestPostProcessors.jwt;

@SpringBootTest
@AutoConfigureMockMvc
@Import(TestDatabase.class)
class BookingApiTest {

    @Autowired
    private MockMvcTester mvc;
    @MockitoBean
    private EntityClient entityClient;
    @MockitoBean
    private LocationClient locationClient;
    @MockitoBean
    private SocketClient socketClient;

    private static final RequestPostProcessor SERVICE = as("service:test", "ROLE_SERVICE");

    @BeforeEach
    void everyDriverIsNearbyAndApproved() {
        when(locationClient.nearbyDrivers(any())).thenReturn(LongStream.rangeClosed(1, 8).mapToObj(id -> new DriverLocation(id, 28.6, 77.2)).toList());
        when(entityClient.driver(any())).thenAnswer(call -> driver(call.getArgument(0), DriverApprovalStatus.APPROVED));
    }

    private static DriverProfile driver(Long id, DriverApprovalStatus status) {
        return new DriverProfile(id, "Asha", "98", "L" + id, status, null, null);
    }

    private static RequestPostProcessor as(String subject, String... authorities) {
        return jwt().jwt(token -> token.subject(subject)).authorities(AuthorityUtils.createAuthorityList(authorities));
    }

    private MvcTestResult book() {
        return mvc.post().uri("/api/v1/booking").with(as("7", "ROLE_RIDER")).contentType(MediaType.APPLICATION_JSON).content("""
                {"startLocation":{"latitude":28.6,"longitude":77.2},
                 "endLocation":{"latitude":28.7,"longitude":77.3}}""").exchange();
    }

    private Long bookingId() throws Exception {
        MvcTestResult result = book();
        assertThat(result).hasStatus(201);
        return JsonPath.<Number>read(result.getResponse().getContentAsString(), "$.bookingId").longValue();
    }

    private Long offeredBookingId() throws Exception {
        Long id = bookingId();
        verify(socketClient, timeout(3000)).offerRide(new RideOffer(id, 7L, LongStream.rangeClosed(1, 8).boxed().toList()));
        return id;
    }

    private MvcTestResult accept(Long bookingId, long driverId) {
        return mvc.put().uri("/api/v1/booking/{id}/driver", bookingId).with(SERVICE).contentType(MediaType.APPLICATION_JSON)
                .content("{\"driverId\":" + driverId + "}").exchange();
    }

    @Test
    void offersTheRideToNearbyDrivers() throws Exception {
        when(locationClient.nearbyDrivers(any())).thenReturn(List.of(new DriverLocation(3L, 28.6, 77.2)));
        Long id = bookingId();
        verify(socketClient, timeout(3000)).offerRide(new RideOffer(id, 7L, List.of(3L)));
    }

    @Test
    void sendsNoOfferWhenNobodyIsNearby() throws Exception {
        when(locationClient.nearbyDrivers(any())).thenReturn(List.of());
        bookingId();
        verify(socketClient, after(500).never()).offerRide(any());
    }

    @Test
    void onlyOneOfManyDriversGetsTheRide() throws Exception {
        Long id = offeredBookingId();
        List<Callable<Integer>> attempts = LongStream.rangeClosed(1, 8)
                .<Callable<Integer>>mapToObj(driver -> () -> accept(id, driver).getResponse().getStatus()).toList();
        try (var pool = Executors.newFixedThreadPool(8)) {
            List<Integer> statuses = pool.invokeAll(attempts).stream().map(f -> f.resultNow()).toList();
            assertThat(statuses).filteredOn(s -> s == 200).hasSize(1);
            assertThat(statuses).filteredOn(s -> s == 409).hasSize(7);
        }
    }

    @Test
    void acceptingTwiceIsHarmless() throws Exception {
        Long id = offeredBookingId();
        assertThat(accept(id, 5)).hasStatusOk();
        assertThat(accept(id, 5)).hasStatusOk().bodyJson().extractingPath("$.bookingStatus").isEqualTo("SCHEDULED");
    }

    @Test
    void rejectsAnUnknownRider() {
        when(entityClient.rider(7L)).thenThrow(HttpClientErrorException.create(HttpStatus.NOT_FOUND, "", null, null, null));
        assertThat(book()).hasStatus(422);
        verify(locationClient, never()).nearbyDrivers(any());
    }

    @Test
    void saysSoWhenTheEntityServiceIsDown() {
        when(entityClient.rider(7L)).thenThrow(new ServiceUnavailableException("entity", null));
        assertThat(book()).hasStatus(503);
    }

    private MvcTestResult read(Long id, String subject, String... authorities) {
        return mvc.get().uri("/api/v1/booking/{id}", id).with(as(subject, authorities)).exchange();
    }

    @Test
    void aRideIsOnlyVisibleToItsRiderItsDriverAndStaff() throws Exception {
        Long id = offeredBookingId();
        assertThat(read(id, "7", "ROLE_RIDER")).hasStatusOk();
        assertThat(read(id, "8", "ROLE_RIDER")).hasStatus(404);
        assertThat(read(id, "7", "ROLE_DRIVER")).hasStatus(404);
        assertThat(read(id, "5", "ROLE_DRIVER")).hasStatus(404);
        assertThat(accept(id, 5)).hasStatusOk();
        assertThat(read(id, "5", "ROLE_DRIVER")).hasStatusOk();
        assertThat(read(id, "900", "ride:view")).hasStatusOk();
        assertThat(read(id, "900", "payment:view")).hasStatus(404);
        assertThat(mvc.get().uri("/api/v1/booking/{id}", id)).hasStatus(401);
    }

    @Test
    void onlyApprovedDriversWhoGotTheOfferCanAccept() throws Exception {
        Long id = offeredBookingId();
        assertThat(accept(id, 99)).hasStatus(403);
        when(entityClient.driver(4L)).thenReturn(driver(4L, DriverApprovalStatus.PENDING));
        assertThat(accept(id, 4)).hasStatus(403);
        assertThat(mvc.put().uri("/api/v1/booking/{id}/driver", id).with(as("5", "ROLE_DRIVER")).contentType(MediaType.APPLICATION_JSON)
                .content("{\"driverId\":5}")).hasStatus(403);
    }

    @Test
    void onlyRidersBook() {
        assertThat(mvc.post().uri("/api/v1/booking").with(as("5", "ROLE_DRIVER")).contentType(MediaType.APPLICATION_JSON).content("""
                {"startLocation":{"latitude":28.6,"longitude":77.2},"endLocation":{"latitude":28.7,"longitude":77.3}}""")).hasStatus(403);
    }
}
