package com.rootcore.internal;

import org.junit.Test;

import java.lang.ref.WeakReference;
import java.util.ArrayList;
import java.util.List;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicInteger;

import static org.junit.Assert.*;

public class ObjectRegistryTest {

    private static final class CloseCounter implements AutoCloseable {
        final AtomicInteger closes = new AtomicInteger();
        final CountDownLatch closeEntered = new CountDownLatch(1);

        @Override
        public void close() {
            closes.incrementAndGet();
            closeEntered.countDown();
        }
    }

    private static WeakReference<Object> createClosedInstanceReference(
            RootCoreServer.ObjectRegistry registry) throws Exception {
        Object instance = new Object();
        RootCoreServer.ObjectEntry entry =
                registry.register("gc", new RootCoreServer.ObjectEntry(instance));

        assertSame(entry, registry.remove("gc"));
        assertNull(entry.closeAndWait(2_000));

        return new WeakReference<>(instance);
    }

    @Test
    public void repeatedExportSharesPhysicalEntryAndClosesAfterLastRelease()
            throws Exception {
        RootCoreServer.ObjectRegistry registry =
                new RootCoreServer.ObjectRegistry();
        CloseCounter instance = new CloseCounter();

        RootCoreServer.ObjectEntry first =
                registry.register("first", new RootCoreServer.ObjectEntry(instance));
        RootCoreServer.ObjectEntry second =
                registry.register("second", new RootCoreServer.ObjectEntry(instance));

        assertSame(first, second);
        assertEquals(2, first.referenceCount());

        assertSame(first, registry.remove("first"));
        assertFalse(first.isClosing());
        assertEquals(0, instance.closes.get());

        assertSame(first, registry.remove("second"));
        assertTrue(first.isClosing());

        assertNull(first.closeAndWait(2_000));
        assertEquals(1, instance.closes.get());
    }

    @Test
    public void repeatedReleaseIsIdempotentAndClosesExactlyOnce()
            throws Exception {
        RootCoreServer.ObjectRegistry registry =
                new RootCoreServer.ObjectRegistry();
        CloseCounter instance = new CloseCounter();

        RootCoreServer.ObjectEntry entry =
                registry.register("only", new RootCoreServer.ObjectEntry(instance));

        assertSame(entry, registry.release("only", CloseCounter.class.getName()));
        assertTrue(entry.isClosing());

        assertNull(registry.release("only", CloseCounter.class.getName()));

        assertNull(entry.closeAndWait(2_000));
        assertEquals(1, instance.closes.get());
    }

    @Test
    public void arrayHandleUsesCanonicalTypeNameForRelease() throws Exception {
        RootCoreServer.ObjectRegistry registry =
                new RootCoreServer.ObjectRegistry();
        Object array = new String[]{"one", "two"};
        String typeName = RootCoreServer.rootTypeName(array.getClass());

        assertEquals("java.lang.String[]", typeName);
        assertEquals("int[][]", RootCoreServer.rootTypeName(int[][].class));

        RootCoreServer.ObjectEntry entry =
                registry.register("array", new RootCoreServer.ObjectEntry(array));
        assertSame(entry, registry.release("array", typeName));
        assertTrue(entry.isClosing());
        assertNull(entry.closeAndWait(2_000));
    }

    @Test
    public void equalButDistinctInstancesHaveDifferentEntries() {
        RootCoreServer.ObjectRegistry registry =
                new RootCoreServer.ObjectRegistry();

        Object firstInstance = new EqualObject();
        Object secondInstance = new EqualObject();

        RootCoreServer.ObjectEntry first =
                registry.register("first", new RootCoreServer.ObjectEntry(firstInstance));
        RootCoreServer.ObjectEntry second =
                registry.register("second", new RootCoreServer.ObjectEntry(secondInstance));

        assertNotSame(first, second);
    }

    private static final class EqualObject {
        @Override
        public boolean equals(Object other) {
            return other instanceof EqualObject;
        }

        @Override
        public int hashCode() {
            return 1;
        }
    }

