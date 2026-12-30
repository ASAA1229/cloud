package com.asaa.cloud.provisioning;

import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.TreeMap;

/**
 * One entry of the resource catalogue (RES-01): a resource type and the typed, validated settings it accepts.
 * {@link #normalize} rejects unknown settings and wrong types, applies defaults, and returns the settings in a
 * stable (sorted) order, so equal requests always produce the same stored spec and the same idempotency hash.
 */
public record ResourceTypeSpec(String type, String displayName, String description, List<Field> fields) {

    public enum Kind { INTEGER, BOOLEAN, CHOICE, TEXT }

    /**
     * One setting. For INTEGER, {@code min}/{@code max} bound the value; for CHOICE, {@code choices} lists the
     * allowed values; for TEXT, the value must match {@code pattern} and be at most {@code maxLength} characters.
     * A field without a default is required unless it is {@code optional}; an optional field that is not given is
     * left out of the stored settings.
     */
    public record Field(String name, Kind kind, String description, Integer min, Integer max, List<String> choices,
                        Object defaultValue, String pattern, Integer maxLength, boolean optional) {

        static final int MAX_TEXT = 100;

        public static Field integer(String name, String description, int min, int max, Integer defaultValue) {
            return new Field(name, Kind.INTEGER, description, min, max, List.of(), defaultValue, null, null, false);
        }

        public static Field bool(String name, String description, Boolean defaultValue) {
            return new Field(name, Kind.BOOLEAN, description, null, null, List.of(), defaultValue, null, null, false);
        }

        public static Field choice(String name, String description, List<String> choices, String defaultValue) {
            return new Field(name, Kind.CHOICE, description, null, null, List.copyOf(choices), defaultValue, null, null, false);
        }

        public static Field text(String name, String description, String pattern, String defaultValue) {
            return text(name, description, pattern, defaultValue, MAX_TEXT);
        }

        public static Field text(String name, String description, String pattern, String defaultValue, int maxLength) {
            return new Field(name, Kind.TEXT, description, null, null, List.of(), defaultValue, pattern, maxLength, false);
        }

        /** The same setting, but a request may leave it out. */
        public Field asOptional() {
            return new Field(name, kind, description, min, max, choices, null, pattern, maxLength, true);
        }

        public boolean required() {
            return defaultValue == null && !optional;
        }

        Object validate(Object value) {
            switch (kind) {
                case INTEGER -> {
                    if (!(value instanceof Integer || value instanceof Long || value instanceof Short)) {
                        throw new InvalidSpecException("'" + name + "' must be a whole number");
                    }
                    long n = ((Number) value).longValue();
                    if (n < min || n > max) {
                        throw new InvalidSpecException("'" + name + "' must be between " + min + " and " + max);
                    }
                    return (int) n;
                }
                case BOOLEAN -> {
                    if (!(value instanceof Boolean)) {
                        throw new InvalidSpecException("'" + name + "' must be true or false");
                    }
                    return value;
                }
                case CHOICE -> {
                    if (!(value instanceof String s) || !choices.contains(s)) {
                        throw new InvalidSpecException("'" + name + "' must be one of " + choices);
                    }
                    return s;
                }
                case TEXT -> {
                    if (!(value instanceof String s) || s.length() > maxLength || !s.matches(pattern)) {
                        throw new InvalidSpecException("'" + name + "' is not valid: " + description);
                    }
                    return s;
                }
                default -> throw new IllegalStateException(kind.name());
            }
        }
    }

    public static class InvalidSpecException extends RuntimeException {
        public InvalidSpecException(String message) {
            super(message);
        }
    }

    public Map<String, Object> normalize(Map<String, Object> requested) {
        Map<String, Object> input = requested == null ? Map.of() : requested;
        Map<String, Field> byName = new LinkedHashMap<>();
        fields.forEach(f -> byName.put(f.name(), f));
        for (String key : input.keySet()) {
            if (!byName.containsKey(key)) {
                throw new InvalidSpecException("Unknown setting '" + key + "' for " + type + "; allowed: " + byName.keySet());
            }
        }
        Map<String, Object> normalized = new TreeMap<>();
        for (Field field : fields) {
            Object value = input.get(field.name());
            if (value == null) {
                if (field.required()) {
                    throw new InvalidSpecException("'" + field.name() + "' is required for " + type);
                }
                if (field.defaultValue() != null) {
                    normalized.put(field.name(), field.defaultValue());
                }
            } else {
                normalized.put(field.name(), field.validate(value));
            }
        }
        return normalized;
    }
}
