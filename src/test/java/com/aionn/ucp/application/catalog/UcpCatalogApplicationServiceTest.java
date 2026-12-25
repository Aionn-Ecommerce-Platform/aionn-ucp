package com.aionn.ucp.application.catalog;

import com.aionn.ucp.application.port.out.commerce.CatalogQueryPort;


import com.aionn.ucp.adapter.rest.dto.catalog.request.UcpCatalogLookupRequest;
import com.aionn.ucp.adapter.rest.dto.catalog.response.UcpCatalogLookupResponse;
import com.aionn.ucp.adapter.rest.dto.catalog.UcpCatalogModels.*;
import com.aionn.ucp.adapter.rest.dto.catalog.request.UcpCatalogSearchRequest;
import com.aionn.ucp.adapter.rest.dto.catalog.response.UcpCatalogSearchResponse;
import com.aionn.ucp.adapter.rest.dto.catalog.request.UcpProductDetailRequest;
import com.aionn.ucp.adapter.rest.dto.catalog.response.UcpProductDetailResponse;
import com.aionn.ucp.application.TestUcpProtocolPolicy;
import com.aionn.ucp.domain.exception.UcpProtocolException;
import com.aionn.ucp.infrastructure.schema.PinnedUcpSchemaValidator;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.mockito.ArgumentCaptor;
import org.mockito.Mock;
import org.mockito.junit.jupiter.MockitoExtension;

import java.math.BigDecimal;
import java.util.List;
import java.util.Map;
import java.util.Optional;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

@ExtendWith(MockitoExtension.class)
class UcpCatalogApplicationServiceTest {

        @Mock
        private CatalogQueryPort catalogQueryPort;

        private PinnedUcpSchemaValidator schemaValidator;
        private UcpCatalogApplicationService service;

        @BeforeEach
        void setUp() {
                schemaValidator = new PinnedUcpSchemaValidator();
                service = new UcpCatalogApplicationService(catalogQueryPort, schemaValidator,
                                new TestUcpProtocolPolicy("VND"));
        }

        private CatalogQueryPort.ProductView sampleProduct(String productId, String name, BigDecimal minPrice,
                        BigDecimal maxPrice) {
                CatalogQueryPort.VariantView v1 = new CatalogQueryPort.VariantView(
                                productId + "-sku-1",
                                name + " - Blue / S",
                                minPrice,
                                "USD",
                                true,
                                Map.of("Color", "Blue", "Size", "S"));

                CatalogQueryPort.VariantView v2 = new CatalogQueryPort.VariantView(
                                productId + "-sku-2",
                                name + " - Red / M",
                                maxPrice,
                                "USD",
                                false,
                                Map.of("Color", "Red", "Size", "M"));

                return new CatalogQueryPort.ProductView(
                                productId,
                                name,
                                "Description for " + name,
                                List.of("https://example.com/img1.jpg"),
                                List.of(v1, v2));
        }

