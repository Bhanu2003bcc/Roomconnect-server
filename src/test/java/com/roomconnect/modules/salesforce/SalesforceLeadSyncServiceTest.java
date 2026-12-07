package com.roomconnect.modules.salesforce;

import com.roomconnect.models.Listing;
import com.roomconnect.models.Role;
import com.roomconnect.models.SiteVisit;
import com.roomconnect.models.User;
import com.roomconnect.models.VisitorProfile;
import com.roomconnect.repositories.ListingRepository;
import com.roomconnect.repositories.SiteVisitRepository;
import com.roomconnect.repositories.UserRepository;
import com.roomconnect.repositories.VisitorProfileRepository;
import com.roomconnect.services.SalesforceAuthService;
import com.roomconnect.services.SalesforceLeadSyncService;
import com.roomconnect.shared.config.SalesforceProperties;
import com.roomconnect.shared.exception.SalesforcePermanentException;
import com.roomconnect.shared.exception.SalesforceTransientException;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.mockito.Mock;
import org.mockito.junit.jupiter.MockitoExtension;
import org.springframework.http.HttpMethod;
import org.springframework.http.HttpStatus;
import org.springframework.http.MediaType;
import org.springframework.test.web.client.MockRestServiceServer;
import org.springframework.web.client.ResourceAccessException;
import org.springframework.web.client.RestClient;

import java.time.Instant;
import java.time.OffsetDateTime;
import java.time.ZoneOffset;
import java.util.Optional;
import java.util.UUID;

import static org.hamcrest.Matchers.containsString;
import static org.hamcrest.Matchers.not;
import static org.junit.jupiter.api.Assertions.assertDoesNotThrow;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.verifyNoInteractions;
import static org.mockito.Mockito.when;
import static org.springframework.test.web.client.ExpectedCount.once;
import static org.springframework.test.web.client.match.MockRestRequestMatchers.content;
import static org.springframework.test.web.client.match.MockRestRequestMatchers.header;
import static org.springframework.test.web.client.match.MockRestRequestMatchers.jsonPath;
import static org.springframework.test.web.client.match.MockRestRequestMatchers.method;
import static org.springframework.test.web.client.match.MockRestRequestMatchers.requestTo;
import static org.springframework.test.web.client.response.MockRestResponseCreators.withStatus;

@ExtendWith(MockitoExtension.class)
class SalesforceLeadSyncServiceTest {

    @Mock
    private SalesforceAuthService authService;

    @Mock
    private SiteVisitRepository siteVisitRepository;

    @Mock
    private UserRepository userRepository;

    @Mock
    private VisitorProfileRepository visitorProfileRepository;

    @Mock
    private ListingRepository listingRepository;

    private MockRestServiceServer server;
    private SalesforceProperties properties;
    private SalesforceLeadSyncService syncService;

    private UUID tourId;
    private UUID visitorId;
    private UUID listingId;
    private SiteVisit visit;
    private User visitor;
    private VisitorProfile profile;
    private Listing listing;

    @BeforeEach
    void setUp() {
        RestClient.Builder builder = RestClient.builder();
        server = MockRestServiceServer.bindTo(builder).build();

        properties = new SalesforceProperties();
        properties.setEnabled(true);
        properties.setApiVersion("v62.0");
        properties.setExternalIdField("RoomConnect_User_ID__c");
        properties.setLeadSource("Web");
        properties.setLeadStatus("New");

        syncService = new SalesforceLeadSyncService(
                properties,
                authService,
                builder.build(),
                siteVisitRepository,
                userRepository,
                visitorProfileRepository,
                listingRepository
        );

        tourId = UUID.fromString("11111111-1111-1111-1111-111111111111");
        visitorId = UUID.fromString("22222222-2222-2222-2222-222222222222");
        listingId = UUID.fromString("33333333-3333-3333-3333-333333333333");

        visit = SiteVisit.builder()
                .id(tourId)
                .visitorId(visitorId)
                .listingId(listingId)
                .ownerId(UUID.randomUUID())
                .requestedTime(OffsetDateTime.of(2026, 12, 10, 15, 30, 0, 0, ZoneOffset.UTC))
                .status(SiteVisit.TourStatus.REQUESTED)
                .notes("Looking for a quiet room near metro")
                .build();

        visitor = User.builder()
                .id(visitorId)
                .phone("+919876543210")
                .email("aarav.sharma@example.com")
                .passwordHash("super_secret_bcrypt_hash")
                .role(Role.visitor)
                .build();

        profile = VisitorProfile.builder()
                .userId(visitorId)
                .fullName("Aarav Sharma")
                .build();

        listing = Listing.builder()
                .id(listingId)
                .title("Sunny PG Room")
                .addressText("Sector 62, Noida")
                .build();
    }

