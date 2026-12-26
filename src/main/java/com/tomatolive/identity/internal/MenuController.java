package com.tomatolive.identity.internal;

import com.tomatolive.identity.ActorDirectory;
import com.tomatolive.shared.security.CurrentActor;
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
    MenuResponse menu(CurrentActor actor, @PathVariable UUID id) {
        // An unapproved restaurant is visible only to its owner and the admin (REQ-023).
        boolean privileged = actor.isAdmin() || actor.id().equals(id);
        if (directory.restaurant(id).filter(r -> privileged || r.approved()).isEmpty()) {
            throw new ApiException(ErrorCode.NOT_FOUND, "Restaurant not found.");
        }
        return new MenuResponse(directory.menu(id));
    }
}
