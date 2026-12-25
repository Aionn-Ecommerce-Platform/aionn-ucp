package com.aionn.ucp.application.port.out;

import java.util.Optional;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

/**
 * Reads the platform profile a request names in its {@code UCP-Agent} header
 * ({@code profile="<url>"}). The profile declares the UCP version the platform speaks and, for
 * the order capability, the URL that receives order event webhooks.
 */
public interface UcpPlatformProfilePort {

    Pattern PROFILE_PARAM = Pattern.compile("profile\\s*=\\s*\"([^\"]+)\"");

    /** Request attribute with the profile URL of an MCP call, which sends it in its meta, not a header. */
    String REQUEST_ATTRIBUTE = "ucp.platform.profile";

    /** The profile, or empty when it cannot be fetched or is not a usable UCP profile. */
    Optional<PlatformProfile> fetch(String profileUrl);

    /** The profile URL carried by a {@code UCP-Agent} header value, if any. */
    static Optional<String> profileUrl(String ucpAgentHeader) {
        if (ucpAgentHeader == null || ucpAgentHeader.isBlank()) {
            return Optional.empty();
        }
        Matcher matcher = PROFILE_PARAM.matcher(ucpAgentHeader);
        return matcher.find() ? Optional.of(matcher.group(1).trim()) : Optional.empty();
    }

    /**
     * @param version         the protocol version the platform declares ({@code ucp.version})
     * @param orderWebhookUrl where order events go ({@code dev.ucp.shopping.order} config), or null
     */
    record PlatformProfile(String profileUrl, String version, String orderWebhookUrl) {
    }
}