    @Test
    void syncTourLead_whenDisabled_skipsRepositoriesAndHttp() {
        properties.setEnabled(false);

        syncService.syncTourLead(tourId);

        verifyNoInteractions(siteVisitRepository, userRepository, visitorProfileRepository, listingRepository, authService);
        server.verify();
    }

    @Test
    void syncTourLead_newVisitor_createsLeadViaExternalIdUpsert() {
        stubRepositories();
        when(authService.getToken()).thenReturn(token("tok-1"));

        String expectedUrl = "https://my-org.my.salesforce.com/services/data/v62.0/sobjects/Lead/RoomConnect_User_ID__c/" + visitorId;
        server.expect(once(), requestTo(expectedUrl))
                .andExpect(method(HttpMethod.PATCH))
                .andExpect(header("Authorization", "Bearer tok-1"))
                .andExpect(jsonPath("$.FirstName").value("Aarav"))
                .andExpect(jsonPath("$.LastName").value("Sharma"))
                .andExpect(jsonPath("$.Email").value("aarav.sharma@example.com"))
                .andExpect(jsonPath("$.Phone").value("+919876543210"))
                .andExpect(jsonPath("$.Company").value("Rent2Live"))
                .andExpect(jsonPath("$.LeadSource").value("Web"))
                .andExpect(jsonPath("$.Status").value("New"))
                .andExpect(jsonPath("$.Description", containsString(tourId.toString())))
                .andExpect(jsonPath("$.Description", containsString("Sunny PG Room")))
                .andExpect(jsonPath("$.Description", containsString("Sector 62, Noida")))
                .andExpect(content().string(not(containsString("super_secret_bcrypt_hash"))))
                .andRespond(withStatus(HttpStatus.CREATED)
                        .contentType(MediaType.APPLICATION_JSON)
                        .body("{\"id\":\"00Q123\",\"success\":true,\"created\":true}"));

        assertDoesNotThrow(() -> syncService.syncTourLead(tourId));
        server.verify();
    }

    @Test
    void syncTourLead_existingVisitorAndDuplicateRequests_updatesIdempotently() {
        stubRepositories();
        when(authService.getToken()).thenReturn(token("tok-1"));

        String expectedUrl = "https://my-org.my.salesforce.com/services/data/v62.0/sobjects/Lead/RoomConnect_User_ID__c/" + visitorId;
        server.expect(once(), requestTo(expectedUrl))
                .andExpect(method(HttpMethod.PATCH))
                .andRespond(withStatus(HttpStatus.NO_CONTENT));
        server.expect(once(), requestTo(expectedUrl))
                .andExpect(method(HttpMethod.PATCH))
                .andRespond(withStatus(HttpStatus.NO_CONTENT));

        syncService.syncTourLead(tourId);
        syncService.syncTourLead(tourId);

        server.verify();
    }

    @Test
    void syncTourLead_missingOptionalFields_populatesSafeDefaults() {
        visitor.setEmail(null);
        visit.setNotes(null);
        when(siteVisitRepository.findById(tourId)).thenReturn(Optional.of(visit));
        when(userRepository.findById(visitorId)).thenReturn(Optional.of(visitor));
        when(visitorProfileRepository.findById(visitorId)).thenReturn(Optional.empty());
        when(listingRepository.findById(listingId)).thenReturn(Optional.empty());
        when(authService.getToken()).thenReturn(token("tok-1"));

        String expectedUrl = "https://my-org.my.salesforce.com/services/data/v62.0/sobjects/Lead/RoomConnect_User_ID__c/" + visitorId;
        server.expect(once(), requestTo(expectedUrl))
                .andExpect(method(HttpMethod.PATCH))
                .andExpect(jsonPath("$.FirstName").doesNotExist())
                .andExpect(jsonPath("$.LastName").value("RoomConnect Visitor"))
                .andExpect(jsonPath("$.Email").doesNotExist())
                .andExpect(jsonPath("$.Phone").value("+919876543210"))
                .andExpect(jsonPath("$.Company").value("Rent2Live"))
                .andRespond(withStatus(HttpStatus.CREATED));

        syncService.syncTourLead(tourId);
        server.verify();
    }

