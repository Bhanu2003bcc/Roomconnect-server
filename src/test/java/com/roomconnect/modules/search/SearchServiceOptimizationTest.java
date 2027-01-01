package com.roomconnect.modules.search;

import com.roomconnect.controllers.ListingController;
import com.roomconnect.controllers.SiteVisitController;
import com.roomconnect.dto.ListingResponse;
import com.roomconnect.dto.SearchRequest;
import com.roomconnect.models.Category;
import com.roomconnect.models.Listing;
import com.roomconnect.models.ListingMedia;
import com.roomconnect.models.SiteVisit;
import com.roomconnect.repositories.ListingMediaRepository;
import com.roomconnect.repositories.ListingRepository;
import com.roomconnect.services.AiListingDescriptionService;
import com.roomconnect.services.ListingService;
import com.roomconnect.services.MediaService;
import com.roomconnect.services.SearchService;
import com.roomconnect.services.SiteVisitService;
import com.roomconnect.shared.config.JwtUtil;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.mockito.ArgumentCaptor;
import org.mockito.Mock;
import org.mockito.junit.jupiter.MockitoExtension;
import org.springframework.data.domain.Page;
import org.springframework.data.domain.PageImpl;
import org.springframework.jdbc.core.JdbcTemplate;

import java.math.BigDecimal;
import java.time.OffsetDateTime;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.UUID;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.times;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

@ExtendWith(MockitoExtension.class)
class SearchServiceOptimizationTest {

    @Mock
    private JdbcTemplate jdbcTemplate;

    @Mock
    private MediaService mediaService;

    @Test
    void search_usesSingleSpatialQueryWithCountOverAndExplicitColumns() {
        UUID listingId = UUID.randomUUID();
        Map<String, Object> row = new HashMap<>();
        row.put("id", listingId);
        row.put("owner_id", UUID.randomUUID());
        row.put("city_id", 1);
        row.put("title", "Sunny Room");
        row.put("category", "pg");
        row.put("gender_preference", "any");
        row.put("status", "available");
        row.put("rent_amount", BigDecimal.valueOf(10000));
        row.put("notice_period_days", 30);
        row.put("total_count", 1L);

        when(jdbcTemplate.queryForList(anyString(), any(Object[].class))).thenReturn(List.of(row));
        when(mediaService.getListingMediaBatch(List.of(listingId))).thenReturn(Map.of());

        SearchService searchService = new SearchService(jdbcTemplate, mediaService);
        SearchRequest req = new SearchRequest();
        req.setLat(28.62);
        req.setLng(77.36);

        SearchService.SearchResult result = searchService.search(req);

        assertEquals(1L, result.total());
        assertEquals(1, result.items().size());
        assertEquals(30, result.items().get(0).getNoticePeriodDays());

        ArgumentCaptor<String> sqlCaptor = ArgumentCaptor.forClass(String.class);
        verify(jdbcTemplate, times(1)).queryForList(sqlCaptor.capture(), any(Object[].class));
        verify(jdbcTemplate, never()).queryForObject(anyString(), any(Class.class), any(Object[].class));

        String sql = sqlCaptor.getValue();
        assertFalse(sql.contains("SELECT l.*"));
        assertTrue(sql.contains("COUNT(*) OVER() AS total_count"));
        assertTrue(sql.contains("<->"));
    }

    @Test
    void search_emptyFirstPage_skipsFallbackCountQuery() {
        when(jdbcTemplate.queryForList(anyString(), any(Object[].class))).thenReturn(List.of());

        SearchService searchService = new SearchService(jdbcTemplate, mediaService);
        SearchRequest req = new SearchRequest();
        req.setLat(28.62);
        req.setLng(77.36);
        req.setPage(0);

        SearchService.SearchResult result = searchService.search(req);

        assertEquals(0L, result.total());
        assertTrue(result.items().isEmpty());
        verify(jdbcTemplate, never()).queryForObject(anyString(), any(Class.class), any(Object[].class));
    }

