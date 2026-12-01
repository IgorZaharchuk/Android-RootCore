package com.rootcore.internal;

import android.app.BroadcastOptions;
import android.content.Context;
import android.content.Intent;
import android.os.Binder;
import android.os.Build;
import android.os.Bundle;
import android.os.Handler;
import android.os.IBinder;
import android.os.Looper;
import android.os.Process;
import android.os.RemoteException;
import android.os.UserHandle;

import java.lang.reflect.Constructor;
import java.lang.reflect.InvocationTargetException;
import java.lang.reflect.Method;
import java.util.UUID;
import java.util.ArrayList;
import java.util.HashMap;
import java.lang.ref.ReferenceQueue;
import java.lang.ref.WeakReference;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.concurrent.TimeoutException;

import com.rootcore.RootCorePolicy;
import com.rootcore.RootCallback;
import com.rootcore.RootCoreValue;
import com.rootcore.ipc.IRootCoreManager;
import com.rootcore.ipc.IRootCoreClient;

public final class RootCoreServer extends IRootCoreManager.Stub {

    private static final String TAG = "RootCore";
    private static final long IDLE_TIMEOUT_MS = 15_000L;
    private static final long RELEASE_CLOSE_TIMEOUT_MS = 8_000L;

    private final Context context;
    private final int clientUid;
    private final String sessionId;
    private final RootCorePolicy policy;
    private final Handler handler = new Handler(Looper.getMainLooper());
    private final ObjectRegistry objects = new ObjectRegistry();
    private final ThreadLocal<List<RegisteredObject>> operationObjects =
            new ThreadLocal<>();
    private final OperationGate operationGate = new OperationGate();
    private static final int MAX_CONCURRENT_OPERATIONS = 16;

    private IBinder clientToken;
    private IRootCoreClient client;
    private IBinder.DeathRecipient deathRecipient;
    private volatile boolean connected;
    private volatile boolean closed;

    private final Runnable idleShutdown = this::shutdownIfIdle;

    public RootCoreServer(
            Context context,
            int clientUid,
            String sessionId,
            String encodedPolicy
    ) {
        if (sessionId == null || sessionId.isEmpty()) {
            throw new IllegalArgumentException("Session ID is empty");
        }
        this.context = context;
        this.clientUid = clientUid;
        this.sessionId = sessionId;
        this.policy = RootCorePolicy.decode(encodedPolicy);
    }

    public void start() {
        if (Process.myUid() != 0) {
            throw new SecurityException("Root process has UID " + Process.myUid());
        }

        handler.postDelayed(idleShutdown, IDLE_TIMEOUT_MS);

        Intent intent = new Intent(
                context.getPackageName() + ".ROOTCORE_BIND." + sessionId
        );
        intent.setPackage(context.getPackageName());
        intent.putExtra("extra.session_id", sessionId);
        intent.addFlags(0x00400000); // FLAG_RECEIVER_FROM_SHELL
        Bundle binderBundle = new Bundle();
        binderBundle.putBinder("binder", asBinder());
        intent.putExtra("extra.bundle", binderBundle);

        UserHandle targetUser = UserHandle.getUserHandleForUid(clientUid);
        if (Build.VERSION.SDK_INT >= 34) {
            BroadcastOptions options = BroadcastOptions.makeBasic();
            options.setShareIdentityEnabled(true);
            // RootServerMain supplies a package context for the target user.
            // API 34 exposes the options overload only for sendBroadcast().
            context.sendBroadcast(intent, null, options.toBundle());
        } else {
            context.sendBroadcastAsUser(intent, targetUser);
        }

        android.util.Log.i(TAG, "Binder broadcast sent; root UID=" + Process.myUid());
    }

    @Override
    public int ping() {
        enforceClient();
        touch();
        return Process.myUid();
    }

    @Override
    public synchronized void connect(IRootCoreClient client)
            throws RemoteException {
        enforceClient();

        if (closed) {
            throw new RemoteException("Root Core session is already closed");
        }

        if (client == null || client.asBinder() == null
                || !client.asBinder().isBinderAlive()) {
            throw new RemoteException("Client callback is not alive");
        }

        if (connected) {
            if (clientToken == client.asBinder()) return;
            throw new RemoteException("A client is already connected");
        }

        // The client callback observes the real Binder caller UID.
        // A forged broadcast/Binder cannot make this callback observe UID 0.
        int peerUid = client.verifyRootPeer();
        if (peerUid != 0) {
            throw new SecurityException(
                    "Root peer authentication failed; callback caller UID="
                            + peerUid
            );
        }

        this.client = client;
        clientToken = client.asBinder();
        deathRecipient = this::onClientDied;
        clientToken.linkToDeath(deathRecipient, 0);
        connected = true;
        touch();

        android.util.Log.i(TAG, "Client connected; callback peer UID=0");
    }

    private static String safeEnvelopeString(
            Bundle bundle, String key, String fallback
    ) {
        if (bundle == null) return fallback;
        try {
            Object value = bundle.get(key);
            if (!(value instanceof String)) return fallback;
            String text = (String) value;
            if (text.trim().isEmpty()
                    || text.getBytes(java.nio.charset.StandardCharsets.UTF_8).length
                    > RootCoreCodec.MAX_STRING_BYTES) {
                return fallback;
            }
            return text;
        } catch (Throwable ignored) {
            return fallback;
        }
    }

    @Override
    public Bundle execute(Bundle encodedRequest) throws RemoteException {
        enforceClient();

        String requestId = safeEnvelopeString(
                encodedRequest, "requestId", "unknown"
        );
        String operation = safeEnvelopeString(
                encodedRequest, "operation", "UNKNOWN"
        );

        boolean slotAcquired = false;
        List<RegisteredObject> createdObjects = new ArrayList<>();
        operationObjects.set(createdObjects);

        try {
            enforceConnectedClient();

            com.rootcore.RootCoreRequest request =
                    RootCoreCodec.decodeRequest(encodedRequest);
            requestId = request.getRequestId();
            operation = request.getOperation();

            enforceTypedOperationPermission(operation);

            int admission = operationGate.tryAcquire(MAX_CONCURRENT_OPERATIONS);

            if (admission == OperationGate.CLOSED) {
                throw new IllegalStateException(
                        "Root Core session is closing"
                );
            }
            if (admission == OperationGate.LIMIT_REACHED) {
                throw new ResourceLimitException(
                        "Concurrent RootCore operation limit reached"
                );
            }
            slotAcquired = true;
            touch();

            com.rootcore.RootCoreValue result =
                    RootCoreDispatcher.dispatch(this, request);

            Bundle response = RootCoreCodec.encodeResponse(
                    com.rootcore.RootCoreResponse.success(requestId, result)
            );

            // Ownership is now transferred to the client-visible response.
            createdObjects.clear();
            return response;

        } catch (Throwable error) {
            rollbackOperationObjects(createdObjects, error);

            Throwable cause = unwrap(error);
            if (cause instanceof Error) {
                throw (Error) cause;
            }
            String code = protocolErrorCode(cause);
            String message = cause.getClass().getSimpleName()
                    + ": " + String.valueOf(cause.getMessage());

            try {
                return RootCoreCodec.encodeResponse(
                        com.rootcore.RootCoreResponse.failure(
                                requestId,
                                new com.rootcore.RootCoreResponse.Error(
                                        code,
                                        cause.getClass().getName(),
                                        message,
                                        operation,
                                        java.util.Collections.emptyMap()
                                )
                        )
                );
            } catch (Throwable encodingError) {
                if (encodingError instanceof Error) {
                    throw (Error) encodingError;
                }
                throw asRemoteException(
                        "RootCore protocol response failed", encodingError
                );
            }
        } finally {
            operationObjects.remove();
            if (slotAcquired) {
                operationGate.release();
                touch();
            }
        }
    }

