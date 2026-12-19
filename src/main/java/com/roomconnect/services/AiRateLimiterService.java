package com.roomconnect.services;

import com.roomconnect.shared.config.AiProperties;
import com.roomconnect.shared.exception.AppException;
import io.github.bucket4j.Bandwidth;
import io.github.bucket4j.Bucket;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.springframework.http.HttpStatus;
import org.springframework.stereotype.Service;

import java.time.Duration;
import java.util.UUID;
import java.util.concurrent.ConcurrentHashMap;

/**
 * Per-owner rate limiter for AI generation endpoints using Bucket4j.
 */
@Slf4j
@Service
@RequiredArgsConstructor
public class AiRateLimiterService {

    private final AiProperties aiProperties;
    private final ConcurrentHashMap<UUID, Bucket> ownerBuckets = new ConcurrentHashMap<>();

    /**
     * Consumes one AI generation token for the given owner, or throws HTTP 429 if exhausted.
     */
    public void checkAndConsume(UUID ownerId) {
        Bucket bucket = ownerBuckets.computeIfAbsent(ownerId, id -> createBucket());
        if (!bucket.tryConsume(1)) {
            log.warn("AI_RATE_LIMIT_EXCEEDED ownerId={} limitPerHour={}", ownerId, aiProperties.getRateLimitPerHour());
            throw new AppException(
                    "AI generation rate limit exceeded. Please try again later.",
                    HttpStatus.TOO_MANY_REQUESTS);
        }
    }

    private Bucket createBucket() {
        int capacity = aiProperties.getRateLimitPerHour();
        Bandwidth limit = Bandwidth.builder()
                .capacity(capacity)
                .refillGreedy(capacity, Duration.ofHours(1))
                .build();
        return Bucket.builder().addLimit(limit).build();
    }
}
