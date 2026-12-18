package com.aionn.ucp.application.policy;

import java.time.Duration;


public interface UcpProtocolPolicy {

    Duration cartExpiry();

    Duration checkoutTtl();

    String storefrontBaseUrl();

    int catalogSearchDefaultLimit();

    int catalogSearchMaxLimit();

    String marketCurrency();
}
