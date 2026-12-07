package com.roomconnect.services;

import com.roomconnect.shared.config.SalesforceProperties;
import com.roomconnect.worker.SalesforceLeadSyncJob;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.jobrunr.scheduling.JobScheduler;
import org.springframework.beans.factory.ObjectProvider;
import org.springframework.stereotype.Component;
import org.springframework.transaction.event.TransactionPhase;
import org.springframework.transaction.event.TransactionalEventListener;

/**
 * Listens for committed site visit creation events and enqueues a background
 * JobRunr job to synchronize the enquiry to Salesforce CRM.
 */
@Slf4j
@Component
@RequiredArgsConstructor
public class SalesforceTourEventListener {

    private final SalesforceProperties salesforceProperties;
    private final ObjectProvider<JobScheduler> jobSchedulerProvider;
    private final SalesforceLeadSyncJob salesforceLeadSyncJob;

    @TransactionalEventListener(phase = TransactionPhase.AFTER_COMMIT)
    public void onSiteVisitCreated(SiteVisitCreatedEvent event) {
        if (!salesforceProperties.isEnabled()) {
            log.debug("Salesforce integration disabled; not scheduling sync job for tour {}", event.tourId());
            return;
        }

        JobScheduler jobScheduler = jobSchedulerProvider.getIfAvailable();
        if (jobScheduler == null) {
            log.warn("JobScheduler bean not available; skipping Salesforce sync job for tour {}", event.tourId());
            return;
        }

        try {
            // Use tourId as the deterministic JobRunr job ID to prevent duplicate scheduling.
            jobScheduler.enqueue(event.tourId(), () -> salesforceLeadSyncJob.syncLeadForTour(event.tourId()));
            log.debug("Enqueued Salesforce Lead sync job for tour {}", event.tourId());
        } catch (Exception ex) {
            log.error("Failed to enqueue Salesforce Lead sync job for tour {}: {}",
                    event.tourId(), ex.getMessage(), ex);
        }
    }
}