        @Test
        void searchCatalogReturnsMatchingProductsWithPaginationAndValidSchema() {
                CatalogQueryPort.ProductView p1 = sampleProduct("prod-1", "Running Shoes", BigDecimal.valueOf(80.00),
                                BigDecimal.valueOf(100.00));
                when(catalogQueryPort.search(any())).thenReturn(List.of(p1));

                UcpCatalogSearchRequest request = new UcpCatalogSearchRequest(
                                "shoes",
                                new UcpSearchFiltersDto(null, new UcpPriceFilterDto(5000L, 12000L)),
                                new UcpPaginationRequestDto(10, null),
                                null, null, null);

                UcpCatalogSearchResponse response = service.searchCatalog(request);

                assertThat(response).isNotNull();
                assertThat(response.ucp().version()).isEqualTo("2026-08-25");
                assertThat(response.products()).hasSize(1);

                UcpProductDto product = response.products().get(0);
                assertThat(product.id()).isEqualTo("prod-1");
                assertThat(product.title()).isEqualTo("Running Shoes");
                assertThat(product.description().plain()).isEqualTo("Description for Running Shoes");
                assertThat(product.priceRange().min().amount()).isEqualTo(8000L);
                assertThat(product.priceRange().max().amount()).isEqualTo(10000L);
                assertThat(product.variants()).hasSize(2);
                assertThat(product.variants().get(0).id()).isEqualTo("prod-1-sku-1");
                assertThat(product.variants().get(0).availability().available()).isTrue();
                assertThat(product.variants().get(0).availability().status()).isEqualTo("in_stock");
                assertThat(product.variants().get(1).availability().available()).isFalse();
                assertThat(product.variants().get(1).availability().status()).isEqualTo("out_of_stock");

                assertThat(response.pagination().hasNextPage()).isFalse();
                assertThat(response.pagination().totalCount()).isEqualTo(1);

                ArgumentCaptor<CatalogQueryPort.SearchCriteria> captor = ArgumentCaptor
                                .forClass(CatalogQueryPort.SearchCriteria.class);
                verify(catalogQueryPort).search(captor.capture());
                assertThat(captor.getValue().query()).isEqualTo("shoes");
                assertThat(captor.getValue().limit()).isEqualTo(10);
                // Minor units are interpreted in the store's market currency (VND, 0
                // fraction digits) â€” 5000 minor = 5000 major, not the old buggy USD /100.
                assertThat(captor.getValue().minPrice()).isEqualByComparingTo("5000");
                assertThat(captor.getValue().maxPrice()).isEqualByComparingTo("12000");
        }

        @Test
        void searchCatalogMapsListPriceForDiscountedVariants() {
                CatalogQueryPort.VariantView discounted = new CatalogQueryPort.VariantView(
                                "sku-1", "Perfume A (50ml)", new BigDecimal("1982000"),
                                new BigDecimal("2339000"), "VND", true, Map.of("size", "50ml"), null);
                CatalogQueryPort.VariantView regular = new CatalogQueryPort.VariantView(
                                "sku-2", "Perfume A (100ml)", new BigDecimal("2500000"),
                                new BigDecimal("2500000"), "VND", true, Map.of("size", "100ml"), null);
                CatalogQueryPort.ProductView product = new CatalogQueryPort.ProductView(
                                "prod-perfume", "Perfume A", "Description", List.of(), List.of(discounted, regular));
                when(catalogQueryPort.search(any())).thenReturn(List.of(product));

                UcpCatalogSearchResponse response = service.searchCatalog(
                                new UcpCatalogSearchRequest("perfume", null, null, null, null, null));

                UcpProductDto dto = response.products().get(0);
                assertThat(dto.priceRange().min().amount()).isEqualTo(1982000L);
                assertThat(dto.priceRange().max().amount()).isEqualTo(2500000L);
                assertThat(dto.listPriceRange()).isNotNull();
                assertThat(dto.listPriceRange().min().amount()).isEqualTo(2339000L);
                assertThat(dto.listPriceRange().max().amount()).isEqualTo(2339000L);
                assertThat(dto.variants().get(0).price().amount()).isEqualTo(1982000L);
                assertThat(dto.variants().get(0).listPrice().amount()).isEqualTo(2339000L);
                assertThat(dto.variants().get(1).listPrice()).isNull();
        }

        @Test
        void searchCatalogMapsProductRatingAggregate() {
                CatalogQueryPort.VariantView variant = new CatalogQueryPort.VariantView(
                                "sku-rated", "Perfume Rated", new BigDecimal("100"), "VND", true, Map.of("size", "50ml"));
                CatalogQueryPort.ProductView product = new CatalogQueryPort.ProductView(
                                "prod-rated", "Perfume Rated", "Description", List.of(), List.of(variant),
                                new CatalogQueryPort.RatingView(4.56, 12L));
                when(catalogQueryPort.search(any())).thenReturn(List.of(product));

                UcpCatalogSearchResponse response = service.searchCatalog(
                                new UcpCatalogSearchRequest("perfume", null, null, null, null, null));

                UcpProductDto dto = response.products().get(0);
                assertThat(dto.rating()).isNotNull();
                assertThat(dto.rating()).containsEntry("value", 4.56).containsEntry("scale_max", 5)
                                .containsEntry("count", 12L);
        }

