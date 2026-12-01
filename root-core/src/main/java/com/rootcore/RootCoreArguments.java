package com.rootcore;

import java.lang.reflect.Array;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

/**
 * Explicitly typed arguments for a remote constructor or method.
 *
 * Parameter types are explicit so that overloaded methods and typed null
 * arguments can be resolved unambiguously on the root side.
 */
public final class RootCoreArguments {
    private final List<String> parameterTypeNames;
    private final List<Object> values;

    private RootCoreArguments(List<String> typeNames, List<Object> values) {
        this.parameterTypeNames = new ArrayList<>(typeNames);
        this.values = new ArrayList<>(values);
    }

    public static Builder builder() {
        return new Builder();
    }

    public static RootCoreArguments empty() {
        return builder().build();
    }

    List<String> parameterTypeNames() {
        return new ArrayList<>(parameterTypeNames);
    }

    private static final int MAX_NESTING_DEPTH = 16;
    private static final int MAX_COLLECTION_ITEMS = 1024;
    private static final int MAX_TOTAL_VALUES = 4096;
    private static final int MAX_STRING_BYTES = 64 * 1024;
    private static final int MAX_BYTE_ARRAY_BYTES = 192 * 1024;

    private static final class EncodeBudget {
        private int totalValues;
        private final java.util.IdentityHashMap<Object, Boolean> active =
                new java.util.IdentityHashMap<>();

        void visit(int depth) {
            if (depth > MAX_NESTING_DEPTH) {
                throw new IllegalArgumentException(
                        "Maximum argument nesting depth exceeded"
                );
            }
            if (++totalValues > MAX_TOTAL_VALUES) {
                throw new IllegalArgumentException(
                        "Maximum total argument value count exceeded"
                );
            }
        }

        void enter(Object container) {
            if (active.put(container, Boolean.TRUE) != null) {
                throw new IllegalArgumentException(
                        "Cyclic argument collection is not supported"
                );
            }
        }

        void leave(Object container) {
            active.remove(container);
        }
    }

    List<RootCoreValue> encodedValues(String sessionId) {
        if (values.size() > MAX_COLLECTION_ITEMS) {
            throw new IllegalArgumentException(
                    "Argument count exceeds item limit"
            );
        }

        EncodeBudget budget = new EncodeBudget();
        List<RootCoreValue> result = new ArrayList<>(values.size());
        for (int i = 0; i < values.size(); i++) {
            Object value = values.get(i);
            if (value instanceof RootCallbackRef
                    && !RootCallback.class.getName().equals(parameterTypeNames.get(i))
                    && !Object.class.getName().equals(parameterTypeNames.get(i))) {
                throw new IllegalArgumentException(
                        "Callback reference requires RootCallback or a compatible parameter type"
                );
            }
            result.add(encode(value, sessionId, 0, budget));
        }
        return result;
    }

    static String typeName(Class<?> type) {
        if (type.isArray()) {
            return typeName(type.getComponentType()) + "[]";
        }
        return type.getName();
    }

    static RootCoreValue encode(Object value, String sessionId) {
        return encode(value, sessionId, 0, new EncodeBudget());
    }

