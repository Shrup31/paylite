--liquibase formatted sql

--changeset merchant-access:004-refresh-activity
ALTER TABLE merchant_access.refresh_tokens
    ADD COLUMN last_activity_at TIMESTAMP WITH TIME ZONE;

-- An upgrade is not a new login. The last known activity is the token issue time.
UPDATE merchant_access.refresh_tokens
SET last_activity_at = issued_at;

ALTER TABLE merchant_access.refresh_tokens
    ALTER COLUMN last_activity_at SET NOT NULL;
