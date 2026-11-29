package com.rootcore;

import org.junit.Test;

import java.util.Arrays;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.Map;
import java.util.Set;

import static org.junit.Assert.*;

public class RootCoreArgumentsTest {

    @Test
    public void encodesNestedMapListSetAndArray() {
        Set<Object> nestedSet = new LinkedHashSet<>();
        nestedSet.add("set-value");

        Map<String, Object> nestedMap = new LinkedHashMap<>();
        nestedMap.put("items", Arrays.asList("first", "second"));
        nestedMap.put("set", nestedSet);
        nestedMap.put("array", new Object[] {"array-value"});

        RootCoreValue encoded =
                RootCoreArguments.encode(nestedMap, "session-local");

        assertEquals(RootCoreValue.Kind.MAP, encoded.getKind());

        Map<String, RootCoreValue> fields = encoded.asFields();
        assertEquals(RootCoreValue.Kind.LIST,
                fields.get("items").getKind());
        assertEquals(RootCoreValue.Kind.SET,
                fields.get("set").getKind());
        assertEquals(RootCoreValue.Kind.ARRAY,
                fields.get("array").getKind());

        assertEquals("first",
                fields.get("items").asSequence().get(0).asString());
        assertEquals("set-value",
                fields.get("set").asSequence().get(0).asString());
        assertEquals("array-value",
                fields.get("array").asSequence().get(0).asString());
    }

    @Test
    public void rejectsNonStringMapKeys() {
        Map<Object, Object> values = new LinkedHashMap<>();
        values.put(1, "value");

        try {
            RootCoreArguments.encode(values, "session-local");
            fail("Non-string map keys must be rejected");
        } catch (IllegalArgumentException expected) {
            assertTrue(expected.getMessage().contains("keys must be strings"));
        }
    }

    @Test
    public void rejectsUnsupportedApplicationObjects() {
        try {
            RootCoreArguments.encode(new Object(), "session-local");
            fail("Unsupported objects must be rejected");
        } catch (IllegalArgumentException expected) {
            assertTrue(expected.getMessage().contains("Unsupported RootCore argument type"));
        }
    }

    @Test
    public void rejectsSelfReferentialCollection() {
        java.util.List<Object> values = new java.util.ArrayList<>();
        values.add(values);

        try {
            RootCoreArguments.encode(values, "session-local");
            fail("Cyclic collection must be rejected");
        } catch (IllegalArgumentException expected) {
            assertTrue(expected.getMessage().contains("Cyclic"));
        }
    }

    @Test
    public void rejectsExcessiveNesting() {
        java.util.List<Object> root = new java.util.ArrayList<>();
        java.util.List<Object> current = root;

        for (int i = 0; i < 17; i++) {
            java.util.List<Object> child = new java.util.ArrayList<>();
            current.add(child);
            current = child;
        }

        try {
            RootCoreArguments.encode(root, "session-local");
            fail("Excessive nesting must be rejected");
        } catch (IllegalArgumentException expected) {
            assertTrue(expected.getMessage().contains("nesting depth"));
        }
    }

    @Test
    public void rejectsOversizedCollection() {
        java.util.List<Object> values = new java.util.ArrayList<>();
        for (int i = 0; i < 1025; i++) {
            values.add(i);
        }

        try {
            RootCoreArguments.encode(values, "session-local");
            fail("Oversized collection must be rejected");
        } catch (IllegalArgumentException expected) {
            assertTrue(expected.getMessage().contains("item limit"));
        }
    }

    @Test
    public void permitsSharedAcyclicSubcollection() {
        java.util.List<Object> shared = new java.util.ArrayList<>();
        shared.add("value");

        java.util.List<Object> root = new java.util.ArrayList<>();
        root.add(shared);
        root.add(shared);

        RootCoreValue encoded =
                RootCoreArguments.encode(root, "session-local");

        assertEquals(RootCoreValue.Kind.LIST, encoded.getKind());
        assertEquals(2, encoded.asSequence().size());
    }



    @Test
    public void rejectsOversizedStringsAndByteArrays() {
        char[] chars = new char[64 * 1024 + 1];
        Arrays.fill(chars, 'x');

        assertThrows(
                IllegalArgumentException.class,
                () -> RootCoreArguments.encode(
                        new String(chars), "session-local"));

        assertThrows(
                IllegalArgumentException.class,
                () -> RootCoreArguments.encode(
                        new byte[192 * 1024 + 1], "session-local"));
    }

    @Test
    public void rejectsExcessiveTotalValueCount() {
        java.util.List<Object> root = new java.util.ArrayList<>();

        for (int i = 0; i < 1024; i++) {
            java.util.List<Object> child = new java.util.ArrayList<>();
            child.add(1);
            child.add(2);
            child.add(3);
            child.add(4);
            root.add(child);
        }

        assertThrows(
                IllegalArgumentException.class,
                () -> RootCoreArguments.encode(root, "session-local"));
    }

    @Test
    public void rejectsExcessiveTopLevelParameterCount() {
        RootCoreArguments.Builder builder = RootCoreArguments.builder();

        for (int i = 0; i < 1025; i++) {
            builder.add(int.class, i);
        }

        assertThrows(
                IllegalArgumentException.class,
                () -> builder.build().encodedValues("session-local"));
    }

}
