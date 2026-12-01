package com.rootcore.internal;

import android.os.Bundle;

import com.rootcore.RootCoreRequest;
import com.rootcore.RootCoreResponse;
import com.rootcore.RootCoreValue;

import org.junit.Test;
import org.junit.runner.RunWith;
import org.robolectric.RobolectricTestRunner;
import org.robolectric.annotation.Config;

import java.util.ArrayList;
import java.util.Arrays;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

import static org.junit.Assert.*;

@RunWith(RobolectricTestRunner.class)
@Config(sdk = 35)
public final class RootCoreCodecTest {

    @Test
    public void objectReferencesRequireNonEmptyIdentifiers() {
        assertThrows(
                IllegalArgumentException.class,
                () -> RootCoreValue.objectRef("", "session", "java.lang.String")
        );
        assertThrows(
                IllegalArgumentException.class,
                () -> RootCoreValue.objectRef("object", "", "java.lang.String")
        );
        assertThrows(
                IllegalArgumentException.class,
                () -> RootCoreValue.objectRef("object", "session", "")
        );
    }

    @Test
    public void protocolV4ValueKindCodesIncludeCallbackReferences() {
        assertEquals(14, RootCoreValue.Kind.OBJECT_REF.getCode());
        assertEquals(15, RootCoreValue.Kind.SET.getCode());
        assertEquals(
                RootCoreValue.Kind.OBJECT_REF,
                RootCoreValue.Kind.fromCode(14)
        );
        assertEquals(
                RootCoreValue.Kind.SET,
                RootCoreValue.Kind.fromCode(15)
        );
        assertEquals(
                RootCoreValue.Kind.CALLBACK_REF,
                RootCoreValue.Kind.fromCode(16)
        );
        assertThrows(
                IllegalArgumentException.class,
                () -> RootCoreValue.Kind.fromCode(17)
        );
    }

    @Test
    public void callbackReferencesRoundTripWithSessionIdentity() {
        RootCoreValue callback = RootCoreValue.callbackRef("callback-id", "session-id");
        RootCoreValue decoded = RootCoreCodec.decodeValue(
                RootCoreCodec.encodeValue(callback)
        );
        assertEquals(RootCoreValue.Kind.CALLBACK_REF, decoded.getKind());
        assertEquals("callback-id",
                decoded.asFields().get("callbackId").asString());
        assertEquals("session-id",
                decoded.asFields().get("sessionId").asString());
    }

    @Test
    public void requestRoundTripsNestedTypedValues() {
        Map<String, RootCoreValue> nested = new LinkedHashMap<>();
        nested.put("name", RootCoreValue.of("root"));
        nested.put("enabled", RootCoreValue.of(true));
        nested.put("items", RootCoreValue.list(Arrays.asList(
                RootCoreValue.of(7),
                RootCoreValue.nullValue(),
                RootCoreValue.of("value")
        )));
        nested.put("array", RootCoreValue.array(
                Arrays.asList(RootCoreValue.of("a"), RootCoreValue.of("b")),
                "java.lang.String"
        ));
        nested.put("set", RootCoreValue.set(Arrays.asList(
                RootCoreValue.of("one"),
                RootCoreValue.of("two")
        )));
        nested.put("object", RootCoreValue.objectRef(
                "object-1", "session-1", "com.example.RootObject"
        ));

        RootCoreRequest original = new RootCoreRequest(
                "request-1", "CREATE_OBJECT", nested
        );

        RootCoreRequest decoded = RootCoreCodec.decodeRequest(
                RootCoreCodec.encodeRequest(original)
        );

        assertEquals(4, decoded.getProtocolVersion());
        assertEquals("request-1", decoded.getRequestId());
        assertEquals("CREATE_OBJECT", decoded.getOperation());

        Map<String, RootCoreValue> fields = decoded.getArguments();
        assertEquals("root", fields.get("name").asString());
        assertTrue(fields.get("enabled").asBoolean());

        List<RootCoreValue> items = fields.get("items").asSequence();
        assertEquals(3, items.size());
        assertEquals(7, items.get(0).asInt());
        assertEquals(RootCoreValue.Kind.NULL, items.get(1).getKind());

        RootCoreValue array = fields.get("array");
        assertEquals("java.lang.String", array.getComponentTypeName());
        assertEquals("b", array.asSequence().get(1).asString());

        assertEquals(RootCoreValue.Kind.SET, fields.get("set").getKind());
        assertEquals("object-1",
                fields.get("object").asFields().get("objectId").asString());
    }

