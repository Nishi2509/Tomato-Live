package com.tomatolive.order.api;

import com.fasterxml.jackson.annotation.JsonAlias;
import com.tomatolive.order.application.CreateOrderCommand;
import com.tomatolive.shared.geo.GeoPoint;
import com.tomatolive.shared.web.ApiException;
import com.tomatolive.shared.web.ErrorCode;
import com.tomatolive.shared.web.Problems;
import io.swagger.v3.oas.annotations.media.Schema;
import java.math.BigDecimal;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.UUID;

/**
 * Lenient create-order body (ADR-0017): snake_case, unknown fields ignored, common aliases
 * accepted. Any client {@code total} is not even bound.
 */
@Schema(
        name = "CreateOrderRequest",
        description = "A free-text delivery address (delivery, delivery_address as a string) is accepted and"
                + " ignored; the customer's home location is used. restaurant may be {\"id\": ...} or"
                + " restaurant_uuid; items may be plain item id strings (quantity 1); quantity must be a whole"
                + " number.")
public record CreateOrderRequest(
        @JsonAlias({"restaurantId", "restaurant_uuid", "restaurantUuid"})
        String restaurantId,

        List<Item> items,

        @JsonAlias({"dropoff", "delivery_location", "deliveryLocation", "delivery_address", "deliveryAddress"})
        Location delivery,

        @JsonAlias({"latitude", "delivery_lat", "deliveryLat"})
        Double lat,

        @JsonAlias({"longitude", "lon", "delivery_lng", "deliveryLng"})
        Double lng,

        String notes) {

    static final int MAX_ITEMS = 50;
    static final int MAX_QUANTITY = 99;
    static final BigDecimal MAX_PRICE = BigDecimal.valueOf(10_000);

    @Schema(description = "Accepted aliases: menu_item_id or id; qty or count; unit_price or amount")
    public record Item(
            @JsonAlias({"menuItemId", "menu_item_id", "id"}) String itemId,
            String name,
            @JsonAlias({"qty", "count"}) Integer quantity,

            @JsonAlias({"unitPrice", "unit_price", "amount"})
            BigDecimal price) {}

    @Schema(description = "Accepted aliases for the longitude: lon, longitude; for the latitude: latitude")
    public record Location(
            @JsonAlias({"latitude"}) Double lat,
            @JsonAlias({"longitude", "lon"}) Double lng) {}

    static final String CONTROL_MESSAGE = "must not contain control characters";

    /** True for control characters other than tab, newline and carriage return (Postgres rejects NUL). */
    static boolean hasControlCharacters(String text) {
        return text != null
                && text.chars().anyMatch(c -> Character.isISOControl(c) && c != '\t' && c != '\n' && c != '\r');
    }

    /** Validates and converts; every problem is reported at once as a 400 validation-failed. */
    public CreateOrderCommand toCommand() {
        List<Map<String, Object>> errors = new ArrayList<>();

        UUID restaurant = null;
        if (restaurantId == null || restaurantId.isBlank()) {
            errors.add(Problems.fieldError("restaurant_id", "must not be blank", null));
        } else {
            try {
                restaurant = UUID.fromString(restaurantId.trim());
            } catch (IllegalArgumentException e) {
                errors.add(Problems.fieldError("restaurant_id", "must be a UUID", restaurantId));
            }
        }

        List<CreateOrderCommand.Line> lines = new ArrayList<>();
        if (items == null || items.isEmpty()) {
            errors.add(Problems.fieldError("items", "must contain at least one item", null));
        } else if (items.size() > MAX_ITEMS) {
            errors.add(Problems.fieldError("items", "must contain at most " + MAX_ITEMS + " items", null));
        } else {
            for (int i = 0; i < items.size(); i++) {
                Item item = items.get(i);
                String f = "items[" + i + "]";
                if (item == null) {
                    errors.add(Problems.fieldError(f, "must not be null", null));
                    continue;
                }
                int quantity = item.quantity() == null ? 1 : item.quantity();
                if (quantity < 1 || quantity > MAX_QUANTITY) {
                    errors.add(Problems.fieldError(
                            f + ".quantity", "must be between 1 and " + MAX_QUANTITY, item.quantity()));
                }
                if (item.price() != null
                        && (item.price().signum() < 0 || item.price().compareTo(MAX_PRICE) > 0)) {
                    errors.add(Problems.fieldError(f + ".price", "must be between 0 and " + MAX_PRICE, item.price()));
                }
                if (hasControlCharacters(item.itemId())) {
                    // the id is stored as the item name when it is not on the menu (PricingService)
                    errors.add(Problems.fieldError(f + ".item_id", CONTROL_MESSAGE, null));
                }
                if (hasControlCharacters(item.name())) {
                    errors.add(Problems.fieldError(f + ".name", CONTROL_MESSAGE, null));
                }
                lines.add(new CreateOrderCommand.Line(item.itemId(), item.name(), quantity, item.price()));
            }
        }

        if (hasControlCharacters(notes)) {
            errors.add(Problems.fieldError("notes", CONTROL_MESSAGE, null));
        }

        GeoPoint drop = null;
        Double dLat = delivery != null && delivery.lat() != null ? delivery.lat() : lat;
        Double dLng = delivery != null && delivery.lng() != null ? delivery.lng() : lng;
        if (dLat != null || dLng != null) {
            if (dLat == null || dLng == null) {
                errors.add(Problems.fieldError("delivery", "needs both lat and lng", null));
            } else {
                try {
                    drop = new GeoPoint(dLat, dLng);
                } catch (IllegalArgumentException e) {
                    errors.add(Problems.fieldError("delivery", "coordinates out of range", dLat + "," + dLng));
                }
            }
        }

        if (!errors.isEmpty()) {
            throw new ApiException(ErrorCode.VALIDATION_FAILED, "Request validation failed.", errors);
        }
        return new CreateOrderCommand(restaurant, lines, drop);
    }
}
