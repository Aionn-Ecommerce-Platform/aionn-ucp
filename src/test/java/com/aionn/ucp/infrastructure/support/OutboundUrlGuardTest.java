package com.aionn.ucp.infrastructure.support;

import org.junit.jupiter.api.Test;

import static org.assertj.core.api.Assertions.assertThat;

class OutboundUrlGuardTest {

    @Test
    void refusesInternalAndMalformedDestinationsByDefault() {
        assertThat(OutboundUrlGuard.isSafe("http://localhost:8284/hook", false)).isFalse();
        assertThat(OutboundUrlGuard.isSafe("http://host.docker.internal:8284/hook", false)).isFalse();
        assertThat(OutboundUrlGuard.isSafe("http://127.0.0.1/hook", false)).isFalse();
        assertThat(OutboundUrlGuard.isSafe("http://10.1.2.3/hook", false)).isFalse();
        assertThat(OutboundUrlGuard.isSafe("http://172.20.0.5/hook", false)).isFalse();
        assertThat(OutboundUrlGuard.isSafe("http://192.168.0.1/hook", false)).isFalse();
        assertThat(OutboundUrlGuard.isSafe("http://169.254.169.254/latest", false)).isFalse();
        assertThat(OutboundUrlGuard.isSafe("http://[::1]/hook", false)).isFalse();
        assertThat(OutboundUrlGuard.isSafe("http://[fd00::1]/hook", false)).isFalse();
        assertThat(OutboundUrlGuard.isSafe("ftp://example.com/file", false)).isFalse();
        assertThat(OutboundUrlGuard.isSafe("://broken", false)).isFalse();
        assertThat(OutboundUrlGuard.isSafe("", false)).isFalse();
        assertThat(OutboundUrlGuard.isSafe(null, false)).isFalse();
    }

    @Test
    void localBenchMayReachInternalHostsButStillOnlyOverHttp() {
        assertThat(OutboundUrlGuard.isSafe("http://host.docker.internal:8285/profiles/agent.json", true)).isTrue();
        assertThat(OutboundUrlGuard.isSafe("http://localhost:8284/hook", true)).isTrue();
        assertThat(OutboundUrlGuard.isSafe("file:///etc/passwd", true)).isFalse();
        assertThat(OutboundUrlGuard.isSafe("http:///no-host", true)).isFalse();
    }
}
