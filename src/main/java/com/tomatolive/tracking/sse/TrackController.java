package com.tomatolive.tracking.sse;

import com.tomatolive.shared.security.CurrentActor;
import io.swagger.v3.oas.annotations.Operation;
import java.util.UUID;
import org.springframework.http.CacheControl;
import org.springframework.http.MediaType;
import org.springframework.http.ResponseEntity;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.RequestHeader;
import org.springframework.web.bind.annotation.RestController;
import org.springframework.web.servlet.mvc.method.annotation.SseEmitter;

@RestController
class TrackController {

    private final TrackService tracking;

    TrackController(TrackService tracking) {
        this.tracking = tracking;
    }

    @Operation(
            summary = "Follow an order live (SSE)",
            description = "Events: snapshot (on connect), status, location, eta, end (then the stream closes)."
                    + " Owner customer or admin; browsers can pass the JWT as ?access_token=. A reconnect"
                    + " (Last-Event-ID) is answered with a fresh snapshot; history is not replayed.")
    @GetMapping("/api/orders/{id}/track")
    ResponseEntity<SseEmitter> track(
            CurrentActor actor,
            @PathVariable UUID id,
            // accepted for EventSource reconnects; every connect starts with a full snapshot, so it is not needed
            @RequestHeader(value = "Last-Event-ID", required = false) String lastEventId) {
        SseEmitter emitter = tracking.open(actor, id);
        return ResponseEntity.ok()
                .contentType(MediaType.TEXT_EVENT_STREAM)
                .cacheControl(CacheControl.noCache())
                .header("X-Accel-Buffering", "no")
                .body(emitter);
    }
}