    private static RootCoreValue encode(
            Object value,
            String sessionId,
            int depth,
            EncodeBudget budget
    ) {
        budget.visit(depth);

        if (value == null) return RootCoreValue.nullValue();

        if (value instanceof RootCallbackRef) {
            RootCallbackRef callback = (RootCallbackRef) value;
            if (!sessionId.equals(callback.sessionId())) {
                throw new IllegalArgumentException(
                        "RootCallbackRef belongs to another session"
                );
            }
            return callback.referenceValue();
        }

        if (value instanceof RootObject<?>) {
            RootObject<?> object = (RootObject<?>) value;
            if (!sessionId.equals(object.sessionId())) {
                throw new IllegalArgumentException(
                        "RootObject belongs to another session"
                );
            }
            return object.referenceValue();
        }

        if (value instanceof Boolean) return RootCoreValue.of((Boolean) value);
        if (value instanceof Byte) return RootCoreValue.of((Byte) value);
        if (value instanceof Short) return RootCoreValue.of((Short) value);
        if (value instanceof Integer) return RootCoreValue.of((Integer) value);
        if (value instanceof Long) return RootCoreValue.of((Long) value);
        if (value instanceof Float) return RootCoreValue.of((Float) value);
        if (value instanceof Double) return RootCoreValue.of((Double) value);

        if (value instanceof Character) {
            return RootCoreValue.of(String.valueOf(value));
        }

        if (value instanceof String) {
            String text = (String) value;
            if (text.getBytes(java.nio.charset.StandardCharsets.UTF_8).length
                    > MAX_STRING_BYTES) {
                throw new IllegalArgumentException("Argument string is too large");
            }
            return RootCoreValue.of(text);
        }

        if (value instanceof byte[]) {
            byte[] bytes = (byte[]) value;
            if (bytes.length > MAX_BYTE_ARRAY_BYTES) {
                throw new IllegalArgumentException(
                        "Argument byte array is too large"
                );
            }
            return RootCoreValue.of(bytes);
        }

        if (value.getClass().isArray()) {
            budget.enter(value);
            try {
                int length = Array.getLength(value);
                if (length > MAX_COLLECTION_ITEMS) {
                    throw new IllegalArgumentException(
                            "Argument array exceeds item limit"
                    );
                }

                List<RootCoreValue> items = new ArrayList<>(length);
                for (int i = 0; i < length; i++) {
                    items.add(encode(
                            Array.get(value, i), sessionId, depth + 1, budget
                    ));
                }
                return RootCoreValue.array(
                        items, typeName(value.getClass().getComponentType())
                );
            } finally {
                budget.leave(value);
            }
        }

        if (value instanceof java.util.Set<?>) {
            budget.enter(value);
            try {
                java.util.Set<?> source = (java.util.Set<?>) value;
                if (source.size() > MAX_COLLECTION_ITEMS) {
                    throw new IllegalArgumentException(
                            "Argument set exceeds item limit"
                    );
                }

                List<RootCoreValue> items = new ArrayList<>(source.size());
                for (Object item : source) {
                    items.add(encode(item, sessionId, depth + 1, budget));
                }
                return RootCoreValue.set(items);
            } finally {
                budget.leave(value);
            }
        }

        if (value instanceof Iterable<?>) {
            budget.enter(value);
            try {
                List<RootCoreValue> items = new ArrayList<>();
                for (Object item : (Iterable<?>) value) {
                    if (items.size() >= MAX_COLLECTION_ITEMS) {
                        throw new IllegalArgumentException(
                                "Argument iterable exceeds item limit"
                        );
                    }
                    items.add(encode(item, sessionId, depth + 1, budget));
                }
                return RootCoreValue.list(items);
            } finally {
                budget.leave(value);
            }
        }

        if (value instanceof Map<?, ?>) {
            budget.enter(value);
            try {
                Map<?, ?> source = (Map<?, ?>) value;
                if (source.size() > MAX_COLLECTION_ITEMS) {
                    throw new IllegalArgumentException(
                            "Argument map exceeds item limit"
                    );
                }

                Map<String, RootCoreValue> fields = new LinkedHashMap<>();
                for (Map.Entry<?, ?> entry : source.entrySet()) {
                    if (!(entry.getKey() instanceof String)) {
                        throw new IllegalArgumentException(
                                "RootCore map keys must be strings"
                        );
                    }
                    fields.put((String) entry.getKey(),
                            encode(entry.getValue(), sessionId, depth + 1, budget));
                }
                return RootCoreValue.map(fields);
            } finally {
                budget.leave(value);
            }
        }

        throw new IllegalArgumentException(
                "Unsupported RootCore argument type: "
                        + value.getClass().getName()
                        + ". Pass a RootObject for root-side instances."
        );
    }

    public static final class Builder {
        private final List<String> typeNames = new ArrayList<>();
        private final List<Object> values = new ArrayList<>();

        public Builder add(Class<?> parameterType, Object value) {
            if (parameterType == null) {
                throw new IllegalArgumentException("Parameter type is null");
            }
            typeNames.add(typeName(parameterType));
            values.add(value);
            return this;
        }

        /** Adds an argument using a fully qualified class name. */
        public Builder add(String parameterTypeName, Object value) {
            if (parameterTypeName == null || parameterTypeName.trim().isEmpty()
                    || parameterTypeName.length() > 512) {
                throw new IllegalArgumentException("Parameter type name is empty or too long");
            }
            typeNames.add(parameterTypeName.trim());
            values.add(value);
            return this;
        }

        public RootCoreArguments build() {
            return new RootCoreArguments(typeNames, values);
        }
    }
}
