package com.tomatolive.shared.config;

import java.math.BigDecimal;
import java.time.Duration;
import java.util.List;
import org.springframework.boot.context.properties.ConfigurationProperties;
import org.springframework.boot.context.properties.bind.DefaultValue;

/**
 * Typed application settings (prefix {@code app}). Values are bound from the env names listed in
 * Architecture section 12 through application.yml placeholders. Secrets have no default.
 */
@ConfigurationProperties(prefix = "app")
public record AppProperties(
        @DefaultValue Jwt jwt,
        @DefaultValue Dispatch dispatch,
        @DefaultValue Eval eval,
        @DefaultValue Webhook webhook,
        @DefaultValue Eta eta,
        @DefaultValue Llm llm,
        @DefaultValue Surge surge,
        @DefaultValue RateLimit rateLimit,
        @DefaultValue("199.00") BigDecimal defaultItemPrice,
        @DefaultValue("true") boolean locationSamplingEnabled,
        @DefaultValue("false") boolean demoSeed,
        List<String> corsAllowedOrigins) {

    public record Jwt(String secret, @DefaultValue("PT24H") Duration ttl) {}

    public record Dispatch(
            @DefaultValue("4") int workers,
            @DefaultValue("30") int offerTimeoutSeconds,
            @DefaultValue("60") int riderOfflineAfterSeconds,
            @DefaultValue("true") boolean batchingEnabled,
            @DefaultValue({"2000", "4000", "6000"}) List<Integer> radiusStepsM,
            @DefaultValue("250") int idleSleepMs,
            @DefaultValue("50") int candidateLimit) {}

    public record Eval(
            @DefaultValue("false") boolean enabled,
            @DefaultValue("1.5") double spreadKm,
            @DefaultValue("P7D") Duration tokenTtl) {}

    public record Webhook(
            String secret,
            @DefaultValue("300") int toleranceSeconds,
            @DefaultValue("409") int duplicateStatus,
            @DefaultValue("false") boolean autoAcceptOnPayment) {}

    public record Eta(@DefaultValue("20") double speedKmh) {}

    public record Llm(
            @DefaultValue("none") String provider,
            String geminiApiKey,
            @DefaultValue("gemini-3.5-flash-lite") String geminiModel,
            String groqApiKey,
            @DefaultValue("openai/gpt-oss-120b") String groqModel,

            @DefaultValue("https://generativelanguage.googleapis.com/v1beta/openai")
            String geminiBaseUrl,

            @DefaultValue("https://api.groq.com/openai/v1") String groqBaseUrl,
            @DefaultValue("PT2S") Duration connectTimeout,
            @DefaultValue("PT8S") Duration callTimeout,
            @DefaultValue("PT10S") Duration totalTimeout,
            /** Sampling temperature; null leaves it out of the request so the provider default applies. */
            Double temperature) {}

    public record Surge(@DefaultValue("true") boolean enabled) {}

    public record RateLimit(@DefaultValue("true") boolean enabled) {}
}