    @Test
    void syncTourLead_singleWordName_setsLastNameOnly() {
        profile.setFullName("Madonna");
        stubRepositories();
        when(authService.getToken()).thenReturn(token("tok-1"));

        String expectedUrl = "https://my-org.my.salesforce.com/services/data/v62.0/sobjects/Lead/RoomConnect_User_ID__c/" + visitorId;
        server.expect(once(), requestTo(expectedUrl))
                .andExpect(method(HttpMethod.PATCH))
                .andExpect(jsonPath("$.FirstName").doesNotExist())
                .andExpect(jsonPath("$.LastName").value("Madonna"))
                .andRespond(withStatus(HttpStatus.NO_CONTENT));

        syncService.syncTourLead(tourId);
        server.verify();
    }

    @Test
    void syncTourLead_when401Returned_invalidatesTokenAndRetriesOnce() {
        stubRepositories();
        when(authService.getToken()).thenReturn(token("expired-tok"), token("fresh-tok"));

        String expectedUrl = "https://my-org.my.salesforce.com/services/data/v62.0/sobjects/Lead/RoomConnect_User_ID__c/" + visitorId;
        server.expect(once(), requestTo(expectedUrl))
                .andExpect(header("Authorization", "Bearer expired-tok"))
                .andRespond(withStatus(HttpStatus.UNAUTHORIZED));
        server.expect(once(), requestTo(expectedUrl))
                .andExpect(header("Authorization", "Bearer fresh-tok"))
                .andRespond(withStatus(HttpStatus.NO_CONTENT));

        syncService.syncTourLead(tourId);

        verify(authService).invalidateToken();
        server.verify();
    }

    @Test
    void syncTourLead_when400_throwsPermanentException() {
        assertHttpErrorThrows(HttpStatus.BAD_REQUEST, SalesforcePermanentException.class);
    }

    @Test
    void syncTourLead_when403_throwsPermanentException() {
        assertHttpErrorThrows(HttpStatus.FORBIDDEN, SalesforcePermanentException.class);
    }

    @Test
    void syncTourLead_when404_throwsPermanentException() {
        assertHttpErrorThrows(HttpStatus.NOT_FOUND, SalesforcePermanentException.class);
    }

    @Test
    void syncTourLead_when429_throwsTransientException() {
        assertHttpErrorThrows(HttpStatus.TOO_MANY_REQUESTS, SalesforceTransientException.class);
    }

    @Test
    void syncTourLead_when5xx_throwsTransientException() {
        assertHttpErrorThrows(HttpStatus.BAD_GATEWAY, SalesforceTransientException.class);
    }

    @Test
    void syncTourLead_whenTimeout_throwsTransientException() {
        stubRepositories();
        when(authService.getToken()).thenReturn(token("tok-1"));

        String expectedUrl = "https://my-org.my.salesforce.com/services/data/v62.0/sobjects/Lead/RoomConnect_User_ID__c/" + visitorId;
        server.expect(once(), requestTo(expectedUrl))
                .andRespond(request -> {
                    throw new ResourceAccessException("Connect timed out");
                });

        assertThrows(SalesforceTransientException.class, () -> syncService.syncTourLead(tourId));
        server.verify();
    }

    @Test
    void buildLeadPayload_neverExposesSensitiveFields() {
        SalesforceLeadSyncService.SalesforceLeadPayload payload =
                syncService.buildLeadPayload(visit, visitor, profile, listing);

        assertEquals("Aarav", payload.firstName());
        assertEquals("Sharma", payload.lastName());
        assertEquals("Rent2Live", payload.company());
        assertTrue(payload.description().contains(tourId.toString()));
        assertTrue(payload.description().contains("requested"));
        assertNull(visitor.getConsentAt());
    }

    private void assertHttpErrorThrows(HttpStatus status, Class<? extends Throwable> expectedType) {
        stubRepositories();
        when(authService.getToken()).thenReturn(token("tok-1"));

        String expectedUrl = "https://my-org.my.salesforce.com/services/data/v62.0/sobjects/Lead/RoomConnect_User_ID__c/" + visitorId;
        server.expect(once(), requestTo(expectedUrl))
                .andRespond(withStatus(status).body("[{\"message\":\"err\"}]"));

        assertThrows(expectedType, () -> syncService.syncTourLead(tourId));
        server.verify();
    }

    private void stubRepositories() {
        when(siteVisitRepository.findById(tourId)).thenReturn(Optional.of(visit));
        when(userRepository.findById(visitorId)).thenReturn(Optional.of(visitor));
        when(visitorProfileRepository.findById(visitorId)).thenReturn(Optional.of(profile));
        when(listingRepository.findById(listingId)).thenReturn(Optional.of(listing));
    }

    private SalesforceAuthService.SalesforceToken token(String value) {
        return new SalesforceAuthService.SalesforceToken(
                value,
                "https://my-org.my.salesforce.com",
                Instant.parse("2026-12-07T13:00:00Z")
        );
    }
}
