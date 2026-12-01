package com.rootcore;

import java.util.concurrent.atomic.AtomicBoolean;

/**
 * A session-scoped reference to a registered client callback.
 * Closing it prevents new invocations; an invocation already dispatched may finish.
 */
public final class RootCallbackRef implements AutoCloseable {
    private final RootCoreSession session;
    private final String callbackId;
    private final String sessionId;
    private final AtomicBoolean closed = new AtomicBoolean(false);

    RootCallbackRef(RootCoreSession session, String callbackId, String sessionId) {
        if (session == null || callbackId == null || callbackId.isEmpty()
                || sessionId == null || sessionId.isEmpty()) {
            throw new IllegalArgumentException("Invalid callback reference");
        }
        this.session = session;
        this.callbackId = callbackId;
        this.sessionId = sessionId;
    }

    RootCoreValue referenceValue() {
        if (closed.get() || !session.isCallbackRegistered(callbackId)) {
            throw new IllegalStateException("RootCore callback reference is closed");
        }
        return RootCoreValue.callbackRef(callbackId, sessionId);
    }

    String sessionId() { return sessionId; }

    public boolean isClosed() {
        return closed.get() || !session.isCallbackRegistered(callbackId);
    }

    @Override
    public void close() {
        if (closed.compareAndSet(false, true)) session.unregisterCallback(callbackId);
    }
}
