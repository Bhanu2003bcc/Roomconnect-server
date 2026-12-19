package com.roomconnect.controllers;

import com.roomconnect.dto.CreateListingRequest;
import com.roomconnect.dto.GenerateListingDescriptionRequest;
import com.roomconnect.dto.GenerateListingDescriptionResponse;
import com.roomconnect.dto.ListingResponse;
import com.roomconnect.models.Listing;
import com.roomconnect.models.ListingStatus;
import com.roomconnect.services.AiListingDescriptionService;
import com.roomconnect.services.ListingService;
import com.roomconnect.services.MediaService;
import com.roomconnect.shared.config.JwtUtil;
import jakarta.validation.Valid;
import lombok.RequiredArgsConstructor;
import org.springframework.data.domain.Page;
import org.springframework.http.HttpStatus;
import org.springframework.http.ResponseEntity;
import org.springframework.security.access.prepost.PreAuthorize;
import org.springframework.security.core.annotation.AuthenticationPrincipal;
import org.springframework.security.core.userdetails.UserDetails;
import org.springframework.web.bind.annotation.*;

import java.util.List;
import java.util.Map;
import java.util.UUID;

@RestController
@RequestMapping("/api/listings")
@RequiredArgsConstructor
public class ListingController {

    private final ListingService listingService;
    private final MediaService mediaService;
    private final AiListingDescriptionService aiListingDescriptionService;
    private final JwtUtil jwtUtil;

    /** POST /api/listings/ai-description — owner only, rate-limited & guardrail-checked */
    @PostMapping("/ai-description")
    @PreAuthorize("hasRole('owner')")
    public ResponseEntity<GenerateListingDescriptionResponse> generateDescription(
            @AuthenticationPrincipal UUID ownerId,
            @Valid @RequestBody GenerateListingDescriptionRequest req) {
        return ResponseEntity.ok(aiListingDescriptionService.generateDescription(ownerId, req));
    }

    /** POST /api/listings — owner only */
    @PostMapping
    @PreAuthorize("hasRole('owner')")
    public ResponseEntity<ListingResponse> create(
            @AuthenticationPrincipal UUID ownerId,
            @Valid @RequestBody CreateListingRequest req) {
        Listing listing = listingService.createListing(ownerId, req);
        return ResponseEntity.status(HttpStatus.CREATED).body(toResponse(listing));
    }

    /** GET /api/listings/{id} — public */
    @GetMapping("/{id}")
    public ResponseEntity<ListingResponse> getById(@PathVariable UUID id) {
        Listing listing = listingService.getById(id);
        return ResponseEntity.ok(toResponseWithMedia(listing));
    }

    /** PUT /api/listings/{id} — owner only, ownership enforced in service */
    @PutMapping("/{id}")
    @PreAuthorize("hasRole('owner')")
    public ResponseEntity<ListingResponse> update(
            @PathVariable UUID id,
            @AuthenticationPrincipal UUID requesterId,
            @Valid @RequestBody CreateListingRequest req) {
        Listing listing = listingService.updateListing(id, requesterId, req);
        return ResponseEntity.ok(toResponse(listing));
    }

    /** PATCH /api/listings/{id}/status — owner only */
    @PatchMapping("/{id}/status")
    @PreAuthorize("hasRole('owner')")
    public ResponseEntity<Map<String, String>> updateStatus(
            @PathVariable UUID id,
            @AuthenticationPrincipal UUID requesterId,
            @RequestParam String status) {
        listingService.updateStatus(id, requesterId, ListingStatus.valueOf(status.toUpperCase()));
        return ResponseEntity.ok(Map.of("message", "Status updated"));
    }

    /** DELETE /api/listings/{id} — owner only */
    @DeleteMapping("/{id}")
    @PreAuthorize("hasRole('owner')")
    public ResponseEntity<Void> delete(
            @PathVariable UUID id,
            @AuthenticationPrincipal UUID requesterId) {
        listingService.deleteListing(id, requesterId);
        return ResponseEntity.noContent().build();
    }

    /** GET /api/listings/my — owner's own listings */
    @GetMapping("/my")
    @PreAuthorize("hasRole('owner')")
    public ResponseEntity<Page<ListingResponse>> myListings(
            @AuthenticationPrincipal UUID ownerId,
            @RequestParam(defaultValue = "0") int page,
            @RequestParam(defaultValue = "20") int size) {
        Page<Listing> listings = listingService.getOwnerListings(ownerId, page, size);
        List<UUID> listingIds = listings.getContent().stream().map(Listing::getId).toList();
        var mediaByListing = mediaService.getAllListingMediaBatch(listingIds);
        return ResponseEntity.ok(listings.map(l -> toResponseWithMediaList(
                l, mediaByListing.getOrDefault(l.getId(), List.of()))));
    }

    // ── helpers ──────────────────────────────────────────────────────────────

    private ListingResponse toResponse(Listing l) {
        ListingResponse r = new ListingResponse();
        r.setId(l.getId());
        r.setOwnerId(l.getOwnerId());
        r.setCityId(l.getCityId());
        r.setCategory(l.getCategory());
        r.setTitle(l.getTitle());
        r.setDescription(l.getDescription());
        r.setRentAmount(l.getRentAmount());
        r.setDepositAmount(l.getDepositAmount());
        r.setNoticePeriodDays(l.getNoticePeriodDays());
        r.setBathroomType(l.getBathroomType());
        r.setFurnishing(l.getFurnishing());
        r.setGenderPreference(l.getGenderPreference());
        r.setFoodIncluded(l.isFoodIncluded());
        r.setFoodType(l.getFoodType());
        r.setCurfewTime(l.getCurfewTime());
        r.setAc(l.getAc());
        r.setWifi(l.isWifi());
        r.setParking(l.isParking());
        r.setLaundry(l.isLaundry());
        r.setAddressText(l.getAddressText());
        r.setLatitude(l.getLatitude());
        r.setLongitude(l.getLongitude());
        r.setStatus(l.getStatus());
        r.setAvailableFromDate(l.getAvailableFromDate());
        r.setCreatedAt(l.getCreatedAt());
        r.setUpdatedAt(l.getUpdatedAt());
        return r;
    }

    private ListingResponse toResponseWithMedia(Listing l) {
        return toResponseWithMediaList(l, mediaService.getListingMedia(l.getId()));
    }

    private ListingResponse toResponseWithMediaList(Listing l, List<com.roomconnect.models.ListingMedia> mediaList) {
        ListingResponse r = toResponse(l);
        List<ListingResponse.MediaItem> mediaItems = mediaList
                .stream()
                .map(m -> {
                    ListingResponse.MediaItem item = new ListingResponse.MediaItem();
                    item.setId(m.getId());
                    String thumbKey = m.getThumbnailKey() != null && !m.getThumbnailKey().isBlank() ? m.getThumbnailKey() : m.getFileKey();
                    item.setUrl(mediaService.getPublicUrl(m.getFileKey()));
                    item.setThumbnailUrl(mediaService.getPublicUrl(thumbKey));
                    item.setSortOrder(m.getSortOrder());
                    return item;
                })
                .toList();
        r.setMedia(mediaItems);
        return r;
    }
}