    @Test
    public void concurrentReleaseClosesPhysicalInstanceExactlyOnce()
            throws Exception {
        RootCoreServer.ObjectRegistry registry =
                new RootCoreServer.ObjectRegistry();
        CloseCounter instance = new CloseCounter();

        RootCoreServer.ObjectEntry entry =
                registry.register("a", new RootCoreServer.ObjectEntry(instance));
        registry.register("b", new RootCoreServer.ObjectEntry(instance));

        ExecutorService executor = Executors.newFixedThreadPool(2);
        try {
            Future<?> first = executor.submit(() -> {
                RootCoreServer.ObjectEntry removed = registry.remove("a");
                if (removed.isClosing()) removed.requestClose();
            });
            Future<?> second = executor.submit(() -> {
                RootCoreServer.ObjectEntry removed = registry.remove("b");
                if (removed.isClosing()) removed.requestClose();
            });

            first.get(5, TimeUnit.SECONDS);
            second.get(5, TimeUnit.SECONDS);

            assertNull(entry.closeAndWait(2_000));
            assertEquals(1, instance.closes.get());
        } finally {
            executor.shutdownNow();
        }
    }

    @Test
    public void closeWaitsForActiveInvocationLease() throws Exception {
        RootCoreServer.ObjectRegistry registry =
                new RootCoreServer.ObjectRegistry();
        CloseCounter instance = new CloseCounter();

        RootCoreServer.ObjectEntry entry =
                registry.register("only", new RootCoreServer.ObjectEntry(instance));

        entry.acquireLease();
        registry.remove("only");
        entry.requestClose();

        assertFalse(instance.closeEntered.await(100, TimeUnit.MILLISECONDS));

        entry.releaseLease();

        assertTrue(instance.closeEntered.await(2, TimeUnit.SECONDS));
        assertNull(entry.closeAndWait(2_000));
        assertEquals(1, instance.closes.get());
    }

    @Test
    public void detachAllWaitsForActiveInvocationLeaseBeforeClosing()
            throws Exception {
        RootCoreServer.ObjectRegistry registry =
                new RootCoreServer.ObjectRegistry();
        CloseCounter instance = new CloseCounter();

        RootCoreServer.ObjectEntry entry =
                registry.register("only", new RootCoreServer.ObjectEntry(instance));

        entry.acquireLease();

        List<RootCoreServer.ObjectEntry> detached = registry.detachAll();

        assertEquals(1, detached.size());
        assertSame(entry, detached.get(0));
        assertTrue(entry.isClosing());

        entry.requestClose();
        assertFalse(instance.closeEntered.await(100, TimeUnit.MILLISECONDS));

        entry.releaseLease();

        assertTrue(instance.closeEntered.await(2, TimeUnit.SECONDS));
        assertNull(entry.closeAndWait(2_000));
        assertEquals(1, instance.closes.get());
    }

    @Test
    public void concurrentCloseRequestsRunAutoCloseableExactlyOnce()
            throws Exception {
        CloseCounter instance = new CloseCounter();
        RootCoreServer.ObjectEntry entry =
                new RootCoreServer.ObjectEntry(instance);

        ExecutorService executor = Executors.newFixedThreadPool(8);
        CountDownLatch start = new CountDownLatch(1);

        try {
            List<Future<?>> requests = new ArrayList<>();
            for (int i = 0; i < 8; i++) {
                requests.add(executor.submit(() -> {
                    start.await();
                    entry.requestClose();
                    return null;
                }));
            }

            start.countDown();

            for (Future<?> request : requests) {
                request.get(5, TimeUnit.SECONDS);
            }

            assertNull(entry.closeAndWait(2_000));
            assertEquals(1, instance.closes.get());
        } finally {
            executor.shutdownNow();
        }
    }

    @Test
    public void closeFailureIsPreservedForAllWaiters() {
        RuntimeException failure = new RuntimeException("close failed");
        AutoCloseable instance = () -> {
            throw failure;
        };

        RootCoreServer.ObjectEntry entry =
                new RootCoreServer.ObjectEntry(instance);

        assertSame(failure, entry.closeAndWait(2_000));
        assertSame(failure, entry.closeAndWait(2_000));
    }

