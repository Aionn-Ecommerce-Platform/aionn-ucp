package com.aionn.ucp.adapter.rest.filter;

import com.aionn.ucp.application.port.out.commerce.AgentCredentialPort;
import com.aionn.ucp.application.port.out.commerce.UserRoleQueryPort;

import com.aionn.ucp.adapter.rest.dto.response.UcpErrorResponse;
import com.aionn.ucp.adapter.rest.dto.UcpMessage;
import com.aionn.ucp.application.UcpProtocolConstants;
import com.aionn.ucp.application.oauth.UcpOAuthSettings;
import com.aionn.ucp.application.policy.UcpScopePolicy;
import com.aionn.ucp.infrastructure.config.UcpPolicyProperties;
import com.aionn.ucp.infrastructure.config.UcpProperties;
import com.fasterxml.jackson.databind.ObjectMapper;
import jakarta.servlet.FilterChain;
import jakarta.servlet.ServletException;
import jakarta.servlet.http.HttpServletRequest;
import jakarta.servlet.http.HttpServletResponse;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.beans.factory.ObjectProvider;
import org.springframework.beans.factory.annotation.Autowired;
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
import java.util.Set;

@Component
public class UcpAgentAuthenticationFilter extends OncePerRequestFilter {

    public static final String HEADER_API_KEY = "X-UCP-Api-Key";
    public static final String ATTR_PLATFORM_ID = UcpProtocolConstants.ATTR_PLATFORM_ID;
    public static final String ATTR_AGENT_ID = UcpProtocolConstants.ATTR_AGENT_ID;
    public static final String ATTR_AGENT_OWNER_ID = UcpProtocolConstants.ATTR_AGENT_OWNER_ID;
    public static final String ATTR_AGENT_PERMISSIONS = UcpProtocolConstants.ATTR_AGENT_PERMISSIONS;
    public static final String PLATFORM_PRINCIPAL_PREFIX = UcpProtocolConstants.PLATFORM_PRINCIPAL_PREFIX;

    private static final Logger log = LoggerFactory.getLogger(UcpAgentAuthenticationFilter.class);
    private static final String ROLE_UCP_PLATFORM = "ROLE_UCP_PLATFORM";
    private static final String ROLE_UCP_AGENT = "ROLE_UCP_AGENT";
    public static final String ROLE_UCP_GUEST = "ROLE_UCP_GUEST";

    private final Map<String, String> platformKeys; // apiKey -> platformId
    private final ObjectMapper objectMapper = new ObjectMapper();
    private final UcpProperties properties;
    private final AgentCredentialPort agentCredentialPort;
    private final UserRoleQueryPort userRoleQueryPort;
    private boolean guestAccess;

    public UcpAgentAuthenticationFilter(UcpProperties properties) {
        this(properties, (AgentCredentialPort) null, (UserRoleQueryPort) null);
    }

    @Autowired
    public UcpAgentAuthenticationFilter(UcpProperties properties,
            ObjectProvider<AgentCredentialPort> agentCredentialPort,
            ObjectProvider<UserRoleQueryPort> userRoleQueryPort) {
        this(properties,
                agentCredentialPort != null ? agentCredentialPort.getIfAvailable() : null,
                userRoleQueryPort != null ? userRoleQueryPort.getIfAvailable() : null);
    }

    public UcpAgentAuthenticationFilter(UcpProperties properties, AgentCredentialPort agentCredentialPort) {
        this(properties, agentCredentialPort, null);
    }

    public UcpAgentAuthenticationFilter(UcpProperties properties, AgentCredentialPort agentCredentialPort,
            UserRoleQueryPort userRoleQueryPort) {
        this.properties = properties;
        this.platformKeys = properties != null ? properties.parsePlatformApiKeys() : Map.of();
        this.agentCredentialPort = agentCredentialPort;
        this.userRoleQueryPort = userRoleQueryPort;
    }

    @Override
    protected boolean shouldNotFilter(HttpServletRequest request) {
        String path = UcpOAuthBearerFilter.pathWithinApplication(request);
        // Only gate the capability endpoints, not the public discovery document. The OAuth
        // endpoints authenticate clients (token/revoke) or the signed-in customer (consent) themselves.
        return path == null || !path.startsWith("/ucp") || path.startsWith("/ucp/oauth2/");
    }