    private void enforceTypedOperationPermission(String operation) {
        boolean allowed;
        switch (operation) {
            case "CREATE_OBJECT":
                allowed = policy.allowsCreate();
                break;
            case "INVOKE_METHOD":
            case "INVOKE_STATIC_METHOD":
                allowed = policy.allowsInvoke();
                break;
            case "GET_FIELD":
            case "GET_ARRAY_ELEMENTS":
            case "GET_STATIC_FIELD":
                allowed = policy.allowsRead();
                break;
            case "SET_FIELD":
            case "SET_ARRAY_ELEMENTS":
            case "SET_STATIC_FIELD":
                allowed = policy.allowsWrite();
                break;
            case "RELEASE_OBJECT":
                // A client may always relinquish its own session-scoped handle.
                allowed = true;
                break;
            default:
                throw new IllegalArgumentException(
                        "Unknown RootCore operation: " + operation
                );
        }

        if (!allowed) {
            throw new SecurityException(
                    "Operation denied by RootCorePolicy capability: " + operation
            );
        }

        if (Process.myUid() != 0) {
            throw new SecurityException(
                    "Client code execution requires UID 0"
            );
        }
    }

    private static final class ResourceLimitException
            extends RuntimeException {
        ResourceLimitException(String message) {
            super(message);
        }
    }

    private static Throwable unwrap(Throwable error) {
        Throwable current = error;
        while (current instanceof InvocationTargetException
                && ((InvocationTargetException) current).getCause() != null) {
            current = ((InvocationTargetException) current).getCause();
        }
        return current;
    }

    private static final class ObjectClosedException
            extends IllegalStateException {
        ObjectClosedException(String message) {
            super(message);
        }
    }

    private static String protocolErrorCode(Throwable error) {
        if (error instanceof ResourceLimitException) return "RESOURCE_LIMIT";
        if (error instanceof ObjectClosedException) return "OBJECT_CLOSED";
        if (error instanceof SecurityException) return "PERMISSION_DENIED";
        if (error instanceof NoSuchFieldException) return "FIELD_NOT_FOUND";
        if (error instanceof NoSuchMethodException) return "METHOD_NOT_FOUND";
        if (error instanceof ClassNotFoundException) return "INVALID_ARGUMENT";
        if (error instanceof IllegalArgumentException
                || error instanceof IndexOutOfBoundsException
                || error instanceof NegativeArraySizeException) {
            return "INVALID_ARGUMENT";
        }
        if (error instanceof ArrayStoreException
                || error instanceof ClassCastException
                || error instanceof UnsupportedOperationException) {
            return "TYPE_MISMATCH";
        }
        if (error instanceof IllegalStateException) return "EXECUTION_FAILED";
        return "EXECUTION_FAILED";
    }

    private static final class RegisteredObject {
        final String id;
        final ObjectEntry entry;

        RegisteredObject(String id, ObjectEntry entry) {
            this.id = id;
            this.entry = entry;
        }
    }

    private void registerObject(String id, ObjectEntry candidate)
            throws Throwable {
        ObjectEntry entry;

        try {
            entry = objects.register(id, candidate);
            if (entry == null) {
                throw new IllegalStateException(
                        "RootCore session is closing"
                );
            }
        } catch (Throwable registrationError) {
            // A candidate may be another wrapper around an instance already
            // owned by the registry. Never close that shared physical object
            // just because this additional reference could not be registered.
            if (!objects.containsInstance(candidate.instance())) {
                closeFailedRegistration(candidate, registrationError);
            }
            throw registrationError;
        }

        List<RegisteredObject> current = operationObjects.get();
        if (current == null) {
            ObjectEntry removed = objects.remove(id);
            ObjectEntry cleanup = removed == null ? entry : removed;
            IllegalStateException registrationError =
                    new IllegalStateException(
                            "Object registration outside an active operation"
                    );
            if (cleanup.isClosing()) {
                closeFailedRegistration(cleanup, registrationError);
            }
            throw registrationError;
        }

        try {
            current.add(new RegisteredObject(id, entry));
        } catch (Throwable trackingError) {
            ObjectEntry removed = objects.remove(id);
            ObjectEntry cleanup = removed == null ? entry : removed;
            if (cleanup.isClosing()) {
                closeFailedRegistration(cleanup, trackingError);
            }
            throw trackingError;
        }
    }

    private void closeFailedRegistration(
            ObjectEntry entry,
            Throwable originalError
    ) {
        try {
            entry.requestClose();
        } catch (Throwable closeError) {
            originalError.addSuppressed(closeError);
        }

        try {
            Throwable closeError =
                    entry.closeAndWait(RELEASE_CLOSE_TIMEOUT_MS);
            if (closeError != null) {
                originalError.addSuppressed(closeError);
            }
        } catch (Throwable closeError) {
            originalError.addSuppressed(closeError);
        }
    }

    private void rollbackOperationObjects(
            List<RegisteredObject> created,
            Throwable originalError
    ) {
        List<ObjectEntry> closing = new ArrayList<>();

        for (int i = created.size() - 1; i >= 0; i--) {
            RegisteredObject registered = created.get(i);
            ObjectEntry removed = objects.remove(registered.id);
            ObjectEntry entry = removed == null
                    ? registered.entry : removed;

            if (entry.isClosing()) {
                try {
                    entry.requestClose();
                    closing.add(entry);
                } catch (Throwable closeError) {
                    originalError.addSuppressed(closeError);
                }
            }
        }

        long deadline = System.nanoTime()
                + RELEASE_CLOSE_TIMEOUT_MS * 1_000_000L;

        for (ObjectEntry entry : closing) {
            long remaining = deadline - System.nanoTime();
            if (remaining <= 0L) break;

            try {
                Throwable closeError = entry.closeAndWait(
                        Math.max(1L, remaining / 1_000_000L)
                );
                if (closeError != null) {
                    originalError.addSuppressed(closeError);
                }
            } catch (Throwable closeError) {
                originalError.addSuppressed(closeError);
            }
        }

        created.clear();
    }

    com.rootcore.RootCoreValue typedCreate(
            Map<String, com.rootcore.RootCoreValue> args
    ) throws Throwable {
        List<ObjectEntry> leases = new ArrayList<>();
        try {
            String className = stringArg(args, "className");
            Class<?> type = loadClientType(className);
            int modifiers = type.getModifiers();
            if (type.isPrimitive() || type.isArray() || type.isInterface()
                    || type.isEnum()
                    || java.lang.reflect.Modifier.isAbstract(modifiers)) {
                throw new IllegalArgumentException(
                        "CREATE_OBJECT requires a concrete, non-array class"
                );
            }
            requireRemoteTargetClass(type);
            Class<?>[] parameterTypes = typeArray(args.get("parameterTypes"));
            Object[] values = objectArray(args.get("arguments"), parameterTypes, leases);

            Constructor<?> constructor = type.getDeclaredConstructor(parameterTypes);
            if (!constructor.isAccessible()) constructor.setAccessible(true);

            Object instance;
            try {
                instance = constructor.newInstance(values);
            } catch (InvocationTargetException error) {
                throw unwrap(error);
            }

            String id = UUID.randomUUID().toString();
            ObjectEntry entry = new ObjectEntry(instance);
            registerObject(id, entry);

            return com.rootcore.RootCoreValue.objectRef(
                    id, sessionId, rootTypeName(instance.getClass())
            );
        } finally {
            releaseLeases(leases);
        }
    }