    @Test
    public void successfulResponseRoundTrips() {
        RootCoreResponse original = RootCoreResponse.success(
                "request-2",
                RootCoreValue.map(new LinkedHashMap<String, RootCoreValue>() {{
                    put("result", RootCoreValue.of(42));
                }})
        );

        RootCoreResponse decoded = RootCoreCodec.decodeResponse(
                RootCoreCodec.encodeResponse(original)
        );

        assertTrue(decoded.isSuccess());
        assertEquals("request-2", decoded.getRequestId());
        assertEquals(42,
                decoded.getResult().asFields().get("result").asInt());
    }

    @Test
    public void structuredFailureResponseRoundTrips() {
        Map<String, RootCoreValue> details = new LinkedHashMap<>();
        details.put("field", RootCoreValue.of("name"));

        RootCoreResponse original = RootCoreResponse.failure(
                "request-3",
                new RootCoreResponse.Error(
                        "INVOCATION_FAILED",
                        "java.lang.IllegalArgumentException",
                        "Invalid argument",
                        "INVOKE_METHOD",
                        details
                )
        );

        RootCoreResponse decoded = RootCoreCodec.decodeResponse(
                RootCoreCodec.encodeResponse(original)
        );

        assertFalse(decoded.isSuccess());
        assertEquals("request-3", decoded.getRequestId());
        assertEquals("INVOCATION_FAILED", decoded.getError().getCode());
        assertEquals("INVOKE_METHOD", decoded.getError().getOperation());
        assertEquals("name",
                decoded.getError().getDetails().get("field").asString());
    }

    @Test
    public void unsupportedProtocolVersionIsRejected() {
        Bundle request = new Bundle();
        request.putInt("version", 999);

        assertThrows(IllegalArgumentException.class,
                () -> RootCoreCodec.decodeRequest(request));
    }

    @Test
    public void oversizedStringIsRejectedBeforeParcelEncoding() {
        String oversized = repeat('x', RootCoreCodec.MAX_STRING_BYTES + 1);

        Map<String, RootCoreValue> fields = new LinkedHashMap<>();
        fields.put("value", RootCoreValue.of(oversized));

        RootCoreRequest request = new RootCoreRequest(
                "request-4", "PING", fields
        );

        assertThrows(IllegalArgumentException.class,
                () -> RootCoreCodec.encodeRequest(request));
    }

    @Test
    public void oversizedCollectionIsRejected() {
        List<RootCoreValue> values = new ArrayList<>();
        for (int i = 0; i <= RootCoreCodec.MAX_COLLECTION_ITEMS; i++) {
            values.add(RootCoreValue.of(i));
        }

        Map<String, RootCoreValue> fields = new LinkedHashMap<>();
        fields.put("items", RootCoreValue.list(values));

        RootCoreRequest request = new RootCoreRequest(
                "request-5", "PING", fields
        );

        assertThrows(IllegalArgumentException.class,
                () -> RootCoreCodec.encodeRequest(request));
    }

    private static String repeat(char value, int count) {
        char[] chars = new char[count];
        Arrays.fill(chars, value);
        return new String(chars);
    }

