-- Poster campaigns shown on the landing page, targeted by coarse visitor location.
-- Visitor IP addresses and device identifiers are never persisted; only aggregate daily counts are.

CREATE TABLE ad_campaigns (
    id UUID PRIMARY KEY,
    name VARCHAR(120) NOT NULL,
    status VARCHAR(16) NOT NULL,
    placement VARCHAR(16) NOT NULL,
    image_key VARCHAR(80),
    image_type VARCHAR(32),
    image_width INTEGER,
    image_height INTEGER,
    alt_text VARCHAR(200) NOT NULL,
    click_url VARCHAR(500),
    display_seconds INTEGER NOT NULL,
    priority INTEGER NOT NULL,
    frequency_mode VARCHAR(24) NOT NULL,
    frequency_limit INTEGER,
    target_countries TEXT[] NOT NULL DEFAULT '{}',
    target_regions TEXT[] NOT NULL DEFAULT '{}',
    starts_at TIMESTAMPTZ,
    ends_at TIMESTAMPTZ,
    created_by VARCHAR(120) NOT NULL,
    created_at TIMESTAMPTZ NOT NULL,
    updated_at TIMESTAMPTZ NOT NULL,
    CONSTRAINT ad_campaigns_status_chk CHECK (status IN ('DRAFT', 'ACTIVE', 'PAUSED')),
    CONSTRAINT ad_campaigns_placement_chk CHECK (placement IN ('LANDING')),
    CONSTRAINT ad_campaigns_frequency_chk CHECK (frequency_mode IN ('EVERY_ROTATION', 'ONCE_PER_SESSION', 'ONCE_EVER', 'MAX_PER_DAY')),
    CONSTRAINT ad_campaigns_display_chk CHECK (display_seconds BETWEEN 3 AND 30),
    CONSTRAINT ad_campaigns_limit_chk CHECK (frequency_limit IS NULL OR frequency_limit BETWEEN 1 AND 100),
    CONSTRAINT ad_campaigns_window_chk CHECK (ends_at IS NULL OR starts_at IS NULL OR ends_at > starts_at)
);

CREATE INDEX ad_campaigns_status_idx ON ad_campaigns (placement, status);

CREATE TABLE ad_daily_stats (
    campaign_id UUID NOT NULL REFERENCES ad_campaigns (id) ON DELETE CASCADE,
    day DATE NOT NULL,
    country VARCHAR(2) NOT NULL,
    impressions BIGINT NOT NULL DEFAULT 0,
    clicks BIGINT NOT NULL DEFAULT 0,
    PRIMARY KEY (campaign_id, day, country)
);

CREATE INDEX ad_daily_stats_day_idx ON ad_daily_stats (day);