    com.rootcore.RootCoreValue typedInvoke(
            Map<String, com.rootcore.RootCoreValue> args
    ) throws Throwable {
        List<ObjectEntry> leases = new ArrayList<>();
        try {
            ObjectEntry entry = requireObject(args.get("object"));
            Object target = entry.acquireLease();
            leases.add(entry);

            String methodName = stringArg(args, "methodName");
            Class<?>[] parameterTypes = typeArray(args.get("parameterTypes"));
            Object[] values = objectArray(args.get("arguments"), parameterTypes, leases);

            Method method;
            try {
                method = findMethod(entry.type(), methodName, parameterTypes);
                requireRemoteMethod(method);
            } catch (SecurityException notClientMethod) {
                method = findSafeCollectionMethod(
                        target, methodName, parameterTypes
                );
                if (method == null) throw notClientMethod;
            }
            if (java.lang.reflect.Modifier.isStatic(method.getModifiers())) {
                throw new SecurityException(
                        "Static methods must be invoked through INVOKE_STATIC_METHOD"
                );
            }
            if (!method.isAccessible()) method.setAccessible(true);

            Object result;
            try {
                result = method.invoke(target, values);
            } catch (InvocationTargetException error) {
                throw unwrap(error);
            }
            return toRootValue(result, method.getReturnType());
        } finally {
            releaseLeases(leases);
        }
    }

    com.rootcore.RootCoreValue typedInvokeStatic(
            Map<String, com.rootcore.RootCoreValue> args
    ) throws Throwable {
        List<ObjectEntry> leases = new ArrayList<>();
        try {
            Class<?> type = loadClientType(stringArg(args, "className"));
            requireRemoteTargetClass(type);

            String methodName = stringArg(args, "methodName");
            Class<?>[] parameterTypes =
                    typeArray(args.get("parameterTypes"));
            Object[] values = objectArray(
                    args.get("arguments"), parameterTypes, leases
            );

            Method method = findMethod(type, methodName, parameterTypes);
            requireRemoteTargetClass(method.getDeclaringClass());

            if (!java.lang.reflect.Modifier.isStatic(method.getModifiers())) {
                throw new IllegalArgumentException(
                        "Method is not static: " + methodName
                );
            }

            if (!method.isAccessible()) {
                method.setAccessible(true);
            }

            Object result;
            try {
                result = method.invoke(null, values);
            } catch (InvocationTargetException error) {
                throw unwrap(error);
            }

            return toRootValue(result, method.getReturnType());
        } finally {
            releaseLeases(leases);
        }
    }

    com.rootcore.RootCoreValue typedRelease(
            Map<String, com.rootcore.RootCoreValue> args
    ) throws Throwable {
        ObjectRef ref = objectRef(args.get("object"));

        if (!sessionId.equals(ref.sessionId)) {
            throw new SecurityException("Object belongs to another session");
        }

        ObjectEntry removed = objects.release(ref.objectId, ref.typeName);
        if (removed == null) {
            // Repeated or already completed release is an idempotent no-op.
            return com.rootcore.RootCoreValue.of(true);
        }

        if (removed.isClosing()) {
            Throwable closeError =
                    removed.closeAndWait(RELEASE_CLOSE_TIMEOUT_MS);
            if (closeError != null) throw closeError;
        }

        return com.rootcore.RootCoreValue.of(true);
    }

    com.rootcore.RootCoreValue typedGetField(
            Map<String, com.rootcore.RootCoreValue> args
    ) throws Throwable {
        ObjectEntry entry = requireObject(args.get("object"));
        Object target = entry.acquireLease();
        try {
            if (target.getClass().isArray()) {
                if (args.containsKey("arrayLength")) {
                    if (args.containsKey("arrayIndex")
                            || args.containsKey("fieldName")) {
                        throw new IllegalArgumentException(
                                "Array length request contains conflicting fields"
                        );
                    }
                    com.rootcore.RootCoreValue marker =
                            requiredArg(args, "arrayLength");
                    if (marker.getKind() != com.rootcore.RootCoreValue.Kind.BOOLEAN
                            || !marker.asBoolean()) {
                        throw new IllegalArgumentException("Invalid array length request");
                    }
                    return com.rootcore.RootCoreValue.of(
                            java.lang.reflect.Array.getLength(target)
                    );
                }
                if (args.containsKey("fieldName")) {
                    throw new IllegalArgumentException(
                            "Array element request contains a field name"
                    );
                }
                int index = intArg(args, "arrayIndex");
                Object item = java.lang.reflect.Array.get(target, index);
                return toRootValue(item, target.getClass().getComponentType());
            }
            if (args.containsKey("arrayLength") || args.containsKey("arrayIndex")) {
                throw new IllegalArgumentException(
                        "Array access fields require an array target"
                );
            }
            String name = stringArg(args, "fieldName");
            java.lang.reflect.Field field = findField(entry.type(), name);
            requireRemoteTargetClass(field.getDeclaringClass());

            if (java.lang.reflect.Modifier.isStatic(field.getModifiers())) {
                throw new IllegalArgumentException("Use GET_STATIC_FIELD for static fields");
            }
            if (!field.isAccessible()) field.setAccessible(true);

            Object value = field.get(target);
            return toRootValue(value, field.getType());
        } finally {
            entry.releaseLease();
        }
    }

    com.rootcore.RootCoreValue typedSetField(
            Map<String, com.rootcore.RootCoreValue> args
    ) throws Throwable {
        ObjectEntry entry = requireObject(args.get("object"));
        Object target = entry.acquireLease();
        List<ObjectEntry> leases = new ArrayList<>();

        try {
            if (target.getClass().isArray()) {
                if (args.containsKey("fieldName")
                        || args.containsKey("arrayLength")) {
                    throw new IllegalArgumentException(
                            "Array element request contains conflicting fields"
                    );
                }
                int index = intArg(args, "arrayIndex");
                Class<?> componentType = target.getClass().getComponentType();
                Object value = fromRootValue(
                        requiredArg(args, "value"), componentType, leases
                );
                java.lang.reflect.Array.set(target, index, value);
                return com.rootcore.RootCoreValue.voidValue();
            }
            if (args.containsKey("arrayIndex")
                    || args.containsKey("arrayLength")) {
                throw new IllegalArgumentException(
                        "Array access fields require an array target"
                );
            }
            String name = stringArg(args, "fieldName");
            java.lang.reflect.Field field = findField(entry.type(), name);
            requireRemoteTargetClass(field.getDeclaringClass());

            if (java.lang.reflect.Modifier.isStatic(field.getModifiers())) {
                throw new IllegalArgumentException("Use SET_STATIC_FIELD for static fields");
            }
            if (!field.isAccessible()) field.setAccessible(true);

            Object value = fromRootValue(
                    requiredArg(args, "value"), field.getType(), leases
            );
            field.set(target, value);
            return com.rootcore.RootCoreValue.voidValue();
        } finally {
            releaseLeases(leases);
            entry.releaseLease();
        }
    }

