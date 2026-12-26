package com.tomatolive.identity.internal;

import com.tomatolive.identity.ActorProvisioning;
import com.tomatolive.shared.config.AppProperties;
import com.tomatolive.shared.geo.GeoPoint;
import com.tomatolive.shared.geo.Geohash;
import com.tomatolive.shared.security.Role;
import java.math.BigDecimal;
import java.util.ArrayList;
import java.util.List;
import java.util.UUID;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

/** JDBC batch inserts: per-entity JPA saves would be far too slow for 500+ actors per call. */
@Service
class ActorProvisioningImpl implements ActorProvisioning {

    private static final String[] DEMO_DISHES = {"Margherita Pizza", "Veg Biryani", "Paneer Wrap"};
    private static final int DEFAULT_PREP_MINUTES = 15;

    private final JdbcTemplate jdbc;
    private final BigDecimal basePrice;

    ActorProvisioningImpl(JdbcTemplate jdbc, AppProperties props) {
        this.jdbc = jdbc;
        this.basePrice = props.defaultItemPrice();
    }

    @Override
    @Transactional
    public List<UUID> createCustomers(List<GeoPoint> homes) {
        List<UUID> ids = insertUsers(Role.CUSTOMER, homes.size(), "Customer");
        jdbc.batchUpdate(
                "INSERT INTO customer (id, home_lat, home_lng) VALUES (?, ?, ?)",
                indexes(homes.size()),
                500,
                (ps, i) -> {
                    ps.setObject(1, ids.get(i));
                    ps.setDouble(2, homes.get(i).lat());
                    ps.setDouble(3, homes.get(i).lng());
                });
        return ids;
    }

    @Override
    @Transactional
    public List<UUID> createRestaurants(List<GeoPoint> locations) {
        List<UUID> ids = insertUsers(Role.RESTAURANT, locations.size(), "Restaurant");
        List<Integer> idx = indexes(locations.size());
        jdbc.batchUpdate(
                "INSERT INTO restaurant (id, name, lat, lng, cell, default_prep_minutes) VALUES (?, ?, ?, ?, ?, ?)",
                idx,
                500,
                (ps, i) -> {
                    GeoPoint p = locations.get(i);
                    ps.setObject(1, ids.get(i));
                    // Every eval call adds a fresh batch; a short id tag keeps same-numbered ones apart in lists.
                    ps.setString(
                            2,
                            "Eval Restaurant " + (i + 1) + " · "
                                    + ids.get(i).toString().substring(0, 4));
                    ps.setDouble(3, p.lat());
                    ps.setDouble(4, p.lng());
                    ps.setString(5, Geohash.cell(p));
                    ps.setInt(6, DEFAULT_PREP_MINUTES);
                });
        List<Object[]> menu = new ArrayList<>(ids.size() * DEMO_DISHES.length);
        for (UUID rid : ids) {
            for (int d = 0; d < DEMO_DISHES.length; d++) {
                menu.add(
                        new Object[] {UUID.randomUUID(), rid, DEMO_DISHES[d], basePrice.add(BigDecimal.valueOf(d * 20L))
                        });
            }
        }
        jdbc.batchUpdate(
                "INSERT INTO menu_item (id, restaurant_id, name, price) VALUES (?, ?, ?, ?)", menu, 500, (ps, row) -> {
                    for (int c = 0; c < row.length; c++) {
                        ps.setObject(c + 1, row[c]);
                    }
                });
        return ids;
    }

    @Override
    @Transactional
    public List<UUID> createRiderUsers(int count) {
        return insertUsers(Role.RIDER, count, "Rider");
    }

    private List<UUID> insertUsers(Role role, int count, String label) {
        List<UUID> ids = new ArrayList<>(count);
        for (int i = 0; i < count; i++) {
            ids.add(UUID.randomUUID());
        }
        jdbc.batchUpdate(
                "INSERT INTO app_user (id, role, display_name) VALUES (?, ?, ?)", indexes(count), 500, (ps, i) -> {
                    ps.setObject(1, ids.get(i));
                    ps.setString(2, role.name());
                    ps.setString(3, "Eval " + label + " " + (i + 1));
                });
        return ids;
    }

    private static List<Integer> indexes(int n) {
        List<Integer> l = new ArrayList<>(n);
        for (int i = 0; i < n; i++) {
            l.add(i);
        }
        return l;
    }
}
