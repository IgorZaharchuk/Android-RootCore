# Android-RootCore

**Android-RootCore** is a typed root execution bridge for Android applications.

It provides a Binder-based communication channel between an Android client
application and a separate process running with root privileges.

RootCore is a passive executor. The client decides when to perform an
operation and supplies the policy that authorizes the requested capabilities.

## Project status

- Version: `0.9.2`
- Protocol: version 2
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
- Create objects from client application classes in the root process.
- Invoke permitted instance and static methods.
- Read and write permitted instance and static fields.
- Query authorized content providers.
- Launch activities allowed by an exact policy rule.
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
| `QUERY_PROVIDER` | Query an authorized provider from the root process |
| `LAUNCH_ACTIVITY` | Launch an activity matching an exact policy rule |
| `CREATE_OBJECT` | Execute a client class constructor as UID 0 |
| `INVOKE_METHOD` | Execute a client instance method as UID 0 |
| `INVOKE_STATIC_METHOD` | Execute a client static method as UID 0 |
| `GET_*` / `SET_*` | Read or modify permitted fields; class initialization may run |
| `RELEASE_OBJECT` | Release a remote reference; `AutoCloseable.close()` may run |

Classes supplied by the client are loaded through the client application's
ClassLoader. Their code must be trusted by the application developer.

A policy restricting RootCore operations is not a security boundary around
that code. Do not grant object creation, reflection or field access unless
the application intentionally needs client code to execute with UID 0.

### Deny-all by default

The default policy grants no operations:

    RootCorePolicy policy = RootCorePolicy.denyAll();

Build a policy with only the required capabilities:

    RootCorePolicy policy = RootCorePolicy.builder()
        .allowQueryProvider()
        .allowProviderAuthority(
            "com.samsung.android.app.routines.externalprovider")
        .allowUriExtension()
        .build();

Instance methods, static methods, instance fields and static fields have
separate permissions. Grant only the operations the application needs.

### Activity rules

Activity launch authorization is rule-based. A rule can constrain the
component, action, flags and allowed extras.

Do not grant activity launch access without defining the exact activities
and arguments the application requires.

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
        .allowCreateObject()
        .allowInvokeMethod()
        .allowReleaseObject()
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

The class and its required members must be available to the client
application's ClassLoader. Constructors and invoked methods execute as UID 0.

`RootObject<T>` supports:

- `invoke(...)` and `invokeObject(...)`
- `getField(...)` and `getObjectField(...)`
- `setField(...)`
- `close()`

A remote object handle belongs to its creating session. Handles from another
session cannot be used as arguments in the current session.

Multiple handles to the same root-side object share its lifecycle. The object
is closed after its final reference is released. Active invocations are
allowed to finish before `AutoCloseable.close()` is called.

## Static members

Use `RootClass<T>` for static member access:

    RootCorePolicy policy = RootCorePolicy.builder()
        .allowInvokeStaticMethod()
        .allowGetStaticField()
        .allowSetStaticField()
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

Static operations require their own policy grants. An instance-method grant
does not authorize static method invocation, and instance field permissions
do not authorize static field access.

## Typed arguments and values

`RootCoreArguments` describes parameter types and values explicitly:

    RootCoreArguments arguments = RootCoreArguments.builder()
        .add(String.class, "text")
        .add(int.class, 42)
        .build();

Supported values include null, primitive wrappers, strings, byte arrays,
arrays, lists, sets, maps with string keys and `RootObject` references.

Numeric arguments are not implicitly converted between primitive types.
Pass values matching the declared parameter types.

Recursive value graphs are bounded. Cyclic containers, excessive nesting,
oversized collections, strings and byte arrays are rejected.

For lower-level protocol access, use `RootCoreRequest`, `RootCoreResponse`
and `RootCoreValue` with `RootCoreSession.execute()`.

## Typed operations

Protocol v2 defines 11 operations:

| Operation | Purpose |
|---|---|
| `PING` | Check the root process and Binder connection |
| `QUERY_PROVIDER` | Query an authorized content provider |
| `LAUNCH_ACTIVITY` | Launch an activity allowed by policy |
| `CREATE_OBJECT` | Create a client class instance in the root process |
| `INVOKE_METHOD` | Invoke an instance method |
| `INVOKE_STATIC_METHOD` | Invoke a static method |
| `RELEASE_OBJECT` | Release a remote object reference |
| `GET_FIELD` | Read an instance field |
| `SET_FIELD` | Write an instance field |
| `GET_STATIC_FIELD` | Read a static field |
| `SET_STATIC_FIELD` | Write a static field |

Requests and responses use typed values. RootCore does not expose a general
purpose shell or arbitrary command execution interface.

## Session lifecycle and errors

`RootCoreSession` provides:

- `execute(RootCoreRequest)`
- `ping()`
- `createObject(Class<T>)`
- `createObject(Class<T>, RootCoreArguments)`
- `getClass(Class<T>)`
- `close()`
- `awaitTermination(long)`
- `isRootProcessAlive()`
- `isConnected()`
- `getSessionId()`

Typed operation failures are returned in `RootCoreResponse`.
`RootCoreException` exposes the error code, remote type, operation and
structured details when a typed API operation fails.

Binder death closes the client session. A new session can be opened
independently after the previous session has terminated.

RootCore manages the root process for the lifetime of its session. It does
not require a permanent daemon or background watcher.

## Security safeguards

RootCore includes:

- Deny-all policy by default.
- Per-operation authorization.
- Provider authority restrictions.
- Exact Activity rules for component, action, flags and extras.
- Typed request and response values.
- Constrained reflection and class-loader origin checks.
- Binder client authentication using a reverse callback.
- Root sender UID verification for broadcasts on Android 14 (API 34) and
  newer.
- Bounded policy, configuration and value payloads.
- Bounded operation concurrency and Binder call timeouts.
- Binder death handling and bounded session cleanup.
- Private short-lived bootstrap configuration transfer.
- Provider projection validation.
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

Applications should implement required functionality as explicit typed
operations and grant narrowly scoped policies.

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