    com.rootcore.RootCoreValue typedGetArrayElements(
            Map<String, com.rootcore.RootCoreValue> args
    ) throws Throwable {
        ObjectEntry entry = requireObject(args.get("object"));
        Object target = entry.acquireLease();
        try {
            if (!target.getClass().isArray()) {
                throw new IllegalArgumentException("Array range access requires an array target");
            }
            int start = intArg(args, "startIndex");
            int count = intArg(args, "count");
            if (count > 1024) throw new ResourceLimitException("Array batch exceeds 1024 elements");
            int length = java.lang.reflect.Array.getLength(target);
            if (start > length || count > length - start) {
                throw new IndexOutOfBoundsException("Array range is out of bounds");
            }
            Class<?> componentType = target.getClass().getComponentType();
            List<com.rootcore.RootCoreValue> values = new ArrayList<>(count);
            for (int i = 0; i < count; i++) {
                Object item = java.lang.reflect.Array.get(target, start + i);
                values.add(toRootValue(item, componentType));
            }
            return com.rootcore.RootCoreValue.array(values);
        } finally {
            entry.releaseLease();
        }
    }

    com.rootcore.RootCoreValue typedSetArrayElements(
            Map<String, com.rootcore.RootCoreValue> args
    ) throws Throwable {
        ObjectEntry entry = requireObject(args.get("object"));
        Object target = entry.acquireLease();
        List<ObjectEntry> leases = new ArrayList<>();
        try {
            if (!target.getClass().isArray()) {
                throw new IllegalArgumentException("Array range write requires an array target");
            }
            com.rootcore.RootCoreValue encoded = requiredArg(args, "values");
            if (encoded.getKind() != com.rootcore.RootCoreValue.Kind.ARRAY
                    && encoded.getKind() != com.rootcore.RootCoreValue.Kind.LIST) {
                throw new IllegalArgumentException("Array range values must be ARRAY or LIST");
            }
            List<com.rootcore.RootCoreValue> values = encoded.asSequence();
            if (values.size() > 1024) throw new ResourceLimitException("Array batch exceeds 1024 elements");
            int start = intArg(args, "startIndex");
            int length = java.lang.reflect.Array.getLength(target);
            if (start > length || values.size() > length - start) {
                throw new IndexOutOfBoundsException("Array range is out of bounds");
            }
            Class<?> componentType = target.getClass().getComponentType();
            Object converted = java.lang.reflect.Array.newInstance(componentType, values.size());
            for (int i = 0; i < values.size(); i++) {
                Object item = fromRootValue(values.get(i), componentType, leases);
                java.lang.reflect.Array.set(converted, i, item);
            }
            // Validate every conversion before mutating the destination array.
            for (int i = 0; i < values.size(); i++) {
                java.lang.reflect.Array.set(target, start + i,
                        java.lang.reflect.Array.get(converted, i));
            }
            return com.rootcore.RootCoreValue.voidValue();
        } finally {
            releaseLeases(leases);
            entry.releaseLease();
        }
    }

    com.rootcore.RootCoreValue typedGetStaticField(
            Map<String, com.rootcore.RootCoreValue> args
    ) throws Throwable {
        Class<?> type = loadClientType(stringArg(args, "className"));
        requireRemoteTargetClass(type);

        java.lang.reflect.Field field =
                findField(type, stringArg(args, "fieldName"));
        requireRemoteTargetClass(field.getDeclaringClass());
        if (!java.lang.reflect.Modifier.isStatic(field.getModifiers())) {
            throw new IllegalArgumentException("Field is not static");
        }
        if (!field.isAccessible()) field.setAccessible(true);
        return toRootValue(field.get(null), field.getType());
    }

    com.rootcore.RootCoreValue typedSetStaticField(
            Map<String, com.rootcore.RootCoreValue> args
    ) throws Throwable {
        List<ObjectEntry> leases = new ArrayList<>();
        try {
            Class<?> type = loadClientType(stringArg(args, "className"));
            requireRemoteTargetClass(type);

            java.lang.reflect.Field field =
                    findField(type, stringArg(args, "fieldName"));
            requireRemoteTargetClass(field.getDeclaringClass());
            if (!java.lang.reflect.Modifier.isStatic(field.getModifiers())) {
                throw new IllegalArgumentException("Field is not static");
            }
            if (!field.isAccessible()) field.setAccessible(true);

            Object value = fromRootValue(
                    requiredArg(args, "value"), field.getType(), leases
            );
            field.set(null, value);
            return com.rootcore.RootCoreValue.voidValue();
        } finally {
            releaseLeases(leases);
        }
    }

    private ObjectEntry requireObject(com.rootcore.RootCoreValue value) {
        ObjectRef ref = objectRef(value);

        if (!sessionId.equals(ref.sessionId)) {
            throw new SecurityException("Object belongs to another session");
        }

        ObjectEntry entry = objects.get(ref.objectId);
        if (entry == null) {
            throw new ObjectClosedException("Unknown or released object ID");
        }
        if (!rootTypeName(entry.type()).equals(ref.typeName)) {
            throw new SecurityException("Object reference type does not match registry");
        }
        return entry;
    }

    private ObjectRef objectRef(com.rootcore.RootCoreValue value) {
        if (value == null || value.getKind()
                != com.rootcore.RootCoreValue.Kind.OBJECT_REF) {
            throw new IllegalArgumentException("Expected OBJECT_REF");
        }
        Map<String, com.rootcore.RootCoreValue> fields = value.asFields();
        return new ObjectRef(
                stringArg(fields, "objectId"),
                stringArg(fields, "sessionId"),
                stringArg(fields, "typeName")
        );
    }

    private static final class ObjectRef {
        final String objectId;
        final String sessionId;
        final String typeName;
        ObjectRef(String id, String session, String type) {
            objectId = id;
            sessionId = session;
            typeName = type;
        }
    }

    private static com.rootcore.RootCoreValue requiredArg(
            Map<String, com.rootcore.RootCoreValue> args, String key
    ) {
        com.rootcore.RootCoreValue value = args.get(key);
        if (value == null) throw new IllegalArgumentException("Missing argument: " + key);
        return value;
    }

    private static String stringArg(
            Map<String, com.rootcore.RootCoreValue> args, String key
    ) {
        com.rootcore.RootCoreValue value = requiredArg(args, key);
        if (value.getKind() != com.rootcore.RootCoreValue.Kind.STRING) {
            throw new IllegalArgumentException("Expected STRING: " + key);
        }
        return value.asString();
    }

    private static int intArg(
            Map<String, com.rootcore.RootCoreValue> args, String key
    ) {
        com.rootcore.RootCoreValue value = requiredArg(args, key);
        if (value.getKind() != com.rootcore.RootCoreValue.Kind.INT) {
            throw new IllegalArgumentException("Expected INT: " + key);
        }
        int result = value.asInt();
        if (result < 0) throw new IndexOutOfBoundsException("Negative array index");
        return result;
    }

    private static final int MAX_TYPE_ARRAY_DEPTH = 16;
    private static final int MAX_TYPE_NAME_LENGTH = 512;

    private Class<?> loadClientType(String name) throws ClassNotFoundException {
        return loadClientType(name, 0);
    }

    private Class<?> loadClientType(String name, int depth)
            throws ClassNotFoundException {
        if (name == null || name.trim().isEmpty()
                || name.length() > MAX_TYPE_NAME_LENGTH) {
            throw new IllegalArgumentException("Class name is empty or too long");
        }
        if (depth > MAX_TYPE_ARRAY_DEPTH) {
            throw new IllegalArgumentException("Array type nesting is too deep");
        }

        switch (name) {
            case "boolean": return boolean.class;
            case "byte": return byte.class;
            case "short": return short.class;
            case "int": return int.class;
            case "long": return long.class;
            case "float": return float.class;
            case "double": return double.class;
            case "char": return char.class;
            default:
                if (name.endsWith("[]")) {
                    Class<?> component = loadClientType(
                            name.substring(0, name.length() - 2),
                            depth + 1
                    );
                    return java.lang.reflect.Array.newInstance(component, 0).getClass();
                }
                return context.getClassLoader().loadClass(name);
        }
    }

