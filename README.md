# Android-RootCore

**Android-RootCore** is a typed root execution bridge for Android applications.

It provides a Binder-based communication channel between an Android client
application and a separate process running with root privileges.

RootCore is a passive executor. The client decides when to perform an
operation and supplies the policy that authorizes the requested capabilities.

## Project status

- Version: `0.13.0`
- Protocol: version 5
- Minimum Android version: Android 10 (API 29)
- Compile SDK: 35
- Public API language: Java
- IPC: Android Binder
- Native code: not required

This is a pre-1.0 release. API and protocol details may evolve.

## Architecture

A client opens a `RootCoreSession` and communicates with a separate root
process.

The client can:

- Execute typed protocol requests.
- Create objects from any class resolvable through the application ClassLoader, except RootCore internals.
- Invoke permitted instance and static methods.
- Read and write permitted instance and static fields.
- Release remote object references and close the session.

A returned `RootObject<T>` or `RootClass<T>` is a remote handle. It is not
a local instance of the corresponding class.

The client and root process have separate Java object instances. Methods,
constructors, class initializers and object cleanup execute in the root
process when invoked through the corresponding API.

## Security model

**RootCore is not a sandbox for client-supplied code.**

The policy controls which RootCore operations are accepted. It does not
make arbitrary Java code safe to execute with root privileges.

In particular:

| Capability | Consequence |
|---|---|
| `CREATE` | Execute a selected class constructor as UID 0 |
| `INVOKE` | Execute client instance and static methods as UID 0 |
| `READ` | Read instance and static fields; class initialization may run |
| `WRITE` | Modify instance and static fields |
| Handle release | Always permitted for references owned by the current session; `AutoCloseable.close()` may run |

Classes are resolved through the application ClassLoader and its parent
loaders, so application, dependency, Java and Android framework classes can
be selected by name. RootCore API and implementation classes remain excluded.
Their code and every invoked platform method must be trusted by the application
developer. `INVOKE` can reach powerful APIs such as `Runtime.exec()`; RootCore
does not wrap that access in a separate shell capability.

A policy restricting RootCore operations is not a security boundary around
that code. Do not grant object creation, reflection or field access unless
the application intentionally needs client code to execute with UID 0.

### Deny-all by default

The default policy grants no operations:

    RootCorePolicy policy = RootCorePolicy.denyAll();

Build a policy with only the required capabilities:

    RootCorePolicy policy = RootCorePolicy.builder()
        .allowCreate()
        .allowInvoke()
        .build();

The policy has four compact capabilities: `CREATE`, `INVOKE`, `READ`
and `WRITE`. Instance and static members share the corresponding capability.
Releasing a session-owned object handle is always permitted so resources can
be cleaned up even when no other capability is granted.

## Opening a session

`RootCore.open()` must not run on the Android main thread.
The timeout must be at least 1000 milliseconds.

    RootCorePolicy policy = RootCorePolicy.denyAll();

    RootCoreSession session =
        RootCore.open(context, policy, 5000L);

    try {
        int rootUid = session.ping();
    } finally {
        session.close();
    }

The first root request may trigger a confirmation dialog from the installed
root manager.

A session should be closed when it is no longer needed.

## Remote objects

Create a remote instance with typed constructor arguments:

    RootCorePolicy policy = RootCorePolicy.builder()
        .allowCreate()
        .allowInvoke()
        .build();

    RootCoreSession session =
        RootCore.open(context, policy, 5000L);

    RootCoreArguments arguments = RootCoreArguments.builder()
        .add(String.class, "example")
        .build();

    RootObject<MyWorker> worker =
        session.createObject(MyWorker.class, arguments);

    try {
        String result = worker.invoke(
            "process",
            String.class,
            RootCoreArguments.empty()
        );
    } finally {
        worker.close();
        session.close();
    }

The class must be resolvable through the client application's ClassLoader,
including its parent loaders. Application classes, dependencies, Java classes
and Android framework classes can be selected. RootCore API and implementation
classes are reserved and cannot be selected as remote targets. Methods and
fields are resolved across class hierarchies and interfaces. Private members
are attempted through reflection; Android hidden-API enforcement, runtime
access checks and final-field restrictions may still prevent access. Constructors
and invoked methods execute as UID 0.

`RootObject<T>` supports:

