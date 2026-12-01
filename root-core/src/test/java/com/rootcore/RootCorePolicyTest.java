package com.rootcore;

import android.util.Base64;

import org.junit.Test;
import org.junit.runner.RunWith;
import org.robolectric.RobolectricTestRunner;
import org.robolectric.annotation.Config;

import java.nio.charset.StandardCharsets;

import static org.junit.Assert.*;

@RunWith(RobolectricTestRunner.class)
@Config(sdk = 35)
public final class RootCorePolicyTest {

    @Test
    public void denyAllRejectsEveryObjectOperation() {
        RootCorePolicy policy = RootCorePolicy.denyAll();

        assertFalse(policy.allowsOperation("CREATE_OBJECT"));
        assertFalse(policy.allowsOperation("INVOKE_METHOD"));
        assertFalse(policy.allowsOperation("GET_FIELD"));
        assertFalse(policy.allowsOperation("SET_STATIC_FIELD"));
    }

    @Test
    public void grantsOnlyExplicitOperations() {
        RootCorePolicy policy = RootCorePolicy.builder()
                .allowCreateObject()
                .allowInvokeMethod()
                .build();

        assertTrue(policy.allowsOperation("CREATE_OBJECT"));
        assertTrue(policy.allowsOperation("INVOKE_METHOD"));
        assertFalse(policy.allowsOperation("INVOKE_STATIC_METHOD"));
        assertFalse(policy.allowsOperation("GET_FIELD"));
    }

    @Test
    public void policyEncodingRoundTrips() {
        RootCorePolicy original = RootCorePolicy.builder()
                .allowCreateObject()
                .allowInvokeMethod()
                .allowGetField()
                .allowSetField()
                .build();

        RootCorePolicy decoded = RootCorePolicy.decode(original.encode());

        assertTrue(decoded.allowsOperation("CREATE_OBJECT"));
        assertTrue(decoded.allowsOperation("INVOKE_METHOD"));
        assertTrue(decoded.allowsOperation("GET_FIELD"));
        assertTrue(decoded.allowsOperation("SET_FIELD"));
        assertFalse(decoded.allowsOperation("SET_STATIC_FIELD"));
    }

    @Test
    public void invalidOperationNamesAreRejected() {
        assertThrows(IllegalArgumentException.class,
                () -> RootCorePolicy.builder().allowOperation("query_provider"));
        assertThrows(IllegalArgumentException.class,
                () -> RootCorePolicy.builder().allowOperation("QUERY PROVIDER"));
        assertThrows(IllegalArgumentException.class,
                () -> RootCorePolicy.builder().allowOperation(""));
    }

    @Test
    public void protocolV2PolicyShapeIsRejected() {
        String legacy = Base64.encodeToString(
                "{\"operations\":[],\"providers\":[]}"
                        .getBytes(StandardCharsets.UTF_8),
                Base64.URL_SAFE | Base64.NO_WRAP
        );

        assertThrows(IllegalArgumentException.class,
                () -> RootCorePolicy.decode(legacy));
    }

    @Test
    public void malformedEncodedPolicyIsRejected() {
        assertThrows(IllegalArgumentException.class,
                () -> RootCorePolicy.decode(null));
        assertThrows(IllegalArgumentException.class,
                () -> RootCorePolicy.decode(""));
        assertThrows(IllegalArgumentException.class,
                () -> RootCorePolicy.decode("not-a-policy"));
    }
}