    private void requireRemoteTargetClass(Class<?> type) {
        if (type == null) {
            throw new IllegalArgumentException("Remote target class is null");
        }
        Package targetPackage = type.getPackage();
        String packageName = targetPackage == null ? "" : targetPackage.getName();
        boolean rootCoreApi = "com.rootcore".equals(packageName);
        boolean rootCoreImplementation =
                packageName.equals("com.rootcore.internal")
                        || packageName.startsWith("com.rootcore.internal.")
                        || packageName.equals("com.rootcore.ipc")
                        || packageName.startsWith("com.rootcore.ipc.")
                        || packageName.equals("com.rootcore.bootstrap")
                        || packageName.startsWith("com.rootcore.bootstrap.");
        if (rootCoreApi || rootCoreImplementation) {
            throw new SecurityException(
                    "RootCore API and implementation classes cannot be remote targets: "
                            + type.getName()
            );
        }
    }

    private Class<?>[] typeArray(com.rootcore.RootCoreValue value)
            throws ClassNotFoundException {
        if (value == null || value.getKind() != com.rootcore.RootCoreValue.Kind.ARRAY
                && value.getKind() != com.rootcore.RootCoreValue.Kind.LIST) {
            throw new IllegalArgumentException("parameterTypes must be ARRAY or LIST");
        }
        List<com.rootcore.RootCoreValue> items = value.asSequence();
        Class<?>[] result = new Class<?>[items.size()];
        for (int i = 0; i < items.size(); i++) {
            if (items.get(i).getKind() != com.rootcore.RootCoreValue.Kind.STRING) {
                throw new IllegalArgumentException("Parameter type must be STRING");
            }
            result[i] = loadClientType(items.get(i).asString());
        }
        return result;
    }

    private Object[] objectArray(
            com.rootcore.RootCoreValue value,
            Class<?>[] types,
            List<ObjectEntry> leases
    ) throws Throwable {
        if (value == null
                || (value.getKind() != com.rootcore.RootCoreValue.Kind.ARRAY
                && value.getKind() != com.rootcore.RootCoreValue.Kind.LIST)) {
            throw new IllegalArgumentException("arguments must be ARRAY or LIST");
        }

        List<com.rootcore.RootCoreValue> items = value.asSequence();
        if (items.size() != types.length) {
            throw new IllegalArgumentException("Argument count does not match parameter count");
        }

        Object[] result = new Object[items.size()];
        for (int i = 0; i < items.size(); i++) {
            result[i] = fromRootValue(items.get(i), types[i], leases);
        }
        return result;
    }

    private static Object requireScalarType(Object value, Class<?> target) {
        Class<?> expected = target.isPrimitive()
                ? boxedPrimitiveType(target)
                : target;
        if (!expected.isInstance(value)) {
            throw new IllegalArgumentException(
                    "Value type " + value.getClass().getName()
                            + " is not assignable to " + target.getName()
            );
        }
        return value;
    }

    private static Class<?> boxedPrimitiveType(Class<?> type) {
        if (type == boolean.class) return Boolean.class;
        if (type == byte.class) return Byte.class;
        if (type == short.class) return Short.class;
        if (type == int.class) return Integer.class;
        if (type == long.class) return Long.class;
        if (type == float.class) return Float.class;
        if (type == double.class) return Double.class;
        if (type == char.class) return Character.class;
        if (type == void.class) return Void.class;
        throw new IllegalArgumentException("Unknown primitive type: " + type);
    }

    private Object fromRootValue(
            com.rootcore.RootCoreValue value,
            Class<?> target,
            List<ObjectEntry> leases
    ) throws Throwable {
        if (value == null) throw new IllegalArgumentException("Value is null");

        switch (value.getKind()) {
            case NULL:
                if (target.isPrimitive()) {
                    throw new IllegalArgumentException("NULL for primitive");
                }
                return null;
            case BOOLEAN: return requireScalarType(value.asBoolean(), target);
            case BYTE: return requireScalarType(value.asByte(), target);
            case SHORT: return requireScalarType(value.asShort(), target);
            case INT: return requireScalarType(value.asInt(), target);
            case LONG: return requireScalarType(value.asLong(), target);
            case FLOAT: return requireScalarType(value.asFloat(), target);
            case DOUBLE: return requireScalarType(value.asDouble(), target);
            case STRING:
                if (target == char.class || target == Character.class) {
                    String text = value.asString();
                    if (text.length() != 1) {
                        throw new IllegalArgumentException("Expected one character");
                    }
                    return text.charAt(0);
                }
                return requireScalarType(value.asString(), target);
            case BYTE_ARRAY:
                return requireScalarType(value.asByteArray(), target);
            case OBJECT_REF:
                return acquireObjectValue(value, target, leases);
            case CALLBACK_REF:
                return callbackProxy(value, target);
            case ARRAY:
            case LIST:
            case SET: {
                List<com.rootcore.RootCoreValue> items = value.asSequence();

                if (value.getKind() == com.rootcore.RootCoreValue.Kind.ARRAY) {
                    Class<?> component;
                    if (target.isArray()) {
                        component = target.getComponentType();
                    } else if (value.getComponentTypeName() != null) {
                        component = loadClientType(value.getComponentTypeName());
                    } else if (target == Object.class
                            || target == java.io.Serializable.class
                            || target == Cloneable.class) {
                        component = Object.class;
                    } else {
                        throw new UnsupportedOperationException(
                                "Array cannot be converted to " + target
                        );
                    }

                    Object array = java.lang.reflect.Array.newInstance(
                            component, items.size()
                    );
                    for (int i = 0; i < items.size(); i++) {
                        java.lang.reflect.Array.set(
                                array, i, fromRootValue(items.get(i), component, leases)
                        );
                    }
                    if (!target.isInstance(array)) {
                        throw new IllegalArgumentException(
                                "Array value is not assignable to " + target
                        );
                    }
                    return array;
                }

                if (value.getKind() == com.rootcore.RootCoreValue.Kind.SET) {
                    if (target != Object.class
                            && !target.isAssignableFrom(java.util.LinkedHashSet.class)) {
                        throw new UnsupportedOperationException(
                                "SET cannot be converted to " + target
                        );
                    }
                    java.util.LinkedHashSet<Object> set =
                            new java.util.LinkedHashSet<>();
                    for (com.rootcore.RootCoreValue item : items) {
                        set.add(fromRootValue(item, Object.class, leases));
                    }
                    return set;
                }

                if (target == Object.class
                        || target.isAssignableFrom(ArrayList.class)) {
                    ArrayList<Object> list = new ArrayList<>();
                    for (com.rootcore.RootCoreValue item : items) {
                        list.add(fromRootValue(item, Object.class, leases));
                    }
                    return list;
                }

                throw new UnsupportedOperationException(
                        "LIST cannot be converted to " + target
                );
            }
            case MAP: {
                if (target != Object.class
                        && !target.isAssignableFrom(LinkedHashMap.class)) {
                    throw new UnsupportedOperationException(
                            "MAP cannot be converted to " + target
                    );
                }

                Map<String, Object> map = new LinkedHashMap<>();
                for (Map.Entry<String, com.rootcore.RootCoreValue> entry
                        : value.asFields().entrySet()) {
                    map.put(
                            entry.getKey(),
                            fromRootValue(entry.getValue(), Object.class, leases)
                    );
                }
                return map;
            }
            case VOID:
                throw new IllegalArgumentException("VOID cannot be used as an argument");
            default:
                throw new IllegalArgumentException("Unsupported value kind");
        }
    }

