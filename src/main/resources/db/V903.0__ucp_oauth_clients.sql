-- OAuth clients created at runtime through Dynamic Client Registration (RFC 7591).
-- Clients configured statically through UCP_OAUTH_CLIENTS stay in configuration; this table
-- only holds self-registered clients. Confidential client secrets are stored as SHA-256 hashes.

CREATE TABLE ucp_oauth_clients (
    client_id                  VARCHAR(120)  PRIMARY KEY,
    client_name                VARCHAR(200)  NOT NULL,
    platform_id                VARCHAR(120)  NOT NULL,
    client_secret_sha256       VARCHAR(64),
    token_endpoint_auth_method VARCHAR(40)   NOT NULL,
    redirect_uris              JSONB         NOT NULL,
    allowed_scopes             JSONB,
    created_at                 TIMESTAMPTZ   NOT NULL DEFAULT NOW()
);

CREATE INDEX idx_ucp_oauth_clients_platform ON ucp_oauth_clients(platform_id);
