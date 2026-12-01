package com.rootcore;

import com.rootcore.internal.RootCoreResponse;

import java.util.Map;
import java.util.concurrent.atomic.AtomicBoolean;

/**
 * Client-side handle for an object instance living in the RootCore process.
 *
 * This is a remote handle, not a local instance of T.
 */
public final class RootObject<T> implements AutoCloseable {
    private final RootCoreSession session;
    private final String sessionId;
    private final String objectId;
    private final String typeName;
    private final AtomicBoolean closed = new AtomicBoolean(false);

    RootObject(RootCoreSession session, RootCoreValue reference) {
        if (session == null || reference == null
                || reference.getKind() != RootCoreValue.Kind.OBJECT_REF) {
            throw new IllegalArgumentException("Invalid remote object reference");
        }

        Map<String, RootCoreValue> fields = reference.asFields();
        this.session = session;
        this.sessionId = session.getSessionId();
        this.objectId = requiredString(fields, "objectId");
        this.typeName = requiredString(fields, "typeName");

        String referenceSession = requiredString(fields, "sessionId");
        if (!sessionId.equals(referenceSession)) {
            throw new IllegalArgumentException(
                    "Object reference belongs to another session"
            );
        }
    }

    private static String requiredString(
            Map<String, RootCoreValue> fields, String name
    ) {
        RootCoreValue value = fields.get(name);
        if (value == null || value.getKind() != RootCoreValue.Kind.STRING
                || value.asString().isEmpty()) {
            throw new IllegalArgumentException(
                    "Malformed object reference: " + name
            );
        }
        return value.asString();
    }

    String sessionId() {
        return sessionId;
    }

    RootCoreValue referenceValue() {
        ensureOpen();
        return RootCoreValue.objectRef(objectId, sessionId, typeName);
    }

    private void ensureOpen() {
        if (isClosed()) {
            throw new IllegalStateException("RootObject or its session is closed");
        }
    }

    public String getTypeName() {
        return typeName;
    }

    public boolean isClosed() {
        return closed.get() || !session.isOpen();
    }

    /** Invokes a method and decodes its result into Java values/remote handles. */
    @SuppressWarnings("unchecked")
    public <R> R invoke(
            String methodName,
            Class<R> returnType,
            RootCoreArguments arguments
    ) throws android.os.RemoteException {
        ensureOpen();
        if (methodName == null || methodName.trim().isEmpty()) {
            throw new IllegalArgumentException("Method name is empty");
        }
        if (returnType == null) {
            throw new IllegalArgumentException("Return type is null");
        }

        RootCoreValue result = session.invokeObject(
                referenceValue(), methodName,
                arguments == null ? RootCoreArguments.empty() : arguments
        );
        Object decoded = session.decodeApiValue(result, returnType);
        if (decoded == null) return null;
        if (returnType == Object.class) return (R) decoded;
        if (!RootCoreTypes.box(returnType).isInstance(decoded)) {
            throw new RootCoreException(new RootCoreResponse.Error(
                    "TYPE_MISMATCH",
                    IllegalStateException.class.getName(),
                    "Remote result is " + decoded.getClass().getName()
                            + ", not " + returnType.getName(),
                    "INVOKE_METHOD",
                    null
            ));
        }
        return (R) decoded;
    }

    /** Invokes a method whose result must be another root-side object. */
    public <R> RootObject<R> invokeObject(
            String methodName,
            RootCoreArguments arguments
    ) throws android.os.RemoteException {
        ensureOpen();
        if (methodName == null || methodName.trim().isEmpty()) {
            throw new IllegalArgumentException("Method name is empty");
        }
        RootCoreValue result = session.invokeObject(
                referenceValue(), methodName,
                arguments == null ? RootCoreArguments.empty() : arguments
        );
        if (result.getKind() == RootCoreValue.Kind.NULL) {
            return null;
        }
        if (result.getKind() != RootCoreValue.Kind.OBJECT_REF) {
            throw new IllegalStateException(
                    "Method did not return a remote object: " + methodName
            );
        }
        return new RootObject<>(session, result);
    }

    @SuppressWarnings("unchecked")
    public <R> R getField(
            String fieldName, Class<R> fieldType
    ) throws android.os.RemoteException {
        ensureOpen();
        if (fieldName == null || fieldName.trim().isEmpty()) {
            throw new IllegalArgumentException("Field name is empty");
        }
        if (fieldType == null) {
            throw new IllegalArgumentException("Field type is null");
        }

        Object decoded = session.decodeApiValue(
                session.getObjectField(referenceValue(), fieldName),
                fieldType
        );
        if (decoded == null) return null;
        if (fieldType == Object.class) return (R) decoded;
        if (!RootCoreTypes.box(fieldType).isInstance(decoded)) {
            throw new IllegalStateException(
                    "Field value is not of requested type " + fieldType.getName()
            );
        }
        return (R) decoded;
    }

