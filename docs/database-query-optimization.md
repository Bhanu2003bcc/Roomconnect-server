# Database Query & Latency Optimization Report

This document records the root-cause analysis and production fixes for slow **listing search** (`GET /api/search`) and **listing display** (`GET /api/listings/my`, `GET /api/tours/*`, `GET /api/admin/listings`) in `Roomconnect-server`.

---

## 1. Root Causes Identified

### Issue 1: N+1 Queries When Showing Listings & Tours
- **`GET /api/listings/my` (`ListingController.myListings`)**: Mapped each `Listing` via `toResponseWithMedia()`, calling `mediaService.getListingMedia(l.getId())` per listing. For `size=100`, this fired **101 sequential SQL queries** (`1 + 100`).
- **`GET /api/tours/visitor` & `GET /api/tours/owner` (`SiteVisitController.enrichTours`)**: Called `listingRepository.findById(v.getListingId())` inside `.map()` (**1 + N** queries).
- **`GET /api/admin/listings` (`AdminService.getAllListings`)**: Called `mediaService.getListingMedia(l.getId())` per listing (**1 + N** queries).

### Issue 2: Missing Indexes on `listing_media` and `listings`
- `V3__listings_schema.sql` created `listing_media` with **only a primary key index on `id`**. There was no index on `(listing_id, processing_status, sort_order)`, forcing PostgreSQL to perform a **sequential scan + sort** on `listing_media` for every listing/batch media query.
- `listings` lacked a partial GIST index for `status = 'available'` and a composite index for `(status, category, rent_amount)`.

### Issue 3: Duplicate Spatial Query, Non-Indexable Sort, & `SELECT l.*` Over-Fetching (`SearchService`)
- `SearchService.search()` executed the PostGIS `ST_DWithin(l.geo, ...)` query **twice** per search (once for `SELECT COUNT(*)` and once for `SELECT l.*`).
- `ORDER BY ST_Distance(l.geo, ...)` could not leverage the PostGIS GIST index for ordering.
- `SELECT l.*` transferred heavy `GEOGRAPHY` (`geo`) and `TSVECTOR` (`search_vector`) columns over the network from Supabase on every search card.

---

## 2. Production Fixes Implemented

### A. Flyway Migration (`V14__optimize_listing_and_media_indexes.sql`)
- `idx_listing_media_listing_status_sort` on `listing_media (listing_id, processing_status, sort_order)`
- `idx_listings_available_geo` (`USING GIST (geo) WHERE status = 'available'`)
- `idx_listings_status_category_rent` on `listings (status, category, rent_amount)`

### B. Batch-Loading to Eliminate N+1 (`MediaService`, `ListingController`, `AdminService`, `SiteVisitController`)
- Added `MediaService.getAllListingMediaBatch(List<UUID> listingIds)` using a single `WHERE listing_id IN (...)` query.
- Updated `ListingController.myListings` and `AdminService.getAllListings` to fetch all media in **1 batch query** instead of N queries.
- Updated `SiteVisitController.enrichTours` to batch-load referenced listings with `listingRepository.findAllById(...)` in **1 query**.

### C. Single-Query Spatial Search (`SearchService`)
- Replaced `SELECT l.*` with explicit column projection (excluding `geo` and `search_vector`).
- Merged `COUNT(*)` and paginated `SELECT` into a single query using `COUNT(*) OVER() AS total_count` (eliminating the duplicate `ST_DWithin` scan on all normal searches).
- Switched ordering to the PostGIS GIST KNN operator `l.geo <-> ST_SetSRID(ST_MakePoint(?, ?)::geography, 4326) ASC`.

---

## 3. Query Count Impact

| Endpoint | Before | After |
|---|---|---|
| `GET /api/listings/my?size=100` | `101` SQL queries (`1 + 100`) | **`2` SQL queries** (`1` page + `1` batch media) |
| `GET /api/tours/visitor` (`N` tours) | `1 + N` SQL queries | **`2` SQL queries** (`1` tours + `1` batch `findAllById`) |
| `GET /api/admin/listings` (`N` listings) | `1 + N` SQL queries | **`2` SQL queries** (`1` listings + `1` batch media) |
| `GET /api/search` | `3` SQL queries (`COUNT` + `SELECT l.*` + media) | **`2` SQL queries** (`COUNT(*) OVER()` + explicit columns + media) |

---

## 4. Verification & `EXPLAIN ANALYZE` Check
After Flyway `V14` runs on PostgreSQL, you can verify index usage in Supabase SQL Editor:
```sql
EXPLAIN ANALYZE
SELECT id, title, rent_amount
FROM listings
WHERE status = 'available'
  AND ST_DWithin(geo, ST_SetSRID(ST_MakePoint(77.36, 28.62)::geography, 4326), 5000)
ORDER BY geo <-> ST_SetSRID(ST_MakePoint(77.36, 28.62)::geography, 4326) ASC
LIMIT 20 OFFSET 0;
```
Look for `Index Scan using idx_listings_available_geo` (or `listings_geo_idx`) and `Index Scan using idx_listing_media_listing_status_sort` on `listing_media`.