    private com.rootcore.RootCoreValue toRootValue(
            Object value, Class<?> declaredType
    ) throws Throwable {
        if (declaredType == void.class) {
            return com.rootcore.RootCoreValue.voidValue();
        }
        if (value == null) {
            return com.rootcore.RootCoreValue.nullValue();
        }

        if (value instanceof Boolean) return com.rootcore.RootCoreValue.of((Boolean) value);
        if (value instanceof Byte) return com.rootcore.RootCoreValue.of((Byte) value);
        if (value instanceof Short) return com.rootcore.RootCoreValue.of((Short) value);
        if (value instanceof Integer) return com.rootcore.RootCoreValue.of((Integer) value);
        if (value instanceof Long) return com.rootcore.RootCoreValue.of((Long) value);
        if (value instanceof Float) return com.rootcore.RootCoreValue.of((Float) value);
        if (value instanceof Double) return com.rootcore.RootCoreValue.of((Double) value);
        if (value instanceof Character) {
            return com.rootcore.RootCoreValue.of(String.valueOf(value));
        }
        if (value instanceof String) {
            return com.rootcore.RootCoreValue.of((String) value);
        }
        if (value instanceof byte[]) {
            byte[] bytes = (byte[]) value;
            if (bytes.length > RootCoreCodec.MAX_BYTE_ARRAY_BYTES) {
                throw new ResourceLimitException(
                        "Result byte array exceeds size limit"
                );
            }
            return com.rootcore.RootCoreValue.of(bytes);
        }

        // Every other result is represented by a session-scoped remote handle.
        // This preserves identity and lets the client mutate the original
        // arrays and collections through the ordinary object API.
        String id = UUID.randomUUID().toString();
        ObjectEntry entry = new ObjectEntry(value);
        registerObject(id, entry);
        return com.rootcore.RootCoreValue.objectRef(
                id, sessionId, rootTypeName(value.getClass())
        );
    }

    static String rootTypeName(Class<?> type) {
        if (type.isArray()) {
            return rootTypeName(type.getComponentType()) + "[]";
        }
        return type.getName();
    }

    private Object callbackProxy(RootCoreValue value, Class<?> target) {
        if (!target.isAssignableFrom(RootCallback.class)) {
            throw new IllegalArgumentException(
                    "CALLBACK_REF requires RootCallback or a compatible parameter type"
            );
        }
        Map<String, RootCoreValue> fields = value.asFields();
        String callbackId = stringArg(fields, "callbackId");
        String callbackSessionId = stringArg(fields, "sessionId");
        if (!sessionId.equals(callbackSessionId)) {
            throw new SecurityException("Callback belongs to another session");
        }

        IRootCoreClient callbackClient = client;
        if (callbackClient == null || !connected || closed) {
            throw new IllegalStateException("RootCore client callback is unavailable");
        }

        // The proxy is owned by the root-side object receiving it. Do not keep
        // a session-wide cache: released callback references must not consume
        // server-side slots for the rest of the session.
        RootCallback proxy = argument -> {
            if (argument == null) {
                throw new IllegalArgumentException("Callback argument is null");
            }
            RootCoreSessionValueValidator.validate(argument);
            Bundle response = callbackClient.invokeCallback(
                    sessionId, callbackId, RootCoreCodec.encodeValue(argument)
            );
            if (response == null) {
                throw new IllegalStateException("Callback returned no response");
            }
            if (!response.getBoolean("success", false)) {
                String type = response.getString("errorType", "java.lang.Exception");
                String message = response.getString("errorMessage", "Callback failed");
                throw new IllegalStateException(
                        "RootCore callback failed: " + type + ": " + message
                );
            }
            Bundle encodedResult = response.getBundle("result");
            if (encodedResult == null) {
                throw new IllegalStateException("Callback response has no result");
            }
            RootCoreValue result = RootCoreCodec.decodeValue(encodedResult);
            RootCoreSessionValueValidator.validate(result);
            return result;
        };
        return proxy;
    }

    private Object acquireObjectValue(
            com.rootcore.RootCoreValue value,
            Class<?> target,
            List<ObjectEntry> leases
    ) {
        ObjectEntry entry = requireObject(value);
        Object instance = entry.acquireLease();
        leases.add(entry);

        if (target != Object.class && !target.isInstance(instance)) {
            throw new IllegalArgumentException(
                    "Object reference is not assignable to " + target.getName()
            );
        }
        return instance;
    }

    private static void releaseLeases(List<ObjectEntry> leases) {
        for (int i = leases.size() - 1; i >= 0; i--) {
            try {
                leases.get(i).releaseLease();
            } catch (Throwable ignored) {
                // Lease release must not hide the original operation error.
            }
        }
        leases.clear();
    }

    private static Method findSafeCollectionMethod(
            Object target, String name, Class<?>[] parameterTypes
    ) {
        Class<?> contract = null;
        if (target instanceof java.util.NavigableMap) {
            contract = java.util.NavigableMap.class;
        } else if (target instanceof java.util.SortedMap) {
            contract = java.util.SortedMap.class;
        } else if (target instanceof java.util.Map) {
            contract = java.util.Map.class;
        } else if (target instanceof java.util.NavigableSet) {
            contract = java.util.NavigableSet.class;
        } else if (target instanceof java.util.SortedSet) {
            contract = java.util.SortedSet.class;
        } else if (target instanceof java.util.Deque) {
            contract = java.util.Deque.class;
        } else if (target instanceof java.util.Queue) {
            contract = java.util.Queue.class;
        } else if (target instanceof java.util.List) {
            contract = java.util.List.class;
        } else if (target instanceof java.util.Set) {
            contract = java.util.Set.class;
        } else if (target instanceof java.util.Collection) {
            contract = java.util.Collection.class;
        } else if (target instanceof java.util.ListIterator) {
            contract = java.util.ListIterator.class;
        } else if (target instanceof java.util.Iterator) {
            contract = java.util.Iterator.class;
        } else if (target instanceof java.util.Map.Entry) {
            contract = java.util.Map.Entry.class;
        } else if (target instanceof Iterable) {
            contract = Iterable.class;
        }
        if (contract == null) return null;
        try {
            return contract.getMethod(name, parameterTypes);
        } catch (NoSuchMethodException ignored) {
            return null;
        }
    }

    private void requireRemoteMethod(Method method) {
        if (method.getDeclaringClass() == Object.class) {
            throw new SecurityException(
                    "Methods declared by java.lang.Object are not remote targets: "
                            + method.getName()
            );
        }
        requireRemoteTargetClass(method.getDeclaringClass());
    }

    private static Method findMethod(
            Class<?> type, String name, Class<?>[] parameterTypes
    ) throws NoSuchMethodException {
        Class<?> current = type;

        // Class declarations always take precedence over interface defaults.
        while (current != null) {
            try {
                return current.getDeclaredMethod(name, parameterTypes);
            } catch (NoSuchMethodException ignored) {
                current = current.getSuperclass();
            }
        }

        Method interfaceMethod = findInterfaceMethod(
                type, name, parameterTypes
        );
        if (interfaceMethod != null) {
            return interfaceMethod;
        }

        throw new NoSuchMethodException(type.getName() + "." + name);
    }