    @Test
    public void decodeRejectsDuplicateFieldNames() {
        Map<String, RootCoreValue> fields = new LinkedHashMap<>();
        fields.put("first", RootCoreValue.of(1));
        fields.put("second", RootCoreValue.of(2));

        Bundle encoded = RootCoreCodec.encodeValue(
                RootCoreValue.map(fields));

        Bundle encodedFields = encoded.getBundle("fields");
        ArrayList<String> keys =
                encodedFields.getStringArrayList("keys");

        keys.set(1, keys.get(0));
        encodedFields.putStringArrayList("keys", keys);
        encoded.putBundle("fields", encodedFields);

        assertThrows(
                IllegalArgumentException.class,
                () -> RootCoreCodec.decodeValue(encoded));
    }

    @Test
    public void decodeRejectsMismatchedFieldKeyAndValueCounts() {
        Map<String, RootCoreValue> fields = new LinkedHashMap<>();
        fields.put("first", RootCoreValue.of(1));
        fields.put("second", RootCoreValue.of(2));

        Bundle encoded = RootCoreCodec.encodeValue(
                RootCoreValue.map(fields));

        Bundle encodedFields = encoded.getBundle("fields");
        ArrayList<Bundle> values =
                encodedFields.getParcelableArrayList("values");

        values.remove(values.size() - 1);
        encodedFields.putParcelableArrayList("values", values);
        encoded.putBundle("fields", encodedFields);

        assertThrows(
                IllegalArgumentException.class,
                () -> RootCoreCodec.decodeValue(encoded));
    }

    @Test
    public void decodeRejectsScalarWithWrongParcelType() {
        Bundle encoded = RootCoreCodec.encodeValue(RootCoreValue.of(42));
        encoded.putString("v", "42");

        assertThrows(
                IllegalArgumentException.class,
                () -> RootCoreCodec.decodeValue(encoded));
    }

    @Test
    public void decodeRejectsExcessiveNestingDepth() {
        Bundle value = new Bundle();
        value.putInt("kind", RootCoreValue.Kind.INT.getCode());
        value.putInt("v", 1);

        for (int i = 0; i < RootCoreCodec.MAX_DEPTH + 1; i++) {
            Bundle wrapper = new Bundle();
            wrapper.putInt(
                    "kind", RootCoreValue.Kind.ARRAY.getCode());

            ArrayList<Bundle> items = new ArrayList<>();
            items.add(value);
            wrapper.putParcelableArrayList("items", items);

            value = wrapper;
        }

        Bundle hostile = value;

        assertThrows(
                IllegalArgumentException.class,
                () -> RootCoreCodec.decodeValue(hostile));
    }

    @Test
    public void decodeRejectsExcessiveTotalValueCount() {
        ArrayList<Bundle> groups = new ArrayList<>();

        for (int group = 0; group < 4; group++) {
            ArrayList<Bundle> items = new ArrayList<>();

            for (int i = 0; i < RootCoreCodec.MAX_COLLECTION_ITEMS; i++) {
                Bundle scalar = new Bundle();
                scalar.putInt("kind", RootCoreValue.Kind.INT.getCode());
                scalar.putInt("v", i);
                items.add(scalar);
            }

            Bundle list = new Bundle();
            list.putInt("kind", RootCoreValue.Kind.LIST.getCode());
            list.putParcelableArrayList("items", items);
            groups.add(list);
        }

        Bundle root = new Bundle();
        root.putInt("kind", RootCoreValue.Kind.ARRAY.getCode());
        root.putParcelableArrayList("items", groups);

        assertThrows(
                IllegalArgumentException.class,
                () -> RootCoreCodec.decodeValue(root));
    }

    @Test
    public void decodeRejectsOversizedByteArray() {
        Bundle encoded = new Bundle();
        encoded.putInt(
                "kind", RootCoreValue.Kind.BYTE_ARRAY.getCode());
        encoded.putByteArray(
                "v", new byte[RootCoreCodec.MAX_BYTE_ARRAY_BYTES + 1]);

        assertThrows(
                IllegalArgumentException.class,
                () -> RootCoreCodec.decodeValue(encoded));
    }

}