    @Test
    public void detachAllReturnsEachPhysicalInstanceOnlyOnce() {
        RootCoreServer.ObjectRegistry registry =
                new RootCoreServer.ObjectRegistry();

        Object shared = new Object();
        Object another = new Object();

        registry.register("one", new RootCoreServer.ObjectEntry(shared));
        registry.register("two", new RootCoreServer.ObjectEntry(shared));
        registry.register("three", new RootCoreServer.ObjectEntry(another));

        List<RootCoreServer.ObjectEntry> detached = registry.detachAll();

        assertEquals(2, detached.size());
        assertEquals(0, registry.size());
        assertNull(registry.register("four", new RootCoreServer.ObjectEntry(new Object())));

        for (RootCoreServer.ObjectEntry entry : detached) {
            assertTrue(entry.isClosing());
        }
    }

    @Test
    public void releasingOneReferenceDoesNotCloseSharedObjectDuringRollback()
            throws Exception {
        RootCoreServer.ObjectRegistry registry =
                new RootCoreServer.ObjectRegistry();
        CloseCounter instance = new CloseCounter();

        RootCoreServer.ObjectEntry first =
                registry.register("preexisting", new RootCoreServer.ObjectEntry(instance));
        registry.register("created-during-operation",
                new RootCoreServer.ObjectEntry(instance));

        RootCoreServer.ObjectEntry removed =
                registry.remove("created-during-operation");

        if (removed.isClosing()) removed.requestClose();

        assertFalse(removed.isClosing());
        assertEquals(1, removed.referenceCount());
        assertEquals(0, instance.closes.get());

        registry.remove("preexisting");
        assertNull(first.closeAndWait(2_000));
        assertEquals(1, instance.closes.get());
    }

    @Test
    public void closedInstanceCannotBeExportedAgainWhileStillReachable()
            throws Exception {
        RootCoreServer.ObjectRegistry registry =
                new RootCoreServer.ObjectRegistry();
        CloseCounter instance = new CloseCounter();

        RootCoreServer.ObjectEntry entry =
                registry.register("first", new RootCoreServer.ObjectEntry(instance));
        registry.remove("first");
        assertNull(entry.closeAndWait(2_000));

        try {
            registry.register("second", new RootCoreServer.ObjectEntry(instance));
            fail("A closed physical instance must remain tombstoned");
        } catch (IllegalStateException expected) {
            // Expected while the physical instance remains reachable.
        }
    }

    @Test
    public void closedIdentityDoesNotKeepInstanceReachable() throws Exception {
        RootCoreServer.ObjectRegistry registry =
                new RootCoreServer.ObjectRegistry();
        WeakReference<Object> reference =
                createClosedInstanceReference(registry);

        for (int i = 0; i < 80 && reference.get() != null; i++) {
            System.gc();
            System.runFinalization();
            Thread.sleep(25);
        }

        assertNull("Closed identity must not retain its instance", reference.get());

        RootCoreServer.ObjectEntry next = registry.register(
                "after-gc", new RootCoreServer.ObjectEntry(new Object())
        );
        assertNotNull(next);
    }

    @Test
    public void physicalObjectLimitAppliesOnlyToActiveObjects()
            throws Exception {
        RootCoreServer.ObjectRegistry registry =
                new RootCoreServer.ObjectRegistry();

        for (int i = 0; i < 300; i++) {
            Object instance = new Object();
            String id = "object-" + i;

            RootCoreServer.ObjectEntry entry =
                    registry.register(id, new RootCoreServer.ObjectEntry(instance));
            assertNotNull(entry);
            assertSame(entry, registry.remove(id));
            assertNull(entry.closeAndWait(2_000));
        }

        Object finalInstance = new Object();
        RootCoreServer.ObjectEntry finalEntry = registry.register(
                "after-churn", new RootCoreServer.ObjectEntry(finalInstance)
        );
        assertNotNull(finalEntry);
        assertEquals(1, registry.size());
    }

}