    private static Method findInterfaceMethod(
            Class<?> type, String name, Class<?>[] parameterTypes
    ) {
        Method best = null;

        for (Class<?> current = type;
             current != null;
             current = current.getSuperclass()) {
            for (Class<?> iface : current.getInterfaces()) {
                Method candidate = findInterfaceMethodRecursive(
                        iface, name, parameterTypes
                );
                best = moreSpecificInterfaceMethod(best, candidate);
            }
        }

        return best;
    }

    private static Method findInterfaceMethodRecursive(
            Class<?> iface, String name, Class<?>[] parameterTypes
    ) {
        Method best = null;

        try {
            Method declared = iface.getDeclaredMethod(name, parameterTypes);
            int modifiers = declared.getModifiers();

            // Static and private interface methods are not inherited.
            if (java.lang.reflect.Modifier.isPublic(modifiers)
                    && !java.lang.reflect.Modifier.isStatic(modifiers)) {
                best = declared;
            }
        } catch (NoSuchMethodException ignored) {
        }

        for (Class<?> parent : iface.getInterfaces()) {
            Method candidate = findInterfaceMethodRecursive(
                    parent, name, parameterTypes
            );
            best = moreSpecificInterfaceMethod(best, candidate);
        }

        return best;
    }

    private static Method moreSpecificInterfaceMethod(
            Method current, Method candidate
    ) {
        if (candidate == null) return current;
        if (current == null) return candidate;

        Class<?> currentType = current.getDeclaringClass();
        Class<?> candidateType = candidate.getDeclaringClass();

        if (currentType.isAssignableFrom(candidateType)) {
            return candidate;
        }
        return current;
    }

    private static java.lang.reflect.Field findField(Class<?> type, String name)
            throws NoSuchFieldException {
        Class<?> current = type;
        while (current != null) {
            try {
                return current.getDeclaredField(name);
            } catch (NoSuchFieldException ignored) {
                current = current.getSuperclass();
            }
        }
        throw new NoSuchFieldException(type.getName() + "." + name);
    }

    private static RemoteException asRemoteException(String message, Throwable error) {
        Throwable cause = error;
        if (cause instanceof InvocationTargetException
                && ((InvocationTargetException) cause).getCause() != null) {
            cause = ((InvocationTargetException) cause).getCause();
        }
        RemoteException result = new RemoteException(
                message + ": " + cause.getClass().getSimpleName()
                        + ": " + String.valueOf(cause.getMessage())
        );
        result.initCause(cause);
        return result;
    }

    static final class ObjectRegistry {
        private static final int MAX_REFERENCES = 256;
        private static final int MAX_OBJECTS = 256;

        private final Map<String, ObjectEntry> entries = new HashMap<>();
        private final ReferenceQueue<Object> collectedIdentities =
                new ReferenceQueue<>();
        private final Map<IdentityWeakReference, IdentityRecord> identities =
                new HashMap<>();

        private int activePhysicalObjects;
        private boolean closed;

        private static final class IdentityRecord {
            ObjectEntry entry;

            IdentityRecord(ObjectEntry entry) {
                this.entry = entry;
            }
        }

        private static final class IdentityWeakReference
                extends WeakReference<Object> {
            private final int identityHash;

            IdentityWeakReference(
                    Object instance,
                    ReferenceQueue<Object> queue
            ) {
                super(instance, queue);
                identityHash = System.identityHashCode(instance);
            }

            @Override
            public int hashCode() {
                return identityHash;
            }

            @Override
            public boolean equals(Object other) {
                if (this == other) return true;
                if (!(other instanceof IdentityWeakReference)) return false;

                Object mine = get();
                return mine != null
                        && mine == ((IdentityWeakReference) other).get();
            }
        }

        private void drainCollectedIdentities() {
            IdentityWeakReference reference;
            while ((reference =
                    (IdentityWeakReference) collectedIdentities.poll()) != null) {
                identities.remove(reference);
            }
        }

        synchronized ObjectEntry register(String id, ObjectEntry candidate) {
            if (closed) return null;

            drainCollectedIdentities();

            Object instance = candidate.instance();
            IdentityWeakReference lookup =
                    new IdentityWeakReference(instance, null);
            IdentityRecord record = identities.get(lookup);
            boolean newIdentity = record == null;

            if (entries.size() >= MAX_REFERENCES) {
                throw new ResourceLimitException(
                        "RootCore remote reference limit reached ("
                                + MAX_REFERENCES + ")"
                );
            }

            if (newIdentity && activePhysicalObjects >= MAX_OBJECTS) {
                throw new ResourceLimitException(
                        "RootCore physical object limit reached ("
                                + MAX_OBJECTS + ")"
                );
            }

            ObjectEntry entry;
            if (newIdentity) {
                entry = candidate;
                IdentityWeakReference key =
                        new IdentityWeakReference(instance, collectedIdentities);
                record = new IdentityRecord(entry);
                identities.put(key, record);
                activePhysicalObjects++;

                IdentityRecord registeredRecord = record;
                entry.setCloseFinishedCallback(
                        () -> onEntryCloseFinished(key, registeredRecord, entry)
                );
            } else {
                entry = record.entry;
                if (entry == null || !entry.addReference()) {
                    throw new IllegalStateException(
                            "Object has already entered its closing lifecycle"
                    );
                }
            }

            if (newIdentity && !entry.addReference()) {
                throw new IllegalStateException(
                        "New object could not acquire its first reference"
                );
            }

            entries.put(id, entry);
            return entry;
        }

        private synchronized void onEntryCloseFinished(
                IdentityWeakReference key,
                IdentityRecord record,
                ObjectEntry entry
        ) {
            if (record.entry != entry) return;

            record.entry = null;
            if (activePhysicalObjects > 0) {
                activePhysicalObjects--;
            }
            drainCollectedIdentities();
        }

        synchronized boolean containsInstance(Object instance) {
            drainCollectedIdentities();
            return identities.containsKey(
                    new IdentityWeakReference(instance, null)
            );
        }

        synchronized ObjectEntry get(String id) {
            return closed || id == null ? null : entries.get(id);
        }

        synchronized ObjectEntry remove(String id) {
            if (closed || id == null) return null;

            ObjectEntry entry = entries.remove(id);
            if (entry != null) {
                entry.releaseReference();
            }
            return entry;
        }

        synchronized ObjectEntry release(String id, String typeName) {
            if (closed || id == null) return null;

            ObjectEntry entry = entries.get(id);
            if (entry == null) return null;

            if (!rootTypeName(entry.type()).equals(typeName)) {
                throw new SecurityException(
                        "Object reference type does not match registry"
                );
            }

            entries.remove(id);
            entry.releaseReference();
            return entry;
        }

        synchronized int size() {
            return entries.size();
        }

        synchronized List<ObjectEntry> detachAll() {
            closed = true;

            List<ObjectEntry> result = new ArrayList<>();
            for (IdentityRecord record : identities.values()) {
                if (record.entry != null) {
                    result.add(record.entry);
                    record.entry.markClosing();
                }
            }

            entries.clear();
            return result;
        }
    }

    static final class ObjectEntry {
        private final Object instance;

        private boolean closing;
        private boolean closeStarted;
        private boolean closeFinished;
        private boolean closeFinishing;
        private int activeInvocations;
        private int references;
        private Throwable closeError;
        private Runnable closeFinishedCallback;

