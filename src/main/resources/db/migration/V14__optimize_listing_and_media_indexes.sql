-- Optimize listing_media lookups (eliminates sequential scans on N+1 / batch queries)
CREATE INDEX IF NOT EXISTS idx_listing_media_listing_status_sort
    ON listing_media (listing_id, processing_status, sort_order);

-- Partial GIST index for active available listings used by spatial search
CREATE INDEX IF NOT EXISTS idx_listings_available_geo
    ON listings USING GIST (geo)
    WHERE status = 'available';

-- Composite index for common status + category + rent filter combinations
CREATE INDEX IF NOT EXISTS idx_listings_status_category_rent
    ON listings (status, category, rent_amount);
