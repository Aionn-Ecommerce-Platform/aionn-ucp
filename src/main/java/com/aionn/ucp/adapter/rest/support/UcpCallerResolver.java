package com.aionn.ucp.adapter.rest.support;

import com.aionn.ucp.adapter.rest.dto.identity.UcpIdentityModels.UcpIdentityLinkResponse;
import com.aionn.ucp.application.UcpProtocolConstants;
import com.aionn.ucp.application.port.out.UcpIdentityLinkPort;
import com.aionn.ucp.domain.exception.UcpProtocolException;
import jakarta.servlet.http.HttpServletRequest;
import lombok.RequiredArgsConstructor;
import org.springframework.security.core.Authentication;
import org.springframework.stereotype.Component;

import java.time.Clock;
import java.time.Instant;












@Component
@RequiredArgsConstructor
public class UcpCallerResolver {

    private final UcpIdentityLinkPort identityLinkPort;
    private final Clock clock;


    public String resolveUserId(Authentication authentication, HttpServletRequest request) {
        if (authentication == null || !authentication.isAuthenticated()
                || "anonymousUser".equals(authentication.getPrincipal())) {
            return null;
        }
        String name = authentication.getName();
        if (name == null || name.isBlank() || UcpProtocolConstants.GUEST_PRINCIPAL.equals(name)) {
            // Guest access: no customer; carts and checkouts are owned by a ucp:guest:<id> identity.
            return null;
        }
        if (!name.startsWith(UcpProtocolConstants.PLATFORM_PRINCIPAL_PREFIX)) {
            // Buyer JWT or agent credential: the principal is already the customer.
            return name;
        }
        return resolvePlatformCaller(name, request);
    }

    private String resolvePlatformCaller(String principal, HttpServletRequest request) {
        String platformId = principal.substring(UcpProtocolConstants.PLATFORM_PRINCIPAL_PREFIX.length());
        String subject = request != null ? request.getHeader(UcpProtocolConstants.HEADER_SUBJECT) : null;
        if (subject == null || subject.isBlank()) {
            return principal;
        }
        UcpIdentityLinkResponse link = identityLinkPort
                .findByPlatformAndSubject(platformId, subject.trim())
                .orElseThrow(() -> new UcpProtocolException(403, "identity_link_required",
                        "No identity link exists for platform subject on this platform", "error"));
        if (!"ACTIVE".equalsIgnoreCase(link.status())) {
            throw new UcpProtocolException(403, "identity_link_inactive",
                    "The identity link for this platform subject is not active", "error");
        }
        Instant expiresAt = link.expiresAt();
        if (expiresAt != null && !expiresAt.isAfter(clock.instant())) {
            throw new UcpProtocolException(403, "identity_link_inactive",
                    "The identity link for this platform subject has expired", "error");
        }
        return link.customerId();
    }
}
