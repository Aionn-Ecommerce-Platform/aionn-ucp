package com.aionn.ucp.application.oauth;

/**
 * OAuth 2.0 protocol error (RFC 6749 §4.1.2.1 / §5.2).
 *
 * {@code redirectable} tells the authorization endpoint whether the error may be sent back to
 * the client's redirect URI. Errors about the client or the redirect URI itself must never be
 * redirected (RFC 6749 §4.1.2.1), to avoid open redirects.
 */
public class UcpOAuthException extends RuntimeException {

    private final String error;
    private final int status;
    private final boolean redirectable;

    public UcpOAuthException(String error, String description, int status, boolean redirectable) {
        super(description);
        this.error = error;
        this.status = status;
        this.redirectable = redirectable;
    }

    public static UcpOAuthException redirectable(String error, String description) {
        return new UcpOAuthException(error, description, 400, true);
    }

    public static UcpOAuthException badRequest(String error, String description) {
        return new UcpOAuthException(error, description, 400, false);
    }

    public static UcpOAuthException invalidClient(String description) {
        return new UcpOAuthException("invalid_client", description, 401, false);
    }

    public String getError() {
        return error;
    }

    public int getStatus() {
        return status;
    }

    public boolean isRedirectable() {
        return redirectable;
    }
}
