package com.aionn.ucp.application.checkout;

import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

public final class UcpPaymentSanitizer {

    private static final List<String> SAFE_INSTRUMENT_KEYS = List.of(
            "id", "handler_id", "type", "selected", "billing_address", "display");

    private UcpPaymentSanitizer() {
    }

    public static Map<String, Object> sanitize(Map<String, Object> payment) {
        if (payment == null) {
            return null;
        }
        Map<String, Object> result = new LinkedHashMap<>();
        Object instruments = payment.get("instruments");
        if (instruments instanceof List<?> list) {
            List<Object> safeInstruments = new ArrayList<>();
            for (Object item : list) {
                if (item instanceof Map<?, ?> values) {
                    Map<String, Object> safe = new LinkedHashMap<>();
                    for (String key : SAFE_INSTRUMENT_KEYS) {
                        if (values.containsKey(key)) {
                            safe.put(key, sanitizeValue(values.get(key)));
                        }
                    }
                    safeInstruments.add(safe);
                }
            }
            result.put("instruments", safeInstruments);
        }
        return result;
    }

    public static Map<String, Object> selectInstrument(Map<String, Object> payment) {
        if (payment == null) {
            return null;
        }
        Object instruments = payment.get("instruments");
        if (!(instruments instanceof List<?> list) || list.isEmpty()) {
            return null;
        }
        Map<String, Object> first = null;
        for (Object item : list) {
            if (item instanceof Map<?, ?> values) {
                Map<String, Object> instrument = stringKeyed(values);
                if (Boolean.TRUE.equals(instrument.get("selected"))) {
                    return instrument;
                }
                if (first == null) {
                    first = instrument;
                }
            }
        }
        return first;
    }

    public static Map<String, Object> stringKeyed(Map<?, ?> values) {
        Map<String, Object> result = new LinkedHashMap<>();
        values.forEach((key, value) -> {
            if (key instanceof String name) {
                result.put(name, value);
            }
        });
        return result;
    }

    private static Object sanitizeValue(Object value) {
        if (value instanceof Map<?, ?> map) {
            Map<String, Object> copy = new LinkedHashMap<>();
            map.forEach((key, nested) -> {
                if (key instanceof String name && !"credential".equals(name)) {
                    copy.put(name, sanitizeValue(nested));
                }
            });
            return copy;
        }
        if (value instanceof List<?> list) {
            List<Object> copy = new ArrayList<>();
            for (Object item : list) {
                copy.add(sanitizeValue(item));
            }
            return copy;
        }
        return value;
    }
}
