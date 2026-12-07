package com.roomconnect.services;

import java.util.UUID;

/**
 * Domain event published when a site visit is created and persisted.
 */
public record SiteVisitCreatedEvent(UUID tourId) {
}
