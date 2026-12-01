package com.rootcore.internal;

import com.rootcore.RootCoreRequest;
import com.rootcore.RootCoreValue;

/**
 * Protocol v5 object-operation router.
 * The server retains ownership of its registry and object lifecycle.
 */
final class RootCoreDispatcher {
    private RootCoreDispatcher() {}

    static RootCoreValue dispatch(
            RootCoreServer server, RootCoreRequest request
    ) throws Throwable {
        java.util.Map<String, RootCoreValue> args = request.getArguments();
        switch (request.getOperation()) {
            case "CREATE_OBJECT":
                return server.typedCreate(args);
            case "INVOKE_METHOD":
                return server.typedInvoke(args);
            case "INVOKE_STATIC_METHOD":
                return server.typedInvokeStatic(args);
            case "RELEASE_OBJECT":
                return server.typedRelease(args);
            case "GET_FIELD":
                return server.typedGetField(args);
            case "SET_FIELD":
                return server.typedSetField(args);
            case "GET_ARRAY_ELEMENTS":
                return server.typedGetArrayElements(args);
            case "SET_ARRAY_ELEMENTS":
                return server.typedSetArrayElements(args);
            case "GET_STATIC_FIELD":
                return server.typedGetStaticField(args);
            case "SET_STATIC_FIELD":
                return server.typedSetStaticField(args);
            default:
                throw new IllegalArgumentException(
                        "Unknown RootCore operation: " + request.getOperation()
                );
        }
    }

}
