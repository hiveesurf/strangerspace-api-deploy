-- Persistent operational records only.
-- Chat transcripts, media tokens, guest bearer tokens, and passwords are intentionally absent.

CREATE TABLE abuse_reports (
    id UUID PRIMARY KEY,
    reporter_subject_ref VARCHAR(64) NOT NULL,
    target_subject_ref VARCHAR(64) NOT NULL,
    report_type VARCHAR(32) NOT NULL,
    reason_code VARCHAR(32) NOT NULL,
    room_ref VARCHAR(64),
    stream_ref VARCHAR(64),
    created_at TIMESTAMPTZ NOT NULL,
    status VARCHAR(32) NOT NULL,
    reviewer_reference VARCHAR(120),
    reviewer_notes VARCHAR(1000),
    resolution_code VARCHAR(32),
    resolved_at TIMESTAMPTZ,
    CONSTRAINT abuse_reports_type_chk CHECK (report_type IN ('CALL', 'STREAM', 'COMMENT')),
    CONSTRAINT abuse_reports_reason_chk CHECK (reason_code IN (
        'HARASSMENT', 'THREATS', 'SEXUAL_MISCONDUCT', 'SUSPECTED_MINOR',
        'SPAM_OR_SCAM', 'IMPERSONATION', 'ILLEGAL_CONTENT', 'OTHER'
    )),
    CONSTRAINT abuse_reports_status_chk CHECK (status IN ('OPEN', 'IN_REVIEW', 'RESOLVED', 'DISMISSED')),
    CONSTRAINT abuse_reports_no_self CHECK (reporter_subject_ref <> target_subject_ref)
);

CREATE INDEX abuse_reports_status_created_idx ON abuse_reports (status, created_at DESC);
CREATE INDEX abuse_reports_target_idx ON abuse_reports (target_subject_ref);

CREATE TABLE moderation_actions (
    id UUID PRIMARY KEY,
    subject_ref VARCHAR(64) NOT NULL,
    action_type VARCHAR(40) NOT NULL,
    reason_code VARCHAR(40) NOT NULL,
    source_report_id UUID REFERENCES abuse_reports (id),
    issued_at TIMESTAMPTZ NOT NULL,
    expires_at TIMESTAMPTZ,
    issued_by VARCHAR(120),
    status VARCHAR(32) NOT NULL,
    notes VARCHAR(1000),
    CONSTRAINT moderation_actions_type_chk CHECK (action_type IN (
        'WARNING', 'TEMPORARY_RESTRICTION', 'BROADCAST_SUSPENSION', 'PERMANENT_RESTRICTION'
    )),
    CONSTRAINT moderation_actions_status_chk CHECK (status IN ('ACTIVE', 'EXPIRED', 'REVOKED'))
);

CREATE INDEX moderation_actions_subject_idx ON moderation_actions (subject_ref, status);

CREATE TABLE admin_users (
    id UUID PRIMARY KEY,
    username VARCHAR(80) NOT NULL UNIQUE,
    password_hash VARCHAR(120) NOT NULL,
    role VARCHAR(32) NOT NULL,
    status VARCHAR(32) NOT NULL,
    totp_secret VARCHAR(80),
    created_at TIMESTAMPTZ NOT NULL,
    last_login_at TIMESTAMPTZ,
    CONSTRAINT admin_users_role_chk CHECK (role IN ('ADMIN', 'MODERATOR')),
    CONSTRAINT admin_users_status_chk CHECK (status IN ('ACTIVE', 'DISABLED'))
);

CREATE TABLE audit_events (
    id UUID PRIMARY KEY,
    actor_reference VARCHAR(120) NOT NULL,
    action VARCHAR(80) NOT NULL,
    target_reference VARCHAR(120),
    occurred_at TIMESTAMPTZ NOT NULL,
    correlation_id VARCHAR(64),
    metadata VARCHAR(1000)
);

CREATE INDEX audit_events_occurred_idx ON audit_events (occurred_at DESC);
