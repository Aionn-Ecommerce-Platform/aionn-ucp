package com.aionn.ucp.adapter.rest.filter;

import com.aionn.ucp.adapter.rest.dto.UcpMessage;
import com.aionn.ucp.adapter.rest.dto.response.UcpErrorResponse;
import com.aionn.ucp.application.UcpProtocolConstants;
import com.aionn.ucp.application.oauth.UcpOAuthApplicationService;
import com.aionn.ucp.application.oauth.UcpOAuthApplicationService.AccessGrant;
import com.aionn.ucp.application.oauth.UcpOAuthScopes;
import com.aionn.ucp.application.oauth.UcpOAuthSettings;
import com.aionn.ucp.application.policy.UcpScopePolicy;
import com.aionn.ucp.infrastructure.config.UcpProperties;
import com.fasterxml.jackson.databind.ObjectMapper;
import jakarta.servlet.FilterChain;
import jakarta.servlet.ServletException;
import jakarta.servlet.http.HttpServletRequest;
import jakarta.servlet.http.HttpServletResponse;
import org.springframework.http.HttpHeaders;
import org.springframework.http.HttpStatus;
import org.springframework.http.MediaType;
import org.springframework.security.authentication.UsernamePasswordAuthenticationToken;
import org.springframework.security.core.authority.SimpleGrantedAuthority;
import org.springframework.security.core.context.SecurityContextHolder;
import org.springframework.stereotype.Component;
import org.springframework.web.filter.OncePerRequestFilter;

import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.Set;

/**
 * Authenticates user identity tokens issued by the identity-linking authorization server
 * ({@code Authorization: Bearer ucpat_...}) on UCP capability endpoints.
 *
 * A valid token authenticates the request as the linked customer and carries the internal
 * permissions mapped from its OAuth scopes; REST endpoints are checked here and MCP tools are
 * checked per call. Failures follow the UCP identity-linking error contract: 401
 * {@code identity_required} or 403 {@code insufficient_scope} with a {@code WWW-Authenticate:
 * Bearer} challenge (RFC 6750 §3) pointing to the protected-resource metadata (RFC 9728).
 * Other bearer tokens (storefront buyer JWTs) are left to {@link UcpBuyerAuthenticationFilter}.
 */
@Component
public class UcpOAuthBearerFilter extends OncePerRequestFilter {

    public static final String ROLE_UCP_OAUTH = "ROLE_UCP_OAUTH";

    private final UcpOAuthApplicationService oauthService;
    private final UcpOAuthSettings settings;
    private final UcpProperties properties;
    private final Map<String, String> platformKeys;
    private final ObjectMapper objectMapper = new ObjectMapper();

    public UcpOAuthBearerFilter(UcpOAuthApplicationService oauthService, UcpProperties properties) {
        this.oauthService = oauthService;
        this.settings = oauthService.settings();
        this.properties = properties;
        this.platformKeys = properties != null ? properties.parsePlatformApiKeys() : Map.of();
    }

    @Override
    protected boolean shouldNotFilter(HttpServletRequest request) {
        String path = pathWithinApplication(request);
        return !path.startsWith("/ucp/") || path.startsWith("/ucp/oauth2/");
    }

    /** Request path without the servlet context path, so deployments under a prefix work. */
    static String pathWithinApplication(HttpServletRequest request) {
        String uri = request.getRequestURI();
        String context = request.getContextPath();
        if (uri != null && context != null && !context.isEmpty() && uri.startsWith(context)) {
            return uri.substring(context.length());
        }
        return uri;
    }

