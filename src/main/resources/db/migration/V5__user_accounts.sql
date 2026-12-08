-- Google-signed-in accounts for Connections / Connect Again / Bridge Rooms.
-- Meet, Live, and Voice remain guest-only and do not require these rows.

CREATE TABLE user_accounts (
    id VARCHAR(40) PRIMARY KEY,
    google_sub VARCHAR(128) NOT NULL,
    email VARCHAR(320),
    email_verified BOOLEAN NOT NULL DEFAULT FALSE,
    display_name VARCHAR(120),
    avatar_url VARCHAR(500),
    bond_id VARCHAR(40) NOT NULL REFERENCES bond_identities (id),
    created_at TIMESTAMPTZ NOT NULL,
    last_login_at TIMESTAMPTZ NOT NULL,
    CONSTRAINT user_accounts_google_sub_uniq UNIQUE (google_sub)
);

CREATE INDEX user_accounts_bond_idx ON user_accounts (bond_id);
CREATE INDEX user_accounts_email_idx ON user_accounts (email);

CREATE TABLE user_sessions (
    id VARCHAR(40) PRIMARY KEY,
    user_id VARCHAR(40) NOT NULL REFERENCES user_accounts (id) ON DELETE CASCADE,
    secret_hash VARCHAR(64) NOT NULL,
    created_at TIMESTAMPTZ NOT NULL,
    expires_at TIMESTAMPTZ NOT NULL
);

CREATE INDEX user_sessions_user_idx ON user_sessions (user_id);
CREATE INDEX user_sessions_expires_idx ON user_sessions (expires_at);
