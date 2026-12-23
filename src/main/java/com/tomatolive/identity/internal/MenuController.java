package com.tomatolive.identity.internal;

import com.tomatolive.identity.ActorDirectory;
import com.tomatolive.shared.web.ApiException;
import com.tomatolive.shared.web.ErrorCode;
import java.util.UUID;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.RestController;

@RestController
class MenuController {

    private final ActorDirectory directory;

    MenuController(ActorDirectory directory) {
        this.directory = directory;
    }

    @GetMapping("/api/restaurants/{id}/menu")
    MenuResponse menu(@PathVariable UUID id) {
        if (directory.restaurant(id).isEmpty()) {
            throw new ApiException(ErrorCode.NOT_FOUND, "Restaurant not found.");
        }
        return new MenuResponse(directory.menu(id));
    }
}
