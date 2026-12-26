package com.tomatolive.identity.internal;

import com.tomatolive.identity.ActorDirectory;
import com.tomatolive.identity.MenuItemInfo;
import com.tomatolive.identity.RestaurantInfo;
import com.tomatolive.shared.approval.ApprovalStatus;
import com.tomatolive.shared.geo.GeoPoint;
import java.util.List;
import java.util.Optional;
import java.util.UUID;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

@Service
@Transactional(readOnly = true)
class ActorDirectoryImpl implements ActorDirectory {

    private final RestaurantRepository restaurants;
    private final CustomerRepository customers;
    private final MenuItemRepository menus;

    ActorDirectoryImpl(RestaurantRepository restaurants, CustomerRepository customers, MenuItemRepository menus) {
        this.restaurants = restaurants;
        this.customers = customers;
        this.menus = menus;
    }

    @Override
    public Optional<RestaurantInfo> restaurant(UUID restaurantId) {
        return restaurants
                .findById(restaurantId)
                .map(r -> new RestaurantInfo(
                        r.getId(),
                        r.getName(),
                        new GeoPoint(r.getLat(), r.getLng()),
                        r.getCell(),
                        r.getDefaultPrepMinutes(),
                        r.getApprovalStatus() == ApprovalStatus.APPROVED));
    }

    @Override
    public Optional<GeoPoint> customerHome(UUID customerId) {
        return customers
                .findById(customerId)
                .filter(c -> c.getHomeLat() != null && c.getHomeLng() != null)
                .map(c -> new GeoPoint(c.getHomeLat(), c.getHomeLng()));
    }

    @Override
    public boolean customerExists(UUID customerId) {
        return customers.existsById(customerId);
    }

    @Override
    public List<MenuItemInfo> menu(UUID restaurantId) {
        return menus.findByRestaurantIdAndAvailableTrueOrderByNameAscIdAsc(restaurantId).stream()
                .map(m -> new MenuItemInfo(m.getId(), m.getName(), m.getPrice()))
                .toList();
    }

    @Override
    public List<MenuItemInfo> hiddenMenu(UUID restaurantId) {
        return menus.findByRestaurantIdAndAvailableFalseOrderByNameAscIdAsc(restaurantId).stream()
                .map(m -> new MenuItemInfo(m.getId(), m.getName(), m.getPrice()))
                .toList();
    }
}
