package com.tomatolive.support.api;

import com.tomatolive.support.delay.DelayReason;
import com.tomatolive.support.delay.DelayService;
import io.swagger.v3.oas.annotations.Operation;
import jakarta.validation.constraints.Max;
import jakarta.validation.constraints.Min;
import java.time.Instant;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import org.springframework.format.annotation.DateTimeFormat;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.RestController;

/** Admin only (the security chain guards /api/admin/**). */
@RestController
class AdminDelaysController {

    /** One classification with the evidence that triggered it. */
    record DelayItem(
            UUID orderId,
            DelayReason primaryReason,
            DelayReason secondaryReason,
            Map<String, Object> evidence,
            Instant firstDetectedAt,
            Instant classifiedAt) {}

    record DelaysResponse(List<DelayItem> items, Map<DelayReason, Long> counts) {}

    private final DelayService delays;

    AdminDelaysController(DelayService delays) {
        this.delays = delays;
    }

    @Operation(
            summary = "Late orders and why",
            description =
                    "Orders that are late now, with the latest classification each, optionally for one primary reason and first detected since a time,"
                            + " plus the number of orders per reason. The list holds at most 'limit' items (max 500);"
                            + " the counts cover all matches.")
    @GetMapping("/api/admin/delays")
    DelaysResponse list(
            @RequestParam(required = false) DelayReason reason,
            @RequestParam(required = false) @DateTimeFormat(iso = DateTimeFormat.ISO.DATE_TIME) Instant since,
            @RequestParam(defaultValue = "100") @Min(1) @Max(DelayService.MAX_PAGE) int limit) {
        DelayService.Report report = delays.report(reason, since, limit);
        List<DelayItem> items = report.items().stream()
                .map(s -> new DelayItem(
                        s.orderId(), s.primary(), s.secondary(), s.evidence(), s.firstDetectedAt(), s.classifiedAt()))
                .toList();
        return new DelaysResponse(items, report.counts());
    }
}
