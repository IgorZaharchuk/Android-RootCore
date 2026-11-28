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
}
