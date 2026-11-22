package dev.cogitor.signal.mcp.tool;

import dev.cogitor.signal.i18n.UiText;

import java.util.ArrayList;
import java.util.Arrays;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;

/**
 * One declared argument of an MCP tool.
 *
 * <p>The SDK validates incoming arguments against the JSON schema built here (input validation is on by
 * default), so a precise declaration is what turns a malformed call into an immediate protocol error instead
 * of a {@code null} reaching a handler.
 *
 * @param allowed       enumerated values, empty when any value of the declared type is accepted
 * @param item          element schema of an {@code array}, {@code null} for every other type
 * @param fields        member schemas of an {@code object} item
 * @param descriptionCode key of the argument documentation; wording never lives here
 */
public record McpParam(
        String name,
        String type,
        boolean required,
        String descriptionCode,
        List<String> allowed,
        McpParam item,
        List<McpParam> fields) {

    private static final String STRING = "string";
    private static final String INTEGER = "integer";
    private static final String NUMBER = "number";
    private static final String BOOLEAN = "boolean";
    private static final String ARRAY = "array";
    private static final String OBJECT = "object";

    public McpParam {
        allowed = allowed == null ? List.of() : List.copyOf(allowed);
        fields = fields == null ? List.of() : List.copyOf(fields);
    }

    public static McpParam string(String name, boolean required, String descriptionCode) {
        return new McpParam(name, STRING, required, descriptionCode, List.of(), null, List.of());
    }

    public static McpParam integer(String name, boolean required, String descriptionCode) {
        return new McpParam(name, INTEGER, required, descriptionCode, List.of(), null, List.of());
    }

    public static McpParam number(String name, boolean required, String descriptionCode) {
        return new McpParam(name, NUMBER, required, descriptionCode, List.of(), null, List.of());
    }

    public static McpParam flag(String name, boolean required, String descriptionCode) {
        return new McpParam(name, BOOLEAN, required, descriptionCode, List.of(), null, List.of());
    }

    /**
     * A string restricted to the constants of an enum, which is how every state, mode and operator of the
     * domain is offered to the client without spelling the values out a second time.
     */
    public static McpParam choice(String name, boolean required, String descriptionCode,
                                  Class<? extends Enum<?>> type) {
        return new McpParam(name, STRING, required, descriptionCode, names(type), null, List.of());
    }

    public static McpParam choice(String name, boolean required, String descriptionCode, String... allowed) {
        return new McpParam(name, STRING, required, descriptionCode, Arrays.asList(allowed), null, List.of());
    }

    /**
     * A list of identifiers, so a bulk tool can declare its argument without a caller guessing the element type.
     */
    public static McpParam integers(String name, boolean required, String descriptionCode) {
        return new McpParam(name, ARRAY, required, descriptionCode, List.of(),
                new McpParam(name, INTEGER, false, null, List.of(), null, List.of()), List.of());
    }

    /**
     * A list of objects described by {@code fields} - the shape of a rule's condition rows.
     */
    public static McpParam objects(String name, boolean required, String descriptionCode, McpParam... fields) {
        McpParam element = new McpParam(name, OBJECT, false, null, List.of(), null, Arrays.asList(fields));
        return new McpParam(name, ARRAY, required, descriptionCode, List.of(), element, List.of());
    }

    public Map<String, Object> schema(UiText text) {
        Map<String, Object> schema = new LinkedHashMap<>();
        schema.put("type", type);
        if (descriptionCode != null) {
            schema.put("description", text.of(descriptionCode));
        }
        if (!allowed.isEmpty()) {
            schema.put("enum", allowed);
        }
        if (item != null) {
            schema.put("items", item.schema(text));
        }
        if (!fields.isEmpty()) {
            Map<String, Object> properties = new LinkedHashMap<>();
            List<String> requiredFields = new ArrayList<>();
            for (McpParam field : fields) {
                properties.put(field.name(), field.schema(text));
                if (field.required()) {
                    requiredFields.add(field.name());
                }
            }
            schema.put("properties", properties);
            if (!requiredFields.isEmpty()) {
                schema.put("required", requiredFields);
            }
        }
        return schema;
    }

    /**
     * The names of an enum type, in declaration order.
     */
    private static List<String> names(Class<? extends Enum<?>> type) {
        LinkedHashSet<String> names = new LinkedHashSet<>();
        for (Enum<?> constant : type.getEnumConstants()) {
            names.add(constant.name());
        }
        return List.copyOf(names);
    }
}
