package com.aionn.ucp.application.catalog;

import com.aionn.ucp.application.port.out.commerce.CatalogQueryPort;

import com.aionn.ucp.adapter.rest.dto.UcpMessage;
import com.aionn.ucp.adapter.rest.dto.cart.UcpResponseMetadata;
import com.aionn.ucp.adapter.rest.dto.catalog.request.UcpCatalogLookupRequest;
import com.aionn.ucp.adapter.rest.dto.catalog.response.UcpCatalogLookupResponse;
import com.aionn.ucp.adapter.rest.dto.catalog.UcpCatalogModels.*;
import com.aionn.ucp.adapter.rest.dto.catalog.request.UcpCatalogSearchRequest;
import com.aionn.ucp.adapter.rest.dto.catalog.response.UcpCatalogSearchResponse;
import com.aionn.ucp.adapter.rest.dto.catalog.request.UcpProductDetailRequest;
import com.aionn.ucp.adapter.rest.dto.catalog.response.UcpProductDetailResponse;
import com.aionn.ucp.application.UcpProtocolConstants;
import com.aionn.ucp.application.policy.UcpProtocolPolicy;
import com.aionn.ucp.application.port.out.UcpSchemaValidationPort;
import com.aionn.ucp.application.port.out.UcpMarketCurrencyPort;
import com.aionn.ucp.domain.exception.UcpProtocolException;
import com.aionn.ucp.domain.util.UcpCurrencyUtil;
import com.fasterxml.jackson.databind.ObjectMapper;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.stereotype.Service;

import java.math.BigDecimal;
import java.util.*;

@Service
public class UcpCatalogApplicationService {

    private static final String MATCH_EXACT = "exact";
    private static final String MATCH_FEATURED = "featured";
    private static final String STATUS_IN_STOCK = "in_stock";
    private static final String STATUS_OUT_OF_STOCK = "out_of_stock";
    private static final int MAX_LOOKUP_IDS = 100;

    private final CatalogQueryPort catalogQueryPort;
    private final UcpSchemaValidationPort schemaValidator;
    private final ObjectMapper objectMapper;
    private final String version;
    private final String marketCurrency;
    private final UcpProtocolPolicy protocolPolicy;

    @Autowired
    public UcpCatalogApplicationService(
            CatalogQueryPort catalogQueryPort,
            @Autowired(required = false) UcpSchemaValidationPort schemaValidator,
            UcpMarketCurrencyPort marketCurrencyPort,
            UcpProtocolPolicy protocolPolicy) {
        this.catalogQueryPort = catalogQueryPort;
        this.schemaValidator = schemaValidator;
        this.objectMapper = new ObjectMapper();
        this.version = UcpProtocolConstants.VERSION;
        this.protocolPolicy = protocolPolicy;
        String configured = marketCurrencyPort == null ? null : marketCurrencyPort.marketCurrency();
        this.marketCurrency = configured != null && !configured.isBlank()
                ? configured
                : protocolPolicy.marketCurrency();
    }

    public UcpCatalogApplicationService(
            CatalogQueryPort catalogQueryPort,
            UcpSchemaValidationPort schemaValidator,
            UcpProtocolPolicy protocolPolicy) {
        this(catalogQueryPort, schemaValidator, null, protocolPolicy);
    }

