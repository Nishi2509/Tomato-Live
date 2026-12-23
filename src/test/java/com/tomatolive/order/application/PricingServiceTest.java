package com.tomatolive.order.application;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.when;

import com.tomatolive.identity.ActorDirectory;
import com.tomatolive.identity.MenuItemInfo;
import com.tomatolive.shared.config.AppProperties;
import java.math.BigDecimal;
import java.util.List;
import java.util.UUID;
import org.junit.jupiter.api.Test;
import tools.jackson.databind.json.JsonMapper;

class PricingServiceTest {

    private static final UUID RESTAURANT = UUID.randomUUID();
    private static final MenuItemInfo BIRYANI =
            new MenuItemInfo(UUID.randomUUID(), "Biryani", new BigDecimal("249.00"));

    private final ActorDirectory directory = mock(ActorDirectory.class);
    private final AppProperties props = new AppProperties(
            null, null, null, null, null, null, null, null, new BigDecimal("199.00"), true, false, List.of());
    private final PricingService pricing = new PricingService(directory, props);

    PricingServiceTest() {
        when(directory.menu(RESTAURANT)).thenReturn(List.of(BIRYANI));
    }

    @Test
    void menuPriceBeatsClientPriceAndMatchesByIdOrName() {
        var priced = pricing.price(
                RESTAURANT,
                List.of(
                        new CreateOrderCommand.Line(BIRYANI.id().toString(), null, 2, new BigDecimal("1")),
                        new CreateOrderCommand.Line(null, " biryani ", 1, null)));
        assertThat(priced).extracting(PricingService.Priced::unitPrice).containsOnly(new BigDecimal("249.00"));
        assertThat(PricingService.total(priced)).isEqualByComparingTo("747.00");
    }

    @Test
    void clientPriceThenDefaultForUnknownItems() {
        var priced = pricing.price(
                RESTAURANT,
                List.of(
                        new CreateOrderCommand.Line("x", "Soup", 2, new BigDecimal("10.5")),
                        new CreateOrderCommand.Line(null, null, 1, null)));
        assertThat(priced.get(0).lineTotal()).isEqualByComparingTo("21.00");
        assertThat(priced.get(1).unitPrice()).isEqualByComparingTo("199.00");
        assertThat(priced.get(1).name()).isEqualTo("Item");
    }

    @Test
    void canonicalHashIgnoresKeyOrderAndWhitespaceButNotValues() {
        JsonMapper mapper = JsonMapper.builder().build();
        var h = new CanonicalJsonHasher(mapper);
        var a = h.hash(mapper.readTree("{\"a\":1,\"b\":[{\"y\":2,\"x\":1}]}"));
        var b = h.hash(mapper.readTree("{ \"b\" : [ {\"x\":1, \"y\":2} ], \"a\":1 }"));
        var c = h.hash(mapper.readTree("{\"a\":2,\"b\":[{\"y\":2,\"x\":1}]}"));
        assertThat(a).isEqualTo(b).isNotEqualTo(c).hasSize(64);
    }
}
