package com.tomatolive.support.ask;

import java.time.Duration;
import java.util.List;
import tools.jackson.databind.JsonNode;

/** Used for {@code LLM_PROVIDER=none} or a provider without a key: answers come from the rule-based responder. */
final class DisabledLlmClient implements LlmClient {

    @Override
    public String provider() {
        return "none";
    }

    @Override
    public boolean enabled() {
        return false;
    }

    @Override
    public AssistantTurn chat(List<JsonNode> messages, JsonNode tools, Duration timeout) {
        throw new IllegalStateException("No LLM provider is configured");
    }
}