    public UcpCatalogSearchResponse searchCatalog(UcpCatalogSearchRequest request) {
        if (request != null) {
            validateRequestSchema("https://ucp.dev/schemas/requests/catalog-search.json", request);
        }
        // Search Inputs: a request MUST carry a query, filters or an extension input; context alone
        // is not a search input.
        boolean hasQuery = request != null && request.query() != null && !request.query().isBlank();
        boolean hasFilters = request != null && request.filters() != null;
        if (!hasQuery && !hasFilters) {
            throw new UcpProtocolException(400, "invalid_request",
                    "A catalog search needs a query or filters", "error", "$.query");
        }
        int limit = protocolPolicy.catalogSearchDefaultLimit();
        int offset = 0;
        if (request != null && request.pagination() != null) {
            if (request.pagination().limit() != null) {
                limit = Math.clamp(request.pagination().limit(), 1, protocolPolicy.catalogSearchMaxLimit());
            }
            offset = decodeCursor(request.pagination().cursor());
        }

        // Price bounds arrive as minor units in the store's market currency
        // (VND), not USD — converting with USD would be off by 100x for VND's
        // zero fraction digits.
        BigDecimal minPrice = null;
        BigDecimal maxPrice = null;
        if (request != null && request.filters() != null && request.filters().price() != null) {
            minPrice = UcpCurrencyUtil.fromMinorUnits(request.filters().price().min(), marketCurrency);
            maxPrice = UcpCurrencyUtil.fromMinorUnits(request.filters().price().max(), marketCurrency);
        }

        String query = request != null ? request.query() : null;
        CatalogQueryPort.SearchCriteria criteria = new CatalogQueryPort.SearchCriteria(
                query, limit, minPrice, maxPrice, offset);

        // The adapter over-fetches one row; a surplus row means a next page exists.
        List<CatalogQueryPort.ProductView> views = catalogQueryPort.search(criteria);
        boolean hasNextPage = views.size() > limit;
        List<CatalogQueryPort.ProductView> page = hasNextPage ? views.subList(0, limit) : views;

        List<UcpProductDto> products = page.stream()
                .map(v -> toProductDto(v, null, false))
                .flatMap(Optional::stream)
                .toList();

        String nextCursor = hasNextPage ? encodeCursor(offset + page.size()) : null;
        UcpPaginationResponseDto pagination = new UcpPaginationResponseDto(hasNextPage, nextCursor, page.size());

        UcpCatalogSearchResponse response = new UcpCatalogSearchResponse(
                UcpResponseMetadata.success(version, CAP_SEARCH),
                products,
                pagination,
                null,
                null,
                null);

        validateSchema(UcpProtocolConstants.CATALOG_SEARCH_SCHEMA_URI, response);
        return response;
    }

    private static final String CAP_SEARCH = "dev.ucp.shopping.catalog.search";
    private static final String CAP_LOOKUP = "dev.ucp.shopping.catalog.lookup";
    private static final String CURSOR_PREFIX = "cursor_";

    private static String encodeCursor(int offset) {
        return CURSOR_PREFIX + offset;
    }






    private static int decodeCursor(String cursor) {
        if (cursor == null || cursor.isBlank() || !cursor.startsWith(CURSOR_PREFIX)) {
            return 0;
        }
        try {
            return Math.max(0, Integer.parseInt(cursor.substring(CURSOR_PREFIX.length())));
        } catch (NumberFormatException e) {
            return 0;
        }
    }

    public UcpCatalogLookupResponse lookupCatalog(UcpCatalogLookupRequest request) {
        validateRequestSchema("https://ucp.dev/schemas/requests/catalog-lookup.json", request);
        if (request == null || request.ids() == null || request.ids().isEmpty()) {
            throw new UcpProtocolException(400, "invalid_request", "Missing required field: ids", "error", "$.ids");
        }
        if (request.ids().size() > MAX_LOOKUP_IDS) {
            throw new UcpProtocolException(400, "invalid_request",
                    "Lookup accepts at most " + MAX_LOOKUP_IDS + " ids", "error", "$.ids");
        }

        CatalogQueryPort.LookupResult result = catalogQueryPort.lookupByProductOrSkuIds(request.ids());
        List<UcpProductDto> products = result.products().stream()
                .map(v -> toProductDto(v, request.ids(), true))
                .flatMap(Optional::stream)
                .toList();

        List<UcpMessage> messages = null;
        if (result.notFound() != null && !result.notFound().isEmpty()) {
            messages = result.notFound().stream()
                    .map(id -> UcpMessage.warning("item_not_found", "Identifier not found in catalog: " + id, "$.ids"))
                    .toList();
        }

        UcpCatalogLookupResponse response = new UcpCatalogLookupResponse(
                UcpResponseMetadata.success(version, CAP_LOOKUP),
                products,
                null,
                messages,
                null);

        validateSchema(UcpProtocolConstants.CATALOG_LOOKUP_SCHEMA_URI, response);
        return response;
    }