    public <R> RootObject<R> getObjectField(
            String fieldName
    ) throws android.os.RemoteException {
        ensureOpen();
        if (fieldName == null || fieldName.trim().isEmpty()) {
            throw new IllegalArgumentException("Field name is empty");
        }
        RootCoreValue result =
                session.getObjectField(referenceValue(), fieldName);
        if (result.getKind() == RootCoreValue.Kind.NULL) {
            return null;
        }
        if (result.getKind() != RootCoreValue.Kind.OBJECT_REF) {
            throw new IllegalStateException(
                    "Field is not a remote object: " + fieldName
            );
        }
        return new RootObject<>(session, result);
    }

    /** Returns the length of a remote Java array. */
    public int getArrayLength() throws android.os.RemoteException {
        ensureArray();
        RootCoreValue result = session.getArrayLength(referenceValue());
        if (result.getKind() != RootCoreValue.Kind.INT) {
            throw new IllegalStateException("Invalid remote array length");
        }
        return result.asInt();
    }

    /** Reads one array element, decoding object elements as RootObject handles. */
    @SuppressWarnings("unchecked")
    public <R> R getArrayElement(
            int index, Class<R> elementType
    ) throws android.os.RemoteException {
        ensureArray();
        if (elementType == null) {
            throw new IllegalArgumentException("Element type is null");
        }
        Object decoded = session.decodeApiValue(
                session.getArrayElement(referenceValue(), index),
                elementType
        );
        if (decoded == null) return null;
        if (elementType != Object.class
                && !RootCoreTypes.box(elementType).isInstance(decoded)) {
            throw new IllegalStateException(
                    "Array element is not of requested type "
                            + elementType.getName()
            );
        }
        return (R) decoded;
    }

    /** Returns an array element as a remote handle when it is an object. */
    public <R> RootObject<R> getArrayObject(int index)
            throws android.os.RemoteException {
        ensureArray();
        RootCoreValue result = session.getArrayElement(referenceValue(), index);
        if (result.getKind() == RootCoreValue.Kind.NULL) {
            return null;
        }
        if (result.getKind() != RootCoreValue.Kind.OBJECT_REF) {
            throw new IllegalStateException(
                    "Array element is not a remote object"
            );
        }
        return new RootObject<>(session, result);
    }

    /** Replaces one element in the root-side array. */
    public void setArrayElement(int index, Object value)
            throws android.os.RemoteException {
        ensureArray();
        session.setArrayElement(referenceValue(), index, value);
    }

    /**
     * Reads a bounded range in one Binder request. Scalar elements are decoded
     * as Java values; object elements are returned as RootObject handles when
     * elementType is Object.class.
     */
    @SuppressWarnings("unchecked")
    public <R> java.util.List<R> getArrayElements(
            int startIndex, int count, Class<R> elementType
    ) throws android.os.RemoteException {
        ensureArray();
        if (startIndex < 0 || count < 0) throw new IndexOutOfBoundsException("Negative array range");
        if (elementType == null) throw new IllegalArgumentException("Element type is null");
        if (count > 1024) throw new IllegalArgumentException("Array batch exceeds 1024 elements");
        RootCoreValue result = session.getArrayElements(referenceValue(), startIndex, count);
        if (result.getKind() != RootCoreValue.Kind.ARRAY) {
            throw new IllegalStateException("Invalid remote array range result");
        }
        java.util.List<R> values = new java.util.ArrayList<>(count);
        for (RootCoreValue item : result.asSequence()) {
            Object decoded = session.decodeApiValue(item, elementType);
            if (decoded != null && elementType != Object.class
                    && !RootCoreTypes.box(elementType).isInstance(decoded)) {
                throw new ClassCastException("Array element is not of requested type "
                        + elementType.getName());
            }
            values.add((R) decoded);
        }
        return java.util.Collections.unmodifiableList(values);
    }

    /** Writes a bounded range in one Binder request. */
    public void setArrayElements(int startIndex, java.util.List<?> values)
            throws android.os.RemoteException {
        ensureArray();
        if (startIndex < 0) throw new IndexOutOfBoundsException("Negative array index");
        if (values == null) throw new IllegalArgumentException("Array values are null");
        if (values.size() > 1024) throw new IllegalArgumentException("Array batch exceeds 1024 elements");
        session.setArrayElements(referenceValue(), startIndex, values);
    }

    private void ensureArray() {
        ensureOpen();
        if (!typeName.endsWith("[]")) {
            throw new IllegalStateException(
                    "Remote object is not an array: " + typeName
            );
        }
    }

    public void setField(
            String fieldName, Object value
    ) throws android.os.RemoteException {
        ensureOpen();
        if (fieldName == null || fieldName.trim().isEmpty()) {
            throw new IllegalArgumentException("Field name is empty");
        }
        session.setObjectField(referenceValue(), fieldName, value);
    }

    @Override
    public void close() throws android.os.RemoteException {
        synchronized (closed) {
            if (closed.get()) return;

            if (!session.isOpen()) {
                closed.set(true);
                return;
            }

            session.releaseObject(
                    RootCoreValue.objectRef(objectId, sessionId, typeName)
            );
            closed.set(true);
        }
    }

}
