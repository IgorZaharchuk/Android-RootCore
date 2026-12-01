package com.rootcore.internal;

import com.rootcore.RootCoreValue;

/** Ensures callback payloads contain values only, never remote references. */
final class RootCoreSessionValueValidator {
    private RootCoreSessionValueValidator() {}

    static void validate(RootCoreValue value) { validate(value, 0); }

    private static void validate(RootCoreValue value, int depth) {
        if (value == null || depth > 16) {
            throw new IllegalArgumentException("Invalid callback value");
        }
        switch (value.getKind()) {
            case OBJECT_REF:
            case CALLBACK_REF:
                throw new IllegalArgumentException(
                        "Callback values cannot contain remote references"
                );
            case ARRAY:
            case LIST:
            case SET:
                for (RootCoreValue item : value.asSequence()) validate(item, depth + 1);
                break;
            case MAP:
                for (RootCoreValue item : value.asFields().values()) validate(item, depth + 1);
                break;
            default:
                break;
        }
    }
}
