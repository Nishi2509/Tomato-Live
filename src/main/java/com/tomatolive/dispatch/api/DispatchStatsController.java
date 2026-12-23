package com.tomatolive.dispatch.api;

import com.tomatolive.dispatch.application.DispatchStatsService;
import com.tomatolive.dispatch.application.DispatchStatsService.Stats;
import io.swagger.v3.oas.annotations.Operation;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.RestController;

/** Admin only (the security chain guards /api/admin/**). */
@RestController
class DispatchStatsController {

    private final DispatchStatsService stats;

    DispatchStatsController(DispatchStatsService stats) {
        this.stats = stats;
    }

    @Operation(
            summary = "Dispatch health and invariant checks",
            description = "double_assignments and riders_over_capacity are SQL invariant checks and must be 0."
                    + " Latency percentiles cover the last 24 hours and are null when there is no data.")
    @GetMapping("/api/admin/dispatch/stats")
    Stats get() {
        return stats.snapshot();
    }
}
