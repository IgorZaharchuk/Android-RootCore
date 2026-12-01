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
    public void denyAllRejectsEveryCapability() {
        RootCorePolicy policy = RootCorePolicy.denyAll();

        assertFalse(policy.allowsCreate());
        assertFalse(policy.allowsInvoke());
        assertFalse(policy.allowsRead());
        assertFalse(policy.allowsWrite());
    }

    @Test
    public void grantsOnlyExplicitCapabilities() {
        RootCorePolicy policy = RootCorePolicy.builder()
                .allowCreate()
                .allowInvoke()
                .build();

        assertTrue(policy.allowsCreate());
        assertTrue(policy.allowsInvoke());
        assertFalse(policy.allowsRead());
        assertFalse(policy.allowsWrite());
    }

    @Test
    public void policyEncodingRoundTrips() {
        RootCorePolicy original = RootCorePolicy.builder()
                .allowCreate()
                .allowInvoke()
                .allowRead()
                .build();

        RootCorePolicy decoded = RootCorePolicy.decode(original.encode());

        assertTrue(decoded.allowsCreate());
        assertTrue(decoded.allowsInvoke());
        assertTrue(decoded.allowsRead());
        assertFalse(decoded.allowsWrite());
    }

    @Test
    public void unknownCapabilitiesAreRejected() {
        String encoded = Base64.encodeToString(
                "{\"capabilities\":[\"EXEC\"]}"
                        .getBytes(StandardCharsets.UTF_8),
                Base64.URL_SAFE | Base64.NO_WRAP
        );

        assertThrows(IllegalArgumentException.class,
                () -> RootCorePolicy.decode(encoded));
    }

    @Test
    public void operationBasedPolicyShapesAreRejected() {
        String legacy = Base64.encodeToString(
                "{\"operations\":[\"CREATE_OBJECT\"]}"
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
