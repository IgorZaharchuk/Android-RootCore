package com.rootcore.internal;

import org.junit.Test;

import java.util.ArrayList;
import java.util.List;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;
import java.util.concurrent.TimeUnit;

import static org.junit.Assert.*;

public class OperationGateTest {

    @Test
    public void acquireAndReleaseUpdatesActiveCount() {
        OperationGate gate = new OperationGate();

        assertEquals(OperationGate.ACQUIRED, gate.tryAcquire(2));
        assertEquals(1, gate.activeCount());

        gate.release();

        assertEquals(0, gate.activeCount());
    }

    @Test
    public void closedGateRejectsNewOperations() {
        OperationGate gate = new OperationGate();

        assertTrue(gate.closeAdmission());

        assertEquals(
                OperationGate.CLOSED,
                gate.tryAcquire(2)
        );
    }

    @Test
    public void existingOperationRemainsActiveAfterClose() {
        OperationGate gate = new OperationGate();

        assertEquals(OperationGate.ACQUIRED, gate.tryAcquire(2));
        assertTrue(gate.closeAdmission());

        assertEquals(1, gate.activeCount());
        assertEquals(OperationGate.CLOSED, gate.tryAcquire(2));

        gate.release();

        assertEquals(0, gate.activeCount());
    }

    @Test
    public void limitIsEnforcedAndSlotCanBeReused() {
        OperationGate gate = new OperationGate();

        assertEquals(OperationGate.ACQUIRED, gate.tryAcquire(2));
        assertEquals(OperationGate.ACQUIRED, gate.tryAcquire(2));
        assertEquals(OperationGate.LIMIT_REACHED, gate.tryAcquire(2));

        gate.release();

        assertEquals(OperationGate.ACQUIRED, gate.tryAcquire(2));
    }

    @Test
    public void closeAdmissionIsIdempotent() {
        OperationGate gate = new OperationGate();

        assertTrue(gate.closeAdmission());
        assertFalse(gate.closeAdmission());
        assertEquals(OperationGate.CLOSED, gate.tryAcquire(1));
    }

    @Test
    public void concurrentAcquireAndCloseRemainConsistent() throws Exception {
        final OperationGate gate = new OperationGate();
        final int workers = 24;

        ExecutorService executor = Executors.newFixedThreadPool(workers + 1);
        CountDownLatch start = new CountDownLatch(1);
        List<Future<Integer>> results = new ArrayList<>();

        try {
            for (int i = 0; i < workers; i++) {
                results.add(executor.submit(() -> {
                    start.await();

                    int result = gate.tryAcquire(16);
                    if (result == OperationGate.ACQUIRED) {
                        gate.release();
                    }
                    return result;
                }));
            }

            Future<?> closeResult = executor.submit(() -> {
                try {
                    start.await();
                    gate.closeAdmission();
                } catch (InterruptedException e) {
                    Thread.currentThread().interrupt();
                    throw new RuntimeException(e);
                }
            });

            start.countDown();

            for (Future<Integer> result : results) {
                int value = result.get(5, TimeUnit.SECONDS);
                assertTrue(
                        value == OperationGate.ACQUIRED
                                || value == OperationGate.CLOSED
                                || value == OperationGate.LIMIT_REACHED
                );
            }

            closeResult.get(5, TimeUnit.SECONDS);

            assertEquals(0, gate.activeCount());
            assertEquals(OperationGate.CLOSED, gate.tryAcquire(16));
        } finally {
            executor.shutdownNow();
        }
    }

    @Test(expected = IllegalStateException.class)
    public void releaseWithoutAcquireThrows() {
        new OperationGate().release();
    }
}
