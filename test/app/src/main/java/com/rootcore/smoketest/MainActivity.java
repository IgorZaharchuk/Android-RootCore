package com.rootcore.smoketest;

import android.app.Activity;
import android.content.ClipboardManager;
import android.content.ClipData;
import android.content.Intent;
import android.os.Bundle;
import android.os.Handler;
import android.os.Looper;
import android.view.ViewGroup;
import android.widget.Button;
import android.widget.LinearLayout;
import android.widget.ScrollView;
import android.widget.TextView;
import android.widget.Toast;

import com.rootcore.RootCore;
import com.rootcore.RootCoreArguments;
import com.rootcore.RootCallback;
import com.rootcore.RootCallbackRef;
import com.rootcore.RootCoreException;
import com.rootcore.RootCorePolicy;
import com.rootcore.internal.RootCoreRequest;
import com.rootcore.internal.RootCoreResponse;
import com.rootcore.RootCoreValue;
import com.rootcore.RootCoreSession;
import com.rootcore.RootClass;
import com.rootcore.RootObject;

import java.io.File;
import java.io.FileOutputStream;
import java.io.IOException;
import java.io.PrintWriter;
import java.io.StringWriter;
import java.nio.charset.StandardCharsets;
import java.text.SimpleDateFormat;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.Date;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.Iterator;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import java.util.Set;
import java.util.Locale;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicInteger;

public final class MainActivity extends Activity {
    private final ExecutorService executor = Executors.newSingleThreadExecutor();
    private final ExecutorService logExecutor = Executors.newSingleThreadExecutor();
    private final Handler mainHandler = new Handler(Looper.getMainLooper());

    private TextView logView;
    private Button runButton;
    private volatile RootCoreSession session;
    private volatile boolean running;
    private int passed;
    private int failed;
    private int skipped;

    private interface Test {
        void run() throws Exception;
    }

    private File logFile() {
        return new File(getFilesDir(), "rootcore-smoke-test.log");
    }

    @Override
    protected void onCreate(Bundle state) {
        super.onCreate(state);

        LinearLayout content = new LinearLayout(this);
        content.setOrientation(LinearLayout.VERTICAL);
        content.setPadding(24, 24, 24, 24);

        TextView title = new TextView(this);
        title.setText("RootCore Device Test Suite");
        title.setTextSize(22);
        content.addView(title);

        runButton = new Button(this);
        runButton.setText("Run all tests");
        content.addView(runButton);

        LinearLayout actions = new LinearLayout(this);
        actions.setOrientation(LinearLayout.HORIZONTAL);

        Button copyButton = new Button(this);
        copyButton.setText("Copy log");
        actions.addView(copyButton, new LinearLayout.LayoutParams(
                0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f));

        Button shareButton = new Button(this);
        shareButton.setText("Share log");
        actions.addView(shareButton, new LinearLayout.LayoutParams(
                0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f));
        content.addView(actions);

        logView = new TextView(this);
        logView.setTextSize(13);
        logView.setText(readExistingLog());

        ScrollView scroll = new ScrollView(this);
        scroll.addView(logView);
        content.addView(scroll, new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, 0, 1f));

        setContentView(content);

        runButton.setOnClickListener(v -> runSuite());
        copyButton.setOnClickListener(v -> copyLog());
        shareButton.setOnClickListener(v -> shareLog());

