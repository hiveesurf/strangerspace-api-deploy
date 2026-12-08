-- Businesses asking to put a banner on the site. Contact details are personal data: kept only for follow-up,
-- visible to administrators, and removed when an administrator deletes the request.
CREATE TABLE ad_inquiries (
    id UUID PRIMARY KEY,
    contact_name VARCHAR(80) NOT NULL,
    company_name VARCHAR(120) NOT NULL,
    logo_key VARCHAR(80) NOT NULL,
    description VARCHAR(2000) NOT NULL,
    phone VARCHAR(32) NOT NULL,
    email VARCHAR(254) NOT NULL,
    status VARCHAR(16) NOT NULL,
    created_at TIMESTAMPTZ NOT NULL,
    updated_at TIMESTAMPTZ NOT NULL,
    CONSTRAINT ad_inquiries_status_chk CHECK (status IN ('NEW', 'CONTACTED', 'CLOSED'))
);

CREATE INDEX ad_inquiries_created_idx ON ad_inquiries (created_at DESC);