    public UcpProductDetailResponse getProduct(UcpProductDetailRequest request) {
        validateRequestSchema("https://ucp.dev/schemas/requests/catalog-product.json", request);
        if (request == null || request.id() == null || request.id().isBlank()) {
            throw new UcpProtocolException(400, "invalid_request", "Missing required field: id", "error", "$.id");
        }

        CatalogQueryPort.ProductView view = catalogQueryPort.findByProductOrSkuId(request.id())
                .orElseThrow(() -> new UcpProtocolException(404, "item_not_found",
                        "Product or SKU not found: " + request.id(), "error", "$.id"));

        UcpProductDto productDto = toProductDto(view, null, false)
                .map(product -> requestedVariantFirst(product, request.id()))
                .orElseThrow(() -> new UcpProtocolException(404, "item_not_found",
                        "Product has no purchasable variants: " + request.id(), "error", "$.id"));

        List<UcpSelectedOptionDto> selected = determineSelectedOptions(request, productDto);

        UcpProductDto detailedProduct = new UcpProductDto(
                productDto.id(),
                productDto.title(),
                productDto.description(),
                productDto.priceRange(),
                productDto.listPriceRange(),
                productDto.variants(),
                productDto.media(),
                productDto.options(),
                productDto.categories(),
                productDto.rating(),
                productDto.tags(),
                productDto.handle(),
                productDto.url(),
                selected);

        UcpProductDetailResponse response = new UcpProductDetailResponse(
                UcpResponseMetadata.success(version, CAP_LOOKUP),
                detailedProduct,
                null,
                null,
                null);

        validateSchema(UcpProtocolConstants.GET_PRODUCT_SCHEMA_URI, response);
        return response;
    }

    /** Get Product by a variant id features that variant: it comes first. */
    private static UcpProductDto requestedVariantFirst(UcpProductDto product, String requestedId) {
        List<UcpVariantDto> variants = product.variants();
        if (variants == null || variants.size() < 2 || requestedId == null
                || requestedId.equals(variants.get(0).id())) {
            return product;
        }
        List<UcpVariantDto> ordered = new ArrayList<>(variants.size());
        variants.stream().filter(v -> requestedId.equals(v.id())).forEach(ordered::add);
        if (ordered.isEmpty()) {
            return product;
        }
        variants.stream().filter(v -> !requestedId.equals(v.id())).forEach(ordered::add);
        return new UcpProductDto(product.id(), product.title(), product.description(), product.priceRange(),
                product.listPriceRange(), ordered, product.media(), product.options(), product.categories(),
                product.rating(), product.tags(), product.handle(), product.url(), product.selected());
    }

    private static Map<String, Object> ratingMap(CatalogQueryPort.RatingView rating) {
        if (rating == null || rating.count() <= 0 || rating.average() <= 0) {
            return null;
        }
        Map<String, Object> map = new LinkedHashMap<>();
        map.put("value", Math.round(rating.average() * 100.0) / 100.0);
        map.put("scale_min", 1);
        map.put("scale_max", 5);
        map.put("count", rating.count());
        return map;
    }

    private Optional<UcpProductDto> toProductDto(CatalogQueryPort.ProductView view, List<String> requestedIds,
            boolean isLookup) {
        if (view == null || view.variants() == null || view.variants().isEmpty()) {
            return Optional.empty();
        }

        String currency = resolveCurrency(view.variants());
        List<UcpVariantDto> variants = mapVariants(view, requestedIds, isLookup, currency);
        if (variants.isEmpty()) {
            return Optional.empty();
        }

        UcpPriceRangeDto priceRange = calculatePriceRange(variants, currency);
        UcpPriceRangeDto listPriceRange = calculateListPriceRange(variants, currency);
        Map<String, Set<String>> optionValuesByName = aggregateOptionValues(view.variants());
        List<UcpProductOptionDto> options = buildOptions(optionValuesByName);
        List<UcpMediaDto> media = buildMedia(view);

        UcpDescriptionDto description = new UcpDescriptionDto(
                view.description() != null && !view.description().isBlank() ? view.description() : view.name());

        return Optional.of(new UcpProductDto(
                view.productId(),
                view.name(),
                description,
                priceRange,
                listPriceRange,
                variants,
                media,
                options,
                null,
                ratingMap(view.rating()),
                null,
                null,
                null,
                null));
    }