        @Test
        void searchCatalogWithEmptyResultsConformsToSchema() {
                when(catalogQueryPort.search(any())).thenReturn(List.of());

                UcpCatalogSearchResponse response = service
                                .searchCatalog(new UcpCatalogSearchRequest("nonexistent", null, null, null, null,
                                                null));

                assertThat(response.products()).isEmpty();
                assertThat(response.pagination().hasNextPage()).isFalse();
                assertThat(response.pagination().cursor()).isNull();
        }

        @Test
        void searchCatalogHonoursRequestCursorAndEmitsNextOffset() {
                // Two pages worth of products: limit=1, the adapter over-fetches one
                // extra so size>limit signals a next page at offset+1.
                CatalogQueryPort.ProductView p1 = sampleProduct("prod-1", "A", BigDecimal.valueOf(10),
                                BigDecimal.valueOf(10));
                CatalogQueryPort.ProductView p2 = sampleProduct("prod-2", "B", BigDecimal.valueOf(20),
                                BigDecimal.valueOf(20));
                when(catalogQueryPort.search(any())).thenReturn(List.of(p1, p2));

                UcpCatalogSearchResponse page1 = service.searchCatalog(new UcpCatalogSearchRequest(
                                "q", null,
                                new UcpPaginationRequestDto(1, null),
                                null, null, null));

                assertThat(page1.products()).hasSize(1);
                assertThat(page1.pagination().hasNextPage()).isTrue();
                assertThat(page1.pagination().cursor()).isEqualTo("cursor_1");

                ArgumentCaptor<CatalogQueryPort.SearchCriteria> captor = ArgumentCaptor
                                .forClass(CatalogQueryPort.SearchCriteria.class);
                verify(catalogQueryPort).search(captor.capture());
                assertThat(captor.getValue().offset()).isEqualTo(0);
        }

        @Test
        void searchCatalogResumesFromSuppliedCursor() {
                CatalogQueryPort.ProductView p2 = sampleProduct("prod-2", "B", BigDecimal.valueOf(20),
                                BigDecimal.valueOf(20));
                when(catalogQueryPort.search(any())).thenReturn(List.of(p2));

                UcpCatalogSearchResponse page2 = service.searchCatalog(new UcpCatalogSearchRequest(
                                "q", null,
                                new UcpPaginationRequestDto(1, "cursor_1"),
                                null, null, null));

                ArgumentCaptor<CatalogQueryPort.SearchCriteria> captor = ArgumentCaptor
                                .forClass(CatalogQueryPort.SearchCriteria.class);
                verify(catalogQueryPort).search(captor.capture());
                assertThat(captor.getValue().offset()).isEqualTo(1);
                assertThat(page2.pagination().hasNextPage()).isFalse();
        }

