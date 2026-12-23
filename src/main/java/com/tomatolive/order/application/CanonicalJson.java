package com.tomatolive.order.application;

import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.util.HexFormat;
import java.util.Map;
import java.util.TreeMap;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.json.JsonMapper;
import tools.jackson.databind.node.ArrayNode;
import tools.jackson.databind.node.ObjectNode;

/** Canonical form of a JSON body (sorted keys, no whitespace) so that formatting never changes a request hash. */
final class CanonicalJson {

    private CanonicalJson() {}

    static String sha256(JsonMapper mapper, JsonNode body) {
        String canonical = mapper.writeValueAsString(sorted(mapper, body));
        try {
            return HexFormat.of()
                    .formatHex(MessageDigest.getInstance("SHA-256").digest(canonical.getBytes(StandardCharsets.UTF_8)));
        } catch (NoSuchAlgorithmException e) {
            throw new IllegalStateException(e);
        }
    }

    private static JsonNode sorted(JsonMapper mapper, JsonNode node) {
        if (node.isObject()) {
            Map<String, JsonNode> ordered = new TreeMap<>();
            for (Map.Entry<String, JsonNode> e : node.properties()) {
                ordered.put(e.getKey(), sorted(mapper, e.getValue()));
            }
            ObjectNode out = mapper.createObjectNode();
            ordered.forEach(out::set);
            return out;
        }
        if (node.isArray()) {
            ArrayNode out = mapper.createArrayNode();
            node.forEach(child -> out.add(sorted(mapper, child)));
            return out;
        }
        return node;
    }
}
