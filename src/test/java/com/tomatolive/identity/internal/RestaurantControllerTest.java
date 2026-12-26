package com.tomatolive.identity.internal;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.when;

import com.tomatolive.identity.ActorDirectory;
import com.tomatolive.settings.DeliverySettings;
import com.tomatolive.shared.geo.GeoPoint;
import com.tomatolive.shared.security.CurrentActor;
import com.tomatolive.shared.security.Role;
import java.util.List;
import java.util.Optional;
import java.util.UUID;
import org.junit.jupiter.api.Test;

/** REQ-021: an empty list is only reported as filtered when there are restaurants to filter out. */
class RestaurantControllerTest {

    private final RestaurantRepository restaurants = mock(RestaurantRepository.class);
    private final ActorDirectory directory = mock(ActorDirectory.class);
    private final RestaurantController controller =
            new RestaurantController(restaurants, directory, mock(DeliverySettings.class));

    @Test
    void aCustomerWithAHomeButNoRestaurantsAtAllIsNotFilteredByDistance() {
        CurrentActor customer = new CurrentActor(UUID.randomUUID(), Role.CUSTOMER);
        when(directory.customerHome(customer.id())).thenReturn(Optional.of(new GeoPoint(12.9, 77.6)));
        when(restaurants.findAllByOrderByNameAscIdAsc()).thenReturn(List.of());

        RestaurantListResponse response = controller.list(customer);

        assertThat(response.items()).isEmpty();
        assertThat(response.filteredByDistance()).isFalse();
    }
}
