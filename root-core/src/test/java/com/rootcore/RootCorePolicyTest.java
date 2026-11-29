package com.rootcore;

import android.content.ComponentName;
import android.content.Intent;

import org.junit.Test;
import org.junit.runner.RunWith;
import org.robolectric.RobolectricTestRunner;
import org.robolectric.annotation.Config;

import java.util.LinkedHashMap;
import java.util.Map;

import static org.junit.Assert.*;

@RunWith(RobolectricTestRunner.class)
@Config(sdk = 35)
public final class RootCorePolicyTest {

    @Test
    public void denyAllRejectsEveryPermissionCategory() {
        RootCorePolicy policy = RootCorePolicy.denyAll();

        assertFalse(policy.allowsOperation("QUERY_PROVIDER"));
        assertFalse(policy.allowsOperation("CREATE_OBJECT"));
        assertFalse(policy.allowsProviderAuthority("com.example.provider"));
        assertFalse(policy.allowsExtension("URI", 1));
        assertFalse(policy.allowsActivity(null));
    }

    @Test
    public void grantsOnlyExplicitOperationsAuthoritiesAndExtensions() {
        RootCorePolicy policy = RootCorePolicy.builder()
                .allowQueryProvider()
                .allowProviderAuthority("com.example.settings")
                .allowUriExtension()
                .build();

        assertTrue(policy.allowsOperation("QUERY_PROVIDER"));
        assertFalse(policy.allowsOperation("LAUNCH_ACTIVITY"));
        assertFalse(policy.allowsOperation("CREATE_OBJECT"));

        assertTrue(policy.allowsProviderAuthority("com.example.settings"));
        assertFalse(policy.allowsProviderAuthority("com.example.other"));

        assertTrue(policy.allowsExtension("URI", 1));
        assertFalse(policy.allowsExtension("URI", 2));
        assertFalse(policy.allowsExtension("INTENT", 1));
    }

    @Test
    public void policyEncodingRoundTripsAllGrantCategories() {
        ComponentName component = new ComponentName(
                "com.example",
                "com.example.LaunchActivity"
        );

        Map<String, RootCorePolicy.ExtraType> extras = new LinkedHashMap<>();
        extras.put("mode", RootCorePolicy.ExtraType.STRING);
        extras.put("enabled", RootCorePolicy.ExtraType.BOOLEAN);

        RootCorePolicy original = RootCorePolicy.builder()
                .allowLaunchActivity()
                .allowProviderAuthority("com.example.provider")
                .allowIntentExtension()
                .allowActivity(component, "com.example.OPEN", 0x20, extras)
                .build();

        RootCorePolicy decoded = RootCorePolicy.decode(original.encode());

        assertTrue(decoded.allowsOperation("LAUNCH_ACTIVITY"));
        assertTrue(decoded.allowsProviderAuthority("com.example.provider"));
        assertTrue(decoded.allowsExtension("INTENT", 1));

        Intent intent = new Intent("com.example.OPEN")
                .setComponent(component)
                .setFlags(0x20)
                .putExtra("mode", "normal")
                .putExtra("enabled", true);

        assertTrue(decoded.allowsActivity(intent));
    }

    @Test
    public void activityRuleRequiresExactComponentActionFlagsKeysAndTypes() {
        ComponentName component = new ComponentName(
                "com.example",
                "com.example.LaunchActivity"
        );

        Map<String, RootCorePolicy.ExtraType> extras = new LinkedHashMap<>();
        extras.put("count", RootCorePolicy.ExtraType.INTEGER);

        RootCorePolicy policy = RootCorePolicy.builder()
                .allowActivity(component, "com.example.OPEN", 0x10, extras)
                .build();

        Intent valid = new Intent("com.example.OPEN")
                .setComponent(component)
                .setFlags(0x10)
                .putExtra("count", 7);
        assertTrue(policy.allowsActivity(valid));

        Intent wrongAction = new Intent("com.example.OTHER")
                .setComponent(component)
                .setFlags(0x10)
                .putExtra("count", 7);
        assertFalse(policy.allowsActivity(wrongAction));

        Intent wrongFlags = new Intent("com.example.OPEN")
                .setComponent(component)
                .setFlags(0x11)
                .putExtra("count", 7);
        assertFalse(policy.allowsActivity(wrongFlags));

        Intent wrongType = new Intent("com.example.OPEN")
                .setComponent(component)
                .setFlags(0x10)
                .putExtra("count", "7");
        assertFalse(policy.allowsActivity(wrongType));

        Intent extraKey = new Intent(valid).putExtra("unexpected", true);
        assertFalse(policy.allowsActivity(extraKey));

        Intent missingExtra = new Intent("com.example.OPEN")
                .setComponent(component)
                .setFlags(0x10);
        assertFalse(policy.allowsActivity(missingExtra));
    }

    @Test
    public void invalidOperationAndExtensionRulesAreRejected() {
        assertThrows(IllegalArgumentException.class,
                () -> RootCorePolicy.builder().allowOperation("query_provider"));
        assertThrows(IllegalArgumentException.class,
                () -> RootCorePolicy.builder().allowOperation("QUERY PROVIDER"));
        assertThrows(IllegalArgumentException.class,
                () -> RootCorePolicy.builder().allowExtension("URI", 0));
        assertThrows(IllegalArgumentException.class,
                () -> RootCorePolicy.builder().allowExtension("URI:V1", 1));
    }

    @Test
    public void invalidProviderAuthoritiesAreRejected() {
        assertThrows(IllegalArgumentException.class,
                () -> RootCorePolicy.builder().allowProviderAuthority(""));
        assertThrows(IllegalArgumentException.class,
                () -> RootCorePolicy.builder().allowProviderAuthority("a/b"));
        assertThrows(IllegalArgumentException.class,
                () -> RootCorePolicy.builder().allowProviderAuthority("a:b"));
        assertThrows(IllegalArgumentException.class,
                () -> RootCorePolicy.builder().allowProviderAuthority("a b"));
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
