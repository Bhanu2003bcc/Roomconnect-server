package com.roomconnect.services;

import com.roomconnect.models.*;
import com.roomconnect.repositories.ListingRepository;
import com.roomconnect.dto.SearchRequest;
import com.roomconnect.dto.ListingResponse;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

import java.math.BigDecimal;
import java.time.OffsetDateTime;
import java.util.*;
import java.util.stream.Collectors;

@Slf4j
@Service
@RequiredArgsConstructor
public class SearchService {

    private final JdbcTemplate jdbcTemplate;
    private final MediaService mediaService;

    /**
     * Full-featured geo+filter search using dynamic native SQL.
     * Results are sorted by distance from the search centre.
     *
     * N+1 fix: after fetching the page of listings, all cover images are loaded
     * in a single batch query (WHERE listing_id IN (...)) rather than one query
     * per listing. Total DB round-trips = 2, regardless of page size.
     */
    @Transactional(readOnly = true)
    public SearchResult search(SearchRequest req) {
        List<Object> params = new ArrayList<>();
        StringBuilder whereClause = new StringBuilder("""
                FROM listings l
                WHERE l.status = 'available'
                  AND ST_DWithin(
                        l.geo,
                        ST_SetSRID(ST_MakePoint(?, ?)::geography, 4326),
                        ?
                      )
                """);
        params.add(req.getLng());
        params.add(req.getLat());
        params.add(req.getRadiusMeters());

        if (req.getCategory() != null) {
            whereClause.append(" AND l.category = ?");
            params.add(req.getCategory().getValue());
        }
        if (req.getGenderPreference() != null && req.getGenderPreference() != GenderPreference.any) {
            whereClause.append(" AND l.gender_preference IN ('any', ?)");
            params.add(req.getGenderPreference().name());
        }
        if (req.getMinRent() != null) {
            whereClause.append(" AND l.rent_amount >= ?");
            params.add(req.getMinRent());
        }
        if (req.getMaxRent() != null) {
            whereClause.append(" AND l.rent_amount <= ?");
            params.add(req.getMaxRent());
        }
        if (Boolean.TRUE.equals(req.getWifi()))         { whereClause.append(" AND l.wifi = true"); }
        if (Boolean.TRUE.equals(req.getParking()))      { whereClause.append(" AND l.parking = true"); }
        if (Boolean.TRUE.equals(req.getLaundry()))      { whereClause.append(" AND l.laundry = true"); }
        if (Boolean.TRUE.equals(req.getFoodIncluded())) { whereClause.append(" AND l.food_included = true"); }
        if (req.getAc() != null) {
            whereClause.append(" AND l.ac = ?");
            params.add(req.getAc().getValue());
        }
        if (req.getBathroomType() != null) {
            whereClause.append(" AND l.bathroom_type = ?");
            params.add(req.getBathroomType().name());
        }

        // Single query: explicit column projection (excludes heavy geo & search_vector)
        // + COUNT(*) OVER() for total count + GIST KNN (<->) ordering.
        String selectSql = """
                SELECT l.id, l.owner_id, l.city_id, l.category, l.title, l.description,
                       l.rent_amount, l.deposit_amount, l.notice_period_days,
                       l.bathroom_type, l.furnishing, l.gender_preference,
                       l.food_included, l.food_type, l.curfew_time, l.ac,
                       l.wifi, l.parking, l.laundry, l.address_text,
                       l.latitude, l.longitude, l.status, l.available_from_date,
                       l.created_at, l.updated_at,
                       COUNT(*) OVER() AS total_count
                """ + whereClause + """
                 ORDER BY l.geo <-> ST_SetSRID(ST_MakePoint(?, ?)::geography, 4326) ASC
                 LIMIT ? OFFSET ?
                """;
        List<Object> queryParams = new ArrayList<>(params);
        queryParams.add(req.getLng());
        queryParams.add(req.getLat());
        queryParams.add(req.getSize());
        queryParams.add((long) req.getPage() * req.getSize());

        List<Map<String, Object>> rows = jdbcTemplate.queryForList(selectSql, queryParams.toArray());

        if (rows.isEmpty()) {
            long total = 0L;
            if (req.getPage() > 0) {
                Long count = jdbcTemplate.queryForObject("SELECT COUNT(*) " + whereClause, Long.class, params.toArray());
                total = count != null ? count : 0L;
            }
            return new SearchResult(List.of(), total, req.getPage(), req.getSize());
        }

        Object totalObj = rows.get(0).get("total_count");
        long total = totalObj instanceof Number n ? n.longValue() : rows.size();

        // ── N+1 fix: batch-load cover media for entire page in one query (query #3) ──
        List<UUID> listingIds = rows.stream()
                .map(row -> (UUID) row.get("id"))
                .collect(Collectors.toList());

        Map<UUID, ListingMedia> coverMediaMap = mediaService.getListingMediaBatch(listingIds);
        log.debug("Batch-loaded cover media for {} listings ({} with a cover photo)",
                listingIds.size(), coverMediaMap.size());

        // Map rows to responses using pre-fetched media — zero additional DB queries
        List<ListingResponse> results = rows.stream()
                .map(row -> mapRow(row, coverMediaMap))
                .collect(Collectors.toList());

        return new SearchResult(results, total, req.getPage(), req.getSize());
    }

