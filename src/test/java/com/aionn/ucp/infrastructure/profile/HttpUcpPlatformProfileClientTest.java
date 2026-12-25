package com.aionn.ucp.infrastructure.profile;

import com.aionn.ucp.application.port.out.UcpPlatformProfilePort;
import com.fasterxml.jackson.databind.ObjectMapper;
import java.time.Clock;
import java.time.Duration;
import java.time.Instant;
import java.time.ZoneOffset;
import java.util.Optional;
import java.util.concurrent.atomic.AtomicReference;
import org.junit.jupiter.api.Test;
import org.springframework.http.HttpMethod;
import org.springframework.http.HttpStatus;
import org.springframework.http.MediaType;
import org.springframework.test.web.client.MockRestServiceServer;
import org.springframework.web.client.RestClient;

import static org.assertj.core.api.Assertions.assertThat;
import static org.springframework.test.web.client.match.MockRestRequestMatchers.method;
import static org.springframework.test.web.client.match.MockRestRequestMatchers.requestTo;
import static org.springframework.test.web.client.response.MockRestResponseCreators.withStatus;
import static org.springframework.test.web.client.response.MockRestResponseCreators.withSuccess;

class HttpUcpPlatformProfileClientTest {

    private static final String PROFILE_URL = "http://localhost:8285/profiles/agent.json";
    private static final String PROFILE = """
            {"ucp": {"version": "2026-08-25", "capabilities": {
              "dev.ucp.shopping.checkout": [{"version": "2026-08-25"}],
              "dev.ucp.shopping.order": [{"version": "2026-08-25",
                "config": {"webhook_url": "http://localhost:8284/events/order"}}]}}}
            """;

    private final ObjectMapper mapper = new ObjectMapper();

    private static final class MutableClock extends Clock {
        private final AtomicReference<Instant> now = new AtomicReference<>(Instant.parse("2026-12-25T00:00:00Z"));

        @Override
        public ZoneOffset getZone() {
            return ZoneOffset.UTC;
        }

        @Override
        public Clock withZone(java.time.ZoneId zone) {
            return this;
        }

        @Override
        public Instant instant() {
            return now.get();
        }

        void advance(Duration duration) {
            now.updateAndGet(instant -> instant.plus(duration));
        }
    }

    @Test
    void readsVersionAndOrderWebhookAndCachesTheProfile() {
        RestClient.Builder builder = RestClient.builder();
        MockRestServiceServer server = MockRestServiceServer.bindTo(builder).build();
        server.expect(requestTo(PROFILE_URL)).andExpect(method(HttpMethod.GET))
                .andRespond(withSuccess(PROFILE, MediaType.APPLICATION_JSON));
        MutableClock clock = new MutableClock();
        HttpUcpPlatformProfileClient client = new HttpUcpPlatformProfileClient(builder.build(), true, clock);

        Optional<UcpPlatformProfilePort.PlatformProfile> profile = client.fetch(PROFILE_URL);
        // Served from the cache: the mock server would fail a second request.
        Optional<UcpPlatformProfilePort.PlatformProfile> again = client.fetch(PROFILE_URL);

        assertThat(profile).isPresent();
        assertThat(profile.get().version()).isEqualTo("2026-08-25");
        assertThat(profile.get().orderWebhookUrl()).isEqualTo("http://localhost:8284/events/order");
        assertThat(again).isEqualTo(profile);
        server.verify();
    }

    @Test
    void unreadableProfilesAreEmptyAndRetriedOnlyAfterTheShortNegativeTtl() {
        RestClient.Builder builder = RestClient.builder();
        MockRestServiceServer server = MockRestServiceServer.bindTo(builder).build();
        server.expect(requestTo(PROFILE_URL)).andRespond(withStatus(HttpStatus.NOT_FOUND));
        server.expect(requestTo(PROFILE_URL)).andRespond(withSuccess(PROFILE, MediaType.APPLICATION_JSON));
        MutableClock clock = new MutableClock();
        HttpUcpPlatformProfileClient client = new HttpUcpPlatformProfileClient(builder.build(), true, clock);

        assertThat(client.fetch(PROFILE_URL)).isEmpty();
        assertThat(client.fetch(PROFILE_URL)).isEmpty();
        clock.advance(Duration.ofSeconds(31));
        assertThat(client.fetch(PROFILE_URL)).isPresent();
        server.verify();
    }

    @Test
    void neverFetchesProhibitedDestinationsOrBlankUrls() {
        RestClient.Builder builder = RestClient.builder();
        MockRestServiceServer server = MockRestServiceServer.bindTo(builder).build();
        HttpUcpPlatformProfileClient client = new HttpUcpPlatformProfileClient(builder.build(), false,
                Clock.systemUTC());

        assertThat(client.fetch(PROFILE_URL)).isEmpty();
        assertThat(client.fetch(" ")).isEmpty();
        assertThat(client.fetch(null)).isEmpty();
        server.verify();
    }

    @Test
    void parsesOlderListShapedCapabilitiesAndRejectsNonProfiles() throws Exception {
        var listShaped = mapper.readTree("""
                {"ucp": {"version": "2026-04-08", "capabilities": [
                  {"name": "dev.ucp.shopping.checkout", "version": "2026-04-08"},
                  {"name": "dev.ucp.shopping.order", "config": {"webhook_url": "https://p.example/hook"}}]}}
                """);
        assertThat(HttpUcpPlatformProfileClient.parse(PROFILE_URL, listShaped))
                .get()
                .extracting(UcpPlatformProfilePort.PlatformProfile::orderWebhookUrl)
                .isEqualTo("https://p.example/hook");
        assertThat(HttpUcpPlatformProfileClient.parse(PROFILE_URL, mapper.readTree("{\"ucp\": {}}")))
                .get()
                .satisfies(p -> {
                    assertThat(p.version()).isNull();
                    assertThat(p.orderWebhookUrl()).isNull();
                });
        assertThat(HttpUcpPlatformProfileClient.parse(PROFILE_URL, mapper.readTree("{\"name\": \"x\"}"))).isEmpty();
        assertThat(HttpUcpPlatformProfileClient.parse(PROFILE_URL, null)).isEmpty();
    }

    @Test
    void extractsTheProfileUrlFromTheUcpAgentHeader() {
        assertThat(UcpPlatformProfilePort.profileUrl("profile=\"https://agent.example/profile.json\""))
                .contains("https://agent.example/profile.json");
        assertThat(UcpPlatformProfilePort.profileUrl("name=x, profile = \"https://a.example/p\""))
                .contains("https://a.example/p");
        assertThat(UcpPlatformProfilePort.profileUrl("Gemini/1.0")).isEmpty();
        assertThat(UcpPlatformProfilePort.profileUrl(null)).isEmpty();
    }
}
