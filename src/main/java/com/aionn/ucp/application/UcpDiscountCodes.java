package com.aionn.ucp.application;

import com.aionn.ucp.domain.exception.UcpProtocolException;
import java.util.ArrayList;
import java.util.HashSet;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Optional;
import java.util.Set;

public final class UcpDiscountCodes {

    public static final int MAX_CODES = 3;
    private static final String SEVERITY_ERROR = "error";
    private static final String PATH_DISCOUNT_CODES = "$.discounts.codes";

    private UcpDiscountCodes() {
    }

    // Returns the requested discount codes when the request carries a {@code discounts.codes}
    // array. An empty list clears existing codes; an absent array returns {@link Optional#empty()}
    // so callers keep their current codes.
    public static Optional<List<String>> from(Map<String, Object> discounts) {
        if (discounts == null || !discounts.containsKey("codes")) {
            return Optional.empty();
        }
        Object codesValue = discounts.get("codes");
        if (!(codesValue instanceof List<?> rawCodes)) {
            throw new UcpProtocolException(400, "invalid_request",
                    "discounts.codes must be an array of strings", SEVERITY_ERROR, PATH_DISCOUNT_CODES);
        }
        List<String> codes = new ArrayList<>();
        Set<String> seen = new HashSet<>();
        for (Object rawCode : rawCodes) {
            if (!(rawCode instanceof String code) || code.isBlank()) {
                throw new UcpProtocolException(400, "invalid_request",
                        "Discount codes must be non-blank strings", SEVERITY_ERROR, PATH_DISCOUNT_CODES);
            }
            // Codes match case-insensitively; the store's voucher codes are upper case.
            String trimmed = code.trim().toUpperCase(Locale.ROOT);
            if (!seen.add(trimmed)) {
                throw new UcpProtocolException(400, "invalid_request",
                        "Duplicate discount code: " + trimmed, SEVERITY_ERROR, PATH_DISCOUNT_CODES);
            }
            codes.add(trimmed);
        }
        if (codes.size() > MAX_CODES) {
            throw new UcpProtocolException(400, "invalid_request",
                    "At most " + MAX_CODES + " discount codes are supported per cart or checkout",
                    SEVERITY_ERROR, PATH_DISCOUNT_CODES);
        }
        return Optional.of(List.copyOf(codes));
    }
}