        append("Ready. Root access is requested only when the test suite starts.");
    }

    private String readExistingLog() {
        File file = logFile();
        if (!file.isFile()) return "";
        try {
            return new String(
                    java.nio.file.Files.readAllBytes(file.toPath()),
                    StandardCharsets.UTF_8
            );
        } catch (IOException error) {
            return "Could not read previous log: " + error + "\n";
        }
    }

    private void runSuite() {
        if (running) return;
        running = true;
        runButton.setEnabled(false);
        passed = failed = skipped = 0;
        append("========================================");
        append("ROOTCORE DEVICE TEST SUITE START");
        executor.execute(() -> {
            try {
                runAll();
            } catch (Throwable error) {
                recordFailure("Suite infrastructure", error);
            } finally {
                RootCoreSession current = session;
                session = null;
                if (current != null) {
                    try {
                        current.close();
                        boolean terminated = current.awaitTermination(25_000L);
                        record(terminated, "Root process terminates after close",
                                "Root process did not terminate within timeout");
                    } catch (Throwable error) {
                        recordFailure("Final session cleanup", error);
                    }
                }
                append("========================================");
                append("SUITE RESULT: PASS=" + passed
                        + " FAIL=" + failed + " SKIP=" + skipped);
                mainHandler.post(() -> {
                    running = false;
                    runButton.setEnabled(true);
                });
            }
        });
    }

    private void runAll() throws Exception {
        RootCorePolicy fullPolicy = RootCorePolicy.builder()
                .allowCreate()
                .allowInvoke()
                .allowRead()
                .allowWrite()
                .build();

        RootCoreSession opened = RootCore.open(
                getApplicationContext(), fullPolicy, 30_000L
        );
        session = opened;

        check("Binder connected", opened.isConnected());
        check("Root process alive", opened.isRootProcessAlive());
        check("Root UID is zero", opened.ping() == 0);

        run("Platform classes can be created and invoked", () -> {
            RootObject<?> builder = opened.createObject(
                    "java.lang.StringBuilder",
                    RootCoreArguments.builder()
                            .add("java.lang.String", "rootcore")
                            .build()
            );
            try {
                check("platform constructor executed",
                        "rootcore".equals(builder.invoke(
                                "toString", String.class,
                                RootCoreArguments.empty())));
            } finally {
                builder.close();
            }
        });

        run("Class-name API supports static methods", () -> {
            RootClass<?> integerClass = opened.getClass("java.lang.Integer");
            check("named class static invocation",
                    integerClass.invokeStatic(
                            "parseInt", Integer.class,
                            RootCoreArguments.builder()
                                    .add("java.lang.String", "42")
                                    .build()) == 42);
        });

        run("Object creation rejects non-instantiable types", () -> {
            Map<String, RootCoreValue> args = new LinkedHashMap<>();
            args.put("className", RootCoreValue.of("java.lang.String[]"));
            args.put("parameterTypes", RootCoreValue.array(new ArrayList<>()));
            args.put("arguments", RootCoreValue.array(new ArrayList<>()));

            RootCoreResponse response = executeTyped(
                    opened, "CREATE_OBJECT", args
            );
            expectTypedFailure(response, "INVALID_ARGUMENT", "CREATE_OBJECT");
        });

        run("RootCore implementation classes cannot be remote targets", () -> {
            Map<String, RootCoreValue> args = new LinkedHashMap<>();
            args.put(
                    "className",
                    RootCoreValue.of("com.rootcore.internal.RootCoreServer")
            );
            args.put("parameterTypes", RootCoreValue.array(new ArrayList<>()));
            args.put("arguments", RootCoreValue.array(new ArrayList<>()));

            RootCoreResponse response = executeTyped(
                    opened, "CREATE_OBJECT", args
            );
            expectTypedFailure(response, "PERMISSION_DENIED", "CREATE_OBJECT");
        });

        run("Remote object handles reject forged session and type references", () -> {
            Map<String, RootCoreValue> createArgs = new LinkedHashMap<>();
            createArgs.put(
                    "className", RootCoreValue.of(SmokeFixture.class.getName())
            );
            createArgs.put(
                    "parameterTypes", RootCoreValue.array(new ArrayList<>())
            );
            createArgs.put(
                    "arguments", RootCoreValue.array(new ArrayList<>())
            );

            RootCoreResponse created = executeTyped(
                    opened, "CREATE_OBJECT", createArgs
            );
            check("probe object created",
                    created.isSuccess()
                            && created.getResult() != null
                            && created.getResult().getKind()
                                    == RootCoreValue.Kind.OBJECT_REF);

            RootCoreValue validReference = created.getResult();
            Map<String, RootCoreValue> referenceFields =
                    validReference.asFields();
            String objectId = referenceFields.get("objectId").asString();
            String sessionId = referenceFields.get("sessionId").asString();
            String typeName = referenceFields.get("typeName").asString();

            try {
                expectTypedFailure(
                        executeTyped(
                                opened,
                                "INVOKE_METHOD",
                                rawInvokeArguments(RootCoreValue.objectRef(
                                        UUID.randomUUID().toString(),
                                        sessionId,
                                        typeName
                                ))
                        ),
                        "OBJECT_CLOSED",
                        "INVOKE_METHOD"
                );

                expectTypedFailure(
                        executeTyped(
                                opened,
                                "INVOKE_METHOD",
                                rawInvokeArguments(RootCoreValue.objectRef(
                                        objectId,
                                        "foreign-session",
                                        typeName
                                ))
                        ),
                        "PERMISSION_DENIED",
                        "INVOKE_METHOD"
                );

                expectTypedFailure(
                        executeTyped(
                                opened,
                                "INVOKE_METHOD",
                                rawInvokeArguments(RootCoreValue.objectRef(
                                        objectId,
                                        sessionId,
                                        String.class.getName()
                                ))
                        ),
                        "PERMISSION_DENIED",
                        "INVOKE_METHOD"
                );
            } finally {
                Map<String, RootCoreValue> releaseArgs = new LinkedHashMap<>();
                releaseArgs.put("object", validReference);
                RootCoreResponse released = executeTyped(
                        opened, "RELEASE_OBJECT", releaseArgs
                );
                check("probe object released", released.isSuccess());
            }
        });

        run("Deny-all policy blocks object creation", () -> {
            RootCoreSession denied = RootCore.open(
                    getApplicationContext(), RootCorePolicy.denyAll(), 30_000L
            );
            try {
                expectRootCoreFailure(
                        () -> denied.createObject(SmokeFixture.class),
                        "CREATE_OBJECT"
                );
            } finally {
                denied.close();
                denied.awaitTermination(25_000L);
            }
        });

        run("Policy blocks ungranted method invocation", () -> {
            RootCorePolicy restricted = RootCorePolicy.builder()
                    .allowCreate()
                    .build();
            RootCoreSession limited = RootCore.open(
                    getApplicationContext(), restricted, 30_000L
            );
            try {
                RootObject<SmokeFixture> object =
                        limited.createObject(SmokeFixture.class);
                expectRootCoreFailure(
                        () -> object.invoke(
                                "sum", Integer.class,
                                RootCoreArguments.builder()
                                        .add(int.class, 1)
                                        .add(int.class, 2).build()
                        ),
                        "INVOKE_METHOD"
                );
            } finally {
                limited.close();
                limited.awaitTermination(25_000L);
            }
        });

        run("Invoke capability applies to instance and static methods", () -> {
            RootCorePolicy restricted = RootCorePolicy.builder()
                    .allowCreate()
                    .allowInvoke()
                    .build();
            RootCoreSession limited = RootCore.open(
                    getApplicationContext(), restricted, 30_000L
            );
            try {
                RootObject<SmokeFixture> instance =
                        limited.createObject(SmokeFixture.class);
                RootClass<SmokeFixture> type =
                        limited.getClass(SmokeFixture.class);
                check("static method uses shared INVOKE capability",
                        type.invokeStatic(
                                "staticAdd",
                                Integer.class,
                                RootCoreArguments.builder()
                                        .add(int.class, 20)
                                        .add(int.class, 22).build()
                        ) == 42);
                instance.close();
            } finally {
                limited.close();
                limited.awaitTermination(25_000L);
            }
        });

        RootObject<SmokeFixture> object = null;
        try {
            object = opened.createObject(
                    SmokeFixture.class,
                    RootCoreArguments.builder().add(int.class, 10).build()
            );

            RootObject<SmokeFixture> tested = object;
            run("Create object with typed constructor arguments", () ->
                    check("constructor field", tested.getField(
                            "counter", Integer.class) == 10));

            run("Read and write instance fields", () -> {
                tested.setField("counter", 41);
                check("instance field round trip",
                        tested.getField("counter", Integer.class) == 41);
                tested.setField("label", "updated");
                check("string field round trip",
                        "updated".equals(tested.getField("label", String.class)));
            });

            run("Invoke instance methods and overloads", () -> {
                check("primitive return",
                        tested.invoke("sum", Integer.class,
                                RootCoreArguments.builder()
                                        .add(int.class, 4)
                                        .add(int.class, 9).build()) == 13);
                check("string overload",
                        "string:x".equals(tested.invoke(
                                "overload", String.class,
                                RootCoreArguments.builder()
                                        .add(String.class, "x").build())));
                check("integer overload",
                        "int:7".equals(tested.invoke(
                                "overload", String.class,
                                RootCoreArguments.builder()
                                        .add(int.class, 7).build())));
                check("long overload requires a long value",
                        "long:7".equals(tested.invoke(
                                "overload", String.class,
                                RootCoreArguments.builder()
                                        .add(long.class, 7L).build())));
                try {
                    tested.invoke(
                            "overload", String.class,
                            RootCoreArguments.builder()
                                    .add(long.class, 7).build());
                    throw new AssertionError(
                            "Implicit integer-to-long conversion was accepted"
                    );
                } catch (RootCoreException expected) {
                    check("implicit numeric widening is rejected",
                            "INVALID_ARGUMENT".equals(expected.getCode()));
                }
            });

            run("Client callback supports reentrant RootCore calls", () -> {
                RootCallbackRef callback = opened.registerCallback(value -> {
                    try (RootObject<SmokeFixture> nested =
                                 opened.createObject(SmokeFixture.class)) {
                        check("nested RootCore session remains usable",
                                nested.getField("counter", Integer.class) == 1);
                    }
                    return RootCoreValue.of(value.asInt() + 1);
                });
                try {
                    int result = tested.invoke(
                            "invokeCallback", Integer.class,
                            RootCoreArguments.builder()
                                    .add(RootCallback.class, callback).build()
                    );
                    check("callback result returned to root-side method", result == 42);
                } finally {
                    callback.close();
                }
                check("callback reference closes locally", callback.isClosed());
                try {
                    tested.invoke(
                            "invokeCallback", Integer.class,
                            RootCoreArguments.builder()
                                    .add(RootCallback.class, callback).build()
                    );
                    throw new AssertionError("Closed callback reference was accepted");
                } catch (IllegalStateException expected) {
                    check("closed callback reference is rejected", true);
                }
            });

            run("Callback references recover after more than 256 releases", () -> {
                for (int i = 0; i < 300; i++) {
                    final int offset = i;
                    RootCallbackRef callback = opened.registerCallback(value ->
                            RootCoreValue.of(value.asInt() + offset));
                    try {
                        int result = tested.invoke(
                                "invokeCallback", Integer.class,
                                RootCoreArguments.builder()
                                        .add(RootCallback.class, callback).build()
                        );
                        if (result != 41 + i) {
                            throw new AssertionError(
                                    "Callback churn returned " + result
                                            + " at iteration " + i
                            );
                        }
                    } finally {
                        callback.close();
                    }
                }
                check("300 callback references invoked and released in one session", true);
            });

            run("Callback exceptions return through the root invocation", () -> {
                RootCallbackRef callback = opened.registerCallback(value -> {
                    throw new IllegalArgumentException("expected callback failure");
                });
                try {
                    try {
                        tested.invoke(
                                "invokeCallback", Integer.class,
                                RootCoreArguments.builder()
                                        .add(RootCallback.class, callback).build()
                        );
                        throw new AssertionError("Callback exception was swallowed");
                    } catch (RootCoreException expected) {
                        check("callback failure is visible to root caller",
                                expected.getMessage().contains("RootCore callback failed"));
                    }
                } finally {
                    callback.close();
                }
            });

            run("Inherited class and interface method resolution", () -> {
                RootObject<SmokeFixture.DerivedFixture> derived =
                        opened.createObject(SmokeFixture.DerivedFixture.class);
                RootObject<SmokeFixture.InterfaceFixture> interfaceObject =
                        opened.createObject(SmokeFixture.InterfaceFixture.class);

                try {
                    check("inherited superclass field",
                            "base-value".equals(
                                    derived.getField("baseField", String.class)));

                    check("subclass field takes precedence",
                            "derived-shadow".equals(
                                    derived.getField("shadowedField", String.class)));

                    check("inherited superclass method",
                            "base:value".equals(derived.invoke(
                                    "inheritedMethod",
                                    String.class,
                                    RootCoreArguments.builder()
                                            .add(String.class, "value")
                                            .build())));

                    check("most specific inherited interface default method",
                            "child-default".equals(interfaceObject.invoke(
                                    "interfaceValue",
                                    String.class,
                                    RootCoreArguments.empty())));
                } finally {
                    derived.close();
                    interfaceObject.close();
                }
            });

            run("Private instance fields and methods are accessible", () -> {
                RootObject<SmokeFixture> privateObject =
                        opened.createObject(SmokeFixture.class);
                try {
                    check("private field read",
                            "private-before".equals(
                                    privateObject.getField("secret", String.class)));
                    privateObject.setField("secret", "private-after");
                    check("private field write",
                            "private-after".equals(
                                    privateObject.getField("secret", String.class)));
                    check("private method invocation",
                            "private-after:value".equals(privateObject.invoke(
                                    "privateEcho", String.class,
                                    RootCoreArguments.builder()
                                            .add(String.class, "value").build())));
                    check("final instance field remains readable",
                            privateObject.getField("immutableValue", Integer.class) == 73);
                } finally {
                    privateObject.close();
                }
            });

            run("Client class initialization and constructor execute as root", () -> {
                RootObject<SmokeFixture.RootExecutionFixture> executionObject =
                        opened.createObject(
                                SmokeFixture.RootExecutionFixture.class);

                try {
                    RootClass<SmokeFixture.RootExecutionFixture> type =
                            opened.getClass(
                                    SmokeFixture.RootExecutionFixture.class);

                    check("class initializer ran with UID 0",
                            type.getStaticField(
                                    "initializerUid", Integer.class) == 0);

                    check("constructor ran with UID 0",
                            executionObject.getField(
                                    "constructorUid", Integer.class) == 0);

                } finally {
                    executionObject.close();
                }
            });

            run("Reflection rejects implicit numeric conversion", () -> {
                expectRootCoreFailure(
                        () -> tested.invoke(
                                "sum",
                                Integer.class,
                                RootCoreArguments.builder()
                                        .add(int.class, 4L)
                                        .add(int.class, 5L)
                                        .build()),
                        "INVALID_ARGUMENT",
                        "INVOKE_METHOD");

            });

            run("Object base methods are not exposed", () -> {
                expectRootCoreFailure(
                        () -> tested.invoke(
                                "toString",
                                String.class,
                                RootCoreArguments.empty()),
                        "PERMISSION_DENIED",
                        "INVOKE_METHOD");

                expectRootCoreFailure(
                        () -> tested.invoke(
                                "hashCode",
                                Integer.class,
                                RootCoreArguments.empty()),
                        "PERMISSION_DENIED",
                        "INVOKE_METHOD");
            });

            run("Read and write capabilities apply to instance and static fields", () -> {
                RootCorePolicy restricted = RootCorePolicy.builder()
                        .allowCreate()
                        .allowRead()
                        .allowWrite()
                        .build();

                RootCoreSession target = RootCore.open(
                        getApplicationContext(), restricted, 30_000L);

                RootObject<SmokeFixture> fieldObject =
                        target.createObject(SmokeFixture.class);

                try {
                    RootClass<SmokeFixture> type =
                            target.getClass(SmokeFixture.class);

                    type.setStaticField("staticCounter", 99);
                    check("static field write uses shared WRITE capability",
                            type.getStaticField("staticCounter", Integer.class) == 99);

                    fieldObject.setField("counter", 77);
                    check("instance field write uses shared WRITE capability",
                            fieldObject.getField("counter", Integer.class) == 77);

                    expectRootCoreFailure(
                            () -> fieldObject.invoke(
                                    "sum", Integer.class,
                                    RootCoreArguments.builder()
                                            .add(int.class, 1)
                                            .add(int.class, 2).build()),
                            "INVOKE_METHOD");
                } finally {
                    fieldObject.close();
                    target.close();
                    check("Capability policy session terminates",
                            target.awaitTermination(25_000L));
                }
            });

            run("AutoCloseable lifecycle honors aliases and active calls", () -> {
                RootClass<SmokeFixture.CloseableFixture> type =
                        opened.getClass(SmokeFixture.CloseableFixture.class);

                type.invokeStatic(
                        "resetProbe", Void.class, RootCoreArguments.empty());

                RootObject<SmokeFixture.CloseableFixture> first =
                        opened.createObject(SmokeFixture.CloseableFixture.class);
                RootObject<SmokeFixture.CloseableFixture> alias = null;

                try {
                    alias = first.invokeObject(
                            "self", RootCoreArguments.empty());

                    check("second handle references same physical object",
                            alias != null);

                    first.close();

                    check("first release does not close shared object",
                            type.invokeStatic(
                                    "getCloseCount",
                                    Integer.class,
                                    RootCoreArguments.empty()) == 0);

                    check("remaining alias remains usable",
                            alias.invoke(
                                    "isUsable",
                                    Boolean.class,
                                    RootCoreArguments.empty()));

                    alias.close();

                    check("shared AutoCloseable closes exactly once",
                            type.invokeStatic(
                                    "getCloseCount",
                                    Integer.class,
                                    RootCoreArguments.empty()) == 1);
                } finally {
                    first.close();
                    if (alias != null) {
                        alias.close();
                    }
                }

                type.invokeStatic(
                        "resetProbe", Void.class, RootCoreArguments.empty());

                RootObject<SmokeFixture.CloseableFixture> active =
                        opened.createObject(SmokeFixture.CloseableFixture.class);

                AtomicInteger invocationErrors = new AtomicInteger();

                Thread invocation = new Thread(() -> {
                    try {
                        active.invoke(
                                "hold",
                                Void.class,
                                RootCoreArguments.builder()
                                        .add(int.class, 900)
                                        .build());
                    } catch (Throwable error) {
                        invocationErrors.incrementAndGet();
                        append("AutoCloseable invocation error: " + error);
                    }
                }, "RootCoreCloseLifecycleProbe");

                try {
                    invocation.start();

                    long deadline = System.nanoTime()
                            + TimeUnit.SECONDS.toNanos(5);

                    boolean started = false;
                    while (System.nanoTime() < deadline) {
                        if (type.invokeStatic(
                                "hasOperationStarted",
                                Boolean.class,
                                RootCoreArguments.empty())) {
                            started = true;
                            break;
                        }
                        Thread.sleep(25L);
                    }

                    check("long-running root invocation started", started);

                    active.close();

                    invocation.join(5_000L);

                    check("in-flight invocation completed",
                            !invocation.isAlive());

                    check("no invocation errors during concurrent release",
                            invocationErrors.get() == 0);

                    check("close waited for active invocation",
                            type.invokeStatic(
                                    "didCloseAfterOperation",
                                    Boolean.class,
                                    RootCoreArguments.empty()));

                    check("operation completed before close",
                            type.invokeStatic(
                                    "isOperationFinished",
                                    Boolean.class,
                                    RootCoreArguments.empty()));

                    check("active object closed exactly once",
                            type.invokeStatic(
                                    "getCloseCount",
                                    Integer.class,
                                    RootCoreArguments.empty()) == 1);
                } finally {
                    active.close();
                    invocation.join(5_000L);
                }
            });

            run("Read and write static fields and invoke static method", () -> {
                RootClass<SmokeFixture> type = opened.getClass(SmokeFixture.class);
                type.setStaticField("staticCounter", 29);
                check("static integer field",
                        type.getStaticField("staticCounter", Integer.class) == 29);
                type.setStaticField("staticLabel", "changed");
                check("static string field",
                        "changed".equals(type.getStaticField(
                                "staticLabel", String.class)));
                check("static method",
                        type.invokeStatic("staticAdd", Integer.class,
                                RootCoreArguments.builder()
                                        .add(int.class, 20)
                                        .add(int.class, 22).build()) == 42);
            });

            run("Transfer scalar and remote array values", () -> {
                check("nullable string",
                        tested.invoke("echo", String.class,
                                RootCoreArguments.builder()
                                        .add(String.class, null).build()) == null);
                RootObject<String[]> array = tested.invokeObject(
                        "echoArray",
                        RootCoreArguments.builder()
                                .add(String[].class, new String[]{"a", "b", "c"})
                                .build());
                try {
                    check("remote array length", array.getArrayLength() == 3);
                    check("remote array element", "b".equals(
                            array.getArrayElement(1, String.class)));
                    try {
                        array.getArrayElement(3, String.class);
                        throw new AssertionError(
                                "Out-of-bounds array access was accepted"
                        );
                    } catch (RootCoreException expected) {
                        check("out-of-bounds array access is INVALID_ARGUMENT",
                                "INVALID_ARGUMENT".equals(expected.getCode()));
                    }
                    array.setArrayElement(1, "changed");
                    check("array mutation affects root object",
                            "changed".equals(array.getArrayElement(1, String.class)));
                    check("batch array read",
                            array.getArrayElements(0, 3, String.class)
                                    .equals(Arrays.asList("a", "changed", "c")));
                    array.setArrayElements(1, Arrays.asList("batch-1", "batch-2"));
                    check("batch array write",
                            array.getArrayElements(0, 3, String.class)
                                    .equals(Arrays.asList("a", "batch-1", "batch-2")));
                    try {
                        array.setArrayElements(0, Arrays.asList("must-not-write", 42));
                        throw new AssertionError("Invalid batch write was accepted");
                    } catch (RootCoreException expected) {
                        check("batch write rejects incompatible element type",
                                "INVALID_ARGUMENT".equals(expected.getCode()));
                    }
                    check("batch write validates before mutation",
                            array.getArrayElements(0, 3, String.class)
                                    .equals(Arrays.asList("a", "batch-1", "batch-2")));
                    try {
                        array.getArrayElements(2, 2, String.class);
                        throw new AssertionError("Out-of-bounds batch read was accepted");
                    } catch (RootCoreException expected) {
                        check("batch range bounds are INVALID_ARGUMENT",
                                "INVALID_ARGUMENT".equals(expected.getCode()));
                    }
                } finally {
                    array.close();
                }

                RootObject<int[]> primitiveArray = tested.invokeObject(
                        "echoIntArray",
                        RootCoreArguments.builder()
                                .add(int[].class, new int[]{4, 8, 15})
                                .build());
                try {
                    check("primitive array element", primitiveArray.getArrayElement(
                            1, int.class) == 8);
                    primitiveArray.setArrayElement(1, 16);
                    check("primitive array mutation", primitiveArray.getArrayElement(
                            1, int.class) == 16);
                    primitiveArray.setArrayElements(0, Arrays.asList(2, 4, 6));
                    check("primitive batch array write",
                            primitiveArray.getArrayElements(0, 3, int.class)
                                    .equals(Arrays.asList(2, 4, 6)));
                } finally {
                    primitiveArray.close();
                }

                RootObject<SmokeFixture.Child[]> childArray = tested.invokeObject(
                        "createChildArray",
                        RootCoreArguments.builder()
                                .add(String.class, "first")
                                .add(String.class, "second")
                                .build());
                RootObject<SmokeFixture.Child> replacement = tested.invokeObject(
                        "createChild",
                        RootCoreArguments.builder()
                                .add(String.class, "replacement").build());
                try {
                    RootObject<SmokeFixture.Child> firstChild =
                            childArray.getArrayObject(0);
                    try {
                        check("object array element handle", "first".equals(
                                firstChild.invoke("getName", String.class,
                                        RootCoreArguments.empty())));
                    } finally {
                        firstChild.close();
                    }
                    childArray.setArrayElement(1, replacement);
                    RootObject<SmokeFixture.Child> replacedChild =
                            childArray.getArrayObject(1);
                    try {
                        check("object array accepts remote references", "replacement".equals(
                                replacedChild.invoke("getName", String.class,
                                        RootCoreArguments.empty())));
                    } finally {
                        replacedChild.close();
                    }
                    List<Object> batchChildren =
                            childArray.getArrayElements(0, 2, Object.class);
                    check("batch object array read returns remote handles",
                            batchChildren.size() == 2
                                    && batchChildren.get(0) instanceof RootObject);
                    for (Object childHandle : batchChildren) {
                        ((RootObject<?>) childHandle).close();
                    }
                } finally {
                    replacement.close();
                    childArray.close();
                }

                byte[] bytes = new byte[]{0, 1, 2, 127, -1};
                check("byte array remains a binary value", Arrays.equals(bytes, tested.invoke(
                        "echoBytes", byte[].class,
                        RootCoreArguments.builder()
                                .add(byte[].class, bytes).build())));
            });

            run("Collections remain live remote objects", () -> {
                List<String> list = new ArrayList<>(Arrays.asList("one", "two"));
                RootObject<List> listObject = tested.invokeObject(
                        "echoList",
                        RootCoreArguments.builder().add(List.class, list).build());
                try {
                    check("list size", listObject.invoke(
                            "size", Integer.class, RootCoreArguments.empty()) == 2);
                    listObject.invoke("add", Boolean.class,
                            RootCoreArguments.builder()
                                    .add(Object.class, "three").build());
                    check("list mutation persists", listObject.invoke(
                            "get", String.class,
                            RootCoreArguments.builder().add(int.class, 2).build())
                            .equals("three"));
                } finally {
                    listObject.close();
                }

                Set<String> set = new LinkedHashSet<>(Arrays.asList("red", "blue"));
                RootObject<Set> setObject = tested.invokeObject(
                        "echoSet",
                        RootCoreArguments.builder().add(Set.class, set).build());
                try {
                    check("set contains original value", setObject.invoke(
                            "contains", Boolean.class,
                            RootCoreArguments.builder()
                                    .add(Object.class, "red").build()));
                    setObject.invoke("add", Boolean.class,
                            RootCoreArguments.builder()
                                    .add(Object.class, "green").build());
                    check("set mutation persists", setObject.invoke(
                            "contains", Boolean.class,
                            RootCoreArguments.builder()
                                    .add(Object.class, "green").build()));
                } finally {
                    setObject.close();
                }

                Map<String, Object> map = new LinkedHashMap<>();
                map.put("text", "value");
                map.put("number", 23);
                RootObject<Map> mapObject = tested.invokeObject(
                        "echoMap",
                        RootCoreArguments.builder().add(Map.class, map).build());
                try {
                    check("map value", "value".equals(mapObject.invoke(
                            "get", String.class,
                            RootCoreArguments.builder()
                                    .add(Object.class, "text").build())));
                    mapObject.invoke("put", Object.class,
                            RootCoreArguments.builder()
                                    .add(Object.class, "added")
                                    .add(Object.class, 44).build());
                    check("map mutation persists", Integer.valueOf(44).equals(
                            mapObject.invoke("get", Integer.class,
                                    RootCoreArguments.builder()
                                            .add(Object.class, "added").build())));

                    RootObject<Set> entries = mapObject.invokeObject(
                            "entrySet", RootCoreArguments.empty());
                    RootObject<Iterator> iterator = null;
                    RootObject<Map.Entry> entry = null;
                    try {
                        iterator = entries.invokeObject(
                                "iterator", RootCoreArguments.empty());
                        entry = iterator.invokeObject(
                                "next", RootCoreArguments.empty());
                        check("nested collection handles preserve map entry access",
                                "text".equals(entry.invoke(
                                        "getKey", String.class,
                                        RootCoreArguments.empty()))
                                        && "value".equals(entry.invoke(
                                                "getValue", String.class,
                                                RootCoreArguments.empty())));
                    } finally {
                        if (entry != null) entry.close();
                        if (iterator != null) iterator.close();
                        entries.close();
                    }
                } finally {
                    mapObject.close();
                }
            });

            run("Recursive value graphs are bounded", () -> {
                List<Object> cyclicArgument = new ArrayList<>();
                cyclicArgument.add(cyclicArgument);

                try {
                    tested.invoke(
                            "echoList",
                            Object.class,
                            RootCoreArguments.builder()
                                    .add(List.class, cyclicArgument)
                                    .build()
                    );
                    throw new AssertionError(
                            "Cyclic client argument was accepted"
                    );
                } catch (IllegalArgumentException expected) {
                    check("cyclic client argument rejected locally", true);
                }

                RootObject<List> cyclic = tested.invokeObject(
                        "selfReferentialList", RootCoreArguments.empty());
                try {
                    check("self-referential collection remains a remote object",
                            cyclic.invoke("size", Integer.class,
                                    RootCoreArguments.empty()) == 1);
                    RootObject<List> same = cyclic.invokeObject(
                            "get", RootCoreArguments.builder()
                                    .add(int.class, 0).build());
                    try {
                        check("cyclic element returns a handle", same != null);
                        same.invoke(
                                "clear", Void.class, RootCoreArguments.empty());
                        check("cyclic element is the original collection",
                                cyclic.invoke("size", Integer.class,
                                        RootCoreArguments.empty()) == 0);
                    } finally {
                        if (same != null) same.close();
                    }
                } finally {
                    cyclic.close();
                }
            });

            run("Create, return, pass and retrieve remote object references", () -> {

                RootObject<SmokeFixture.Child> child = tested.invokeObject(
                        "createChild",
                        RootCoreArguments.builder()
                                .add(String.class, "nested-child").build());
                check("returned object handle", child != null);
                check("child field", "nested-child".equals(
                        child.getField("name", String.class)));

                tested.invoke("attachChild", Void.class,
                        RootCoreArguments.builder()
                                .add(SmokeFixture.Child.class, child).build());

                RootObject<SmokeFixture.Child> fetched =
                        tested.getObjectField("child");
                check("retrieved object handle", fetched != null);
                check("retrieved object value", "nested-child".equals(
                        fetched.invoke("getName", String.class,
                                RootCoreArguments.empty())));

                fetched.close();
                child.close();
            });

            run("Remote exception is returned to client", () -> {
                try {
                    tested.invoke("failDeliberately", Void.class,
                            RootCoreArguments.empty());
                    throw new AssertionError("Expected remote exception");
                } catch (RootCoreException expected) {
                    check("remote exception has operation",
                            "INVOKE_METHOD".equals(expected.getOperation()));
                }
            });

            run("Concurrent Binder method calls", () -> {
                int count = 12;
                ExecutorService pool = Executors.newFixedThreadPool(4);
                CountDownLatch start = new CountDownLatch(1);
                CountDownLatch done = new CountDownLatch(count);
                AtomicInteger errors = new AtomicInteger();

                for (int i = 0; i < count; i++) {
                    final int value = i;
                    pool.execute(() -> {
                        try {
                            start.await();
                            Integer result = tested.invoke(
                                    "sum", Integer.class,
                                    RootCoreArguments.builder()
                                            .add(int.class, value)
                                            .add(int.class, 100).build());
                            if (result != value + 100) errors.incrementAndGet();
                        } catch (Throwable error) {
                            errors.incrementAndGet();
                            append("Concurrent call error: " + error);
                        } finally {
                            done.countDown();
                        }
                    });
                }

                start.countDown();
                boolean completed = done.await(35, TimeUnit.SECONDS);
                pool.shutdownNow();
                check("all concurrent calls completed", completed);
                check("all concurrent results correct", errors.get() == 0);
            });

            run("Object release and local closed-state enforcement", () -> {
                tested.close();
                check("object reports closed", tested.isClosed());
                tested.close();
                try {
                    tested.getField("counter", Integer.class);
                    throw new AssertionError("Closed object accepted a call");
                } catch (IllegalStateException expected) {
                    check("closed handle rejects calls", true);
                }
            });
        } finally {
            if (object != null && !object.isClosed()) {
                try {
                    object.close();
                } catch (Throwable error) {
                    append("Cleanup warning: " + error);
                }
            }
        }

        run("Session state before close", () -> {
            check("session connected", opened.isConnected());
            check("root process alive", opened.isRootProcessAlive());
        });

        opened.close();
        boolean terminated = opened.awaitTermination(25_000L);
        session = null;
        record(terminated, "Session close terminates root process",
                "Root process did not terminate within timeout");

        run("Reopen a fresh session after close", () -> {
            RootCoreSession second = RootCore.open(
                    getApplicationContext(), fullPolicy, 30_000L
            );
            try {
                check("second session UID", second.ping() == 0);
                check("second session connected", second.isConnected());
            } finally {
                second.close();
                check("second root process terminated",
                        second.awaitTermination(25_000L));
            }
        });

        run("Forced Binder death closes the session", () -> {
            RootCoreSession dying = RootCore.open(
                    getApplicationContext(), fullPolicy, 30_000L
            );
            try {
                check("test session connected", dying.isConnected());
                RootObject<SmokeFixture> killer =
                        dying.createObject(SmokeFixture.class);

                try {
                    killer.invoke(
                            "killRootProcess",
                            Void.class,
                            RootCoreArguments.empty()
                    );
                    throw new AssertionError(
                            "Root process survived the kill request"
                    );
                } catch (android.os.RemoteException expected) {
                    check("in-flight Binder call fails after server death", true);
                }

                check("root process exits after Binder death",
                        dying.awaitTermination(15_000L));
                check("session reports disconnected", !dying.isConnected());

                boolean closedByDeathRecipient = false;
                long deadline = System.nanoTime()
                        + TimeUnit.SECONDS.toNanos(5);

                while (System.nanoTime() < deadline) {
                    try {
                        dying.createObject(SmokeFixture.class);
                        throw new AssertionError(
                                "Session accepted a call after Binder death"
                        );
                    } catch (IllegalStateException expected) {
                        closedByDeathRecipient = true;
                        break;
                    } catch (android.os.RemoteException expected) {
                        Thread.sleep(25L);
                    }
                }

                check("Binder death closes client session",
                        closedByDeathRecipient);
            } finally {
                dying.close();
                dying.awaitTermination(25_000L);
            }
        });

        run("Open a fresh session after Binder death", () -> {
            RootCoreSession recovered = RootCore.open(
                    getApplicationContext(), fullPolicy, 30_000L
            );
            try {
                check("recovered session UID", recovered.ping() == 0);
                check("recovered session connected", recovered.isConnected());
            } finally {
                recovered.close();
                check("recovered root process terminated",
                        recovered.awaitTermination(25_000L));
            }
        });

        run("Idle session shuts down after inactivity", () -> {
            RootCoreSession idle = RootCore.open(
                    getApplicationContext(), fullPolicy, 30_000L
            );
            try {
                check("idle session initially connected", idle.isConnected());
                check("idle root process initially alive",
                        idle.isRootProcessAlive());
                check("idle root process terminates",
                        idle.awaitTermination(22_000L));
                check("idle session reports disconnected",
                        !idle.isConnected());
            } finally {
                idle.close();
                idle.awaitTermination(25_000L);
            }
        });

        run("Object registry enforces 256 limit and recovers after churn", () -> {
            RootCoreSession target = RootCore.open(
                    getApplicationContext(), fullPolicy, 30_000L);
            List<RootObject<SmokeFixture>> references = new ArrayList<>();

            try {
                for (int i = 0; i < 256; i++) {
                    references.add(target.createObject(SmokeFixture.class));
                }

                check("256 remote references created",
                        references.size() == 256);

                RootObject<SmokeFixture> overflow = null;
                try {
                    overflow = target.createObject(SmokeFixture.class);
                } catch (RootCoreException expected) {
                    check("257th reference rejected with RESOURCE_LIMIT",
                            "RESOURCE_LIMIT".equals(expected.getCode()));
                    check("reference limit error identifies CREATE_OBJECT",
                            "CREATE_OBJECT".equals(expected.getOperation()));
                }

                if (overflow != null) {
                    overflow.close();
                    throw new AssertionError(
                            "Registry accepted the 257th remote reference");
                }

                for (RootObject<SmokeFixture> reference : references) {
                    reference.close();
                }
                references.clear();

                RootObject<SmokeFixture> recovered =
                        target.createObject(SmokeFixture.class);
                check("registry accepts a new reference after release",
                        recovered != null);
                recovered.close();
            } finally {
                for (RootObject<SmokeFixture> reference : references) {
                    try {
                        reference.close();
                    } catch (Throwable ignored) {
                    }
                }
                target.close();
                check("Object churn session terminates",
                        target.awaitTermination(25_000L));
            }
        });

        run("Concurrent Binder calls remain within the server gate", () -> {
            RootCoreSession target = RootCore.open(
                    getApplicationContext(), fullPolicy, 30_000L);

            ExecutorService pool = Executors.newFixedThreadPool(32);
            CountDownLatch ready = new CountDownLatch(32);
            CountDownLatch start = new CountDownLatch(1);
            CountDownLatch done = new CountDownLatch(32);

            AtomicInteger resourceLimitErrors = new AtomicInteger();
            AtomicInteger unexpectedErrors = new AtomicInteger();

            try {
                RootObject<SmokeFixture> fixtureObject =
                        target.createObject(SmokeFixture.class);
                RootClass<SmokeFixture> type =
                        target.getClass(SmokeFixture.class);

                type.invokeStatic(
                        "resetConcurrencyProbe",
                        Void.class,
                        RootCoreArguments.empty());

                for (int i = 0; i < 32; i++) {
                    pool.execute(() -> {
                        ready.countDown();
                        try {
                            if (!start.await(15, TimeUnit.SECONDS)) {
                                throw new AssertionError(
                                        "Concurrent start barrier timed out");
                            }

                            fixtureObject.invoke(
                                    "holdConcurrent",
                                    Void.class,
                                    RootCoreArguments.builder()
                                            .add(int.class, 2_500)
                                            .build());
                        } catch (RootCoreException error) {
                            if ("RESOURCE_LIMIT".equals(error.getCode())
                                    && "INVOKE_METHOD".equals(
                                            error.getOperation())) {
                                resourceLimitErrors.incrementAndGet();
                            } else {
                                unexpectedErrors.incrementAndGet();
                                append("Concurrent operation error: " + error);
                            }
                        } catch (Throwable error) {
                            unexpectedErrors.incrementAndGet();
                            append("Concurrent operation error: " + error);
                        } finally {
                            done.countDown();
                        }
                    });
                }

                check("all 32 workers reached the start barrier",
                        ready.await(15, TimeUnit.SECONDS));
                start.countDown();

                check("all concurrent requests completed",
                        done.await(60, TimeUnit.SECONDS));
                check("no unexpected concurrent errors",
                        unexpectedErrors.get() == 0);

                Integer maximum = type.invokeStatic(
                        "getMaxConcurrentCalls",
                        Integer.class,
                        RootCoreArguments.empty());

                check("observed server concurrency is positive and at most 16",
                        maximum != null && maximum > 0 && maximum <= 16);

                if (resourceLimitErrors.get() > 0) {
                    check("RootCore rejected operations beyond its gate",
                            maximum != null && maximum == 16);
                    append("  PASS: RESOURCE_LIMIT responses="
                            + resourceLimitErrors.get());
                } else {
                    append("  INFO: Server gate saturation not reached. "
                            + "Observed overlap=" + maximum
                            + "; the client Binder executor is capped at 4 calls, "
                            + "so the device suite cannot reach the 16-slot server "
                            + "gate through the public API. OperationGateTest verifies "
                            + "exact 16-slot admission.");
                }

                fixtureObject.close();
            } finally {
                start.countDown();
                pool.shutdownNow();
                target.close();
                check("Concurrent gate session terminates",
                        target.awaitTermination(25_000L));
            }
        });

    }

    private void expectTypedFailure(
            RootCoreResponse response,
            String expectedCode,
            String expectedOperation
    ) {
        check("typed operation rejected",
                response != null && !response.isSuccess());
        check("typed error code is " + expectedCode,
                response.getError() != null
                        && expectedCode.equals(response.getError().getCode()));
        check("typed error operation is " + expectedOperation,
                response.getError() != null
                        && expectedOperation.equals(
                                response.getError().getOperation()));
    }

    private RootCoreResponse executeTyped(
            RootCoreSession target,
            String operation,
            Map<String, RootCoreValue> arguments
    ) throws Exception {
        RootCoreRequest request = new RootCoreRequest(
                "device-" + UUID.randomUUID(),
                operation,
                arguments
        );
        return com.rootcore.SmokeTestProtocol.execute(target, request);
    }

    private Map<String, RootCoreValue> rawInvokeArguments(
            RootCoreValue objectReference
    ) {
        Map<String, RootCoreValue> args = new LinkedHashMap<>();
        args.put("object", objectReference);
        args.put("methodName", RootCoreValue.of("sum"));
        args.put("parameterTypes", RootCoreValue.array(Arrays.asList(
                RootCoreValue.of("int"),
                RootCoreValue.of("int")
        )));
        args.put("arguments", RootCoreValue.array(Arrays.asList(
                RootCoreValue.of(1),
                RootCoreValue.of(2)
        )));
        return args;
    }

    private void run(String name, Test test) {
        append("TEST: " + name);
        try {
            test.run();
            passed++;
            append("PASS: " + name);
        } catch (Throwable error) {
            failed++;
            appendError("FAIL: " + name, error);
        }
    }

    private void check(String name, boolean condition) {
        if (!condition) throw new AssertionError(name + " failed");
        append("  PASS: " + name);
    }

    private void record(boolean ok, String name, String failure) {
        if (ok) {
            passed++;
            append("PASS: " + name);
        } else {
            failed++;
            append("FAIL: " + name + " — " + failure);
        }
    }

    private void skip(String name, String reason) {
        skipped++;
        append("SKIP: " + name + " — " + reason);
    }

    private void expectRootCoreFailure(Test action, String operation)
            throws Exception {
        try {
            action.run();
            throw new AssertionError("Expected RootCoreException for " + operation);
        } catch (RootCoreException expected) {
            check("denied operation identified: " + operation,
                    operation.equals(expected.getOperation()));
        }
    }

    private void expectRootCoreFailure(
            Test action,
            String expectedCode,
            String expectedOperation
    ) throws Exception {
        try {
            action.run();
            throw new AssertionError(
                    "Expected RootCoreException: "
                            + expectedCode + " / " + expectedOperation);
        } catch (RootCoreException expected) {
            check("error code is " + expectedCode,
                    expectedCode.equals(expected.getCode()));
            check("error operation is " + expectedOperation,
                    expectedOperation.equals(expected.getOperation()));
        }
    }

    private void recordFailure(String name, Throwable error) {
        failed++;
        appendError("FAIL: " + name, error);
    }

    private void append(String message) {
        String time = new SimpleDateFormat(
                "yyyy-MM-dd HH:mm:ss.SSS", Locale.US
        ).format(new Date());
        String line = time + "  " + message + "\n";

        mainHandler.post(() -> {
            if (logView != null) {
                logView.append(line);
                logView.post(() -> {
                    if (logView.getParent() instanceof ScrollView) {
                        ((ScrollView) logView.getParent())
                                .fullScroll(ViewGroup.FOCUS_DOWN);
                    }
                });
            }
        });

        logExecutor.execute(() -> {
            try (FileOutputStream output = new FileOutputStream(logFile(), true)) {
                output.write(line.getBytes(StandardCharsets.UTF_8));
                output.flush();
            } catch (IOException error) {
                android.util.Log.e("RootCoreSmokeTest", "Cannot persist log", error);
            }
        });
    }

    private void appendError(String label, Throwable error) {
        StringWriter trace = new StringWriter();
        error.printStackTrace(new PrintWriter(trace));
        append(label + ": " + error);
        append(trace.toString());
    }

    private void copyLog() {
        logExecutor.execute(() -> {
            String content = readExistingLog();
            mainHandler.post(() -> {
                ClipboardManager clipboard = (ClipboardManager)
                        getSystemService(CLIPBOARD_SERVICE);
                clipboard.setPrimaryClip(ClipData.newPlainText(
                        "RootCore Device Test log", content
                ));
                Toast.makeText(this, "Log copied", Toast.LENGTH_SHORT).show();
            });
        });
    }

    private void shareLog() {
        logExecutor.execute(() -> {
            String content = readExistingLog();
            mainHandler.post(() -> {
                Intent send = new Intent(Intent.ACTION_SEND);
                send.setType("text/plain");
                send.putExtra(Intent.EXTRA_SUBJECT, "RootCore Device Test log");
                send.putExtra(Intent.EXTRA_TEXT, content);
                startActivity(Intent.createChooser(send, "Share RootCore log"));
            });
        });
    }

    @Override
    protected void onDestroy() {
        RootCoreSession current = session;
        session = null;
        executor.execute(() -> {
            if (current != null) current.close();
        });
        executor.shutdown();
        logExecutor.shutdown();
        super.onDestroy();
    }
}
