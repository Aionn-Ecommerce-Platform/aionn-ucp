package com.aionn.ucp.application.port.out.commerce;

import java.time.Instant;
import java.util.List;

public interface SavedPaymentMethodQueryPort {

    List<SavedPaymentMethod> listVerifiedForUser(String userId);

    record SavedPaymentMethod(
            String methodId,
            String provider,
            String last4Digits,
            String status,
            Instant verifiedAt) {
    }
}