        @Test
        void lookupCatalogResolvesProductsWithExactAndFeaturedInputs() {
                CatalogQueryPort.ProductView p1 = sampleProduct("prod-1", "Product One", BigDecimal.valueOf(50.00),
                                BigDecimal.valueOf(60.00));
                CatalogQueryPort.LookupResult result = new CatalogQueryPort.LookupResult(
                                List.of(p1),
                                List.of("unknown-sku-99"));
                when(catalogQueryPort.lookupByProductOrSkuIds(any())).thenReturn(result);

                UcpCatalogLookupRequest request = new UcpCatalogLookupRequest(
                                List.of("prod-1", "prod-1-sku-1", "unknown-sku-99"),
                                null, null, null, null);

                UcpCatalogLookupResponse response = service.lookupCatalog(request);

                assertThat(response.products()).hasSize(1);
                UcpProductDto product = response.products().get(0);
                // Every variant names the requested id it resolved from: the product id reaches all
                // of them, and the requested sku adds its own exact entry on that variant.
                assertThat(product.variants()).hasSize(2);

                // sku-1 matched requested id "prod-1-sku-1" directly -> "exact", and the requested
                // product id resolved to it first -> "featured"
                UcpVariantDto v1 = product.variants().get(0);
                assertThat(v1.id()).isEqualTo("prod-1-sku-1");
                assertThat(v1.inputs()).extracting(UcpInputCorrelationDto::id)
                                .containsExactly("prod-1-sku-1", "prod-1");
                assertThat(v1.inputs()).extracting(UcpInputCorrelationDto::match)
                                .containsExactly("exact", "featured");
                // sku-2 is only reached by the product id, as a non-featured variant.
                UcpVariantDto v2 = product.variants().get(1);
                assertThat(v2.inputs()).extracting(UcpInputCorrelationDto::id).containsExactly("prod-1");
                assertThat(v2.inputs().get(0).match()).isEqualTo("exact");

                // Warning message should be present for unknown-sku-99
                assertThat(response.messages()).hasSize(1);
                assertThat(response.messages().get(0).code()).isEqualTo("item_not_found");
                assertThat(response.messages().get(0).content()).contains("unknown-sku-99");
        }

        @Test
        void lookupCatalogBySkuReturnsOnlyThatVariantAndEveryVariantForAProductId() {
                CatalogQueryPort.ProductView p1 = sampleProduct("prod-1", "Product One", BigDecimal.valueOf(50.00),
                                BigDecimal.valueOf(60.00));
                when(catalogQueryPort.lookupByProductOrSkuIds(any())).thenReturn(
                                new CatalogQueryPort.LookupResult(List.of(p1), List.of()));

                UcpProductDto bySku = service.lookupCatalog(
                                new UcpCatalogLookupRequest(List.of("prod-1-sku-2"), null, null, null, null))
                                .products().get(0);
                assertThat(bySku.variants()).extracting(UcpVariantDto::id).containsExactly("prod-1-sku-2");
                assertThat(bySku.variants().get(0).inputs()).extracting(UcpInputCorrelationDto::match)
                                .containsExactly("exact");

                UcpProductDto byProduct = service.lookupCatalog(
                                new UcpCatalogLookupRequest(List.of("prod-1"), null, null, null, null))
                                .products().get(0);
                assertThat(byProduct.variants()).extracting(UcpVariantDto::id)
                                .containsExactly("prod-1-sku-1", "prod-1-sku-2");
                assertThat(byProduct.variants()).allSatisfy(v -> assertThat(v.inputs())
                                .extracting(UcpInputCorrelationDto::id).containsExactly("prod-1"));
                assertThat(byProduct.variants().get(0).inputs().get(0).match()).isEqualTo("featured");
                assertThat(byProduct.variants().get(1).inputs().get(0).match()).isEqualTo("exact");
        }

        @Test
        void getProductByVariantIdFeaturesThatVariantFirst() {
                CatalogQueryPort.ProductView p1 = sampleProduct("prod-1", "Product One", BigDecimal.valueOf(50.00),
                                BigDecimal.valueOf(60.00));
                when(catalogQueryPort.findByProductOrSkuId("prod-1-sku-2")).thenReturn(Optional.of(p1));

                UcpProductDetailResponse response = service.getProduct(new UcpProductDetailRequest(
                                "prod-1-sku-2", null, null, null, null, null, null));
                assertThat(response.product().variants()).extracting(UcpVariantDto::id)
                                .containsExactly("prod-1-sku-2", "prod-1-sku-1");

                // A product id (or an unknown id) leaves the store's order untouched.
                when(catalogQueryPort.findByProductOrSkuId("prod-1")).thenReturn(Optional.of(p1));
                assertThat(service.getProduct(new UcpProductDetailRequest(
                                "prod-1", null, null, null, null, null, null)).product().variants())
                                .extracting(UcpVariantDto::id).containsExactly("prod-1-sku-1", "prod-1-sku-2");
        }

