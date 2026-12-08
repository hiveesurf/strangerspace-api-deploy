-- Coarse signup geography (no raw IPs) and login events for admin retention analytics.

ALTER TABLE user_accounts
    ADD COLUMN IF NOT EXISTS country VARCHAR(8),
    ADD COLUMN IF NOT EXISTS region VARCHAR(64),
    ADD COLUMN IF NOT EXISTS city VARCHAR(120),
    ADD COLUMN IF NOT EXISTS login_count BIGINT NOT NULL DEFAULT 0;

CREATE INDEX IF NOT EXISTS user_accounts_country_idx ON user_accounts (country);
CREATE INDEX IF NOT EXISTS user_accounts_created_idx ON user_accounts (created_at);
CREATE INDEX IF NOT EXISTS user_accounts_last_login_idx ON user_accounts (last_login_at);

CREATE TABLE user_login_events (
    id BIGSERIAL PRIMARY KEY,
    user_id VARCHAR(40) NOT NULL REFERENCES user_accounts (id) ON DELETE CASCADE,
    logged_in_at TIMESTAMPTZ NOT NULL,
    day DATE NOT NULL,
    country VARCHAR(8),
    region VARCHAR(64),
    city VARCHAR(120),
    is_signup BOOLEAN NOT NULL DEFAULT FALSE
);

CREATE INDEX user_login_events_day_idx ON user_login_events (day);
CREATE INDEX user_login_events_user_day_idx ON user_login_events (user_id, day);
CREATE INDEX user_login_events_country_day_idx ON user_login_events (country, day);
