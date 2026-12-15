package com.aionn.ucp.adapter.rest.filter;

import com.aionn.ucp.infrastructure.config.UcpMetricsProperties;
import jakarta.servlet.FilterChain;
import org.junit.jupiter.api.Test;
import org.springframework.mock.web.MockHttpServletRequest;
import org.springframework.mock.web.MockHttpServletResponse;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;

class UcpMetricsAccessFilterTest {

    @Test
    void rejectsPrometheusRequestWithoutConfiguredToken() throws Exception {
        UcpMetricsAccessFilter filter = new UcpMetricsAccessFilter(new UcpMetricsProperties(""));
        MockHttpServletRequest request = new MockHttpServletRequest("GET", "/actuator/prometheus");
        request.addHeader(UcpMetricsAccessFilter.HEADER, "secret");
        MockHttpServletResponse response = new MockHttpServletResponse();
        FilterChain chain = mock(FilterChain.class);

        filter.doFilter(request, response, chain);

        assertThat(response.getStatus()).isEqualTo(401);
        verify(chain, never()).doFilter(request, response);
    }

    @Test
    void rejectsPrometheusRequestWithWrongToken() throws Exception {
        UcpMetricsAccessFilter filter = new UcpMetricsAccessFilter(new UcpMetricsProperties("secret"));
        MockHttpServletRequest request = new MockHttpServletRequest("GET", "/actuator/prometheus");
        request.addHeader(UcpMetricsAccessFilter.HEADER, "wrong");
        MockHttpServletResponse response = new MockHttpServletResponse();
        FilterChain chain = mock(FilterChain.class);

        filter.doFilter(request, response, chain);

        assertThat(response.getStatus()).isEqualTo(401);
        verify(chain, never()).doFilter(request, response);
    }

    @Test
    void allowsPrometheusRequestWithMatchingToken() throws Exception {
        UcpMetricsAccessFilter filter = new UcpMetricsAccessFilter(new UcpMetricsProperties("secret"));
        MockHttpServletRequest request = new MockHttpServletRequest("GET", "/actuator/prometheus");
        request.addHeader(UcpMetricsAccessFilter.HEADER, "secret");
        MockHttpServletResponse response = new MockHttpServletResponse();
        FilterChain chain = mock(FilterChain.class);

        filter.doFilter(request, response, chain);

        assertThat(response.getStatus()).isEqualTo(200);
        verify(chain).doFilter(request, response);
    }

    @Test
    void ignoresOtherEndpoints() throws Exception {
        UcpMetricsAccessFilter filter = new UcpMetricsAccessFilter(new UcpMetricsProperties(""));
        MockHttpServletRequest request = new MockHttpServletRequest("GET", "/actuator/health/readiness");
        MockHttpServletResponse response = new MockHttpServletResponse();
        FilterChain chain = mock(FilterChain.class);

        filter.doFilter(request, response, chain);

        verify(chain).doFilter(request, response);
    }
}
