package com.aionn.ucp.adapter.rest.controller;

import com.aionn.ucp.application.UcpProtocolConstants;
import com.aionn.ucp.application.oauth.UcpOAuthApplicationService;
import com.aionn.ucp.application.oauth.UcpOAuthApplicationService.AuthorizeRequest;
import com.aionn.ucp.application.oauth.UcpOAuthApplicationService.ClientCredentials;
import com.aionn.ucp.application.oauth.UcpOAuthApplicationService.ConsentInfo;
import com.aionn.ucp.application.oauth.UcpOAuthApplicationService.TokenResponse;
import com.aionn.ucp.application.oauth.UcpOAuthApplicationService.ValidatedAuthorization;
import com.aionn.ucp.application.oauth.UcpOAuthClientRegistrationService;
import com.aionn.ucp.application.oauth.UcpOAuthClientRegistrationService.RegisteredClient;
import com.aionn.ucp.application.oauth.UcpOAuthException;
import com.aionn.ucp.application.oauth.UcpOAuthScopes;
import com.aionn.ucp.application.oauth.UcpOAuthSettings;
import com.aionn.ucp.application.port.out.commerce.UserRoleQueryPort;
import com.fasterxml.jackson.annotation.JsonProperty;
import lombok.extern.slf4j.Slf4j;
import org.springframework.beans.factory.ObjectProvider;
import org.springframework.http.CacheControl;
import org.springframework.http.HttpHeaders;
import org.springframework.http.HttpStatus;
import org.springframework.http.MediaType;
import org.springframework.http.ResponseEntity;
import org.springframework.security.core.Authentication;
import org.springframework.security.core.GrantedAuthority;
import org.springframework.util.MultiValueMap;
import org.springframework.web.bind.annotation.ExceptionHandler;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestHeader;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.RestController;

import java.net.URI;
import java.net.URLDecoder;
import java.nio.charset.StandardCharsets;
import java.util.Base64;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;

/**
 * OAuth 2.0 authorization server endpoints for the {@code dev.ucp.common.identity_linking}
 * capability: RFC 8414 metadata (also served at the OIDC discovery alias), RFC 9728
 * protected-resource metadata, the authorization, consent, token (RFC 6749), revocation
 * (RFC 7009) and dynamic client registration (RFC 7591) endpoints.
 */
@Slf4j
@RestController
public class UcpOAuthController {

    private static final Set<String> NON_CUSTOMER_AUTHORITIES = Set.of(
            "ROLE_UCP_PLATFORM", "ROLE_UCP_AGENT", "ROLE_UCP_OAUTH");

    private final UcpOAuthApplicationService oauthService;
    private final UcpOAuthClientRegistrationService registrationService;
    private final UcpOAuthSettings settings;
    private final UserRoleQueryPort userRoleQueryPort;

    public UcpOAuthController(UcpOAuthApplicationService oauthService,
            UcpOAuthClientRegistrationService registrationService,
            ObjectProvider<UserRoleQueryPort> userRoleQueryPort) {
        this.oauthService = oauthService;
        this.registrationService = registrationService;
        this.settings = oauthService.settings();
        this.userRoleQueryPort = userRoleQueryPort != null ? userRoleQueryPort.getIfAvailable() : null;
    }

    // ---------------------------------------------------------------- metadata

    @GetMapping(value = "/.well-known/oauth-authorization-server", produces = MediaType.APPLICATION_JSON_VALUE)
    public Map<String, Object> authorizationServerMetadata() {
        Map<String, Object> m = new LinkedHashMap<>();
        m.put("issuer", settings.issuer());
        m.put("authorization_endpoint", settings.authorizationEndpoint());
        m.put("token_endpoint", settings.tokenEndpoint());
        m.put("revocation_endpoint", settings.revocationEndpoint());
        m.put("registration_endpoint", settings.registrationEndpoint());
        m.put("scopes_supported", UcpOAuthScopes.supported());
        m.put("response_types_supported", List.of("code"));
        m.put("grant_types_supported", List.of("authorization_code", "refresh_token"));
        m.put("code_challenge_methods_supported", List.of("S256"));
        m.put("token_endpoint_auth_methods_supported", List.of("client_secret_basic", "client_secret_post", "none"));
        m.put("revocation_endpoint_auth_methods_supported", List.of("client_secret_basic", "client_secret_post", "none"));
        m.put("authorization_response_iss_parameter_supported", true);
        return m;
    }

    /** OIDC discovery alias of the authorization server metadata (UCP platforms fall back to it on 404). */
    @GetMapping(value = "/.well-known/openid-configuration", produces = MediaType.APPLICATION_JSON_VALUE)
    public Map<String, Object> openIdConfiguration() {
        return authorizationServerMetadata();
    }