    // ── helpers ──────────────────────────────────────────────────────────────

    /**
     * Maps a raw JDBC result row to a ListingResponse.
     * Cover media is resolved from the pre-fetched coverMediaMap (O(1) lookup)
     * instead of firing an individual DB query per listing.
     */
    private ListingResponse mapRow(Map<String, Object> row, Map<UUID, ListingMedia> coverMediaMap) {
        ListingResponse r = new ListingResponse();
        r.setId((UUID) row.get("id"));
        r.setOwnerId((UUID) row.get("owner_id"));
        r.setCityId((Integer) row.get("city_id"));
        r.setTitle((String) row.get("title"));
        r.setDescription((String) row.get("description"));
        r.setAddressText((String) row.get("address_text"));
        r.setLatitude((Double) row.get("latitude"));
        r.setLongitude((Double) row.get("longitude"));
        Object rent = row.get("rent_amount");
        if (rent instanceof BigDecimal bd) r.setRentAmount(bd);
        Object deposit = row.get("deposit_amount");
        if (deposit instanceof BigDecimal bd) r.setDepositAmount(bd);
        Object noticePeriod = row.get("notice_period_days");
        if (noticePeriod instanceof Number n) r.setNoticePeriodDays(n.intValue());
        r.setWifi(Boolean.TRUE.equals(row.get("wifi")));
        r.setParking(Boolean.TRUE.equals(row.get("parking")));
        r.setLaundry(Boolean.TRUE.equals(row.get("laundry")));
        r.setFoodIncluded(Boolean.TRUE.equals(row.get("food_included")));

        String cat = (String) row.get("category");
        if (cat != null) r.setCategory(Category.fromValue(cat));
        String gp  = (String) row.get("gender_preference");
        if (gp != null)  r.setGenderPreference(GenderPreference.valueOf(gp));
        String stat = (String) row.get("status");
        if (stat != null) r.setStatus(ListingStatus.fromValue(stat));

        Object created = row.get("created_at");
        if (created instanceof java.sql.Timestamp ts) {
            r.setCreatedAt(ts.toInstant().atOffset(java.time.ZoneOffset.UTC));
        } else if (created instanceof OffsetDateTime odt) {
            r.setCreatedAt(odt);
        }
        Object updated = row.get("updated_at");
        if (updated instanceof java.sql.Timestamp ts) {
            r.setUpdatedAt(ts.toInstant().atOffset(java.time.ZoneOffset.UTC));
        } else if (updated instanceof OffsetDateTime odt) {
            r.setUpdatedAt(odt);
        }

        // Attach cover photo from pre-fetched batch map — O(1), no DB call
        ListingMedia cover = coverMediaMap.get(r.getId());
        if (cover != null) {
            ListingResponse.MediaItem item = new ListingResponse.MediaItem();
            item.setId(cover.getId());
            String thumbKey = cover.getThumbnailKey() != null && !cover.getThumbnailKey().isBlank()
                    ? cover.getThumbnailKey() : cover.getFileKey();
            item.setUrl(mediaService.getPublicUrl(cover.getFileKey()));
            item.setThumbnailUrl(mediaService.getPublicUrl(thumbKey));
            item.setSortOrder(cover.getSortOrder());
            r.setMedia(List.of(item));
        } else {
            r.setMedia(List.of());
        }

        return r;
    }

    public record SearchResult(List<ListingResponse> items, long total, int page, int size) {}
}