        @Test
        void lookupCatalogThrowsBadRequestWhenIdsEmpty() {
                assertThatThrownBy(() -> service
                                .lookupCatalog(new UcpCatalogLookupRequest(List.of(), null, null, null, null)))
                                .isInstanceOf(UcpProtocolException.class)
                                .satisfies(ex -> {
                                        UcpProtocolException ucpEx = (UcpProtocolException) ex;
                                        assertThat(ucpEx.getStatusCode()).isEqualTo(400);
                                        assertThat(ucpEx.getErrorCode()).isEqualTo("invalid_request");
                                });

                assertThatThrownBy(() -> service.lookupCatalog(null))
                                .isInstanceOf(UcpProtocolException.class)
                                .satisfies(ex -> assertThat(((UcpProtocolException) ex).getStatusCode())
                                                .isEqualTo(400));
        }

        @Test
        void getProductReturnsProductDetailWithValidSchema() {
                CatalogQueryPort.ProductView p1 = sampleProduct("prod-1", "Single Item", BigDecimal.valueOf(25.00),
                                BigDecimal.valueOf(25.00));
                when(catalogQueryPort.findByProductOrSkuId("prod-1")).thenReturn(Optional.of(p1));

                UcpProductDetailRequest request = new UcpProductDetailRequest(
                                "prod-1",
                                List.of(new UcpSelectedOptionDto("Color", "Blue", null)),
                                null, null, null, null, null);

                UcpProductDetailResponse response = service.getProduct(request);

                assertThat(response.product()).isNotNull();
                assertThat(response.product().id()).isEqualTo("prod-1");
                assertThat(response.product().selected()).hasSize(1);
                assertThat(response.product().selected().get(0).name()).isEqualTo("Color");
                assertThat(response.product().selected().get(0).label()).isEqualTo("Blue");
        }

        @Test
        void getProductThrowsNotFoundWhenMissing() {
                when(catalogQueryPort.findByProductOrSkuId("prod-missing")).thenReturn(Optional.empty());

                assertThatThrownBy(() -> service
                                .getProduct(new UcpProductDetailRequest("prod-missing", null, null, null, null, null,
                                                null)))
                                .isInstanceOf(UcpProtocolException.class)
                                .satisfies(ex -> {
                                        UcpProtocolException ucpEx = (UcpProtocolException) ex;
                                        assertThat(ucpEx.getStatusCode()).isEqualTo(404);
                                        assertThat(ucpEx.getErrorCode()).isEqualTo("item_not_found");
                                });
        }

        @Test
        void getProductThrowsBadRequestWhenIdBlank() {
                assertThatThrownBy(
                                () -> service.getProduct(
                                                new UcpProductDetailRequest("   ", null, null, null, null, null, null)))
                                .isInstanceOf(UcpProtocolException.class)
                                .satisfies(ex -> assertThat(((UcpProtocolException) ex).getStatusCode())
                                                .isEqualTo(400));
        }

