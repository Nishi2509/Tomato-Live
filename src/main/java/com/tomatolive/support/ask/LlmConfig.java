package com.tomatolive.support.ask;

import com.tomatolive.shared.config.AppProperties;
import io.micrometer.core.instrument.MeterRegistry;
import java.util.Locale;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;
import tools.jackson.databind.json.JsonMapper;

/** Picks the LLM provider from {@code LLM_PROVIDER}. Keys come from the environment only. */
@Configuration(proxyBeanMethods = false)
class LlmConfig {

    private static final Logger log = LoggerFactory.getLogger(LlmConfig.class);

    @Bean
    LlmClient llmClient(AppProperties props, JsonMapper mapper, MeterRegistry meters) {
        AppProperties.Llm llm = props.llm();
        String provider =
                llm.provider() == null ? "none" : llm.provider().trim().toLowerCase(Locale.ROOT);
        return switch (provider) {
            case "gemini" ->
                create("gemini", llm.geminiBaseUrl(), llm.geminiApiKey(), llm.geminiModel(), true, llm, mapper, meters);
            case "groq" ->
                create("groq", llm.groqBaseUrl(), llm.groqApiKey(), llm.groqModel(), false, llm, mapper, meters);
            case "none", "" -> new DisabledLlmClient();
            default -> {
                log.warn("Unknown LLM_PROVIDER '{}': using the rule-based answers", provider);
                yield new DisabledLlmClient();
            }
        };
    }

    private static LlmClient create(
            String provider,
            String baseUrl,
            String apiKey,
            String model,
            boolean toolMessageName,
            AppProperties.Llm llm,
            JsonMapper mapper,
            MeterRegistry meters) {
        if (apiKey == null || apiKey.isBlank()) {
            log.warn("LLM_PROVIDER={} but its API key is empty: using the rule-based answers", provider);
            return new DisabledLlmClient();
        }
        log.info("AI support uses provider {} with model {}", provider, model);
        return new OpenAiCompatibleChatClient(
                provider,
                baseUrl,
                apiKey,
                model,
                toolMessageName,
                llm.temperature(),
                llm.connectTimeout(),
                mapper,
                meters);
    }
}
