-- Onboarding approval (REQ-023). Existing and system-created rows are APPROVED by default;
-- only self-registration writes PENDING.
ALTER TABLE restaurant
    ADD COLUMN approval_status  text NOT NULL DEFAULT 'APPROVED',
    ADD COLUMN rejection_reason text,
    ADD COLUMN reviewed_at      timestamptz,
    ADD CONSTRAINT ck_restaurant_approval CHECK (approval_status IN ('PENDING', 'APPROVED', 'REJECTED'));

ALTER TABLE rider
    ADD COLUMN approval_status  text NOT NULL DEFAULT 'APPROVED',
    ADD COLUMN rejection_reason text,
    ADD COLUMN reviewed_at      timestamptz,
    ADD COLUMN phone            text,
    ADD CONSTRAINT ck_rider_approval CHECK (approval_status IN ('PENDING', 'APPROVED', 'REJECTED'));
