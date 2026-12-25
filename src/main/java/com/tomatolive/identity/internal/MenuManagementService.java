package com.tomatolive.identity.internal;

import com.tomatolive.shared.security.CurrentActor;
import com.tomatolive.shared.security.Role;
import com.tomatolive.shared.web.ApiException;
import com.tomatolive.shared.web.ErrorCode;
import java.math.BigDecimal;
import java.math.RoundingMode;
import java.util.UUID;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

/**
 * A restaurant manages its own menu (REQ-016). Items are never deleted because orders reference
 * them; a price change only affects future orders since order lines store their own unit price.
 */
@Service
class MenuManagementService {

    private final RestaurantRepository restaurants;
    private final MenuItemRepository menus;

    MenuManagementService(RestaurantRepository restaurants, MenuItemRepository menus) {
        this.restaurants = restaurants;
        this.menus = menus;
    }

    @Transactional(readOnly = true)
    ManagedMenuResponse list(CurrentActor actor, UUID restaurantId) {
        requireOwner(actor, restaurantId);
        return new ManagedMenuResponse(menus.findByRestaurantIdOrderByNameAscIdAsc(restaurantId).stream()
                .map(ManagedMenuItem::of)
                .toList());
    }

    @Transactional
    ManagedMenuItem add(CurrentActor actor, UUID restaurantId, CreateMenuItemRequest request) {
        requireOwner(actor, restaurantId);
        MenuItem item = new MenuItem(UUID.randomUUID(), restaurantId, request.name(), scale(request.price()));
        return ManagedMenuItem.of(menus.save(item));
    }

    @Transactional
    ManagedMenuItem update(CurrentActor actor, UUID restaurantId, UUID itemId, UpdateMenuItemRequest request) {
        requireOwner(actor, restaurantId);
        if (request.isEmpty()) {
            throw new ApiException(ErrorCode.BAD_REQUEST, "Provide at least one of name, price or available.");
        }
        MenuItem item = menus.findById(itemId)
                .filter(m -> m.getRestaurantId().equals(restaurantId))
                .orElseThrow(() -> new ApiException(ErrorCode.NOT_FOUND, "Menu item not found."));
        if (request.name() != null) {
            item.rename(request.name());
        }
        if (request.price() != null) {
            item.reprice(scale(request.price()));
        }
        if (request.available() != null) {
            item.setAvailable(request.available());
        }
        return ManagedMenuItem.of(item);
    }

    /** Only the restaurant itself (its id is the account id) may touch its menu; 404 if it does not exist. */
    private void requireOwner(CurrentActor actor, UUID restaurantId) {
        if (!actor.is(Role.RESTAURANT) || !actor.id().equals(restaurantId)) {
            if (!restaurants.existsById(restaurantId)) {
                throw new ApiException(ErrorCode.NOT_FOUND, "Restaurant not found.");
            }
            throw new ApiException(ErrorCode.FORBIDDEN, "You can only manage your own menu.");
        }
    }

    private static BigDecimal scale(BigDecimal price) {
        return price.setScale(2, RoundingMode.UNNECESSARY);
    }
}
