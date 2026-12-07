package com.roomconnect.modules.salesforce;

import com.roomconnect.models.Listing;
import com.roomconnect.models.SiteVisit;
import com.roomconnect.repositories.ListingRepository;
import com.roomconnect.repositories.SiteVisitRepository;
import com.roomconnect.services.NotificationService;
import com.roomconnect.services.SalesforceLeadSyncService;
import com.roomconnect.services.SalesforceTourEventListener;
import com.roomconnect.services.SiteVisitCreatedEvent;
import com.roomconnect.services.SiteVisitService;
import com.roomconnect.shared.config.SalesforceProperties;
import com.roomconnect.shared.exception.SalesforcePermanentException;
import com.roomconnect.shared.exception.SalesforceTransientException;
import com.roomconnect.worker.SalesforceLeadSyncJob;
import org.jobrunr.jobs.JobId;
import org.jobrunr.jobs.lambdas.JobLambda;
import org.jobrunr.scheduling.JobScheduler;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.mockito.Mock;
import org.mockito.junit.jupiter.MockitoExtension;
import org.springframework.beans.factory.ObjectProvider;
import org.springframework.context.ApplicationEventPublisher;

import java.time.OffsetDateTime;
import java.util.Optional;
import java.util.UUID;

import static org.junit.jupiter.api.Assertions.assertDoesNotThrow;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.doThrow;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.verifyNoInteractions;
import static org.mockito.Mockito.when;

@ExtendWith(MockitoExtension.class)
class SalesforceTourAndJobTest {

    @Mock
    private SiteVisitRepository siteVisitRepository;

    @Mock
    private ListingRepository listingRepository;

    @Mock
    private NotificationService notificationService;

    @Mock
    private ApplicationEventPublisher eventPublisher;

    @Mock
    private ObjectProvider<JobScheduler> jobSchedulerProvider;

    @Mock
    private JobScheduler jobScheduler;

    @Mock
    private SalesforceLeadSyncService syncService;

    @Test
    void createVisit_publishesSiteVisitCreatedEvent() {
        UUID visitorId = UUID.randomUUID();
        UUID listingId = UUID.randomUUID();
        UUID ownerId = UUID.randomUUID();
        UUID tourId = UUID.randomUUID();

        Listing listing = Listing.builder().id(listingId).ownerId(ownerId).title("Room A").build();
        when(listingRepository.findById(listingId)).thenReturn(Optional.of(listing));
        when(siteVisitRepository.save(any(SiteVisit.class))).thenAnswer(inv -> {
            SiteVisit v = inv.getArgument(0);
            v.setId(tourId);
            return v;
        });

        SiteVisitService siteVisitService = new SiteVisitService(
                siteVisitRepository, listingRepository, notificationService, eventPublisher);

        SiteVisit result = siteVisitService.createVisit(visitorId, listingId, OffsetDateTime.now().plusDays(1), "Notes");

        assertEquals(tourId, result.getId());
        verify(eventPublisher).publishEvent(new SiteVisitCreatedEvent(tourId));
    }

    @Test
    void eventListener_whenDisabled_doesNotEnqueueJob() {
        SalesforceProperties props = new SalesforceProperties();
        props.setEnabled(false);

        SalesforceLeadSyncJob job = new SalesforceLeadSyncJob(syncService);
        SalesforceTourEventListener listener = new SalesforceTourEventListener(props, jobSchedulerProvider, job);

        listener.onSiteVisitCreated(new SiteVisitCreatedEvent(UUID.randomUUID()));

        verifyNoInteractions(jobSchedulerProvider, jobScheduler);
    }

    @Test
    void eventListener_whenEnabled_enqueuesJobWithTourId() {
        SalesforceProperties props = new SalesforceProperties();
        props.setEnabled(true);
        when(jobSchedulerProvider.getIfAvailable()).thenReturn(jobScheduler);
        UUID tourId = UUID.randomUUID();
        when(jobScheduler.enqueue(eq(tourId), any(JobLambda.class))).thenReturn(new JobId(tourId));

        SalesforceLeadSyncJob job = new SalesforceLeadSyncJob(syncService);
        SalesforceTourEventListener listener = new SalesforceTourEventListener(props, jobSchedulerProvider, job);

        listener.onSiteVisitCreated(new SiteVisitCreatedEvent(tourId));

        verify(jobScheduler).enqueue(eq(tourId), any(JobLambda.class));
    }

    @Test
    void eventListener_whenJobSchedulerFails_doesNotBreakBooking() {
        SalesforceProperties props = new SalesforceProperties();
        props.setEnabled(true);
        when(jobSchedulerProvider.getIfAvailable()).thenReturn(jobScheduler);
        UUID tourId = UUID.randomUUID();
        when(jobScheduler.enqueue(eq(tourId), any(JobLambda.class)))
                .thenThrow(new RuntimeException("JobRunr storage unavailable"));

        SalesforceLeadSyncJob job = new SalesforceLeadSyncJob(syncService);
        SalesforceTourEventListener listener = new SalesforceTourEventListener(props, jobSchedulerProvider, job);

        assertDoesNotThrow(() -> listener.onSiteVisitCreated(new SiteVisitCreatedEvent(tourId)));
    }

    @Test
    void syncJob_whenPermanentException_doesNotRethrow() {
        UUID tourId = UUID.randomUUID();
        doThrow(new SalesforcePermanentException("Bad request", 400))
                .when(syncService).syncTourLead(tourId);

        SalesforceLeadSyncJob job = new SalesforceLeadSyncJob(syncService);
        assertDoesNotThrow(() -> job.syncLeadForTour(tourId));
    }

    @Test
    void syncJob_whenTransientException_rethrowsForJobRunrRetry() {
        UUID tourId = UUID.randomUUID();
        doThrow(new SalesforceTransientException("Service unavailable", 503))
                .when(syncService).syncTourLead(tourId);

        SalesforceLeadSyncJob job = new SalesforceLeadSyncJob(syncService);
        assertThrows(SalesforceTransientException.class, () -> job.syncLeadForTour(tourId));
    }
}
