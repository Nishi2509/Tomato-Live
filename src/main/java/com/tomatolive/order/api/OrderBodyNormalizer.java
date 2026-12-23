package com.tomatolive.order.api;

import com.tomatolive.shared.web.ApiException;
import com.tomatolive.shared.web.ErrorCode;
import com.tomatolive.shared.web.Problems;
import java.math.BigDecimal;
import java.util.List;
import java.util.Map;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.node.ArrayNode;
import tools.jackson.databind.node.ObjectNode;

/**
 * Rewrites the plausible-but-odd create-order shapes into the canonical one before binding (ADR-0017):
 * a free-text delivery address (accepted and ignored: nothing is stored and the customer's home location
 * is used), a nested {@code restaurant} object, plain-string items and
 * whole-number quantities. Fractional quantities are rejected here, because binding would truncate them.
 */
final class OrderBodyNormalizer {

    private static final List<String> ADDRESS_KEYS = List.of(
            "delivery",
            "delivery_address",
            "deliveryAddress",
            "dropoff",
            "delivery_location",
            "deliveryLocation",
            "location");
    private static final List<String> QUANTITY_KEYS = List.of("quantity", "qty", "count");

    private OrderBodyNormalizer() {}

    /** Returns a normalized copy; the input (which is hashed for idempotency) is not modified. */
    static JsonNode normalize(JsonNode body) {
        if (body == null || !body.isObject()) {
            return body;
        }
        ObjectNode copy = (ObjectNode) body.deepCopy();
        dropAddressStrings(copy);
        flattenRestaurant(copy);
        JsonNode items = copy.get("items");
        if (items instanceof ArrayNode array) {
            for (int i = 0; i < array.size(); i++) {
                JsonNode item = array.get(i);
                if (item.isString()) {
                    ObjectNode wrapped = array.objectNode();
                    wrapped.put("item_id", item.asString());
                    array.set(i, wrapped);
                } else if (item instanceof ObjectNode object) {
                    normalizeQuantity(object, i);
                }
            }
        }
        return copy;
    }

    private static void dropAddressStrings(ObjectNode body) {
        for (String key : ADDRESS_KEYS) {
            JsonNode value = body.get(key);
            if (value != null && value.isString()) {
                // Text is accepted and ignored: no address is stored, the customer's registered location is used.
                body.remove(key);
            }
        }
    }

    private static void flattenRestaurant(ObjectNode body) {
        JsonNode restaurant = body.get("restaurant");
        if (restaurant == null) {
            return;
        }
        JsonNode id = restaurant.isObject() ? firstPresent(restaurant, "id", "restaurant_id", "uuid") : restaurant;
        if (id != null && id.isString() && !body.hasNonNull("restaurant_id") && !body.hasNonNull("restaurantId")) {
            body.put("restaurant_id", id.asString());
        }
    }

    private static JsonNode firstPresent(JsonNode object, String... keys) {
        for (String key : keys) {
            JsonNode value = object.get(key);
            if (value != null && !value.isNull()) {
                return value;
            }
        }
        return null;
    }

    private static void normalizeQuantity(ObjectNode item, int index) {
        for (String key : QUANTITY_KEYS) {
            JsonNode value = item.get(key);
            if (value == null || value.isNull() || value.isIntegralNumber()) {
                continue;
            }
            BigDecimal number = null;
            if (value.isNumber()) {
                number = value.isFloatingPointNumber() && !Double.isFinite(value.doubleValue())
                        ? null
                        : value.decimalValue();
            } else if (value.isString()) {
                try {
                    number = new BigDecimal(value.asString().trim());
                } catch (NumberFormatException e) {
                    number = null; // left as is: binding rejects it as malformed
                }
            }
            if (number == null) {
                continue;
            }
            if (number.stripTrailingZeros().scale() > 0) {
                throw new ApiException(
                        ErrorCode.VALIDATION_FAILED,
                        "Request validation failed.",
                        List.<Map<String, Object>>of(Problems.fieldError(
                                "items[" + index + "].quantity", "must be a whole number", value.asString())));
            }
            if (number.toBigInteger().bitLength() < 31) {
                item.put(key, number.toBigInteger().intValue());
            }
        }
    }
}
