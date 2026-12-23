package com.tomatolive.support.api;

import com.fasterxml.jackson.annotation.JsonAlias;
import com.tomatolive.shared.security.CurrentActor;
import com.tomatolive.shared.security.Role;
import com.tomatolive.shared.web.ApiException;
import com.tomatolive.shared.web.ErrorCode;
import com.tomatolive.support.ask.AskService;
import io.swagger.v3.oas.annotations.Operation;
import jakarta.validation.Valid;
import jakarta.validation.constraints.NotBlank;
import jakarta.validation.constraints.Size;
import java.util.UUID;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RestController;

/** AI support. Customers ask about their own orders; admins about any order (order_id required). */
@RestController
class AskController {

    record AskRequest(
            @JsonAlias({"message", "query", "text"}) @NotBlank @Size(max = 500)
            String question,

            @JsonAlias("orderId") UUID orderId) {}

    @Operation(
            summary = "Ask where an order is or why it is late",
            description =
                    "Answers from real order, rider, ETA and dispatch data through tool calls. With an LLM key the"
                            + " answer is phrased by Gemini or Groq and checked against the tool results; with no key, or when"
                            + " the LLM fails or contradicts the data, a deterministic answer is returned (fallback=true"
                            + " when an LLM was tried). Without order_id the newest active order is used."
                            + " status, eta_minutes and delay_reason always come from the tools.")
    @PostMapping("/api/support/ask")
    AskService.Result ask(CurrentActor actor, @Valid @RequestBody AskRequest request) {
        if (!actor.is(Role.CUSTOMER) && !actor.isAdmin()) {
            throw new ApiException(ErrorCode.FORBIDDEN, "Only customers can ask about their orders.");
        }
        return asks.ask(actor, request.question(), request.orderId());
    }

    private final AskService asks;

    AskController(AskService asks) {
        this.asks = asks;
    }
}