    @Override
    protected void doFilterInternal(HttpServletRequest request, HttpServletResponse response,
            FilterChain filterChain) throws ServletException, IOException {

        // Discovery is served outside /ucp. Catalog is public by capability policy.
        if (isPublicCatalog(request)) {
            attachPlatformAttributeIfValid(request);
            filterChain.doFilter(request, response);
            return;
        }

        // Neither credential source is wired (tests/standalone): keep the historical
        // pass-through.
        if (platformKeys.isEmpty() && agentCredentialPort == null) {
            filterChain.doFilter(request, response);
            return;
        }

        // Buyer already authenticated; still record a supplied platform key for
        // observability.
        var existing = SecurityContextHolder.getContext().getAuthentication();
        boolean buyerAuthenticated = existing != null && existing.isAuthenticated()
                && !"anonymousUser".equals(existing.getPrincipal());
        if (buyerAuthenticated) {
            attachPlatformAttributeIfValid(request);
            if (!canCompleteCheckout(existing.getName(), request)) {
                writeRoleError(request, response);
                return;
            }
            filterChain.doFilter(request, response);
            return;
        }

        String apiKey = request.getHeader(HEADER_API_KEY);
        if ((apiKey == null || apiKey.isBlank()) && isGuestEligible(request)) {
            bindGuest();
            filterChain.doFilter(request, response);
            return;
        }
        if (apiKey == null || apiKey.isBlank()) {
            writeError(request, response, HttpStatus.UNAUTHORIZED, "signature_missing",
                    "Missing credentials: send header X-UCP-Api-Key with an agent API key (create one at "
                            + "https://tuantranpro.id.vn/account/agent-identities), or authenticate with a "
                            + "buyer session or platform credential.");
            return;
        }

        // Agent identities are the preferred credential source. Platform API keys
        // remain
        // supported for pre-provisioned platform integrations.
        AgentCredentialPort.AgentCredential agent = authenticateAgent(apiKey.trim());
        if (agent != null) {
            Set<String> required = UcpScopePolicy.requiredScopes(
                    request.getMethod(), request.getRequestURI());
            if (!UcpScopePolicy.allows(agent.permissions(), required)) {
                writeScopeError(request, response, required);
                return;
            }
            // Placing an order is buyer-only, and the agent acts as its owner.
            // Admin/staff accounts must not be able to checkout through UCP.
            if (!canCompleteCheckout(agent.ownerId(), request)) {
                writeRoleError(request, response);
                return;
            }
            bindAgent(agent, request);
            filterChain.doFilter(request, response);
            return;
        }

        String platformId = lookupPlatform(apiKey.trim());
        if (platformId == null) {
            log.debug("UCP credential rejected for {}", request.getRequestURI());
            writeError(request, response, HttpStatus.UNAUTHORIZED, "signature_invalid",
                    "Invalid or expired credentials: check X-UCP-Api-Key (agent keys can be recreated at "
                            + "https://tuantranpro.id.vn/account/agent-identities) or your buyer/platform credential.");
            return;
        }
        bindPlatform(platformId, request);
        filterChain.doFilter(request, response);
    }

    /** Applies the guest access policy ({@code aionn.ucp.policy.guest-access}). */
    @Autowired(required = false)
    public void setPolicy(UcpPolicyProperties policy) {
        this.guestAccess = policy != null && policy.guestAccess();
    }

    /**
     * A request with no credential at all may shop as a guest when the policy allows it. A request
     * that presented a bearer token which nothing accepted is NOT downgraded to a guest: it keeps
     * the 401 so a stale or forged token is reported instead of silently ignored. Identity-link
     * management always needs a customer or platform credential.
     */
    private boolean isGuestEligible(HttpServletRequest request) {
        if (!guestAccess) {
            return false;
        }
        String authorization = request.getHeader("Authorization");
        if (authorization != null && !authorization.isBlank()) {
            return false;
        }
        String path = UcpOAuthBearerFilter.pathWithinApplication(request);
        return path != null && (path.equals("/ucp/mcp")
                || path.startsWith("/ucp/v1/carts")
                || path.startsWith("/ucp/v1/checkout-sessions")
                || path.startsWith("/ucp/v1/orders"));
    }

    private static void bindGuest() {
        var auth = new UsernamePasswordAuthenticationToken(
                UcpProtocolConstants.GUEST_PRINCIPAL, null,
                List.of(new SimpleGrantedAuthority(ROLE_UCP_GUEST)));
        SecurityContextHolder.getContext().setAuthentication(auth);
    }

    private boolean isPublicCatalog(HttpServletRequest request) {
        String path = UcpOAuthBearerFilter.pathWithinApplication(request);
        return path != null && (path.startsWith("/ucp/v1/catalog") || path.startsWith("/ucp/catalog")
                || path.startsWith("/ucp/schemas"));
    }

    private AgentCredentialPort.AgentCredential authenticateAgent(String apiKey) {
        if (agentCredentialPort == null) {
            return null;
        }
        try {
            return agentCredentialPort.authenticate(apiKey).orElse(null);
        } catch (RuntimeException ex) {
            log.warn("Agent credential lookup failed: {}", ex.getMessage());
            return null;
        }
    }

    private void bindAgent(AgentCredentialPort.AgentCredential agent, HttpServletRequest request) {
        var auth = new UsernamePasswordAuthenticationToken(
                agent.ownerId(),
                null,
                List.of(new SimpleGrantedAuthority(ROLE_UCP_AGENT)));
        auth.setDetails(agent.agentId());
        SecurityContextHolder.getContext().setAuthentication(auth);
        request.setAttribute(ATTR_AGENT_ID, agent.agentId());
        request.setAttribute(ATTR_AGENT_OWNER_ID, agent.ownerId());
        request.setAttribute(ATTR_AGENT_PERMISSIONS, agent.permissions());
    }

