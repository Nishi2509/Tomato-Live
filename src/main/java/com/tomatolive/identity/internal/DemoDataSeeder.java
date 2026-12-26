package com.tomatolive.identity.internal;

import com.tomatolive.shared.geo.Geohash;
import com.tomatolive.shared.security.Role;
import java.math.BigDecimal;
import java.nio.charset.StandardCharsets;
import java.util.UUID;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.boot.ApplicationArguments;
import org.springframework.boot.ApplicationRunner;
import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty;
import org.springframework.core.env.Environment;
import org.springframework.core.env.Profiles;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.security.crypto.password.PasswordEncoder;
import org.springframework.stereotype.Component;
import org.springframework.transaction.support.TransactionTemplate;

/**
 * Demo accounts, only when {@code DEMO_SEED=true}. Java rather than a V3 migration because Flyway
 * SQL cannot branch on an env flag, and hashes need BCrypt. Ids are derived from the email, so a
 * re-run inserts nothing new (ON CONFLICT DO NOTHING).
 *
 * <p>It also inserts the {@code rider} rows (capacity 2, zero load) for the demo riders, which
 * strictly belong to the rider module; kept here so the seed stays in one place.
 */
@Component
@ConditionalOnProperty(prefix = "app", name = "demo-seed", havingValue = "true")
class DemoDataSeeder implements ApplicationRunner {

    static final String PASSWORD = "Demo@12345";

    private static final Logger log = LoggerFactory.getLogger(DemoDataSeeder.class);

    private final JdbcTemplate jdbc;
    private final PasswordEncoder encoder;
    private final TransactionTemplate tx;

    private final String adminPassword;
    private final boolean prod;

    DemoDataSeeder(
            JdbcTemplate jdbc,
            PasswordEncoder encoder,
            TransactionTemplate tx,
            Environment env,
            @Value("${app.demo.admin-password:}") String adminPassword) {
        this.jdbc = jdbc;
        this.encoder = encoder;
        this.tx = tx;
        this.adminPassword = adminPassword;
        this.prod = env.acceptsProfiles(Profiles.of("prod"));
    }

    @Override
    public void run(ApplicationArguments args) {
        tx.executeWithoutResult(status -> seed());
        log.info(
                "Demo data present (admin, customers, restaurants, riders); non-admin demo logins use the fixed demo password");
    }

    private void seed() {
        String hash = encoder.encode(PASSWORD);
        seedAdmin();

        UUID c1 = user("customer1@tomato.test", Role.CUSTOMER, "Demo Customer One", hash);
        UUID c2 = user("customer2@tomato.test", Role.CUSTOMER, "Demo Customer Two", hash);
        customer(c1, 12.9352, 77.6245);
        customer(c2, 12.9784, 77.6408);
        UUID c3 = user("customer3@tomato.test", Role.CUSTOMER, "Demo Customer Three", hash);
        customer(c3, 12.9611, 77.5800);

        UUID r1 = user("restaurant1@tomato.test", Role.RESTAURANT, "Demo Biryani House", hash);
        UUID r2 = user("restaurant2@tomato.test", Role.RESTAURANT, "Demo Pizza Corner", hash);
        restaurant(r1, "Demo Biryani House", 12.9716, 77.5946);
        restaurant(r2, "Demo Pizza Corner", 12.9500, 77.6100);
        menu(r1, "Chicken Biryani", "249.00");
        menu(r1, "Veg Biryani", "199.00");
        menu(r1, "Raita", "49.00");
        menu(r2, "Margherita Pizza", "299.00");
        menu(r2, "Garlic Bread", "129.00");
        menu(r2, "Cold Coffee", "99.00");
        UUID r3 = user("restaurant3@tomato.test", Role.RESTAURANT, "Demo Dosa Point", hash);
        restaurant(r3, "Demo Dosa Point", 12.9650, 77.6000);
        menu(r3, "Masala Dosa", "119.00");
        menu(r3, "Idli Vada", "89.00");
        menu(r3, "Filter Coffee", "49.00");

        for (int i = 1; i <= 3; i++) {
            UUID rider = user("rider" + i + "@tomato.test", Role.RIDER, "Demo Rider " + i, hash);
            jdbc.update("INSERT INTO rider (id) VALUES (?) ON CONFLICT (id) DO NOTHING", rider);
        }
    }

    /** Admin password is configurable; in prod an unset one means no admin account at all. */
    private void seedAdmin() {
        String configured = adminPassword == null ? "" : adminPassword.strip();
        if (configured.isEmpty()) {
            if (prod) {
                log.warn("DEMO_ADMIN_PASSWORD is not set in the prod profile; demo admin account not created");
                return;
            }
            configured = PASSWORD;
        }
        user("admin@tomato.test", Role.ADMIN, "Demo Admin", encoder.encode(configured));
    }

    private UUID user(String email, Role role, String name, String hash) {
        UUID id = stableId("user:" + email);
        jdbc.update(
                "INSERT INTO app_user (id, email, password_hash, role, display_name) VALUES (?, ?, ?, ?, ?)"
                        + " ON CONFLICT DO NOTHING",
                id,
                email,
                hash,
                role.name(),
                name);
        return id;
    }

    private void customer(UUID id, double lat, double lng) {
        jdbc.update(
                "INSERT INTO customer (id, home_lat, home_lng) VALUES (?, ?, ?) ON CONFLICT (id) DO NOTHING",
                id,
                lat,
                lng);
    }

    private void restaurant(UUID id, String name, double lat, double lng) {
        jdbc.update(
                "INSERT INTO restaurant (id, name, lat, lng, cell) VALUES (?, ?, ?, ?, ?) ON CONFLICT (id) DO NOTHING",
                id,
                name,
                lat,
                lng,
                Geohash.cell(lat, lng));
    }

    private void menu(UUID restaurantId, String name, String price) {
        jdbc.update(
                "INSERT INTO menu_item (id, restaurant_id, name, price) VALUES (?, ?, ?, ?) ON CONFLICT (id) DO NOTHING",
                stableId("menu:" + restaurantId + ":" + name),
                restaurantId,
                name,
                new BigDecimal(price));
    }

    private static UUID stableId(String key) {
        return UUID.nameUUIDFromBytes(key.getBytes(StandardCharsets.UTF_8));
    }
}