- `invoke(...)` and `invokeObject(...)`
- `getField(...)` and `getObjectField(...)`
- `setField(...)`
- `close()`
- `getArrayLength()`, `getArrayElement(...)`, `getArrayObject(...)`, `setArrayElement(...)`, `getArrayElements(...)` and `setArrayElements(...)` for remote arrays

Arrays (except `byte[]`), lists, sets, maps and other object results are
returned as live `RootObject<T>` handles. Operations on these handles affect
the original object in the root process. Collection contract methods such as
`List.get/add`, `Set.contains/add` and `Map.get/put/remove` are available
through `invoke(...)`. Methods returning another object use
`invokeObject(...)`; fields returning objects use `getObjectField(...)`.
Array object elements can be retrieved with `getArrayObject(...)`. These
collection contract methods require the `INVOKE` capability. Array element
reads and writes use `READ` and `WRITE`.

A remote object handle belongs to its creating session. Handles from another
session cannot be used as arguments in the current session.

Multiple handles to the same root-side object share its registry lifetime.
When the final handle is released, the object is removed from the registry.
If it implements `AutoCloseable`, `close()` is called after active invocations
finish. The same physical instance cannot be exported again while it remains
reachable in the root process; this prevents an object from being revived after
its remote lifetime has ended.

## Static members

Use `RootClass<T>` for static member access:

    RootCorePolicy policy = RootCorePolicy.builder()
        .allowInvoke()
        .allowRead()
        .allowWrite()
        .build();

    RootCoreSession session =
        RootCore.open(context, policy, 5000L);

    RootClass<MyWorker> workerClass =
        session.getClass(MyWorker.class);

    try {
        int value = workerClass.invokeStatic(
            "calculate",
            Integer.class,
            RootCoreArguments.builder()
                .add(int.class, 2)
                .add(int.class, 3)
                .build()
        );
    } finally {
        session.close();
    }

Static and instance operations use the same capability grants. The policy
does not need separate flags for static methods or static fields.

## Typed arguments and values

`RootCoreArguments` describes parameter types and values explicitly:

    RootCoreArguments arguments = RootCoreArguments.builder()
        .add(String.class, "text")
        .add(int.class, 42)
        .build();

Supported argument values include null, primitive wrappers, strings, byte
arrays, arrays, lists, sets, maps with string keys and `RootObject`
references. Ordinary client-side arrays and collections are copied into the
root process when passed as arguments. Lists, sets and maps are reconstructed
as `ArrayList`, `LinkedHashSet` and `LinkedHashMap`; use their collection
interfaces as parameter types. Pass a `RootObject` to share an existing
root-side object by reference.

Object results (including arrays except `byte[]`, lists, sets and maps) are
returned as live remote handles rather than snapshots. Use
`invokeObject(...)` or `getObjectField(...)` when the result is an object.
Use `RootObject.getArrayLength()`, `getArrayElement(...)`, `setArrayElement(...)`,
`getArrayElements(...)` and `setArrayElements(...)` to work with remote arrays.
Batch operations transfer up to 1024 elements in one Binder request. Batch
reads return Java scalar values or remote object handles when `Object.class` is
requested. Batch writes validate all values before mutating the destination
range; concurrent access is not isolated. `byte[]` remains a
bounded binary value and is copied across the Binder boundary.

Numeric arguments are not implicitly converted between primitive types.
Pass values matching the declared parameter types. Recursive argument value
graphs are bounded; cyclic client-side argument containers, excessive
nesting, oversized collections, strings and byte arrays are rejected.

The protocol is an internal implementation detail. Applications should use the typed session, object and class APIs.

## Typed operations

Protocol v5 defines 11 operations:

| Operation | Purpose |
|---|---|
| `PING` | Check the root process and Binder connection |
| `CREATE_OBJECT` | Create a client class instance in the root process |
| `INVOKE_METHOD` | Invoke an instance method |
| `INVOKE_STATIC_METHOD` | Invoke a static method |
| `RELEASE_OBJECT` | Release a remote object reference |
| `GET_FIELD` | Read an instance field |
| `SET_FIELD` | Write an instance field |
| `GET_ARRAY_ELEMENTS` | Read a bounded array range |
| `SET_ARRAY_ELEMENTS` | Write a bounded array range |
| `GET_STATIC_FIELD` | Read a static field |
| `SET_STATIC_FIELD` | Write a static field |

Requests and responses use typed values. RootCore does not expose a general
purpose shell or arbitrary command execution interface.

## Session lifecycle and errors

`RootCoreSession` provides:

- `ping()`
- `createObject(Class<T>)`
- `createObject(Class<T>, RootCoreArguments)`
- `getClass(Class<T>)` and `getClass(String)`
- `createObject(String)` and `createObject(String, RootCoreArguments)`
- `close()`
- `awaitTermination(long)`
- `isRootProcessAlive()`
- `isConnected()`
- `getSessionId()`

Typed operation failures from the public object and class APIs are thrown as
`RootCoreException`, which exposes the error code, remote type, operation and
structured details. Raw protocol requests and responses are internal.

Local API failures are reported consistently:

| Situation | Exception |
|---|---|
| Invalid local argument | `IllegalArgumentException` |
| Use after closing an object or session | `IllegalStateException` |
| Negative array index or range | `IndexOutOfBoundsException` |
| Requested result type does not match the returned value | `ClassCastException` |
| Remote operation rejected by policy or root-side validation | `RootCoreException` |
| Binder transport failure or root process death | `RemoteException` |

A range that is locally well-formed but exceeds the actual remote array
bounds is rejected by the root process as `RootCoreException` with code
`INVALID_ARGUMENT`.

Binder death closes the client session. A new session can be opened
independently after the previous session has terminated.

RootCore manages the root process for the lifetime of its session. It does
not require a permanent daemon or background watcher.

## Security safeguards

RootCore includes:

- Deny-all policy by default.
- Capability-based authorization for create, invoke, read and write.
- Typed request and response values.
- Reflection restricted only from targeting RootCore's own API and implementation classes.
- Binder client authentication using a reverse callback.
- Root sender UID verification for broadcasts on Android 14 (API 34) and
  newer.
- Bounded policy, configuration and value payloads.
- Bounded operation concurrency and Binder call timeouts.
- Binder death handling and bounded session cleanup.
- Private short-lived bootstrap configuration transfer.
- Object handle ownership and lifecycle tracking.

These safeguards protect RootCore's own request interface. They do not
sandbox trusted client code executing with UID 0.

## Deliberate limitations

RootCore does not provide built-in arbitrary:

- Shell commands or scripts.
- `exec` operations.
- Java bytecode execution supplied as arbitrary payloads.
- System settings or system property modification.
- Service management.
- Broadcast sending.
- Shizuku, ADB or other fallback execution.

Applications should grant only the broad capabilities they actually need.
Because `INVOKE` permits methods on any resolvable class, it can indirectly
reach process execution and other privileged platform APIs. RootCore does not
provide a dedicated shell protocol, but the capability model is not a sandbox
or a fine-grained method allowlist.

## Root environment

RootCore requires a root environment capable of starting a process with
root privileges.

Compatibility with individual root managers, Android releases and devices
must be verified on actual hardware. API 29+ is the minimum platform
requirement; it does not mean every device or root manager has been tested.

## Build and verification

The project is built through the repository's GitHub Actions workflow.
The workflow builds the Release artifacts, runs unit tests, verifies the
minified bootstrap entry point and produces the RootCore AAR and Smoke Test
APK.

Device smoke tests are required to verify Binder lifecycle, root execution,
policy enforcement and Android framework interactions on actual hardware.

## License

Android-RootCore is distributed under the Apache License, Version 2.0.
See [LICENSE](LICENSE).


## Client callbacks (Protocol v5)

Register a callback in the application process and pass its reference to a
root-side constructor or method whose parameter type is `RootCallback`.

```java
RootCallbackRef callback = session.registerCallback(value ->
        RootCoreValue.of("completed"));

RootCoreArguments arguments = RootCoreArguments.builder()
        .add(RootCallback.class, callback)
        .build();

RootObject<?> object = session.createObject(MyRootSideType.class, arguments);
```

Callbacks execute synchronously in the application process on a bounded
executor separate from outgoing RootCore Binder calls, so a callback may call
the same session again. Each callback has a 20-second execution deadline. A callback timeout closes the session to prevent permanently blocked callback workers from exhausting the bounded executor.
Each argument conversion creates a lightweight root-side proxy owned by the receiving object; RootCore does not retain a session-wide proxy cache. Releasing a callback reference therefore does not consume a server-side slot for the remainder of the session.

Closing `RootCallbackRef` prevents new invocations; an invocation already
dispatched may finish. Closing the session unregisters all callbacks.

Callback input and output use `RootCoreValue` and are transferred by value.
They may contain scalars, byte arrays, arrays, lists, sets, and maps, but may
not contain remote object references or callback references.
