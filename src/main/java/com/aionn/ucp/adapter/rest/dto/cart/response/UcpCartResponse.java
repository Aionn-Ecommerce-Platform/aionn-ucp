package com.aionn.ucp.adapter.rest.dto.cart.response;

import com.aionn.ucp.adapter.rest.dto.cart.UcpResponseMetadata;

import com.aionn.ucp.adapter.rest.dto.UcpMessage;
import com.fasterxml.jackson.annotation.JsonInclude;
import com.fasterxml.jackson.annotation.JsonProperty;
import java.util.List;
import java.util.Map;

@JsonInclude(JsonInclude.Include.NON_NULL)
public record UcpCartResponse(
        @JsonProperty("ucp") UcpResponseMetadata ucp,
        @JsonProperty("id") String id,
        @JsonProperty("currency") String currency,
        @JsonProperty("line_items") List<UcpLineItemResponse> lineItems,
        @JsonProperty("totals") List<UcpTotalResponse> totals,
        @JsonProperty("expires_at") String expiresAt,
        @JsonProperty("messages") List<UcpMessage> messages,
        @JsonProperty("discounts") Map<String, Object> discounts) {

    public UcpCartResponse(
            UcpResponseMetadata ucp,
            String id,
            String currency,
            List<UcpLineItemResponse> lineItems,
            List<UcpTotalResponse> totals,
            String expiresAt,
            List<UcpMessage> messages) {
        this(ucp, id, currency, lineItems, totals, expiresAt, messages, null);
    }
}