    private String resolveCurrency(List<CatalogQueryPort.VariantView> variants) {
        for (CatalogQueryPort.VariantView v : variants) {
            if (v.currency() != null && !v.currency().isBlank()) {
                return v.currency();
            }
        }
        return marketCurrency;
    }

    private List<UcpVariantDto> mapVariants(
            CatalogQueryPort.ProductView view,
            List<String> requestedIds,
            boolean isLookup,
            String defaultCurrency) {
        List<UcpVariantDto> variants = new ArrayList<>();
        for (int i = 0; i < view.variants().size(); i++) {
            CatalogQueryPort.VariantView v = view.variants().get(i);
            String currency = (v.currency() != null && !v.currency().isBlank()) ? v.currency() : defaultCurrency;
            long priceMinor = UcpCurrencyUtil.toMinorUnits(v.price(), currency);

            List<UcpSelectedOptionDto> selectedOptions = extractSelectedOptions(v.attributeValues());
            List<UcpInputCorrelationDto> inputs = determineVariantInputs(view.productId(), v.skuId(), i, requestedIds,
                    isLookup);
            if (inputs != null && inputs.isEmpty()) {
                // Lookup: a variant no requested identifier resolves to is not returned.
                continue;
            }

            UcpPriceDto variantPrice = new UcpPriceDto(priceMinor, currency);
            UcpPriceDto variantListPrice = null;
            if (v.originalPrice() != null && v.price() != null
                    && v.originalPrice().compareTo(v.price()) > 0) {
                variantListPrice = new UcpPriceDto(UcpCurrencyUtil.toMinorUnits(v.originalPrice(), currency), currency);
            }
            UcpAvailabilityDto availability = new UcpAvailabilityDto(v.available(),
                    v.available() ? STATUS_IN_STOCK : STATUS_OUT_OF_STOCK);

            String displayName = v.displayName() != null ? v.displayName() : view.name();
            UcpDescriptionDto desc = new UcpDescriptionDto(
                    view.description() != null && !view.description().isBlank() ? view.description() : view.name());

            variants.add(new UcpVariantDto(
                    v.skuId(),
                    displayName,
                    desc,
                    variantPrice,
                    variantListPrice,
                    null,
                    availability,
                    selectedOptions,
                    null,
                    inputs));
        }
        return variants;
    }

    private List<UcpInputCorrelationDto> determineVariantInputs(
            String productId,
            String skuId,
            int variantIndex,
            List<String> requestedIds,
            boolean isLookup) {
        if (!isLookup || requestedIds == null) {
            return null;
        }

        List<UcpInputCorrelationDto> inputs = new ArrayList<>();
        if (requestedIds.contains(skuId)) {
            inputs.add(new UcpInputCorrelationDto(skuId, MATCH_EXACT));
        }
        if (requestedIds.contains(productId)) {
            inputs.add(new UcpInputCorrelationDto(productId, variantIndex == 0 ? MATCH_FEATURED : MATCH_EXACT));
        }
        return inputs;
    }

    private List<UcpSelectedOptionDto> extractSelectedOptions(Map<String, String> attributeValues) {
        if (attributeValues == null || attributeValues.isEmpty()) {
            return null;
        }
        List<UcpSelectedOptionDto> selected = new ArrayList<>();
        for (Map.Entry<String, String> attr : attributeValues.entrySet()) {
            selected.add(new UcpSelectedOptionDto(attr.getKey(), attr.getValue(), null));
        }
        return selected;
    }

