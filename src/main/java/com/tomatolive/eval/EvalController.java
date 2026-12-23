package com.tomatolive.eval;

import io.swagger.v3.oas.annotations.Operation;
import io.swagger.v3.oas.annotations.tags.Tag;
import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RestController;

/**
 * Public by design (SecurityConfig permits /api/eval/**) and only present when EVAL_ENABLED=true;
 * otherwise the route does not exist and the answer is 404.
 */
@RestController
@ConditionalOnProperty(prefix = "app.eval", name = "enabled", havingValue = "true")
@Tag(name = "Eval")
class EvalController {

    private final EvalService service;

    EvalController(EvalService service) {
        this.service = service;
    }

    @PostMapping("/api/eval/actors")
    @Operation(summary = "Create test riders, restaurants and customers with tokens (test hook)")
    EvalResponse actors(@RequestBody EvalRequest request) {
        return service.provision(request.validate());
    }
}
