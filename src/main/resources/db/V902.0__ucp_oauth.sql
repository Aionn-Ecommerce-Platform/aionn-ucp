-- OAuth 2.0 authorization server for UCP identity linking (Authorization Code + PKCE).
-- Codes and tokens are stored only as SHA-256 hashes; the raw values exist only in transit.

CREATE TABLE ucp_oauth_authorization_codes (
    code_hash       VARCHAR(64)   PRIMARY KEY,
    client_id       VARCHAR(120)  NOT NULL,
    customer_id     VARCHAR(120)  NOT NULL,
    redirect_uri    VARCHAR(1000) NOT NULL,
    scopes          JSONB         NOT NULL,
    code_challenge  VARCHAR(128)  NOT NULL,
    created_at      TIMESTAMPTZ   NOT NULL DEFAULT NOW(),
    expires_at      TIMESTAMPTZ   NOT NULL,
    consumed_at     TIMESTAMPTZ
);

CREATE INDEX idx_ucp_oauth_codes_expires ON ucp_oauth_authorization_codes(expires_at);

CREATE TABLE ucp_oauth_tokens (
    token_hash      VARCHAR(64)   PRIMARY KEY,
    token_type      VARCHAR(10)   NOT NULL,          -- ACCESS | REFRESH
    client_id       VARCHAR(120)  NOT NULL,
    customer_id     VARCHAR(120)  NOT NULL,
    link_id         VARCHAR(80)   NOT NULL REFERENCES ucp_identity_links(link_id),
    scopes          JSONB         NOT NULL,
    refresh_hash    VARCHAR(64),                     -- access tokens: the refresh token they came from
    issued_at       TIMESTAMPTZ   NOT NULL DEFAULT NOW(),
    expires_at      TIMESTAMPTZ   NOT NULL,
    revoked_at      TIMESTAMPTZ
);

CREATE INDEX idx_ucp_oauth_tokens_link ON ucp_oauth_tokens(link_id);
CREATE INDEX idx_ucp_oauth_tokens_refresh ON ucp_oauth_tokens(refresh_hash);
