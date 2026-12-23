package com.tomatolive.dispatch.api;

import com.tomatolive.dispatch.surge.SurgeQueries;
import com.tomatolive.dispatch.surge.SurgeSnapshot;
import io.swagger.v3.oas.annotations.Operation;
import java.util.List;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.RestController;

/** Admin only (the security chain guards /api/admin/**). */
@RestController
class AdminSurgeController {

    record CellView(String cell, String level, double ratio, double demand, int supply) {}

    record SurgeResponse(List<CellView> cells) {}

    private final SurgeQueries surge;

    AdminSurgeController(SurgeQueries surge) {
        this.surge = surge;
    }

    @Operation(
            summary = "Surge level per geohash-5 cell",
            description = "Cells with a live surge key (30 s TTL), highest demand/supply ratio first."
                    + " Empty when SURGE_ENABLED=false or nothing is in demand.")
    @GetMapping("/api/admin/surge")
    SurgeResponse get() {
        return new SurgeResponse(
                surge.cells().stream().map(AdminSurgeController::view).toList());
    }

    private static CellView view(SurgeSnapshot s) {
        return new CellView(s.cell(), s.level().name(), s.ratio(), s.demand(), s.supply());
    }
}
