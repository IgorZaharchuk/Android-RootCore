package com.rootcore.smoketest;

import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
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

    public String echo(String value) {
        return value;
    }

    public String[] echoArray(String[] value) {
        return value;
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
    public List<Object> selfReferentialList() {
        List<Object> result = new ArrayList<>();
        result.add(result);
        return result;
    }

        child = new Child(name);
        return child;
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
}
