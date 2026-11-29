package com.rootcore.internal;

import org.junit.Test;

import java.util.ArrayList;
import java.util.List;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicInteger;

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

    @Test
    public void concurrentAdmissionEnforcesExactSixteenSlotLimit() throws Exception {
        final int maximum = 16;
        final int workers = 64;

        OperationGate gate = new OperationGate();
        ExecutorService executor = Executors.newFixedThreadPool(workers);
        CountDownLatch start = new CountDownLatch(1);
        CountDownLatch attempted = new CountDownLatch(workers);
        CountDownLatch release = new CountDownLatch(1);

        AtomicInteger acquired = new AtomicInteger();
        AtomicInteger limited = new AtomicInteger();
        List<Future<?>> futures = new ArrayList<>();

        try {
            for (int i = 0; i < workers; i++) {
                futures.add(executor.submit(() -> {
                    try {
                        if (!start.await(5, TimeUnit.SECONDS)) {
                            throw new AssertionError("Start signal timed out");
                        }

                        int result = gate.tryAcquire(maximum);
                        if (result == OperationGate.ACQUIRED) {
                            acquired.incrementAndGet();
                            attempted.countDown();

                            if (!release.await(10, TimeUnit.SECONDS)) {
                                throw new AssertionError("Release signal timed out");
                            }
                            gate.release();
                        } else if (result == OperationGate.LIMIT_REACHED) {
                            limited.incrementAndGet();
                            attempted.countDown();
                        } else {
                            attempted.countDown();
                            throw new AssertionError("Unexpected admission result: " + result);
                        }
                    } catch (InterruptedException error) {
                        Thread.currentThread().interrupt();
                        throw new RuntimeException(error);
                    }
                }));
            }

            start.countDown();

            assertTrue("Not all workers attempted admission",
                    attempted.await(10, TimeUnit.SECONDS));
            assertEquals("Exactly 16 operations must be admitted",
                    maximum, acquired.get());
            assertEquals("The remaining 48 operations must be rejected",
                    workers - maximum, limited.get());
            assertEquals("All 16 slots must remain occupied",
                    maximum, gate.activeCount());
        } finally {
            release.countDown();
            executor.shutdown();
            assertTrue("Workers did not terminate",
                    executor.awaitTermination(15, TimeUnit.SECONDS));
        }

        for (Future<?> future : futures) {
            future.get(5, TimeUnit.SECONDS);
        }

        assertEquals("All operation slots must be released", 0, gate.activeCount());
        assertEquals("A slot must be reusable after release",
                OperationGate.ACQUIRED, gate.tryAcquire(maximum));
        gate.release();
        assertEquals(0, gate.activeCount());
    }

    @Test(expected = IllegalStateException.class)
    public void releaseWithoutAcquireThrows() {
        new OperationGate().release();
    }
}