    @Override
    protected void doFilterInternal(HttpServletRequest request, HttpServletResponse response,
            FilterChain filterChain) throws ServletException, IOException {
        String authorization = request.getHeader(HttpHeaders.AUTHORIZATION);
        if (authorization == null || !authorization.regionMatches(true, 0, "Bearer ", 0, 7)) {
            filterChain.doFilter(request, response);
            return;
        }
        String token = authorization.substring(7).trim();
        if (!token.startsWith(UcpOAuthApplicationService.ACCESS_TOKEN_PREFIX)) {
            filterChain.doFilter(request, response); // not ours: storefront buyer JWT
            return;
        }

        Optional<AccessGrant> found = oauthService.authenticate(token);
        if (found.isEmpty()) {
            writeChallenge(request, response, HttpStatus.UNAUTHORIZED, "identity_required",
                    "The access token is invalid, expired or revoked. Re-run identity linking.",
                    "error=\"invalid_token\", error_description=\"The access token is invalid, expired or revoked\"");
            return;
        }
        AccessGrant grant = found.get();

        // A platform that also presents its API key must be the one the token was issued to.
        String apiKey = request.getHeader(UcpAgentAuthenticationFilter.HEADER_API_KEY);
        if (apiKey != null && !apiKey.isBlank()) {
            String platform = lookupPlatform(apiKey.trim());
            if (platform != null && !platform.equals(grant.platformId())) {
                writeChallenge(request, response, HttpStatus.UNAUTHORIZED, "identity_required",
                        "The access token was not issued to this platform.",
                        "error=\"invalid_token\", error_description=\"Token was issued to another client\"");
                return;
            }
        }

        Set<String> required = UcpScopePolicy.requiredScopes(request.getMethod(), pathWithinApplication(request));
        if (!UcpScopePolicy.allows(grant.permissions(), required)) {
            Set<String> scopes = UcpOAuthScopes.scopesGranting(required);
            String scopeParam = scopes.isEmpty() ? "" : ", scope=\"" + String.join(" ", scopes) + "\"";
            writeChallenge(request, response, HttpStatus.FORBIDDEN, "insufficient_scope",
                    scopes.isEmpty()
                            ? "This operation is not available to linked platforms."
                            : "This operation requires scopes: " + String.join(", ", scopes),
                    "error=\"insufficient_scope\"" + scopeParam);
            return;
        }

        var auth = new UsernamePasswordAuthenticationToken(grant.customerId(), null,
                List.of(new SimpleGrantedAuthority(ROLE_UCP_OAUTH)));
        auth.setDetails(grant.clientId());
        SecurityContextHolder.getContext().setAuthentication(auth);
        request.setAttribute(UcpProtocolConstants.ATTR_PLATFORM_ID, grant.platformId());
        // MCP tools enforce their own scopes against this attribute.
        request.setAttribute(UcpProtocolConstants.ATTR_AGENT_PERMISSIONS, grant.permissions());
        filterChain.doFilter(request, response);
    }

    private String lookupPlatform(String candidate) {
        String matched = null;
        byte[] cand = candidate.getBytes(StandardCharsets.UTF_8);
        for (Map.Entry<String, String> e : platformKeys.entrySet()) {
            if (MessageDigest.isEqual(cand, e.getKey().getBytes(StandardCharsets.UTF_8))) {
                matched = e.getValue();
            }
        }
        return matched;
    }

    private void writeChallenge(HttpServletRequest request, HttpServletResponse response, HttpStatus status,
            String code, String message, String errorParams) throws IOException {
        String metadataUrl = settings.protectedResourceMetadataUrl(
                UcpOAuthSettings.resourcePathFor(pathWithinApplication(request)));
        String challenge = "Bearer realm=\"" + settings.issuer() + "\", " + errorParams
                + ", resource_metadata=\"" + metadataUrl + "\"";
        String version = properties != null ? properties.version() : UcpProtocolConstants.VERSION;
        UcpErrorResponse body = UcpErrorResponse.of(version, code, message, UcpMessage.SEVERITY_REQUIRES_BUYER_REVIEW);
        response.setStatus(status.value());
        response.setHeader(HttpHeaders.WWW_AUTHENTICATE, challenge);
        response.setContentType(MediaType.APPLICATION_JSON_VALUE);
        response.setCharacterEncoding("UTF-8");
        response.getWriter().write(objectMapper.writeValueAsString(body));
    }
}
