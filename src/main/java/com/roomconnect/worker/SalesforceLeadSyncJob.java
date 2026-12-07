package com.roomconnect.worker;

import com.roomconnect.services.SalesforceLeadSyncService;
import com.roomconnect.shared.exception.SalesforcePermanentException;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.jobrunr.jobs.annotations.Job;
import org.springframework.stereotype.Component;

import java.util.UUID;

/**
 * JobRunr background worker that synchronizes a site visit enquiry to Salesforce CRM.
 * Permanent errors (validation, bad credentials, 403/404) are logged and swallowed so
 * JobRunr does not endlessly retry them, whereas transient errors propagate for retry.
 */
@Slf4j
@Component
@RequiredArgsConstructor
public class SalesforceLeadSyncJob {

    private final SalesforceLeadSyncService salesforceLeadSyncService;

    @Job(name = "Sync Salesforce Lead for Tour %0", retries = 5)
    public void syncLeadForTour(UUID tourId) {
        try {
            salesforceLeadSyncService.syncTourLead(tourId);
        } catch (SalesforcePermanentException ex) {
            log.error("Permanent Salesforce sync failure for tour {} (HTTP {}): {}. Will not retry.",
                    tourId, ex.getStatusCode(), ex.getMessage());
        }
    }
}
