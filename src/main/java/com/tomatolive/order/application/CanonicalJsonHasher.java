package com.tomatolive.order.application;

import org.springframework.stereotype.Component;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.json.JsonMapper;

/** Public face of {@link CanonicalJson} for the controller. */
@Component
public class CanonicalJsonHasher {

    private final JsonMapper mapper;

    CanonicalJsonHasher(JsonMapper mapper) {
        this.mapper = mapper;
    }

    /** SHA-256 hex of the canonical (key-sorted, whitespace-free) form of the body. */
    public String hash(JsonNode body) {
        return CanonicalJson.sha256(mapper, body);
    }
}
