package com.rootcore.smoketest;

import com.rootcore.RootCallback;
import com.rootcore.RootCoreValue;

import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.Set;

public final class SmokeFixture {
    private static int activeConcurrentCalls;
    private static int maxConcurrentCalls;

    public static synchronized void resetConcurrencyProbe() {
        activeConcurrentCalls = 0;
        maxConcurrentCalls = 0;
    }

    public static synchronized int getMaxConcurrentCalls() {
        return maxConcurrentCalls;
    }

    public void holdConcurrent(int millis) {
        synchronized (SmokeFixture.class) {
            activeConcurrentCalls++;
            maxConcurrentCalls = Math.max(
                    maxConcurrentCalls, activeConcurrentCalls);
        }

        try {
            Thread.sleep(millis);
        } catch (InterruptedException error) {
            Thread.currentThread().interrupt();
            throw new IllegalStateException(
                    "Concurrency probe interrupted", error);
        } finally {
            synchronized (SmokeFixture.class) {
                activeConcurrentCalls--;
            }
        }
    }

    public int counter;
    public String label;
    private String secret = "private-before";
    private final int immutableValue = 73;
    public Child child;
    public static int staticCounter = 17;
    public static String staticLabel = "rootcore";

    public SmokeFixture() {
        this(1);
    }

    public SmokeFixture(int initial) {
        counter = initial;
        label = "fixture";
    }

    private String privateEcho(String value) {
        return secret + ":" + value;
    }

    public int add(int value) {
        counter += value;
        return counter;
    }

    public int sum(int first, int second) {
        return first + second;
    }

    public String overload(String value) {
        return "string:" + value;
    }

    public String overload(int value) {
        return "int:" + value;
    }

    public String overload(long value) {
        return "long:" + value;
    }

    public String echo(String value) {
        return value;
    }

    public String[] echoArray(String[] value) {
        return value;
    }

    public int[] echoIntArray(int[] value) {
        return value;
    }

    public Child[] createChildArray(String first, String second) {
        return new Child[]{new Child(first), new Child(second)};
    }

    public byte[] echoBytes(byte[] value) {
        return value;
    }

    public List<String> echoList(List<String> value) {
        return value;
    }

    public Set<String> echoSet(Set<String> value) {
        return value;
    }

    public Map<String, Object> echoMap(Map<String, Object> value) {
        return value;
    }

    public Child createChild(String name) {
        child = new Child(name);
        return child;
    }

    public List<Object> selfReferentialList() {
        List<Object> result = new ArrayList<>();
        result.add(result);
        return result;
    }

    public void attachChild(Child value) {
        child = value;
    }

    public Child getChild() {
        return child;
    }

    public void failDeliberately() {
        throw new IllegalStateException("Expected smoke-test exception");
    }

    public void killRootProcess() {
        android.os.Process.killProcess(android.os.Process.myPid());
    }

    public int invokeCallback(RootCallback callback) throws Exception {
        return callback.onCall(RootCoreValue.of(41)).asInt();
    }

    public static int staticAdd(int first, int second) {
        return first + second;
    }

    public static final class Child {
        public String name;

        public Child(String name) {
            this.name = name;
        }

        public String getName() {
            return name;
        }
    }

    public static class BaseFixture {
        public String baseField = "base-value";
        public String shadowedField = "base-shadow";

        public String inheritedMethod(String value) {
            return "base:" + value;
        }
    }

    public static final class DerivedFixture extends BaseFixture {
        public String shadowedField = "derived-shadow";
    }

    public interface ParentContract {
        default String interfaceValue() {
            return "parent-default";
        }
    }

    public interface ChildContract extends ParentContract {
        @Override
        default String interfaceValue() {
            return "child-default";
        }
    }

    public static final class InterfaceFixture implements ChildContract {
    }

    public static final class RootExecutionFixture {
        public static final int initializerUid =
                android.os.Process.myUid();

        public final int constructorUid;

        public RootExecutionFixture() {
            constructorUid = android.os.Process.myUid();
        }
    }

    public static final class CloseableFixture implements AutoCloseable {
        private static volatile int closeCount;
        private static volatile boolean operationStarted;
        private static volatile boolean operationFinished;
        private static volatile boolean closeSawOperationFinished;

        public CloseableFixture self() {
            return this;
        }

        public boolean isUsable() {
            return closeCount == 0;
        }

        public void hold(int millis) {
            operationStarted = true;
            try {
                Thread.sleep(millis);
            } catch (InterruptedException error) {
                Thread.currentThread().interrupt();
                throw new IllegalStateException(
                        "Close lifecycle probe interrupted", error);
            } finally {
                operationFinished = true;
            }
        }

        public static synchronized void resetProbe() {
            closeCount = 0;
            operationStarted = false;
            operationFinished = false;
            closeSawOperationFinished = false;
        }

        public static int getCloseCount() {
            return closeCount;
        }

        public static boolean hasOperationStarted() {
            return operationStarted;
        }

        public static boolean isOperationFinished() {
            return operationFinished;
        }

        public static boolean didCloseAfterOperation() {
            return closeSawOperationFinished;
        }

        @Override
        public void close() {
            closeCount++;
            closeSawOperationFinished = operationFinished;
        }
    }

}
