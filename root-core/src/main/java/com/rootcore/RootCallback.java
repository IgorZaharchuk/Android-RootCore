package com.rootcore;

/**
 * A synchronous callback executed in the client application process.
 * Callback values are transferred by value, not as remote object references.
 */
@FunctionalInterface
public interface RootCallback {
    RootCoreValue onCall(RootCoreValue value) throws Exception;
}
