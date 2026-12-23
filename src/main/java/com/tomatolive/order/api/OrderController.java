package com.tomatolive.order.api;

import com.tomatolive.order.application.CanonicalJsonHasher;
import com.tomatolive.order.application.CreateResult;
import com.tomatolive.order.application.OrderQueryService;
import com.tomatolive.order.application.OrderService;
import com.tomatolive.shared.security.CurrentActor;
import com.tomatolive.shared.security.Role;
import com.tomatolive.shared.web.ApiException;
import com.tomatolive.shared.web.ErrorCode;
import io.swagger.v3.oas.annotations.Operation;
import io.swagger.v3.oas.annotations.Parameter;
import io.swagger.v3.oas.annotations.media.Content;
import io.swagger.v3.oas.annotations.media.Schema;
import io.swagger.v3.oas.annotations.responses.ApiResponse;
import java.net.URI;
import java.util.UUID;
import org.springframework.http.HttpHeaders;
import org.springframework.http.HttpStatus;
import org.springframework.http.MediaType;
import org.springframework.http.ResponseEntity;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestHeader;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.RestController;
import tools.jackson.core.JacksonException;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.json.JsonMapper;

@RestController
class OrderController {

    static final String IDEMPOTENCY_HEADER = "Idempotency-Key";
    static final String REPLAYED_HEADER = "Idempotent-Replayed";

    private final OrderService orders;
    private final OrderQueryService queries;
    private final CanonicalJsonHasher hasher;
    private final JsonMapper mapper;

    OrderController(OrderService orders, OrderQueryService queries, CanonicalJsonHasher hasher, JsonMapper mapper) {
        this.orders = orders;
        this.queries = queries;
        this.hasher = hasher;
        this.mapper = mapper;
    }

    @Operation(
            summary = "Place an order (idempotent)",
            description = "Requires the Idempotency-Key header. The same key and body replays the stored response"
                    + " with Idempotent-Replayed: true; the same key with another body gives 422."
                    + " The total is always computed server-side.")
    @ApiResponse(
            responseCode = "201",
            description = "Order created (or replayed)",
            content = @Content(schema = @Schema(implementation = OrderResponse.class)))
    @PostMapping("/api/orders")
    ResponseEntity<String> create(
            CurrentActor actor,
            @Parameter(description = "1-255 visible ASCII characters, unique per request intent")
                    @RequestHeader(value = IDEMPOTENCY_HEADER, required = false)
                    String key,
            @RequestBody JsonNode body) {
        if (!actor.is(Role.CUSTOMER)) {
            throw new ApiException(ErrorCode.FORBIDDEN, "Only customers can place orders.");
        }
        requireValidKey(key);
        CreateOrderRequest request;
        try {
            request = mapper.treeToValue(OrderBodyNormalizer.normalize(body), CreateOrderRequest.class);
        } catch (JacksonException e) {
            throw new ApiException(ErrorCode.MALFORMED_REQUEST, "The request body could not be read.");
        }
        if (request == null) {
            throw new ApiException(ErrorCode.MALFORMED_REQUEST, "The request body must be a JSON object.");
        }
        CreateResult result = orders.create(actor, key, hasher.hash(body), request.toCommand());

        ResponseEntity.BodyBuilder response = ResponseEntity.status(HttpStatus.valueOf(result.status()))
                .contentType(MediaType.APPLICATION_JSON)
                .header(
                        HttpHeaders.LOCATION,
                        URI.create("/api/orders/" + result.orderId()).toString());
        if (result.replayed()) {
            response.header(REPLAYED_HEADER, "true");
        }
        return response.body(result.body());
    }

    @Operation(
            summary = "Get an order",
            description = "Visible to the owning customer, the owning restaurant, the assigned rider and admins."
                    + " Anyone else gets 403; an unknown id gets 404.")
    @GetMapping("/api/orders/{id}")
    OrderResponse get(CurrentActor actor, @PathVariable UUID id) {
        return queries.get(actor, id);
    }

    @Operation(summary = "List own orders, newest first", description = "size is capped at 50.")
    @GetMapping("/api/orders")
    OrderPageResponse list(
            CurrentActor actor,
            @RequestParam(required = false) Integer page,
            @RequestParam(required = false) Integer size) {
        return queries.list(actor, page, size);
    }

    private static void requireValidKey(String key) {
        if (key == null || key.isEmpty() || key.length() > 255 || !key.chars().allMatch(c -> c >= 0x21 && c <= 0x7e)) {
            throw new ApiException(
                    ErrorCode.IDEMPOTENCY_KEY_REQUIRED,
                    "The Idempotency-Key header is required: 1-255 visible ASCII characters.");
        }
    }
}
