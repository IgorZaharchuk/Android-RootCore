package com.rootcore.internal;

/**
 * Atomically controls operation admission and session shutdown.
 */
final class OperationGate {
    static final int ACQUIRED = 1;
    static final int CLOSED = 0;
    static final int LIMIT_REACHED = -1;

    private int activeOperations;
    private boolean closed;

    synchronized int tryAcquire(int maximum) {
        if (closed) return CLOSED;
        if (maximum < 1 || activeOperations >= maximum) {
            return LIMIT_REACHED;
        }
        activeOperations++;
        return ACQUIRED;
    }

    synchronized boolean closeAdmission() {
        if (closed) return false;
        closed = true;
        return true;
    }

    synchronized boolean closeAdmissionIfIdle() {
        if (closed || activeOperations != 0) return false;
        closed = true;
        return true;
    }

    synchronized void release() {
        if (activeOperations <= 0) {
            throw new IllegalStateException(
                    "No active RootCore operation to release"
            );
        }
        activeOperations--;
    }

    synchronized int activeCount() {
        return activeOperations;
    }
}
