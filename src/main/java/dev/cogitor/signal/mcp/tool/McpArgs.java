package dev.cogitor.signal.mcp.tool;

import dev.cogitor.signal.mcp.McpPrincipal;

import java.time.Instant;
import java.time.LocalDate;
import java.time.LocalDateTime;
import java.time.OffsetDateTime;
import java.time.ZoneOffset;
import java.time.format.DateTimeParseException;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;

/**
 * The arguments of one tool call, together with the caller that presented the token.
 *
 * <p>JSON numbers arrive as {@code Integer} or {@code Long} depending on their size and some clients quote
 * every value, so the accessors below convert defensively and report an unusable value as a tool error rather
 * than letting a {@code ClassCastException} escape.
 */
public record McpArgs(McpPrincipal caller, Map<String, Object> values) {

    public McpArgs {
        values = values == null ? Map.of() : values;
    }

    public boolean present(String name) {
        Object value = values.get(name);
        return value != null && !(value instanceof String text && text.isBlank());
    }

    public String string(String name) {
        Object value = values.get(name);
        return value == null ? null : String.valueOf(value).trim();
    }

    public String text(String name, String fallback) {
        String value = string(name);
        return value == null || value.isEmpty() ? fallback : value;
    }

    public String required(String name) {
        String value = string(name);
        if (value == null || value.isEmpty()) {
            throw new McpToolException("error.tool.argumentMissing", name);
        }
        return value;
    }

    public Long id(String name) {
        Object value = values.get(name);
        if (value == null) {
            return null;
        }
        if (value instanceof Number number) {
            return number.longValue();
        }
        try {
            return Long.parseLong(String.valueOf(value).trim());
        } catch (NumberFormatException e) {
            throw new McpToolException("error.tool.numberExpected", name, value);
        }
    }

    public long requiredId(String name) {
        Long value = id(name);
        if (value == null) {
            throw new McpToolException("error.tool.argumentMissing", name);
        }
        return value;
    }

    public Integer integer(String name) {
        Long value = id(name);
        return value == null ? null : value.intValue();
    }

    public int integer(String name, int fallback) {
        Integer value = integer(name);
        return value == null ? fallback : value;
    }

    public Boolean flag(String name) {
        Object value = values.get(name);
        if (value == null) {
            return null;
        }
        if (value instanceof Boolean decision) {
            return decision;
        }
        String text = String.valueOf(value).trim();
        if ("true".equalsIgnoreCase(text) || "yes".equalsIgnoreCase(text)) {
            return Boolean.TRUE;
        }
        if ("false".equalsIgnoreCase(text) || "no".equalsIgnoreCase(text)) {
            return Boolean.FALSE;
        }
        throw new McpToolException("error.tool.booleanExpected", name, value);
    }

    public boolean flag(String name, boolean fallback) {
        Boolean value = flag(name);
        return value == null ? fallback : value;
    }

    /**
     * An optional enum argument; {@code null} when the caller left it out.
     */
    public <E extends Enum<E>> E choice(String name, Class<E> type) {
        String value = string(name);
        if (value == null || value.isEmpty()) {
            return null;
        }
        try {
            return Enum.valueOf(type, value.toUpperCase(Locale.ROOT));
        } catch (IllegalArgumentException e) {
            throw new McpToolException("error.tool.valueExpected", name, value, allowed(type));
        }
    }

    public <E extends Enum<E>> E choice(String name, Class<E> type, E fallback) {
        E value = choice(name, type);
        return value == null ? fallback : value;
    }

    /**
     * A date or date-time argument: {@code 2026-11-22}, {@code 2026-11-22T07:00:00Z} or
     * {@code 2026-11-22T08:00:00+01:00}. A bare date is read as midnight UTC, so a day window never
     * depends on the server time zone.
     */
    public Instant instant(String name) {
        String value = string(name);
        if (value == null || value.isEmpty()) {
            return null;
        }
        try {
            return OffsetDateTime.parse(value).toInstant();
        } catch (DateTimeParseException ignored) {
            // not an offset date-time; try the remaining shapes
        }
        try {
            return Instant.parse(value);
        } catch (DateTimeParseException ignored) {
            // not an instant; a bare date or a local date-time is still acceptable
        }
        try {
            return LocalDateTime.parse(value).toInstant(ZoneOffset.UTC);
        } catch (DateTimeParseException ignored) {
            // try a date
        }
        try {
            return LocalDate.parse(value).atStartOfDay(ZoneOffset.UTC).toInstant();
        } catch (DateTimeParseException e) {
            throw new McpToolException("error.tool.dateExpected", name, value);
        }
    }

    /**
     * A list of identifiers, tolerating the quoted numbers some clients send.
     */
    public List<Long> ids(String name) {
        Object value = values.get(name);
        if (value == null) {
            return List.of();
        }
        if (!(value instanceof List<?> list)) {
            throw new McpToolException("error.tool.listExpected", name, value);
        }
        List<Long> ids = new ArrayList<>(list.size());
        for (Object element : list) {
            if (element instanceof Number number) {
                ids.add(number.longValue());
            } else if (element != null) {
                try {
                    ids.add(Long.parseLong(String.valueOf(element).trim()));
                } catch (NumberFormatException e) {
                    throw new McpToolException("error.tool.numberExpected", name, element);
                }
            }
        }
        if (ids.isEmpty()) {
            throw new McpToolException("error.tool.listEmpty", name);
        }
        return ids;
    }

    /**
     * A list of objects, used by the tools that accept nested rows such as rule conditions.
     */
    public List<Map<String, Object>> rows(String name) {
        Object value = values.get(name);
        if (value == null) {
            return List.of();
        }
        if (!(value instanceof List<?> list)) {
            throw new McpToolException("error.tool.listExpected", name, value);
        }
        List<Map<String, Object>> rows = new ArrayList<>(list.size());
        for (Object element : list) {
            if (!(element instanceof Map<?, ?> map)) {
                throw new McpToolException("error.tool.objectExpected", name, element);
            }
            Map<String, Object> row = new LinkedHashMap<>();
            map.forEach((key, item) -> row.put(String.valueOf(key), item));
            rows.add(row);
        }
        return rows;
    }

    public McpArgs child(Map<String, Object> values) {
        return new McpArgs(caller, values);
    }

    /**
     * The accepted names, so a rejected value can be reported together with the list the caller has to choose from.
     */
    private static <E extends Enum<E>> List<String> allowed(Class<E> type) {
        return Arrays.stream(type.getEnumConstants()).map(Enum::name).toList();
    }
}
