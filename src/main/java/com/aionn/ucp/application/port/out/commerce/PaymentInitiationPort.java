package com.aionn.ucp.application.port.out.commerce;

public interface PaymentInitiationPort {

    Result initiateSavedCardPayment(String orderId, String userId, String paymentMethodId, String returnUrl,
            String idempotencyKey);

    // Starts a VNPay hosted-page payment; the result carries the signed payment URL in redirectUrl.
    Result initiateVnpayPayment(String orderId, String userId, String returnUrl, String idempotencyKey);

    Result syncPayment(String paymentId, String userId);

    void cancelPendingForOrder(String orderId, String reasonCode, String reason);

    record Result(
            String paymentId,
            String status,
            boolean captured,
            String redirectUrl,
            String clientSecret,
            String errorCode,
            String errorReason) {
    }
}
