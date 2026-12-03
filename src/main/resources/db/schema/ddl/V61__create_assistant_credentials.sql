-- Siri hands-free mode: one row per device credential (backend AssistantCredentialEntity).
-- The iOS app keeps a rotating refresh token in its Keychain and trades it for 10-minute assistant
-- access tokens. Only SHA-256 hex hashes of refresh tokens are stored.
-- A credential lives only as long as the Clerk session that enrolled it (clerk_session_id): the
-- session.ended / removed / revoked webhooks revoke it. Rows are hard-deleted on account deletion.

SET LOCAL lock_timeout = '5s';

CREATE TABLE assistant_credentials (
    id                  VARCHAR(60)  PRIMARY KEY,
    user_id             VARCHAR(60)  NOT NULL REFERENCES users (id),
    clerk_session_id    VARCHAR(100) NOT NULL,
    installation_id     VARCHAR(100) NOT NULL,
    device_name         VARCHAR(100),
    platform            VARCHAR(10)  NOT NULL,
    scopes              VARCHAR(200) NOT NULL,
    refresh_token_hash  VARCHAR(64)  NOT NULL,
    previous_token_hash VARCHAR(64),
    rotated_at          TIMESTAMPTZ,
    expires_at          TIMESTAMPTZ  NOT NULL,
    last_used_at        TIMESTAMPTZ,
    revoked_at          TIMESTAMPTZ,
    revoked_reason      VARCHAR(30),
    created_at          TIMESTAMPTZ  NOT NULL,
    updated_at          TIMESTAMPTZ  NOT NULL,
    is_deleted          BOOLEAN      NOT NULL DEFAULT FALSE,
    version             INTEGER      NOT NULL DEFAULT 0,
    CONSTRAINT chk_assistant_credentials_platform CHECK (platform IN ('ios')),
    CONSTRAINT chk_assistant_credentials_refresh_hash CHECK (refresh_token_hash ~ '^[0-9a-f]{64}$'),
    CONSTRAINT chk_assistant_credentials_previous_hash
        CHECK (previous_token_hash IS NULL OR previous_token_hash ~ '^[0-9a-f]{64}$'),
    CONSTRAINT chk_assistant_credentials_revoked
        CHECK ((revoked_at IS NULL) = (revoked_reason IS NULL)),
    CONSTRAINT chk_assistant_credentials_revoked_reason CHECK (revoked_reason IS NULL OR revoked_reason IN
        ('replaced', 'limit', 'signed_out', 'user_removed', 'session_ended', 'reuse_detected'))
);

-- Token lookups on every refresh / revoke.
CREATE UNIQUE INDEX uq_assistant_credentials_refresh_hash ON assistant_credentials (refresh_token_hash);
CREATE INDEX idx_assistant_credentials_previous_hash
    ON assistant_credentials (previous_token_hash) WHERE previous_token_hash IS NOT NULL;
-- Session webhooks revoke by Clerk session.
CREATE INDEX idx_assistant_credentials_clerk_session
    ON assistant_credentials (clerk_session_id) WHERE revoked_at IS NULL;
CREATE INDEX idx_assistant_credentials_user_id ON assistant_credentials (user_id);
-- One live credential per app install per user (enroll replaces the old one).
CREATE UNIQUE INDEX uq_assistant_credentials_active_install
    ON assistant_credentials (user_id, installation_id) WHERE revoked_at IS NULL AND NOT is_deleted;

COMMENT ON TABLE assistant_credentials IS 'Siri device credentials: rotating refresh tokens (hashed) tied to a Clerk session';
COMMENT ON COLUMN assistant_credentials.refresh_token_hash IS 'Hex SHA-256 of the current refresh token';
COMMENT ON COLUMN assistant_credentials.previous_token_hash IS 'Hex SHA-256 of the token the last rotation replaced; accepted for the grace window after rotated_at';
COMMENT ON COLUMN assistant_credentials.expires_at IS 'Sliding expiry: moved forward on every refresh';
