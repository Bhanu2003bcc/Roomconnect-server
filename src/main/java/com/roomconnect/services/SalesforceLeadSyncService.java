package com.roomconnect.services;

import com.fasterxml.jackson.annotation.JsonInclude;
import com.fasterxml.jackson.annotation.JsonProperty;
import com.roomconnect.models.Listing;
import com.roomconnect.models.SiteVisit;
import com.roomconnect.models.User;
import com.roomconnect.models.VisitorProfile;
import com.roomconnect.repositories.ListingRepository;
import com.roomconnect.repositories.SiteVisitRepository;
import com.roomconnect.repositories.UserRepository;
import com.roomconnect.repositories.VisitorProfileRepository;
import com.roomconnect.shared.config.SalesforceProperties;
import com.roomconnect.shared.exception.SalesforcePermanentException;
import com.roomconnect.shared.exception.SalesforceTransientException;
import lombok.extern.slf4j.Slf4j;
import org.springframework.beans.factory.annotation.Qualifier;
import org.springframework.http.MediaType;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;
import org.springframework.web.client.ResourceAccessException;
import org.springframework.web.client.RestClient;
import org.springframework.web.client.RestClientResponseException;

import java.util.UUID;

/**
 * Synchronizes Rent2Live site visit enquiries to Salesforce CRM as Lead records
 * using idempotent External ID upsert ({@code RoomConnect_User_ID__c}).
 */
@Slf4j
@Service
public class SalesforceLeadSyncService {

    private static final String DEFAULT_COMPANY = "Rent2Live";
    private static final String DEFAULT_LAST_NAME = "RoomConnect Visitor";
    private static final int MAX_FIRST_NAME_LENGTH = 40;
    private static final int MAX_LAST_NAME_LENGTH = 80;

    private final SalesforceProperties properties;
    private final SalesforceAuthService authService;
    private final RestClient restClient;
    private final SiteVisitRepository siteVisitRepository;
    private final UserRepository userRepository;
    private final VisitorProfileRepository visitorProfileRepository;
    private final ListingRepository listingRepository;

    public SalesforceLeadSyncService(
            SalesforceProperties properties,
            SalesforceAuthService authService,
            @Qualifier("salesforceRestClient") RestClient restClient,
            SiteVisitRepository siteVisitRepository,
            UserRepository userRepository,
            VisitorProfileRepository visitorProfileRepository,
            ListingRepository listingRepository) {
        this.properties = properties;
        this.authService = authService;
        this.restClient = restClient;
        this.siteVisitRepository = siteVisitRepository;
        this.userRepository = userRepository;
        this.visitorProfileRepository = visitorProfileRepository;
        this.listingRepository = listingRepository;
    }

    /**
     * Loads the tour and visitor details and upserts a Lead in Salesforce.
     *
     * @param tourId the site visit UUID
     */
    @Transactional(readOnly = true)
    public void syncTourLead(UUID tourId) {
        if (!properties.isEnabled()) {
            log.debug("Salesforce integration is disabled. Skipping lead sync for tour {}", tourId);
            return;
        }

        SiteVisit visit = siteVisitRepository.findById(tourId).orElse(null);
        if (visit == null) {
            log.warn("Site visit {} not found; skipping Salesforce lead sync", tourId);
            return;
        }

        User visitor = userRepository.findById(visit.getVisitorId()).orElse(null);
        if (visitor == null) {
            log.warn("Visitor {} for tour {} not found; skipping Salesforce lead sync", visit.getVisitorId(), tourId);
            return;
        }

        VisitorProfile profile = visitorProfileRepository.findById(visit.getVisitorId()).orElse(null);
        Listing listing = listingRepository.findById(visit.getListingId()).orElse(null);

        SalesforceLeadPayload payload = buildLeadPayload(visit, visitor, profile, listing);
        upsertLeadWithRetryOnUnauthorized(visitor.getId(), tourId, payload);
    }

    public SalesforceLeadPayload buildLeadPayload(
            SiteVisit visit,
            User visitor,
            VisitorProfile profile,
            Listing listing) {
        NameParts nameParts = splitName(profile != null ? profile.getFullName() : null);

        String email = isNonBlank(visitor.getEmail()) ? visitor.getEmail().trim() : null;
        String phone = isNonBlank(visitor.getPhone()) ? visitor.getPhone().trim() : null;
        String description = buildDescription(visit, listing);

        return new SalesforceLeadPayload(
                nameParts.firstName(),
                nameParts.lastName(),
                email,
                phone,
                DEFAULT_COMPANY,
                properties.getLeadSource(),
                properties.getLeadStatus(),
                description
        );
    }