    @GetMapping(value = {
            "/.well-known/oauth-protected-resource",
            "/.well-known/oauth-protected-resource/**"}, produces = MediaType.APPLICATION_JSON_VALUE)
    public Map<String, Object> protectedResourceMetadata(jakarta.servlet.http.HttpServletRequest request) {
        // RFC 9728 3.3: `resource` is identical to the identifier the metadata URL was built from: the
        // origin for the root document, origin + path for /.well-known/oauth-protected-resource/<path>.
        String path = request != null ? request.getRequestURI() : null;
        String prefix = "/.well-known/oauth-protected-resource";
        int at = path != null ? path.indexOf(prefix) : -1;
        String resourcePath = at >= 0 ? path.substring(at + prefix.length()) : "";
        if (resourcePath.endsWith("/")) {
            resourcePath = resourcePath.substring(0, resourcePath.length() - 1);
        }
        Map<String, Object> m = new LinkedHashMap<>();
        m.put("resource", settings.issuer() + resourcePath);
        m.put("authorization_servers", List.of(settings.issuer()));
        m.put("scopes_supported", UcpOAuthScopes.supported());
        m.put("bearer_methods_supported", List.of("header"));
        return m;
    }

    // --------------------------------------------- dynamic client registration

    /** RFC 7591 client registration: returns the new client_id (and a one-time secret if confidential). */
    @PostMapping(value = "/ucp/oauth2/register", consumes = MediaType.APPLICATION_JSON_VALUE,
            produces = MediaType.APPLICATION_JSON_VALUE)
    public ResponseEntity<Map<String, Object>> register(@RequestBody(required = false) Map<String, Object> metadata,
            jakarta.servlet.http.HttpServletRequest request) {
        String caller = request != null ? request.getRemoteAddr() : null;
        RegisteredClient c = registrationService.register(metadata, caller);
        Map<String, Object> body = new LinkedHashMap<>();
        body.put("client_id", c.clientId());
        body.put("client_id_issued_at", c.issuedAt().getEpochSecond());
        body.put("client_name", c.clientName());
        body.put("redirect_uris", c.redirectUris());
        body.put("grant_types", c.grantTypes());
        body.put("response_types", c.responseTypes());
        body.put("token_endpoint_auth_method", c.tokenEndpointAuthMethod());
        body.put("scope", c.scope());
        if (c.clientSecret() != null) {
            body.put("client_secret", c.clientSecret());
            body.put("client_secret_expires_at", 0);
        }
        return ResponseEntity.status(HttpStatus.CREATED)
                .cacheControl(CacheControl.noStore())
                .header("Pragma", "no-cache")
                .body(body);
    }

    // --------------------------------------------------- authorization endpoint

    @GetMapping("/ucp/oauth2/authorize")
    public ResponseEntity<?> authorize(@RequestParam MultiValueMap<String, String> query) {
        AuthorizeRequest req = toAuthorizeRequest(query.toSingleValueMap());
        log.info("OAuth authorize request client_id='{}' redirect_uri='{}' response_type='{}' scope='{}' "
                        + "state_length={} pkce_method='{}' challenge_present={} resource='{}'",
                req.clientId(), req.redirectUri(), req.responseType(), req.scope(),
                req.state() == null ? 0 : req.state().length(), req.codeChallengeMethod(),
                req.codeChallenge() != null, query.getFirst("resource"));
        try {
            ValidatedAuthorization validated = oauthService.validate(req);
            log.info("OAuth authorize accepted client_id='{}' scopes={}", req.clientId(), validated.scopes());
        } catch (UcpOAuthException ex) {
            log.warn("OAuth authorize rejected client_id='{}': {} - {}",
                    req.clientId(), ex.getError(), ex.getMessage());
            if (ex.isRedirectable()) {
                return redirect(oauthService.errorRedirect(req.redirectUri(), ex.getError(), ex.getMessage(),
                        req.state()));
            }
            return oauthError(ex);
        }
        // Valid request: hand over to the storefront, where the customer signs in and consents.
        return redirect(oauthService.consentRedirect(query.toSingleValueMap()));
    }

    /** Consent screen data for the storefront. */
    @GetMapping(value = "/ucp/oauth2/consent", produces = MediaType.APPLICATION_JSON_VALUE)
    public ConsentResponse consentInfo(@RequestParam MultiValueMap<String, String> query) {
        ConsentInfo info = oauthService.consentInfo(toAuthorizeRequest(query.toSingleValueMap()));
        return new ConsentResponse(info.clientId(), info.clientName(), info.scopes().stream()
                .map(d -> new ScopeView(d.scope(), d.description()))
                .toList());
    }

    /** The signed-in customer's decision; returns where the browser should go next. */
    @PostMapping(value = "/ucp/oauth2/consent", consumes = MediaType.APPLICATION_JSON_VALUE,
            produces = MediaType.APPLICATION_JSON_VALUE)
    public ResponseEntity<?> consent(@RequestBody Map<String, String> body, Authentication authentication) {
        String customerId = signedInCustomer(authentication);
        if (customerId == null) {
            return oauthError(new UcpOAuthException("login_required",
                    "Sign in with a customer account to authorize this app", 401, false));
        }
        boolean approve = "approve".equals(body.get("decision"));
        String target = oauthService.decide(toAuthorizeRequest(body), customerId, approve);
        return ResponseEntity.ok(Map.of("redirect_to", target));
    }

