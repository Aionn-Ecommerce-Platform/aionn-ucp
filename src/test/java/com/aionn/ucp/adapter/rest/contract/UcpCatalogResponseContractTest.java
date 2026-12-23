package com.aionn.ucp.adapter.rest.contract;

import com.aionn.ucp.adapter.rest.advice.UcpControllerAdvice;
import com.aionn.ucp.adapter.rest.controller.UcpCatalogController;
import com.aionn.ucp.adapter.rest.dto.cart.UcpResponseMetadata;
import com.aionn.ucp.adapter.rest.dto.catalog.UcpCatalogModels.UcpAvailabilityDto;
import com.aionn.ucp.adapter.rest.dto.catalog.UcpCatalogModels.UcpDescriptionDto;
import com.aionn.ucp.adapter.rest.dto.catalog.UcpCatalogModels.UcpInputCorrelationDto;
import com.aionn.ucp.adapter.rest.dto.catalog.UcpCatalogModels.UcpPriceDto;
import com.aionn.ucp.adapter.rest.dto.catalog.UcpCatalogModels.UcpPriceRangeDto;
import com.aionn.ucp.adapter.rest.dto.catalog.UcpCatalogModels.UcpProductDto;
import com.aionn.ucp.adapter.rest.dto.catalog.UcpCatalogModels.UcpVariantDto;
import com.aionn.ucp.adapter.rest.dto.catalog.response.UcpCatalogLookupResponse;
import com.aionn.ucp.adapter.rest.dto.catalog.response.UcpCatalogSearchResponse;
import com.aionn.ucp.adapter.rest.dto.catalog.response.UcpProductDetailResponse;
import com.aionn.ucp.application.UcpProtocolConstants;
import com.aionn.ucp.application.catalog.UcpCatalogApplicationService;
import com.aionn.ucp.infrastructure.schema.PinnedUcpSchemaValidator;
import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.mockito.Mock;
import org.mockito.junit.jupiter.MockitoExtension;
import org.springframework.http.MediaType;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.test.web.servlet.MvcResult;
import org.springframework.test.web.servlet.setup.MockMvcBuilders;

import java.util.List;

import static org.assertj.core.api.Assertions.assertThatCode;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.when;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

/**
 * Contract test for the UCP REST adapter: the JSON that leaves the controller must satisfy the
 * pinned UCP 2026-08-25 JSON Schemas (validated with the same {@link PinnedUcpSchemaValidator}
 * that protects the live adapter), not just the Java DTO shape.
 */
@ExtendWith(MockitoExtension.class)
class UcpCatalogResponseContractTest {

    private static final String VERSION = UcpProtocolConstants.VERSION;

    @Mock
    private UcpCatalogApplicationService catalogService;

    private MockMvc mockMvc;
    private final ObjectMapper objectMapper = new ObjectMapper();
    private final PinnedUcpSchemaValidator schemaValidator = new PinnedUcpSchemaValidator();

    @BeforeEach
    void setUp() {
        mockMvc = MockMvcBuilders
                .standaloneSetup(new UcpCatalogController(catalogService))
                .setControllerAdvice(new UcpControllerAdvice())
                .build();
    }

    private UcpProductDto sampleProduct() {
        UcpPriceDto price = new UcpPriceDto(2000L, "USD");
        UcpVariantDto variant = new UcpVariantDto(
                "prod-1-sku",
                "Shoes Variant",
                new UcpDescriptionDto("Shoes"),
                price,
                "prod-1-sku",
                new UcpAvailabilityDto(true, "in_stock"),
                null, null,
                List.of(new UcpInputCorrelationDto("prod-1", "exact")));
        return new UcpProductDto(
                "prod-1",
                "Shoes",
                new UcpDescriptionDto("Shoes"),
                new UcpPriceRangeDto(price, price),
                List.of(variant),
                null, null, null, null, null, null, null, null);
    }

    private JsonNode performAndRead(String path, String requestBody) throws Exception {
        MvcResult result = mockMvc.perform(post(path)
                        .contentType(MediaType.APPLICATION_JSON)
                        .content(requestBody))
                .andExpect(status().isOk())
                .andReturn();
        return objectMapper.readTree(result.getResponse().getContentAsString());
    }

    @Test
    void catalogSearchResponseMatchesPinnedUcpSchema() throws Exception {
        when(catalogService.searchCatalog(any())).thenReturn(new UcpCatalogSearchResponse(
                UcpResponseMetadata.success(VERSION),
                List.of(sampleProduct()),
                null, null, null, null));

        JsonNode body = performAndRead("/ucp/v1/catalog/search",
                "{\"query\":\"shoes\",\"pagination\":{\"limit\":10}}");

        assertThatCode(() -> schemaValidator.validate(UcpProtocolConstants.CATALOG_SEARCH_SCHEMA_URI, body))
                .doesNotThrowAnyException();
    }

    @Test
    void catalogLookupResponseMatchesPinnedUcpSchema() throws Exception {
        when(catalogService.lookupCatalog(any())).thenReturn(new UcpCatalogLookupResponse(
                UcpResponseMetadata.success(VERSION),
                List.of(sampleProduct()),
                null, null, null));

        JsonNode body = performAndRead("/ucp/v1/catalog/lookup", "{\"ids\":[\"prod-1\"]}");

        assertThatCode(() -> schemaValidator.validate(UcpProtocolConstants.CATALOG_LOOKUP_SCHEMA_URI, body))
                .doesNotThrowAnyException();
    }

    @Test
    void productDetailResponseMatchesPinnedUcpSchema() throws Exception {
        when(catalogService.getProduct(any())).thenReturn(new UcpProductDetailResponse(
                UcpResponseMetadata.success(VERSION),
                sampleProduct(),
                null, null, null));

        JsonNode body = performAndRead("/ucp/v1/catalog/product", "{\"id\":\"prod-1\"}");

        assertThatCode(() -> schemaValidator.validate(UcpProtocolConstants.GET_PRODUCT_SCHEMA_URI, body))
                .doesNotThrowAnyException();
    }
}
