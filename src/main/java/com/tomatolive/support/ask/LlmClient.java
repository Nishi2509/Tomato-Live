package com.tomatolive.support.ask;

import java.time.Duration;
import java.util.List;
import tools.jackson.databind.JsonNode;

/**
 * Port to a chat-completion provider (ADR-0015). Messages and tools are OpenAI-format JSON; the
 * adapter hands back the assistant message untouched so it can be echoed verbatim on the next turn.
 */
interface LlmClient {

    /** Provider label used in metrics and in the response: {@code gemini}, {@code groq} or {@code none}. */
    String provider();

    /** False when no provider or no key is configured: the rule-based answer is used without any call. */
    default boolean enabled() {
        return true;
    }

    /**
     * One chat-completion call with {@code tool_choice=auto}.
     *
     * @param timeout upper bound for this call, connect included
     * @throws LlmException on a timeout, a 429, a 5xx or an unusable response; never returns null
     */
    AssistantTurn chat(List<JsonNode> messages, JsonNode tools, Duration timeout);

    /** What the model said: its raw message, the text (may be null) and the tool calls it wants. */
    record AssistantTurn(JsonNode message, String content, List<ToolCall> toolCalls) {}

    record ToolCall(String id, String name, String arguments) {}
}