    // ----------------------------------------------- token / revocation endpoints

    @PostMapping(value = "/ucp/oauth2/token", consumes = MediaType.APPLICATION_FORM_URLENCODED_VALUE,
            produces = MediaType.APPLICATION_JSON_VALUE)
    public ResponseEntity<?> token(@RequestParam MultiValueMap<String, String> form,
            @RequestHeader(value = HttpHeaders.AUTHORIZATION, required = false) String authorization) {
        Map<String, String> params = form.toSingleValueMap();
        TokenResponse t = oauthService.token(credentials(authorization, params), params);
        Map<String, Object> body = new LinkedHashMap<>();
        body.put("access_token", t.accessToken());
        body.put("token_type", "Bearer");
        body.put("expires_in", t.expiresIn());
        if (t.refreshToken() != null) {
            body.put("refresh_token", t.refreshToken());
        }
        body.put("scope", t.scope());
        return ResponseEntity.ok().cacheControl(CacheControl.noStore()).header("Pragma", "no-cache").body(body);
    }

    @PostMapping(value = "/ucp/oauth2/revoke", consumes = MediaType.APPLICATION_FORM_URLENCODED_VALUE)
    public ResponseEntity<Void> revoke(@RequestParam MultiValueMap<String, String> form,
            @RequestHeader(value = HttpHeaders.AUTHORIZATION, required = false) String authorization) {
        Map<String, String> params = form.toSingleValueMap();
        oauthService.revoke(credentials(authorization, params), params.get("token"));
        return ResponseEntity.ok().build();
    }

    @ExceptionHandler(UcpOAuthException.class)
    public ResponseEntity<Map<String, String>> handle(UcpOAuthException ex) {
        log.warn("OAuth endpoint error: {} - {}", ex.getError(), ex.getMessage());
        return oauthError(ex);
    }

    // ---------------------------------------------------------------- helpers

    private String signedInCustomer(Authentication authentication) {
        if (authentication == null || !authentication.isAuthenticated()
                || "anonymousUser".equals(authentication.getPrincipal())) {
            return null;
        }
        String name = authentication.getName();
        if (name == null || name.isBlank() || name.startsWith(UcpProtocolConstants.PLATFORM_PRINCIPAL_PREFIX)) {
            return null;
        }
        for (GrantedAuthority authority : authentication.getAuthorities()) {
            if (NON_CUSTOMER_AUTHORITIES.contains(authority.getAuthority())) {
                return null; // agents and linked platforms cannot grant consent on the user's behalf
            }
        }
        if (userRoleQueryPort != null && !userRoleQueryPort.hasRole(name, "BUYER")) {
            return null;
        }
        return name;
    }

    private static AuthorizeRequest toAuthorizeRequest(Map<String, String> p) {
        return new AuthorizeRequest(p.get("response_type"), p.get("client_id"), p.get("redirect_uri"),
                p.get("scope"), p.get("state"), p.get("code_challenge"), p.get("code_challenge_method"));
    }

    /** client_secret_basic (Authorization: Basic) or client_secret_post / none (form fields). */
    private static ClientCredentials credentials(String authorization, Map<String, String> form) {
        if (authorization != null && authorization.regionMatches(true, 0, "Basic ", 0, 6)) {
            try {
                String decoded = new String(Base64.getDecoder().decode(authorization.substring(6).trim()),
                        StandardCharsets.UTF_8);
                int colon = decoded.indexOf(':');
                if (colon > 0) {
                    return new ClientCredentials(
                            URLDecoder.decode(decoded.substring(0, colon), StandardCharsets.UTF_8),
                            URLDecoder.decode(decoded.substring(colon + 1), StandardCharsets.UTF_8));
                }
            } catch (IllegalArgumentException ignored) {
                // fall through to invalid_client
            }
            throw UcpOAuthException.invalidClient("Malformed Basic credentials");
        }
        return new ClientCredentials(form.get("client_id"), form.get("client_secret"));
    }

    private static ResponseEntity<?> redirect(String location) {
        return ResponseEntity.status(HttpStatus.FOUND).location(URI.create(location)).build();
    }

    private static ResponseEntity<Map<String, String>> oauthError(UcpOAuthException ex) {
        Map<String, String> body = new LinkedHashMap<>();
        body.put("error", ex.getError());
        if (ex.getMessage() != null) {
            body.put("error_description", ex.getMessage());
        }
        ResponseEntity.BodyBuilder builder = ResponseEntity.status(ex.getStatus())
                .cacheControl(CacheControl.noStore())
                .contentType(MediaType.APPLICATION_JSON);
        if (ex.getStatus() == 401 && "invalid_client".equals(ex.getError())) {
            builder.header(HttpHeaders.WWW_AUTHENTICATE, "Basic realm=\"ucp-oauth\"");
        }
        return builder.body(body);
    }

    public record ConsentResponse(
            @JsonProperty("client_id") String clientId,
            @JsonProperty("client_name") String clientName,
            List<ScopeView> scopes) {
    }

    public record ScopeView(String scope, String description) {
    }
}
