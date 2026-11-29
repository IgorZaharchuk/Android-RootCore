package com.rootcore.smoketest;

import android.app.Activity;
import android.content.ClipData;
import android.content.ClipboardManager;
import android.content.Intent;
import android.content.ComponentName;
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
import com.rootcore.RootCoreException;
import com.rootcore.RootCorePolicy;
import com.rootcore.RootCoreRequest;
import com.rootcore.RootCoreResponse;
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
                .allowCreateObject()
                .allowInvokeMethod()
                .allowInvokeStaticMethod()
                .allowReleaseObject()
                .allowGetField()
                .allowSetField()
                .allowGetStaticField()
                .allowSetStaticField()
                .build();

        RootCoreSession opened = RootCore.open(
                getApplicationContext(), fullPolicy, 30_000L
        );
        session = opened;

        check("Binder connected", opened.isConnected());
        check("Root process alive", opened.isRootProcessAlive());
        check("Root UID is zero", opened.ping() == 0);

        run("Class loader rejects framework classes as client targets", () -> {
            Map<String, RootCoreValue> args = new LinkedHashMap<>();
            args.put("className", RootCoreValue.of(String.class.getName()));
            args.put("parameterTypes", RootCoreValue.array(new ArrayList<>()));
            args.put("arguments", RootCoreValue.array(new ArrayList<>()));

            RootCoreResponse response = executeTyped(
                    opened, "CREATE_OBJECT", args
            );
            expectTypedFailure(
                    response, "PERMISSION_DENIED", "CREATE_OBJECT"
            );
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
                    .allowCreateObject()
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

        run("Instance invocation cannot bypass static-method policy", () -> {
            RootCorePolicy restricted = RootCorePolicy.builder()
                    .allowCreateObject()
                    .allowInvokeMethod()
                    .allowReleaseObject()
                    .build();
            RootCoreSession limited = RootCore.open(
                    getApplicationContext(), restricted, 30_000L
            );
            try {
                RootObject<SmokeFixture> instance =
                        limited.createObject(SmokeFixture.class);
                expectRootCoreFailure(
                        () -> instance.invoke(
                                "staticAdd", Integer.class,
                                RootCoreArguments.builder()
                                        .add(int.class, 20)
                                        .add(int.class, 22).build()
                        ),
                        "INVOKE_METHOD"
                );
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

            run("Static member operations require separate policy grants", () -> {
                RootCorePolicy restricted = RootCorePolicy.builder()
                        .allowCreateObject()
                        .allowInvokeMethod()
                        .allowReleaseObject()
                        .allowGetField()
                        .allowSetField()
                        .build();

                RootCoreSession target = RootCore.open(
                        getApplicationContext(), restricted, 30_000L);

                final RootObject<SmokeFixture> staticPolicyObject =
                        target.createObject(SmokeFixture.class);

                try {
                    RootClass<SmokeFixture> type =
                            target.getClass(SmokeFixture.class);

                    expectRootCoreFailure(
                            () -> type.invokeStatic(
                                    "staticAdd",
                                    Integer.class,
                                    RootCoreArguments.builder()
                                            .add(int.class, 1)
                                            .add(int.class, 2)
                                            .build()),
                            "PERMISSION_DENIED",
                            "INVOKE_STATIC_METHOD");

                    expectRootCoreFailure(
                            () -> type.getStaticField(
                                    "staticCounter", Integer.class),
                            "PERMISSION_DENIED",
                            "GET_STATIC_FIELD");

                    expectRootCoreFailure(
                            () -> type.setStaticField("staticCounter", 99),
                            "PERMISSION_DENIED",
                            "SET_STATIC_FIELD");

                    expectRootCoreFailure(
                            () -> staticPolicyObject.getField(
                                    "staticCounter", Integer.class),
                            "INVALID_ARGUMENT",
                            "GET_FIELD");

                    expectRootCoreFailure(
                            () -> staticPolicyObject.setField("staticCounter", 99),
                            "INVALID_ARGUMENT",
                            "SET_FIELD");
                } finally {
                    if (staticPolicyObject != null) {
                        staticPolicyObject.close();
                    }
                    target.close();
                    check("Restricted static-policy session terminates",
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

            run("Transfer scalar and array values", () -> {
                check("nullable string",
                        tested.invoke("echo", String.class,
                                RootCoreArguments.builder()
                                        .add(String.class, null).build()) == null);
                String[] array = tested.invoke(
                        "echoArray", String[].class,
                        RootCoreArguments.builder()
                                .add(String[].class, new String[]{"a", "b", "c"})
                                .build());
                check("string array", Arrays.equals(
                        new String[]{"a", "b", "c"}, array));

                byte[] bytes = new byte[]{0, 1, 2, 127, -1};
                check("byte array", Arrays.equals(bytes, tested.invoke(
                        "echoBytes", byte[].class,
                        RootCoreArguments.builder()
                                .add(byte[].class, bytes).build())));
            });

            run("Transfer list, set and map values", () -> {
                List<String> list = new ArrayList<>(Arrays.asList("one", "two"));
                Object listResult = tested.invoke(
                        "echoList", Object.class,
                        RootCoreArguments.builder().add(List.class, list).build());
                check("list contents", list.equals(listResult));

                Set<String> set = new LinkedHashSet<>(Arrays.asList("red", "blue"));
                Object setResult = tested.invoke(
                        "echoSet", Object.class,
                        RootCoreArguments.builder().add(Set.class, set).build());
                check("set contents", set.equals(setResult));

                Map<String, Object> map = new LinkedHashMap<>();
                map.put("text", "value");
                map.put("number", 23);
                Object mapResult = tested.invoke(
                        "echoMap", Object.class,
                        RootCoreArguments.builder().add(Map.class, map).build());
                check("map contents", map.equals(mapResult));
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

                try {
                    tested.invoke(
                            "selfReferentialList",
                            Object.class,
                            RootCoreArguments.empty()
                    );
                    throw new AssertionError(
                            "Cyclic root result was accepted"
                    );
                } catch (RootCoreException expected) {
                    check(
                            "cyclic root result rejected with RESOURCE_LIMIT",
                            "RESOURCE_LIMIT".equals(expected.getCode())
                    );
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

        run("External Provider query transfers typed cells and BLOB", () -> {
            final String authority = "com.rootcore.smoketest.fixture";
            final String uri = "content://" + authority + "/items";

            RootCorePolicy providerPolicy = RootCorePolicy.builder()
                    .allowQueryProvider()
                    .allowProviderAuthority(authority)
                    .allowUriExtension()
                    .build();

            RootCoreSession providerSession = RootCore.open(
                    getApplicationContext(), providerPolicy, 30_000L
            );

            try {
                Map<String, RootCoreValue> arguments = new LinkedHashMap<>();
                arguments.put("uri", RootCoreValue.extension(
                        "URI", 1, RootCoreValue.of(uri)));
                arguments.put("projection", RootCoreValue.array(Arrays.asList(
                        RootCoreValue.of("_id"),
                        RootCoreValue.of("name"),
                        RootCoreValue.of("score"),
                        RootCoreValue.of("payload")
                )));

                RootCoreResponse response = executeTyped(
                        providerSession, "QUERY_PROVIDER", arguments);

                check("Provider query response successful", response.isSuccess());

                Map<String, RootCoreValue> result =
                        response.getResult().asFields();

                List<RootCoreValue> columns =
                        result.get("columns").asSequence();
                List<RootCoreValue> rows =
                        result.get("rows").asSequence();

                check("Provider projection returned four columns",
                        columns.size() == 4
                                && "_id".equals(columns.get(0).asString())
                                && "payload".equals(columns.get(3).asString()));

                check("Provider returned two rows", rows.size() == 2);

                Map<String, RootCoreValue> first = rows.get(0).asFields();

                check("Provider integer cell",
                        first.get("c0").asLong() == 101L);
                check("Provider string cell",
                        "first-row".equals(first.get("c1").asString()));
                check("Provider numeric cell",
                        first.get("c2").asLong() == 37L);

                byte[] expectedBlob = new byte[] {
                        0, 1, 2, 17, 64, 127, (byte) 0xFF
                };
                check("Provider BLOB round trip",
                        Arrays.equals(expectedBlob,
                                first.get("c3").asByteArray()));

                Map<String, RootCoreValue> second = rows.get(1).asFields();
                check("Provider second row",
                        second.get("c0").asLong() == 202L
                                && "second-row".equals(
                                        second.get("c1").asString()));

                Map<String, RootCoreValue> invalidArgs =
                        new LinkedHashMap<>();
                invalidArgs.put("uri", RootCoreValue.extension(
                        "URI", 1, RootCoreValue.of(uri)));
                invalidArgs.put("projection", RootCoreValue.array(
                        Arrays.asList(RootCoreValue.of("invalid-column!"))));

                RootCoreResponse invalid = executeTyped(
                        providerSession, "QUERY_PROVIDER", invalidArgs);

                check("Invalid projection rejected",
                        !invalid.isSuccess()
                                && "INVALID_ARGUMENT".equals(
                                        invalid.getError().getCode())
                                && "QUERY_PROVIDER".equals(
                                        invalid.getError().getOperation()));
            } finally {
                providerSession.close();
                check("Provider test root process terminated",
                        providerSession.awaitTermination(25_000L));
            }
        });

        run("Explicit Activity launch enforces component, action, flags and extras", () -> {
            ProbeActivity.reset();

            ComponentName component =
                    new ComponentName(this, ProbeActivity.class);
            String action = "com.rootcore.smoketest.PROBE";

            int flags = Intent.FLAG_ACTIVITY_NEW_TASK;

            Map<String, RootCorePolicy.ExtraType> allowedExtras =
                    new LinkedHashMap<>();
            allowedExtras.put("probe_text",
                    RootCorePolicy.ExtraType.STRING);
            allowedExtras.put("probe_int",
                    RootCorePolicy.ExtraType.INTEGER);
            allowedExtras.put("probe_bool",
                    RootCorePolicy.ExtraType.BOOLEAN);

            RootCorePolicy activityPolicy = RootCorePolicy.builder()
                    .allowLaunchActivity()
                    .allowComponentNameExtension()
                    .allowIntentExtension()
                    .allowActivity(component, action, flags, allowedExtras)
                    .build();

            RootCoreSession activitySession = RootCore.open(
                    getApplicationContext(), activityPolicy, 30_000L
            );

            try {
                Map<String, RootCoreValue> componentFields =
                        new LinkedHashMap<>();
                componentFields.put("packageName",
                        RootCoreValue.of(component.getPackageName()));
                componentFields.put("className",
                        RootCoreValue.of(component.getClassName()));

                RootCoreValue componentValue = RootCoreValue.extension(
                        "COMPONENT_NAME", 1,
                        RootCoreValue.struct(componentFields));

                Map<String, RootCoreValue> extras = new LinkedHashMap<>();
                extras.put("probe_text", RootCoreValue.of("rootcore-device"));
                extras.put("probe_int", RootCoreValue.of(731));
                extras.put("probe_bool", RootCoreValue.of(true));

                Map<String, RootCoreValue> intentFields =
                        new LinkedHashMap<>();
                intentFields.put("component", componentValue);
                intentFields.put("action", RootCoreValue.of(action));
                intentFields.put("flags", RootCoreValue.of(flags));
                intentFields.put("extras", RootCoreValue.struct(extras));

                Map<String, RootCoreValue> arguments =
                        new LinkedHashMap<>();
                arguments.put("intent", RootCoreValue.extension(
                        "INTENT", 1, RootCoreValue.struct(intentFields)));

                RootCoreResponse launched = executeTyped(
                        activitySession, "LAUNCH_ACTIVITY", arguments);

                check("Activity launch operation successful",
                        launched.isSuccess());

                long deadline = System.nanoTime()
                        + TimeUnit.SECONDS.toNanos(10);

                while (!ProbeActivity.received
                        && System.nanoTime() < deadline) {
                    Thread.sleep(50L);
                }

                check("Probe Activity received launch",
                        ProbeActivity.received);
                check("Activity component matches",
                        component.flattenToString().equals(
                                ProbeActivity.receivedComponent));
                check("Activity action matches",
                        action.equals(ProbeActivity.receivedAction));
                check("Activity flags match exactly",
                        ProbeActivity.receivedFlags == flags);
                check("Activity string extra matches",
                        "rootcore-device".equals(
                                ProbeActivity.receivedText));
                check("Activity integer extra matches",
                        ProbeActivity.receivedInt == 731);
                check("Activity boolean extra matches",
                        ProbeActivity.receivedBoolean);
            } finally {
                activitySession.close();
                check("Activity test root process terminated",
                        activitySession.awaitTermination(25_000L));
            }
        });

        run("Provider rejects an ungranted authority", () -> {
            String allowedAuthority = "com.rootcore.smoketest.fixture";
            String deniedUri =
                    "content://com.rootcore.smoketest.notallowed/items";

            RootCorePolicy policy = RootCorePolicy.builder()
                    .allowQueryProvider()
                    .allowProviderAuthority(allowedAuthority)
                    .allowUriExtension()
                    .build();

            RootCoreSession target = RootCore.open(
                    getApplicationContext(), policy, 30_000L);

            try {
                Map<String, RootCoreValue> arguments = new LinkedHashMap<>();
                arguments.put("uri", RootCoreValue.extension(
                        "URI", 1, RootCoreValue.of(deniedUri)));
                arguments.put("projection", RootCoreValue.array(
                        Arrays.asList(RootCoreValue.of("_id"))));

                RootCoreResponse response = executeTyped(
                        target, "QUERY_PROVIDER", arguments);

                expectTypedFailure(
                        response, "PERMISSION_DENIED", "QUERY_PROVIDER");
            } finally {
                target.close();
                check("Denied Provider session terminates",
                        target.awaitTermination(25_000L));
            }
        });

        run("Activity rejects flags outside the exact policy rule", () -> {
            ComponentName component =
                    new ComponentName(this, ProbeActivity.class);
            String action = "com.rootcore.smoketest.FLAG_DENIED";
            int allowedFlags = Intent.FLAG_ACTIVITY_NEW_TASK;
            int deniedFlags = allowedFlags | Intent.FLAG_ACTIVITY_CLEAR_TOP;

            Map<String, RootCorePolicy.ExtraType> allowedExtras =
                    new LinkedHashMap<>();
            allowedExtras.put("probe_int",
                    RootCorePolicy.ExtraType.INTEGER);

            RootCorePolicy policy = RootCorePolicy.builder()
                    .allowLaunchActivity()
                    .allowComponentNameExtension()
                    .allowIntentExtension()
                    .allowActivity(
                            component, action, allowedFlags, allowedExtras)
                    .build();

            RootCoreSession target = RootCore.open(
                    getApplicationContext(), policy, 30_000L);

            try {
                Map<String, RootCoreValue> extras = new LinkedHashMap<>();
                extras.put("probe_int", RootCoreValue.of(731));

                RootCoreResponse response = executeTyped(
                        target,
                        "LAUNCH_ACTIVITY",
                        buildActivityArguments(
                                component, action, deniedFlags, extras));

                expectTypedFailure(
                        response, "PERMISSION_DENIED", "LAUNCH_ACTIVITY");
            } finally {
                target.close();
                check("Wrong-flags Activity session terminates",
                        target.awaitTermination(25_000L));
            }
        });

        run("Activity rejects an extra with a mismatched type", () -> {
            ComponentName component =
                    new ComponentName(this, ProbeActivity.class);
            String action = "com.rootcore.smoketest.TYPE_DENIED";
            int flags = Intent.FLAG_ACTIVITY_NEW_TASK;

            Map<String, RootCorePolicy.ExtraType> allowedExtras =
                    new LinkedHashMap<>();
            allowedExtras.put("probe_int",
                    RootCorePolicy.ExtraType.INTEGER);

            RootCorePolicy policy = RootCorePolicy.builder()
                    .allowLaunchActivity()
                    .allowComponentNameExtension()
                    .allowIntentExtension()
                    .allowActivity(component, action, flags, allowedExtras)
                    .build();

            RootCoreSession target = RootCore.open(
                    getApplicationContext(), policy, 30_000L);

            try {
                Map<String, RootCoreValue> extras = new LinkedHashMap<>();
                extras.put("probe_int", RootCoreValue.of("not-an-integer"));

                RootCoreResponse response = executeTyped(
                        target,
                        "LAUNCH_ACTIVITY",
                        buildActivityArguments(
                                component, action, flags, extras));

                expectTypedFailure(
                        response, "PERMISSION_DENIED", "LAUNCH_ACTIVITY");
            } finally {
                target.close();
                check("Wrong-extra-type Activity session terminates",
                        target.awaitTermination(25_000L));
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

        run("Concurrent operations respect the 16-slot gate", () -> {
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
                    append("  INFO: RootCore gate saturation not reached. "
                            + "Observed overlap=" + maximum
                            + "; Binder transport may have limited concurrency "
                            + "before the RootCore gate.");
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


    private Map<String, RootCoreValue> buildActivityArguments(
            ComponentName component,
            String action,
            int flags,
            Map<String, RootCoreValue> extras
    ) {
        Map<String, RootCoreValue> componentFields = new LinkedHashMap<>();
        componentFields.put("packageName",
                RootCoreValue.of(component.getPackageName()));
        componentFields.put("className",
                RootCoreValue.of(component.getClassName()));

        RootCoreValue componentValue = RootCoreValue.extension(
                "COMPONENT_NAME", 1,
                RootCoreValue.struct(componentFields));

        Map<String, RootCoreValue> intentFields = new LinkedHashMap<>();
        intentFields.put("component", componentValue);
        intentFields.put("action", RootCoreValue.of(action));
        intentFields.put("flags", RootCoreValue.of(flags));
        intentFields.put("extras", RootCoreValue.struct(extras));

        Map<String, RootCoreValue> arguments = new LinkedHashMap<>();
        arguments.put("intent", RootCoreValue.extension(
                "INTENT", 1, RootCoreValue.struct(intentFields)));
        return arguments;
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
        return target.execute(request);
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