    @Test
    void myListings_batchLoadsMediaInsteadOfNPlusOne() {
        ListingService listingService = mock(ListingService.class);
        AiListingDescriptionService aiService = mock(AiListingDescriptionService.class);
        JwtUtil jwtUtil = mock(JwtUtil.class);

        UUID ownerId = UUID.randomUUID();
        Listing l1 = Listing.builder().id(UUID.randomUUID()).ownerId(ownerId).category(Category.PG)
                .title("L1").rentAmount(BigDecimal.TEN).addressText("A1").latitude(28.6).longitude(77.3).build();
        Listing l2 = Listing.builder().id(UUID.randomUUID()).ownerId(ownerId).category(Category.PG)
                .title("L2").rentAmount(BigDecimal.TEN).addressText("A2").latitude(28.6).longitude(77.3).build();

        when(listingService.getOwnerListings(ownerId, 0, 20)).thenReturn(new PageImpl<>(List.of(l1, l2)));
        when(mediaService.getAllListingMediaBatch(List.of(l1.getId(), l2.getId()))).thenReturn(Map.of());

        ListingController controller = new ListingController(listingService, mediaService, aiService, jwtUtil);
        Page<ListingResponse> response = controller.myListings(ownerId, 0, 20).getBody();

        assertEquals(2, response.getContent().size());
        verify(mediaService, times(1)).getAllListingMediaBatch(List.of(l1.getId(), l2.getId()));
        verify(mediaService, never()).getListingMedia(any());
    }

    @Test
    void getVisitorTours_batchLoadsListingsInsteadOfNPlusOne() {
        SiteVisitService siteVisitService = mock(SiteVisitService.class);
        ListingRepository listingRepository = mock(ListingRepository.class);

        UUID visitorId = UUID.randomUUID();
        UUID listingId1 = UUID.randomUUID();
        UUID listingId2 = UUID.randomUUID();

        SiteVisit v1 = SiteVisit.builder().id(UUID.randomUUID()).visitorId(visitorId).listingId(listingId1)
                .ownerId(UUID.randomUUID()).requestedTime(OffsetDateTime.now()).build();
        SiteVisit v2 = SiteVisit.builder().id(UUID.randomUUID()).visitorId(visitorId).listingId(listingId2)
                .ownerId(UUID.randomUUID()).requestedTime(OffsetDateTime.now()).build();

        when(siteVisitService.getVisitorTours(visitorId)).thenReturn(List.of(v1, v2));
        when(listingRepository.findAllById(List.of(listingId1, listingId2))).thenReturn(List.of(
                Listing.builder().id(listingId1).title("Room 1").addressText("Addr 1").rentAmount(BigDecimal.TEN).build(),
                Listing.builder().id(listingId2).title("Room 2").addressText("Addr 2").rentAmount(BigDecimal.TEN).build()
        ));

        SiteVisitController controller = new SiteVisitController(siteVisitService, listingRepository);
        List<SiteVisitController.TourResponse> tours = controller.getVisitorTours(visitorId).getBody();

        assertEquals(2, tours.size());
        verify(listingRepository, times(1)).findAllById(List.of(listingId1, listingId2));
        verify(listingRepository, never()).findById(any());
    }

    @Test
    void getAllListingMediaBatch_groupsMediaInSingleQuery() {
        ListingMediaRepository mediaRepo = mock(ListingMediaRepository.class);
        MediaService realMediaService = new MediaService(mediaRepo, null, null, null);

        UUID l1 = UUID.randomUUID();
        UUID l2 = UUID.randomUUID();
        ListingMedia m1 = ListingMedia.builder().id(UUID.randomUUID()).listingId(l1).sortOrder(0).build();
        ListingMedia m2 = ListingMedia.builder().id(UUID.randomUUID()).listingId(l1).sortOrder(1).build();
        ListingMedia m3 = ListingMedia.builder().id(UUID.randomUUID()).listingId(l2).sortOrder(0).build();

        when(mediaRepo.findByListingIdInAndProcessingStatusOrderBySortOrderAsc(List.of(l1, l2), "done"))
                .thenReturn(List.of(m1, m2, m3));

        Map<UUID, List<ListingMedia>> grouped = realMediaService.getAllListingMediaBatch(List.of(l1, l2));

        assertEquals(2, grouped.get(l1).size());
        assertEquals(1, grouped.get(l2).size());
        verify(mediaRepo, times(1)).findByListingIdInAndProcessingStatusOrderBySortOrderAsc(List.of(l1, l2), "done");
    }
}