        ObjectEntry(Object instance) {
            if (instance == null) {
                throw new IllegalArgumentException("Object instance is null");
            }
            this.instance = instance;
        }

        Object instance() {
            return instance;
        }

        Class<?> type() {
            return instance.getClass();
        }

        synchronized boolean addReference() {
            if (closing || closeStarted || closeFinished) return false;
            references++;
            return true;
        }

        synchronized void releaseReference() {
            if (references <= 0) {
                throw new IllegalStateException(
                        "Object reference count underflow"
                );
            }

            references--;
            if (references == 0) {
                closing = true;
                notifyAll();
            }
        }

        synchronized int referenceCount() {
            return references;
        }

        synchronized void setCloseFinishedCallback(Runnable callback) {
            if (closeStarted || closeFinished) {
                throw new IllegalStateException(
                        "Close callback must be set before closing"
                );
            }
            closeFinishedCallback = callback;
        }

        synchronized boolean isClosing() {
            return closing;
        }

        Object acquireLease() {
            beginInvocation();
            return instance;
        }

        void releaseLease() {
            endInvocation();
        }

        private synchronized void beginInvocation() {
            if (closing) {
                throw new IllegalStateException(
                        "Object is closing or has been released"
                );
            }
            activeInvocations++;
        }

        private synchronized void endInvocation() {
            if (activeInvocations > 0) {
                activeInvocations--;
            }
            notifyAll();
        }

        synchronized void markClosing() {
            closing = true;
            references = 0;
            notifyAll();
        }

        void requestClose() {
            Thread worker;

            synchronized (this) {
                closing = true;
                notifyAll();

                if (closeStarted || closeFinished) return;
                closeStarted = true;

                worker = new Thread(
                        this::performClose,
                        "RootCoreObjectClose"
                );
                worker.setDaemon(true);
            }

            try {
                worker.start();
            } catch (Throwable error) {
                finishClose(error);
            }
        }

        private void performClose() {
            boolean interrupted = false;
            Throwable failure = null;

            try {
                synchronized (this) {
                    while (activeInvocations > 0) {
                        try {
                            wait();
                        } catch (InterruptedException ignored) {
                            interrupted = true;
                        }
                    }
                }

                if (instance instanceof AutoCloseable) {
                    ((AutoCloseable) instance).close();
                }
            } catch (Exception error) {
                failure = error;
            } catch (Error error) {
                failure = error;
                throw error;
            } finally {
                finishClose(failure);
                if (interrupted) Thread.currentThread().interrupt();
            }
        }

        private void finishClose(Throwable error) {
            Runnable callback;
            synchronized (this) {
                if (closeFinished || closeFinishing) return;
                closeFinishing = true;
                if (error != null) closeError = error;
                callback = closeFinishedCallback;
                closeFinishedCallback = null;
            }

            try {
                if (callback != null) callback.run();
            } finally {
                synchronized (this) {
                    closeFinished = true;
                    closeFinishing = false;
                    notifyAll();
                }
            }
        }

        Throwable closeAndWait(long timeoutMs) {
            requestClose();
            long deadline = System.nanoTime() + timeoutMs * 1_000_000L;

            synchronized (this) {
                while (!closeFinished) {
                    long remaining = deadline - System.nanoTime();
                    if (remaining <= 0L) {
                        return new TimeoutException(
                                "Timed out waiting for AutoCloseable.close()"
                        );
                    }

                    try {
                        long waitMs = Math.max(
                                1L,
                                Math.min(remaining / 1_000_000L, 1_000L)
                        );
                        wait(waitMs);
                    } catch (InterruptedException error) {
                        Thread.currentThread().interrupt();
                        return error;
                    }
                }

                return closeError;
            }
        }
    }

    @Override
    public void close() {
        enforceClient();
        handler.post(this::shutdown);
    }

    private void enforceClient() {
        if (Binder.getCallingUid() != clientUid) {
            throw new SecurityException(
                    "Unexpected Binder caller UID: " + Binder.getCallingUid()
            );
        }
    }

    private void enforceConnectedClient() {
        enforceClient();
        if (!connected || closed) {
            throw new SecurityException("Root Core session is not connected");
        }
    }

    private void touch() {
        handler.removeCallbacks(idleShutdown);
        if (!closed) {
            handler.postDelayed(idleShutdown, IDLE_TIMEOUT_MS);
        }
    }

    private void onClientDied() {
        handler.post(() -> {
            android.util.Log.w(TAG, "Client Binder died");
            shutdown();
        });
    }

    private synchronized void shutdown() {
        if (!operationGate.closeAdmission()) return;
        beginShutdown();
    }

    private synchronized void shutdownIfIdle() {
        if (!operationGate.closeAdmissionIfIdle()) {
            if (!closed) {
                handler.postDelayed(idleShutdown, 1_000L);
            }
            return;
        }
        beginShutdown();
    }

    private void beginShutdown() {
        if (closed) return;
        closed = true;

        handler.removeCallbacks(idleShutdown);

        if (clientToken != null && deathRecipient != null) {
            try {
                clientToken.unlinkToDeath(deathRecipient, 0);
            } catch (Throwable ignored) {
            }
        }

        clientToken = null;
        deathRecipient = null;
        connected = false;

        android.util.Log.i(TAG, "Root Core session closing");

        // Existing operations are allowed to finish before object registry
        // entries are detached or marked as closing.
        Thread shutdownWorker = new Thread(() -> {
            long operationDeadline = System.nanoTime()
                    + RELEASE_CLOSE_TIMEOUT_MS * 1_000_000L;

            while (operationGate.activeCount() > 0) {
                long remainingNanos =
                        operationDeadline - System.nanoTime();
                if (remainingNanos <= 0L) {
                    android.util.Log.w(
                            TAG,
                            "Shutdown deadline reached with active operations="
                                    + operationGate.activeCount()
                    );
                    break;
                }

                try {
                    long sleepMs = Math.max(
                            1L,
                            Math.min(25L, remainingNanos / 1_000_000L)
                    );
                    Thread.sleep(sleepMs);
                } catch (InterruptedException error) {
                    Thread.currentThread().interrupt();
                    android.util.Log.w(
                            TAG,
                            "Interrupted while waiting for active operations"
                    );
                    break;
                }
            }

            List<ObjectEntry> remainingObjects = objects.detachAll();

            // Start all object close operations before waiting for any of them.
            for (ObjectEntry entry : remainingObjects) {
                entry.requestClose();
            }

            android.util.Log.i(TAG,
                    "Root Core objects detached=" + remainingObjects.size());

            long closeDeadline = System.nanoTime()
                    + RELEASE_CLOSE_TIMEOUT_MS * 1_000_000L;

            for (ObjectEntry entry : remainingObjects) {
                long remainingNanos = closeDeadline - System.nanoTime();
                if (remainingNanos <= 0L) {
                    android.util.Log.w(
                            TAG,
                            "Shutdown deadline reached while closing objects"
                    );
                    break;
                }

                long remainingMs = Math.max(1L, remainingNanos / 1_000_000L);
                Throwable closeError = entry.closeAndWait(remainingMs);
                if (closeError != null) {
                    android.util.Log.w(
                            TAG,
                            "Object close did not finish cleanly: "
                                    + closeError.getClass().getSimpleName()
                                    + ": " + closeError.getMessage()
                    );
                }
            }

            android.util.Log.i(
                    TAG,
                    "Root Core shutdown complete; exiting root process"
            );
            System.exit(0);
        }, "RootCoreShutdown");

        shutdownWorker.setDaemon(false);
        shutdownWorker.start();
    }
}
