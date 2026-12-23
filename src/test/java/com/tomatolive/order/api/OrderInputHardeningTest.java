package com.tomatolive.order.api;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import com.tomatolive.order.application.CreateOrderCommand;
import com.tomatolive.shared.web.ApiException;
import com.tomatolive.shared.web.ErrorCode;
import java.util.UUID;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;
import tools.jackson.databind.json.JsonMapper;

/** T-024: lenient aliases and input rejections (BUG-001..004), without Spring or a database. */
class OrderInputHardeningTest {

    private static final JsonMapper MAPPER = JsonMapper.builder()
            .propertyNamingStrategy(tools.jackson.databind.PropertyNamingStrategies.SNAKE_CASE)
            .disable(tools.jackson.databind.DeserializationFeature.FAIL_ON_UNKNOWN_PROPERTIES)
            .build();
    private static final String RID = UUID.randomUUID().toString();
    private static final String IID = UUID.randomUUID().toString();

    private static CreateOrderCommand command(String json) {
        CreateOrderRequest request =
                MAPPER.treeToValue(OrderBodyNormalizer.normalize(MAPPER.readTree(json)), CreateOrderRequest.class);
        return request.toCommand();
    }

    @ParameterizedTest
    @ValueSource(strings = {"delivery", "delivery_address", "dropoff", "delivery_location"})
    void addressGivenAsStringIsAcceptedAndUsesDefaultLocation(String key) {
        CreateOrderCommand cmd = command("{\"restaurant_id\":\"" + RID + "\",\"" + key
                + "\":\"12 MG Road\",\"items\":[{\"name\":\"a\",\"quantity\":1}]}");
        assertThat(cmd.restaurantId()).isEqualTo(UUID.fromString(RID));
        assertThat(cmd.delivery()).isNull();
    }

    @Test
    void deliveryAddressObjectIsAKnownAlias() {
        CreateOrderCommand cmd = command("{\"restaurant_id\":\"" + RID
                + "\",\"delivery_address\":{\"lat\":12.9,\"lng\":77.5},\"items\":[{\"name\":\"a\"}]}");
        assertThat(cmd.delivery()).isNotNull();
        assertThat(cmd.delivery().lat()).isEqualTo(12.9);
    }

    @Test
    void restaurantNestedObjectAndUuidAliasesAreAccepted() {
        assertThat(command("{\"restaurant\":{\"id\":\"" + RID + "\"},\"items\":[{\"name\":\"a\"}]}")
                        .restaurantId())
                .isEqualTo(UUID.fromString(RID));
        assertThat(command("{\"restaurant_uuid\":\"" + RID + "\",\"items\":[{\"name\":\"a\"}]}")
                        .restaurantId())
                .isEqualTo(UUID.fromString(RID));
        assertThat(command("{\"restaurant\":\"" + RID + "\",\"items\":[{\"name\":\"a\"}]}")
                        .restaurantId())
                .isEqualTo(UUID.fromString(RID));
    }

    @Test
    void plainStringItemsBecomeQuantityOneItemIds() {
        CreateOrderCommand cmd = command("{\"restaurant_id\":\"" + RID + "\",\"items\":[\"" + IID + "\"]}");
        assertThat(cmd.items()).hasSize(1);
        assertThat(cmd.items().get(0).itemId()).isEqualTo(IID);
        assertThat(cmd.items().get(0).quantity()).isEqualTo(1);
    }

    @ParameterizedTest
    @ValueSource(strings = {"2", "\"2\"", "2.0", "\"2.00\""})
    void wholeNumberQuantitiesAreAccepted(String quantity) {
        CreateOrderCommand cmd = command(
                "{\"restaurant_id\":\"" + RID + "\",\"items\":[{\"name\":\"a\",\"quantity\":" + quantity + "}]}");
        assertThat(cmd.items().get(0).quantity()).isEqualTo(2);
    }

    @ParameterizedTest
    @ValueSource(strings = {"2.5", "\"2.5\"", "0.1"})
    void fractionalQuantityIsRejectedWithAFieldError(String quantity) {
        assertThatThrownBy(() -> command(
                        "{\"restaurant_id\":\"" + RID + "\",\"items\":[{\"name\":\"a\",\"qty\":" + quantity + "}]}"))
                .isInstanceOfSatisfying(ApiException.class, e -> {
                    assertThat(e.code()).isEqualTo(ErrorCode.VALIDATION_FAILED);
                    assertThat(e.errors())
                            .anySatisfy(err -> assertThat(err).containsEntry("field", "items[0].quantity"));
                });
    }

    @Test
    void controlCharactersInNameAndNotesAreRejectedButTabAndNewlineAreNot() {
        assertThatThrownBy(() -> command("{\"restaurant_id\":\"" + RID
                        + "\",\"notes\":\"a\\u0000b\",\"items\":[{\"name\":\"bad\\u0000name\"}]}"))
                .isInstanceOfSatisfying(
                        ApiException.class,
                        e -> assertThat(e.errors())
                                .extracting(err -> err.get("field"))
                                .contains("items[0].name", "notes"));
        assertThat(command("{\"restaurant_id\":\"" + RID + "\",\"notes\":\"a\\tb\\nc\",\"items\":[{\"name\":\"x\"}]}")
                        .items())
                .hasSize(1);
    }

    @Test
    void statusAliasesBindToStatus() {
        for (String key :
                new String[] {"state", "order_status", "target_status", "new_state", "to", "new_status", "newStatus"}) {
            OrderStatusRequest request = MAPPER.readValue("{\"" + key + "\":\"ACCEPTED\"}", OrderStatusRequest.class);
            assertThat(request.status()).as(key).isEqualTo("ACCEPTED");
        }
    }
}
