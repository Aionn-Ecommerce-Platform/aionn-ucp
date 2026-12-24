package com.aionn.ucp.adapter.rest.filter;

import com.aionn.ucp.infrastructure.integration.aionn.AionnCommerceClient;
import com.aionn.ucp.infrastructure.integration.aionn.AionnCommerceClient.AuthUser;
import com.aionn.ucp.infrastructure.security.HmacBuyerTokenVerifier;
import jakarta.servlet.FilterChain;
import jakarta.servlet.ServletException;
import jakarta.servlet.http.HttpServletRequest;
import jakarta.servlet.http.HttpServletResponse;
import org.springframework.beans.factory.ObjectProvider;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.http.HttpHeaders;
import org.springframework.security.authentication.UsernamePasswordAuthenticationToken;
import org.springframework.security.core.authority.SimpleGrantedAuthority;
import org.springframework.security.core.context.SecurityContextHolder;
import org.springframework.stereotype.Component;
import org.springframework.web.filter.OncePerRequestFilter;

import java.io.IOException;
import java.util.Optional;

@Component
public class UcpBuyerAuthenticationFilter extends OncePerRequestFilter {

    private final AionnCommerceClient commerceClient;
    private final HmacBuyerTokenVerifier tokenVerifier;

    public UcpBuyerAuthenticationFilter(AionnCommerceClient commerceClient) {
        this(commerceClient, (HmacBuyerTokenVerifier) null);
    }

    @Autowired
    public UcpBuyerAuthenticationFilter(AionnCommerceClient commerceClient,
            ObjectProvider<HmacBuyerTokenVerifier> tokenVerifier) {
        this(commerceClient, tokenVerifier != null ? tokenVerifier.getIfAvailable() : null);
    }

    public UcpBuyerAuthenticationFilter(AionnCommerceClient commerceClient, HmacBuyerTokenVerifier tokenVerifier) {
        this.commerceClient = commerceClient;
        this.tokenVerifier = tokenVerifier;
    }

    @Override
    protected boolean shouldNotFilter(HttpServletRequest request) {
        String path = UcpOAuthBearerFilter.pathWithinApplication(request);
        return path == null || (!path.startsWith("/ucp/")
                && !"/.well-known/ucp".equals(path));
    }

    @Override
    protected void doFilterInternal(HttpServletRequest request, HttpServletResponse response,
            FilterChain filterChain) throws ServletException, IOException {
        String authorization = request.getHeader(HttpHeaders.AUTHORIZATION);
        if (authorization != null && authorization.startsWith("Bearer ")
                && SecurityContextHolder.getContext().getAuthentication() == null) {
            resolveBuyer(authorization).ifPresent(user -> {
                var authorities = user.roleSet().stream()
                        .map(SimpleGrantedAuthority::new)
                        .toList();
                var authentication = new UsernamePasswordAuthenticationToken(
                        user.userId(), null, authorities);
                SecurityContextHolder.getContext().setAuthentication(authentication);
            });
        }
        filterChain.doFilter(request, response);
    }

    private Optional<AuthUser> resolveBuyer(String authorization) {
        // Verify the storefront JWT locally when the shared secret is configured; otherwise ask
        // the commerce service (deployments where it validates the bearer token itself).
        if (tokenVerifier != null && tokenVerifier.isEnabled()) {
            return tokenVerifier.verify(authorization);
        }
        return commerceClient.authenticateBuyer(authorization);
    }
}