    private UcpPriceRangeDto calculatePriceRange(List<UcpVariantDto> variants, String currency) {
        long minPrice = variants.get(0).price().amount();
        long maxPrice = minPrice;
        for (UcpVariantDto v : variants) {
            long price = v.price().amount();
            if (price < minPrice) {
                minPrice = price;
            }
            if (price > maxPrice) {
                maxPrice = price;
            }
        }
        return new UcpPriceRangeDto(
                new UcpPriceDto(minPrice, currency),
                new UcpPriceDto(maxPrice, currency));
    }

    private UcpPriceRangeDto calculateListPriceRange(List<UcpVariantDto> variants, String currency) {
        Long minListPrice = null;
        Long maxListPrice = null;
        for (UcpVariantDto v : variants) {
            if (v.listPrice() == null || v.listPrice().amount() == null) {
                continue;
            }
            long amount = v.listPrice().amount();
            if (minListPrice == null || amount < minListPrice) {
                minListPrice = amount;
            }
            if (maxListPrice == null || amount > maxListPrice) {
                maxListPrice = amount;
            }
        }
        if (minListPrice == null) {
            return null;
        }
        return new UcpPriceRangeDto(
                new UcpPriceDto(minListPrice, currency),
                new UcpPriceDto(maxListPrice, currency));
    }

    private Map<String, Set<String>> aggregateOptionValues(List<CatalogQueryPort.VariantView> variants) {
        Map<String, Set<String>> optionValuesByName = new LinkedHashMap<>();
        for (CatalogQueryPort.VariantView v : variants) {
            if (v.attributeValues() != null) {
                for (Map.Entry<String, String> entry : v.attributeValues().entrySet()) {
                    optionValuesByName.computeIfAbsent(entry.getKey(), k -> new LinkedHashSet<>())
                            .add(entry.getValue());
                }
            }
        }
        return optionValuesByName;
    }

    private List<UcpProductOptionDto> buildOptions(Map<String, Set<String>> optionValuesByName) {
        if (optionValuesByName.isEmpty()) {
            return null;
        }
        List<UcpProductOptionDto> options = new ArrayList<>();
        for (Map.Entry<String, Set<String>> entry : optionValuesByName.entrySet()) {
            List<UcpOptionValueDto> optionValues = entry.getValue().stream()
                    .map(val -> new UcpOptionValueDto(val, null, true, true))
                    .toList();
            options.add(new UcpProductOptionDto(entry.getKey(), optionValues));
        }
        return options;
    }

    private List<UcpMediaDto> buildMedia(CatalogQueryPort.ProductView view) {
        if (view.imageUrls() == null || view.imageUrls().isEmpty()) {
            return null;
        }
        return view.imageUrls().stream()
                .map(url -> new UcpMediaDto("image", url, view.name()))
                .toList();
    }

    private List<UcpSelectedOptionDto> determineSelectedOptions(
            UcpProductDetailRequest request,
            UcpProductDto productDto) {
        if (request != null && request.selected() != null && !request.selected().isEmpty()) {
            return request.selected();
        }
        if (productDto.variants() != null && !productDto.variants().isEmpty()) {
            return productDto.variants().get(0).options();
        }
        return null;
    }

    private void validateSchema(String schemaUri, Object response) {
        if (schemaValidator == null) {
            return;
        }
        try {
            schemaValidator.validate(schemaUri, objectMapper.valueToTree(response));
        } catch (UcpProtocolException e) {
            throw e;
        } catch (Exception e) {
            throw new UcpProtocolException(500, "schema_validation_failed",
                    "Response schema validation error: " + e.getMessage(), "error", null);
        }
    }
    private void validateRequestSchema(String schemaUri, Object request) {
        if (schemaValidator == null || request == null) {
            return;
        }
        try {
            schemaValidator.validateRequest(schemaUri, objectMapper.valueToTree(request));
        } catch (RuntimeException ex) {
            String message = ex.getMessage() == null ? "Request payload is invalid" : ex.getMessage();
            if (message.length() > 300) {
                message = message.substring(0, 300);
            }
            throw new UcpProtocolException(400, "invalid_request",
                    "Request failed schema validation: " + message, "error", null);
        }
    }

}
