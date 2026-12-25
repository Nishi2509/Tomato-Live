package com.tomatolive.identity.internal;

import com.tomatolive.shared.security.CurrentActor;
import jakarta.validation.Valid;
import java.net.URI;
import java.util.UUID;
import org.springframework.http.ResponseEntity;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PatchMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RestController;

/** Owner-only menu management; the public, customer-facing menu lives in {@link MenuController}. */
@RestController
@RequestMapping("/api/restaurants/{restaurantId}/menu/items")
class MenuManagementController {

    private final MenuManagementService menu;

    MenuManagementController(MenuManagementService menu) {
        this.menu = menu;
    }

    @GetMapping
    ManagedMenuResponse list(CurrentActor actor, @PathVariable UUID restaurantId) {
        return menu.list(actor, restaurantId);
    }

    @PostMapping
    ResponseEntity<ManagedMenuItem> add(
            CurrentActor actor, @PathVariable UUID restaurantId, @Valid @RequestBody CreateMenuItemRequest request) {
        ManagedMenuItem created = menu.add(actor, restaurantId, request);
        return ResponseEntity.created(URI.create("/api/restaurants/" + restaurantId + "/menu/items/" + created.id()))
                .body(created);
    }

    @PatchMapping("/{itemId}")
    ManagedMenuItem update(
            CurrentActor actor,
            @PathVariable UUID restaurantId,
            @PathVariable UUID itemId,
            @Valid @RequestBody UpdateMenuItemRequest request) {
        return menu.update(actor, restaurantId, itemId, request);
    }
}
