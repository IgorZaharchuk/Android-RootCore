package com.rootcore;

final class RootCoreTypes {

    private RootCoreTypes() {
    }

    static Object normalizeCharacter(Object value, Class<?> expectedType) {
        if ((expectedType == char.class || expectedType == Character.class)
                && value instanceof String) {
            String text = (String) value;
            if (text.length() == 1) {
                return text.charAt(0);
            }
        }
        return value;
    }

    static Class<?> box(Class<?> type) {
        if (!type.isPrimitive()) return type;
        if (type == boolean.class) return Boolean.class;
        if (type == byte.class) return Byte.class;
        if (type == short.class) return Short.class;
        if (type == int.class) return Integer.class;
        if (type == long.class) return Long.class;
        if (type == float.class) return Float.class;
        if (type == double.class) return Double.class;
        if (type == char.class) return Character.class;
        return type;
    }
}