    private void attachPlatformAttributeIfValid(HttpServletRequest request) {
        String apiKey = request.getHeader(HEADER_API_KEY);
        if (apiKey == null || apiKey.isBlank()) {
            return;
        }
        String platformId = lookupPlatform(apiKey.trim());
        if (platformId != null) {
            request.setAttribute(ATTR_PLATFORM_ID, platformId);
        }
    }

    private void bindPlatform(String platformId, HttpServletRequest request) {
        String agent = (String) request.getAttribute(UcpHeaderFilter.ATTR_UCP_AGENT);
        String principal = agent != null && !agent.isBlank() ? agent : platformId;
        var auth = new UsernamePasswordAuthenticationToken(
                PLATFORM_PRINCIPAL_PREFIX + platformId,
                null,
                List.of(new SimpleGrantedAuthority(ROLE_UCP_PLATFORM)));
        auth.setDetails(principal);
        SecurityContextHolder.getContext().setAuthentication(auth);
        request.setAttribute(ATTR_PLATFORM_ID, platformId);
    }




    private String lookupPlatform(String candidate) {
        String matched = null;
        byte[] cand = candidate.getBytes(StandardCharsets.UTF_8);
        for (Map.Entry<String, String> e : platformKeys.entrySet()) {
            byte[] known = e.getKey().getBytes(StandardCharsets.UTF_8);
            if (MessageDigest.isEqual(cand, known)) {
                matched = e.getValue();
            }
        }
        return matched;
    }

    private boolean canCompleteCheckout(String userId, HttpServletRequest request) {
        if (!isCheckoutComplete(request)) {
            return true;
        }
        if (userRoleQueryPort == null) {
            return true;
        }
        return userRoleQueryPort.hasRole(userId, "BUYER");
    }

    private boolean isCheckoutComplete(HttpServletRequest request) {
        String path = request.getRequestURI();
        return path != null
                && "POST".equalsIgnoreCase(request.getMethod())
                && path.startsWith("/ucp/v1/checkout-sessions/")
                && path.endsWith("/complete");
    }

    private void writeRoleError(HttpServletRequest request, HttpServletResponse response) throws IOException {
        writeError(request, response, HttpStatus.FORBIDDEN, "buyer_role_required",
                "Checkout completion requires a buyer account");
    }

    private void writeScopeError(HttpServletRequest request, HttpServletResponse response, Set<String> required)
            throws IOException {
        String version = properties != null ? properties.version() : UcpProtocolConstants.VERSION;
        String scopes = String.join(" ", required);
        UcpErrorResponse error = UcpErrorResponse.of(version, "insufficient_scope",
                "Agent credential is missing a required scope: " + scopes,
                UcpMessage.SEVERITY_UNRECOVERABLE);
        response.setStatus(HttpStatus.FORBIDDEN.value());
        writeOAuthChallenge(request, response, "error=\"insufficient_scope\"");
        response.setContentType(MediaType.APPLICATION_JSON_VALUE);
        response.setCharacterEncoding("UTF-8");
        response.getWriter().write(objectMapper.writeValueAsString(error));
    }

    private void writeError(HttpServletRequest request, HttpServletResponse response, HttpStatus status,
            String code, String message)
            throws IOException {
        String version = properties != null ? properties.version() : UcpProtocolConstants.VERSION;
        UcpErrorResponse error = UcpErrorResponse.of(version, code, message, UcpMessage.SEVERITY_UNRECOVERABLE);
        response.setStatus(status.value());
        if (status == HttpStatus.UNAUTHORIZED) {
            // MCP clients discover the authorization server through this challenge (RFC 9728).
            writeOAuthChallenge(request, response, "signature_invalid".equals(code) ? "error=\"invalid_token\"" : null);
        }
        response.setContentType(MediaType.APPLICATION_JSON_VALUE);
        response.setCharacterEncoding("UTF-8");
        response.getWriter().write(objectMapper.writeValueAsString(error));
    }

    /**
     * Adds the RFC 6750 / RFC 9728 {@code resource_metadata} parameter so OAuth-capable MCP
     * clients know where to fetch protected-resource metadata and start identity linking.
     */
    private void writeOAuthChallenge(HttpServletRequest request, HttpServletResponse response, String errorParam) {
        String issuer = UcpOAuthSettings.originOf(properties != null ? properties.restEndpoint() : null);
        StringBuilder challenge = new StringBuilder("Bearer");
        if (errorParam != null && !errorParam.isBlank()) {
            challenge.append(' ').append(errorParam);
        }
        if (!issuer.isEmpty()) {
            if (challenge.indexOf("=") >= 0) {
                challenge.append(',');
            }
            challenge.append(" realm=\"").append(issuer).append('"')
                    .append(", resource_metadata=\"").append(issuer)
                    .append("/.well-known/oauth-protected-resource")
                    .append(UcpOAuthSettings.resourcePathFor(UcpOAuthBearerFilter.pathWithinApplication(request)))
                    .append('"');
        }
        response.setHeader("WWW-Authenticate", challenge.toString());
    }
}
