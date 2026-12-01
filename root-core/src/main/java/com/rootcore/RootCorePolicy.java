package com.rootcore;

import android.util.Base64;

import org.json.JSONArray;
import org.json.JSONObject;

import java.nio.charset.StandardCharsets;
import java.util.Collections;
import java.util.LinkedHashSet;
import java.util.Set;

public final class RootCorePolicy {
    private static final int MAX_POLICY_BYTES = 64 * 1024;
    private static final int MAX_ENCODED_POLICY_CHARS = 90 * 1024;

    private final Set<String> allowedOperations;

    private RootCorePolicy(Set<String> allowedOperations) {
        this.allowedOperations = Collections.unmodifiableSet(
                new LinkedHashSet<>(allowedOperations)
        );
    }

    public static Builder builder() {
        return new Builder();
    }

    public static RootCorePolicy denyAll() {
        return builder().build();
    }

    public boolean allowsOperation(String operation) {
        return operation != null && allowedOperations.contains(operation);
    }

    String encode() {
        try {
            JSONObject json = new JSONObject();
            JSONArray operations = new JSONArray();
            for (String operation : allowedOperations) {
                operations.put(operation);
            }
            json.put("operations", operations);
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

            // Protocol v3 deliberately rejects the v2 policy shape.
            if (json.length() != 1 || !json.has("operations")) {
                throw new IllegalArgumentException(
                        "Unsupported RootCore policy format"
                );
            }

            JSONArray operations = json.getJSONArray("operations");
            Builder builder = builder();
            for (int i = 0; i < operations.length(); i++) {
                builder.allowOperation(operations.getString(i));
            }
            return builder.build();
        } catch (Exception error) {
            throw new IllegalArgumentException(
                    "Invalid RootCore policy", error
            );
        }
    }

    public static final class Builder {
        private final Set<String> operations = new LinkedHashSet<>();

        public Builder allowOperation(String operation) {
            if (operation == null || !operation.matches("[A-Z_]+")) {
                throw new IllegalArgumentException("Invalid operation");
            }
            operations.add(operation);
            return this;
        }

        public Builder allowCreateObject() {
            return allowOperation("CREATE_OBJECT");
        }

        public Builder allowInvokeMethod() {
            return allowOperation("INVOKE_METHOD");
        }

        public Builder allowInvokeStaticMethod() {
            return allowOperation("INVOKE_STATIC_METHOD");
        }

        public Builder allowReleaseObject() {
            return allowOperation("RELEASE_OBJECT");
        }

        public Builder allowGetField() {
            return allowOperation("GET_FIELD");
        }

        public Builder allowSetField() {
            return allowOperation("SET_FIELD");
        }

        public Builder allowGetStaticField() {
            return allowOperation("GET_STATIC_FIELD");
        }

        public Builder allowSetStaticField() {
            return allowOperation("SET_STATIC_FIELD");
        }

        public RootCorePolicy build() {
            return new RootCorePolicy(operations);
        }
    }
}