        @Test
        void searchCatalogClampsLimit() {
                when(catalogQueryPort.search(any())).thenReturn(List.of());

                // Limit exceeds max 100 -> clamped to 100
                service.searchCatalog(new UcpCatalogSearchRequest("test", null,
                                new UcpPaginationRequestDto(999, null), null, null, null));
                ArgumentCaptor<CatalogQueryPort.SearchCriteria> captor1 = ArgumentCaptor
                                .forClass(CatalogQueryPort.SearchCriteria.class);
                verify(catalogQueryPort).search(captor1.capture());
                assertThat(captor1.getValue().limit()).isEqualTo(100);

                org.assertj.core.api.Assertions.assertThatThrownBy(() -> service.searchCatalog(
                                new UcpCatalogSearchRequest("test", null,
                                                new UcpPaginationRequestDto(-5, null), null, null, null)))
                                .isInstanceOf(UcpProtocolException.class)
                                .satisfies(ex -> org.assertj.core.api.Assertions
                                                .assertThat(((UcpProtocolException) ex).getStatusCode()).isEqualTo(400));
        }

        @Test
        void searchAndLookupOmitProductsWithoutVariants() {
                CatalogQueryPort.ProductView noVariants = new CatalogQueryPort.ProductView(
                                "prod-empty", "Empty Product", "desc", List.of(), List.of());
                when(catalogQueryPort.search(any())).thenReturn(List.of(noVariants));

                UcpCatalogSearchResponse searchResponse = service.searchCatalog(
                                new UcpCatalogSearchRequest("empty", null, null, null, null, null));
                assertThat(searchResponse.products()).isEmpty();

                when(catalogQueryPort.lookupByProductOrSkuIds(any())).thenReturn(
                                new CatalogQueryPort.LookupResult(List.of(noVariants), List.of()));
                UcpCatalogLookupResponse lookupResponse = service.lookupCatalog(
                                new UcpCatalogLookupRequest(List.of("prod-empty"), null, null, null, null));
                assertThat(lookupResponse.products()).isEmpty();
        }

        @Test
        void getProductThrowsWhenProductHasNoVariants() {
                CatalogQueryPort.ProductView noVariants = new CatalogQueryPort.ProductView(
                                "prod-empty", "Empty Product", "desc", List.of(), null);
                when(catalogQueryPort.findByProductOrSkuId("prod-empty")).thenReturn(Optional.of(noVariants));

                assertThatThrownBy(() -> service.getProduct(
                                new UcpProductDetailRequest("prod-empty", null, null, null, null, null, null)))
                                .isInstanceOf(UcpProtocolException.class)
                                .satisfies(ex -> {
                                        UcpProtocolException ucpEx = (UcpProtocolException) ex;
                                        assertThat(ucpEx.getStatusCode()).isEqualTo(404);
                                        assertThat(ucpEx.getMessage()).contains("no purchasable variants");
                                });
        }

        @Test
        void getProductFallbacksToFirstVariantOptionsWhenSelectedNull() {
                CatalogQueryPort.ProductView p1 = sampleProduct("prod-1", "Single Item", BigDecimal.valueOf(25.00),
                                BigDecimal.valueOf(25.00));
                when(catalogQueryPort.findByProductOrSkuId("prod-1")).thenReturn(Optional.of(p1));

                UcpProductDetailRequest request = new UcpProductDetailRequest("prod-1", null, null, null, null, null,
                                null);
                UcpProductDetailResponse response = service.getProduct(request);

                assertThat(response.product().selected()).isNotNull();
                assertThat(response.product().selected()).extracting(UcpSelectedOptionDto::name).contains("Color",
                                "Size");
        }

        @Test
        void serviceWorksWithoutSchemaValidator() {
                UcpCatalogApplicationService serviceWithoutValidator = new UcpCatalogApplicationService(
                                catalogQueryPort, null, new TestUcpProtocolPolicy("VND"));
                CatalogQueryPort.ProductView p1 = sampleProduct("prod-1", "Single Item", BigDecimal.valueOf(25.00),
                                BigDecimal.valueOf(25.00));
                when(catalogQueryPort.findByProductOrSkuId("prod-1")).thenReturn(Optional.of(p1));

                UcpProductDetailResponse response = serviceWithoutValidator.getProduct(
                                new UcpProductDetailRequest("prod-1", null, null, null, null, null, null));
                assertThat(response.product()).isNotNull();
        }
}
