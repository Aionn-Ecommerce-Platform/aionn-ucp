package com.aionn.ucp.infrastructure.support;

import java.net.InetAddress;
import java.net.URI;
import java.net.UnknownHostException;
import java.util.Locale;

/**
 * Decides whether the business may call a URL a platform gave it (webhook targets, platform
 * profiles). Only http(s) URLs are allowed, and by default never ones that resolve to loopback,
 * private, link-local or other internal addresses, so a platform cannot point the business at its
 * own network (SSRF).
 */
public final class OutboundUrlGuard {

    private OutboundUrlGuard() {
    }

    /**
     * @param allowPrivateHosts also accept internal hosts; only for a local test bench where the
     *                          platform runs next to the business (see
     *                          {@code aionn.ucp.policy.allow-private-callback-hosts})
     */
    public static boolean isSafe(String url, boolean allowPrivateHosts) {
        if (url == null || url.isBlank()) {
            return false;
        }
        try {
            URI uri = URI.create(url);
            String scheme = uri.getScheme();
            if (scheme == null || (!"https".equalsIgnoreCase(scheme) && !"http".equalsIgnoreCase(scheme))) {
                return false;
            }
            String host = uri.getHost();
            if (host == null || host.isBlank()) {
                return false;
            }
            if (allowPrivateHosts) {
                return true;
            }
            if (host.startsWith("[") && host.endsWith("]")) {
                host = host.substring(1, host.length() - 1);
            }
            if (isProhibitedHost(host.toLowerCase(Locale.ROOT))) {
                return false;
            }
            return areResolvedAddressesSafe(host);
        } catch (Exception e) {
            return false;
        }
    }

    private static boolean isProhibitedHost(String lowerHost) {
        if (lowerHost.equals("localhost") || lowerHost.endsWith(".localhost") || lowerHost.endsWith(".local")
                || lowerHost.endsWith(".internal") || lowerHost.equals("127.0.0.1") || lowerHost.equals("::1")
                || lowerHost.startsWith("10.") || lowerHost.startsWith("192.168.")
                || lowerHost.startsWith("169.254.")) {
            return true;
        }
        for (int i = 16; i <= 31; i++) {
            if (lowerHost.startsWith("172." + i + ".")) {
                return true;
            }
        }
        return false;
    }

    private static boolean areResolvedAddressesSafe(String host) {
        try {
            InetAddress[] addresses = InetAddress.getAllByName(host);
            if (addresses == null || addresses.length == 0) {
                return false;
            }
            for (InetAddress addr : addresses) {
                if (addr.isLoopbackAddress() || addr.isSiteLocalAddress()
                        || addr.isLinkLocalAddress() || addr.isMulticastAddress()
                        || addr.isAnyLocalAddress() || isIpv6UniqueLocal(addr)) {
                    return false;
                }
            }
            return true;
        } catch (UnknownHostException e) {
            return false;
        }
    }

    private static boolean isIpv6UniqueLocal(InetAddress address) {
        byte[] raw = address.getAddress();
        return raw.length == 16 && (raw[0] & 0xfe) == 0xfc;
    }
}
