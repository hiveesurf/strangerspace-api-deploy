-- Durable Connect Again bonds and Bridge Room metadata.
-- Guest bearer secrets are never stored here; only opaque bond ids and hashed invite tokens.

CREATE TABLE bond_identities (
    id VARCHAR(40) PRIMARY KEY,
    secret_hash VARCHAR(64) NOT NULL,
    created_at TIMESTAMPTZ NOT NULL,
    last_seen_at TIMESTAMPTZ NOT NULL
);

CREATE TABLE connections (
    id VARCHAR(40) PRIMARY KEY,
    bond_low VARCHAR(40) NOT NULL REFERENCES bond_identities (id),
    bond_high VARCHAR(40) NOT NULL REFERENCES bond_identities (id),
    label_low VARCHAR(80) NOT NULL DEFAULT '',
    label_high VARCHAR(80) NOT NULL DEFAULT '',
    created_at TIMESTAMPTZ NOT NULL,
    removed_at TIMESTAMPTZ,
    removed_by VARCHAR(40),
    CONSTRAINT connections_pair_chk CHECK (bond_low < bond_high),
    CONSTRAINT connections_pair_uniq UNIQUE (bond_low, bond_high)
);

CREATE INDEX connections_bond_low_idx ON connections (bond_low) WHERE removed_at IS NULL;
CREATE INDEX connections_bond_high_idx ON connections (bond_high) WHERE removed_at IS NULL;

CREATE TABLE reconnect_invites (
    id VARCHAR(40) PRIMARY KEY,
    connection_id VARCHAR(40) NOT NULL REFERENCES connections (id),
    from_bond VARCHAR(40) NOT NULL REFERENCES bond_identities (id),
    to_bond VARCHAR(40) NOT NULL REFERENCES bond_identities (id),
    status VARCHAR(20) NOT NULL,
    room_id VARCHAR(40),
    created_at TIMESTAMPTZ NOT NULL,
    expires_at TIMESTAMPTZ NOT NULL,
    resolved_at TIMESTAMPTZ,
    CONSTRAINT reconnect_invites_status_chk CHECK (status IN (
        'PENDING', 'ACCEPTED', 'DECLINED', 'CANCELLED', 'EXPIRED'
    ))
);

CREATE INDEX reconnect_invites_to_pending_idx
    ON reconnect_invites (to_bond, expires_at)
    WHERE status = 'PENDING';

CREATE TABLE bridge_rooms (
    id VARCHAR(40) PRIMARY KEY,
    connection_id VARCHAR(40) NOT NULL REFERENCES connections (id),
    status VARCHAR(24) NOT NULL,
    requested_by VARCHAR(40) NOT NULL REFERENCES bond_identities (id),
    call_room_id VARCHAR(40),
    created_at TIMESTAMPTZ NOT NULL,
    expires_at TIMESTAMPTZ NOT NULL,
    closed_at TIMESTAMPTZ,
    CONSTRAINT bridge_rooms_status_chk CHECK (status IN (
        'PENDING_ACCEPT', 'OPEN', 'CLOSED', 'DECLINED', 'EXPIRED', 'CANCELLED'
    ))
);

CREATE INDEX bridge_rooms_connection_idx ON bridge_rooms (connection_id, created_at DESC);

CREATE TABLE bridge_friend_invites (
    id VARCHAR(40) PRIMARY KEY,
    bridge_id VARCHAR(40) NOT NULL REFERENCES bridge_rooms (id),
    from_bond VARCHAR(40) NOT NULL REFERENCES bond_identities (id),
    token_hash VARCHAR(64) NOT NULL UNIQUE,
    status VARCHAR(20) NOT NULL,
    used_by_bond VARCHAR(40) REFERENCES bond_identities (id),
    created_at TIMESTAMPTZ NOT NULL,
    expires_at TIMESTAMPTZ NOT NULL,
    resolved_at TIMESTAMPTZ,
    CONSTRAINT bridge_friend_invites_status_chk CHECK (status IN (
        'OPEN', 'USED', 'REVOKED', 'EXPIRED'
    ))
);

CREATE INDEX bridge_friend_invites_bridge_idx ON bridge_friend_invites (bridge_id);