    private void upsertLeadWithRetryOnUnauthorized(UUID visitorId, UUID tourId, SalesforceLeadPayload payload) {
        SalesforceAuthService.SalesforceToken token = authService.getToken();
        try {
            executeUpsert(token, visitorId, tourId, payload);
        } catch (UnauthorizedException ex) {
            log.info("Salesforce returned HTTP 401 for tour {}; invalidating token and retrying once", tourId);
            authService.invalidateToken();
            SalesforceAuthService.SalesforceToken refreshed = authService.getToken();
            try {
                executeUpsert(refreshed, visitorId, tourId, payload);
            } catch (UnauthorizedException retryEx) {
                log.error("Salesforce returned HTTP 401 after token refresh for tour {}", tourId);
                throw new SalesforcePermanentException(
                        "Salesforce unauthorized after token refresh (HTTP 401)", 401, retryEx);
            }
        }
    }

    private void executeUpsert(
            SalesforceAuthService.SalesforceToken token,
            UUID visitorId,
            UUID tourId,
            SalesforceLeadPayload payload) {
        String uri = String.format("%s/services/data/%s/sobjects/Lead/%s/%s",
                token.instanceUrl(),
                properties.getApiVersion().trim(),
                properties.getExternalIdField().trim(),
                visitorId);

        try {
            var response = restClient.patch()
                    .uri(uri)
                    .header("Authorization", "Bearer " + token.accessToken())
                    .contentType(MediaType.APPLICATION_JSON)
                    .body(payload)
                    .retrieve()
                    .toBodilessEntity();

            log.info("Salesforce Lead upsert succeeded for tour {} and visitor {} (HTTP {})",
                    tourId, visitorId, response.getStatusCode().value());
        } catch (RestClientResponseException ex) {
            int status = ex.getStatusCode().value();
            if (status == 401) {
                throw new UnauthorizedException(ex);
            }
            if (status == 429 || status >= 500) {
                log.warn("Transient Salesforce API error for tour {} (HTTP {})", tourId, status);
                throw new SalesforceTransientException(
                        "Salesforce Lead upsert transient failure (HTTP " + status + ")", status, ex);
            }
            log.error("Permanent Salesforce API error for tour {} (HTTP {}): {}",
                    tourId, status, ex.getResponseBodyAsString());
            throw new SalesforcePermanentException(
                    "Salesforce Lead upsert rejected (HTTP " + status + ")", status, ex);
        } catch (ResourceAccessException ex) {
            log.warn("Network/timeout error during Salesforce Lead upsert for tour {}: {}",
                    tourId, ex.getMessage());
            throw new SalesforceTransientException(
                    "Salesforce Lead upsert timed out or failed to connect", 0, ex);
        }
    }

    private String buildDescription(SiteVisit visit, Listing listing) {
        StringBuilder sb = new StringBuilder();
        sb.append("Tour ID: ").append(visit.getId()).append('\n');
        sb.append("Listing ID: ").append(visit.getListingId()).append('\n');
        if (listing != null && isNonBlank(listing.getTitle())) {
            sb.append("Listing Title: ").append(listing.getTitle().trim()).append('\n');
        }
        if (listing != null && isNonBlank(listing.getAddressText())) {
            sb.append("Property Location: ").append(listing.getAddressText().trim()).append('\n');
        }
        if (visit.getRequestedTime() != null) {
            sb.append("Requested Visit Time: ").append(visit.getRequestedTime()).append('\n');
        }
        String status = visit.getStatus() != null ? visit.getStatus().getValue() : "requested";
        sb.append("Tour Status: ").append(status);
        if (isNonBlank(visit.getNotes())) {
            sb.append('\n').append("Visitor Notes: ").append(visit.getNotes().trim());
        }
        return sb.toString();
    }

    private NameParts splitName(String fullName) {
        if (!isNonBlank(fullName)) {
            return new NameParts(null, DEFAULT_LAST_NAME);
        }
        String normalized = fullName.trim().replaceAll("\\s+", " ");
        int firstSpace = normalized.indexOf(' ');
        if (firstSpace < 0) {
            return new NameParts(null, truncate(normalized, MAX_LAST_NAME_LENGTH));
        }
        String first = truncate(normalized.substring(0, firstSpace), MAX_FIRST_NAME_LENGTH);
        String last = truncate(normalized.substring(firstSpace + 1), MAX_LAST_NAME_LENGTH);
        if (last.isBlank()) {
            last = DEFAULT_LAST_NAME;
        }
        return new NameParts(first, last);
    }

    private static String truncate(String value, int maxLength) {
        return value.length() <= maxLength ? value : value.substring(0, maxLength);
    }

    private static boolean isNonBlank(String value) {
        return value != null && !value.isBlank();
    }

    private record NameParts(String firstName, String lastName) {
    }

    private static final class UnauthorizedException extends RuntimeException {
        UnauthorizedException(Throwable cause) {
            super(cause);
        }
    }

    @JsonInclude(JsonInclude.Include.NON_NULL)
    public record SalesforceLeadPayload(
            @JsonProperty("FirstName") String firstName,
            @JsonProperty("LastName") String lastName,
            @JsonProperty("Email") String email,
            @JsonProperty("Phone") String phone,
            @JsonProperty("Company") String company,
            @JsonProperty("LeadSource") String leadSource,
            @JsonProperty("Status") String status,
            @JsonProperty("Description") String description
    ) {
    }
}
