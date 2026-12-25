package com.tomatolive.identity.internal;

import com.tomatolive.shared.geo.Geohash;
import com.tomatolive.shared.security.Role;
import com.tomatolive.shared.security.TokenIssuer;
import com.tomatolive.shared.web.ApiException;
import com.tomatolive.shared.web.ErrorCode;
import java.util.List;
import java.util.UUID;
import org.springframework.dao.DuplicateKeyException;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.security.crypto.password.PasswordEncoder;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

/** Credentialed account creation: public customer sign-up and admin-registered restaurants. */
@Service
class RegistrationService {

    private static final String DUPLICATE = "An account with this email already exists.";

    private final JdbcTemplate jdbc;
    private final PasswordEncoder encoder;
    private final TokenIssuer tokens;

    RegistrationService(JdbcTemplate jdbc, PasswordEncoder encoder, TokenIssuer tokens) {
        this.jdbc = jdbc;
        this.encoder = encoder;
        this.tokens = tokens;
    }

    /** The role is fixed here, never taken from the request. */
    @Transactional
    LoginResponse registerCustomer(RegisterRequest request) {
        Credentials.requireBcryptSafe(request.password());
        UUID id = insertUser(request.email(), request.password(), Role.CUSTOMER, request.name());
        jdbc.update(
                "INSERT INTO customer (id, home_lat, home_lng) VALUES (?, ?, ?)",
                id,
                request.homeLat(),
                request.homeLng());
        return new LoginResponse(
                tokens.issue(id, Role.CUSTOMER), "Bearer", tokens.defaultTtl().toSeconds(), Role.CUSTOMER.name(), id);
    }

    @Transactional
    AdminRestaurantResponse registerRestaurant(AdminRestaurantRequest request) {
        Credentials.requireBcryptSafe(request.password());
        UUID id = insertUser(request.email(), request.password(), Role.RESTAURANT, request.name());
        int prep = request.defaultPrepMinutes() != null
                ? request.defaultPrepMinutes()
                : AdminRestaurantRequest.DEFAULT_PREP_MINUTES;
        jdbc.update(
                "INSERT INTO restaurant (id, name, lat, lng, cell, default_prep_minutes) VALUES (?, ?, ?, ?, ?, ?)",
                id,
                request.name(),
                request.lat(),
                request.lng(),
                Geohash.cell(request.lat(), request.lng()),
                prep);
        List<AdminRestaurantRequest.Item> items = request.menuItems() == null ? List.of() : request.menuItems();
        if (!items.isEmpty()) {
            jdbc.batchUpdate(
                    "INSERT INTO menu_item (id, restaurant_id, name, price) VALUES (?, ?, ?, ?)",
                    items,
                    items.size(),
                    (ps, item) -> {
                        ps.setObject(1, UUID.randomUUID());
                        ps.setObject(2, id);
                        ps.setString(3, item.name());
                        ps.setBigDecimal(4, item.price());
                    });
        }
        return new AdminRestaurantResponse(id, request.name(), request.email());
    }

    private UUID insertUser(String email, String password, Role role, String displayName) {
        Integer taken =
                jdbc.queryForObject("SELECT count(*) FROM app_user WHERE lower(email) = ?", Integer.class, email);
        if (taken != null && taken > 0) {
            throw new ApiException(ErrorCode.CONFLICT, DUPLICATE);
        }
        UUID id = UUID.randomUUID();
        try {
            jdbc.update(
                    "INSERT INTO app_user (id, email, password_hash, role, display_name) VALUES (?, ?, ?, ?, ?)",
                    id,
                    email,
                    encoder.encode(password),
                    role.name(),
                    displayName);
        } catch (DuplicateKeyException e) {
            // Lost a race with a concurrent registration of the same email.
            throw new ApiException(ErrorCode.CONFLICT, DUPLICATE);
        }
        return id;
    }
}
