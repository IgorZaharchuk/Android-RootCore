package com.rootcore;

import android.util.Base64;

import org.json.JSONArray;
import org.json.JSONObject;

import java.nio.charset.StandardCharsets;
import java.util.Collections;
import java.util.LinkedHashSet;
import java.util.Set;

/**
 * Compact capability policy for remote object operations.
 *
 * Static and instance members share the same capability grants.
 * Releasing a handle is always permitted because it only relinquishes
 * a reference owned by the current session.
 */
public final class RootCorePolicy {
    private static final int MAX_POLICY_BYTES = 64 * 1024;
    private static final int MAX_ENCODED_POLICY_CHARS = 90 * 1024;

    private static final String CREATE = "CREATE";
    private static final String INVOKE = "INVOKE";
    private static final String READ = "READ";
    private static final String WRITE = "WRITE";

    private final Set<String> capabilities;

    private RootCorePolicy(Set<String> capabilities) {
        this.capabilities = Collections.unmodifiableSet(
                new LinkedHashSet<>(capabilities)
        );
    }

    public static Builder builder() {
        return new Builder();
    }

    public static RootCorePolicy denyAll() {
        return builder().build();
    }

    public boolean allowsCreate() {
        return capabilities.contains(CREATE);
    }

    public boolean allowsInvoke() {
        return capabilities.contains(INVOKE);
    }

    public boolean allowsRead() {
        return capabilities.contains(READ);
    }

    public boolean allowsWrite() {
        return capabilities.contains(WRITE);
    }

    String encode() {
        try {
            JSONObject json = new JSONObject();
            JSONArray values = new JSONArray();
            for (String capability : capabilities) {
                values.put(capability);
            }
            json.put("capabilities", values);
            return Base64.encodeToString(
                    json.toString().getBytes(StandardCharsets.UTF_8),
                    Base64.URL_SAFE | Base64.NO_WRAP
            );
        } catch (Exception error) {
            throw new IllegalStateException(
                    "Cannot encode RootCore policy", error
            );
        }
    }

    public static RootCorePolicy decode(String encoded) {
        if (encoded == null || encoded.isEmpty()) {
            throw new IllegalArgumentException("RootCore policy is empty");
        }
        if (encoded.length() > MAX_ENCODED_POLICY_CHARS) {
            throw new IllegalArgumentException("RootCore policy is too large");
        }

        try {
            byte[] decoded = Base64.decode(
                    encoded, Base64.URL_SAFE | Base64.NO_WRAP
            );
            if (decoded.length > MAX_POLICY_BYTES) {
                throw new IllegalArgumentException("RootCore policy is too large");
            }

            String source = StandardCharsets.UTF_8.newDecoder()
                    .onMalformedInput(java.nio.charset.CodingErrorAction.REPORT)
                    .onUnmappableCharacter(java.nio.charset.CodingErrorAction.REPORT)
                    .decode(java.nio.ByteBuffer.wrap(decoded))
                    .toString();
            JSONObject json = new JSONObject(source);

            // Protocol v3 capability policy; older operation-based shapes are rejected.
            if (json.length() != 1 || !json.has("capabilities")) {
                throw new IllegalArgumentException(
                        "Unsupported RootCore policy format"
                );
            }

            JSONArray values = json.getJSONArray("capabilities");
            Builder builder = builder();
            for (int i = 0; i < values.length(); i++) {
                builder.allowCapability(values.getString(i));
            }
            return builder.build();
        } catch (Exception error) {
            throw new IllegalArgumentException(
                    "Invalid RootCore policy", error
            );
        }
    }

    public static final class Builder {
        private final Set<String> capabilities = new LinkedHashSet<>();

        private Builder allowCapability(String capability) {
            if (!CREATE.equals(capability)
                    && !INVOKE.equals(capability)
                    && !READ.equals(capability)
                    && !WRITE.equals(capability)) {
                throw new IllegalArgumentException("Unknown RootCore capability");
            }
            capabilities.add(capability);
            return this;
        }

        public Builder allowCreate() {
            return allowCapability(CREATE);
        }

        public Builder allowInvoke() {
            return allowCapability(INVOKE);
        }

        public Builder allowRead() {
            return allowCapability(READ);
        }

        public Builder allowWrite() {
            return allowCapability(WRITE);
        }

        public RootCorePolicy build() {
            return new RootCorePolicy(capabilities);
        }
    }
}
