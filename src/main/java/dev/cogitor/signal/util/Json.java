package dev.cogitor.signal.util;

import tools.jackson.core.JacksonException;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.ObjectMapper;

import java.util.LinkedHashMap;
import java.util.Map;

/**
 * Small JSON helper around Jackson 3 (the JSON library shipped with Spring Boot 4).
 * Processor params and extra mail properties are stored as JSON objects.
 */
public final class Json {

    private static final ObjectMapper MAPPER = new ObjectMapper();
    private static final String EMPTY_OBJECT = "{}";

    private Json() {
    }

    public static JsonNode parseObject(String json) {
        if (json == null || json.isBlank()) {
            return MAPPER.readTree(EMPTY_OBJECT);
        }
        JsonNode node;
        try {
            node = MAPPER.readTree(json);
        } catch (JacksonException e) {
            throw new IllegalArgumentException("Invalid JSON: " + e.getOriginalMessage(), e);
        }
        if (node == null || !node.isObject()) {
            throw new IllegalArgumentException("A JSON object is expected");
        }
        return node;
    }

    public static Map<String, String> stringMap(String json) {
        Map<String, String> result = new LinkedHashMap<>();
        parseObject(json).properties().forEach(entry -> {
            JsonNode value = entry.getValue();
            if (value != null && !value.isNull()) {
                result.put(entry.getKey(), value.asText());
            }
        });
        return result;
    }

    public static boolean isValidObject(String json) {
        try {
            parseObject(json);
            return true;
        } catch (IllegalArgumentException e) {
            return false;
        }
    }

    /**
     * Serialises any value (a record, a map, a list) to compact JSON. Jackson 3 reports failures with an
     * unchecked {@code JacksonException}, so callers get to decide what an unwritable value means.
     */
    public static String write(Object value) {
        return MAPPER.writeValueAsString(value);
    }

    /**
     * The same value as the object {@link #write} would produce. A domain record can therefore be handed
     * to a renderer without listing its fields a second time; {@code null} becomes an empty map, because a
     * missing value is still an empty object rather than an error.
     */
    @SuppressWarnings("unchecked")
    public static Map<String, Object> toMap(Object value) {
        return value == null ? new LinkedHashMap<>() : (Map<String, Object>) MAPPER.convertValue(value, Map.class);
    }
}
