package com.aionn.ucp.adapter.rest.filter;

import com.aionn.ucp.infrastructure.config.UcpMetricsProperties;
import jakarta.servlet.FilterChain;
import jakarta.servlet.ServletException;
import jakarta.servlet.http.HttpServletRequest;
import jakarta.servlet.http.HttpServletResponse;
import lombok.RequiredArgsConstructor;
import org.springframework.core.Ordered;
import org.springframework.core.annotation.Order;
import org.springframework.stereotype.Component;
import org.springframework.web.filter.OncePerRequestFilter;
import org.springframework.web.util.UrlPathHelper;

import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;

/**
 * Requires {@code X-Metrics-Token} for the Prometheus actuator endpoint so the
 * scrape surface is not publicly readable.
 */
@Component
@Order(Ordered.HIGHEST_PRECEDENCE + 10)
@RequiredArgsConstructor
public class UcpMetricsAccessFilter extends OncePerRequestFilter {

    public static final String HEADER = "X-Metrics-Token";
    private static final String PROMETHEUS_PATH = "/actuator/prometheus";
    private static final String EXAMPLE_TOKEN = "change-me";
    private static final UrlPathHelper PATH_HELPER = UrlPathHelper.defaultInstance;

    private final UcpMetricsProperties properties;

    @Override
    protected boolean shouldNotFilter(HttpServletRequest request) {
        String path = PATH_HELPER.getPathWithinApplication(request);
        return !PROMETHEUS_PATH.equals(path);
    }

    @Override
    protected void doFilterInternal(HttpServletRequest request, HttpServletResponse response,
            FilterChain filterChain) throws ServletException, IOException {
        String expected = properties.scrapeToken();
        String actual = request.getHeader(HEADER);
        if (!isUsable(expected) || actual == null
                || !MessageDigest.isEqual(expected.getBytes(StandardCharsets.UTF_8),
                        actual.getBytes(StandardCharsets.UTF_8))) {
            response.setStatus(HttpServletResponse.SC_UNAUTHORIZED);
            return;
        }
        filterChain.doFilter(request, response);
    }

    private static boolean isUsable(String token) {
        return token != null && !token.isBlank() && !EXAMPLE_TOKEN.equals(token);
    }
}
