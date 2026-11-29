package com.rootcore.internal;

import android.content.ComponentName;
import android.content.Intent;
import android.os.Bundle;
import android.os.RemoteException;

import com.rootcore.RootCorePolicy;

import java.util.ArrayList;
import java.io.ByteArrayOutputStream;
import java.io.InputStream;
import java.nio.charset.StandardCharsets;
import java.util.concurrent.TimeUnit;

final class RootActivityLauncher {
    private static final String TAG = "RootCore";

    private RootActivityLauncher() {}

    static void launch(
            Intent intent,
            int clientUid,
            RootCorePolicy policy
    ) throws RemoteException {

        if (intent == null || intent.getComponent() == null) {
            throw new IllegalArgumentException(
                    "Only explicit Activity components are accepted"
            );
        }

        ComponentName component = intent.getComponent();

        if (!policy.allowsActivity(intent)) {
            throw new SecurityException(
                    "Activity Intent is not allowed by RootCore policy: "
                            + component.flattenToShortString()
            );
        }

        Bundle extras = intent.getExtras();

        ArrayList<String> command = new ArrayList<>();
        command.add("/system/bin/am");
        command.add("start");
        command.add("--user");
        command.add(String.valueOf(clientUid / 100000));
        command.add("-n");
        command.add(intent.getComponent().flattenToShortString());

        if (intent.getAction() != null) {
            command.add("-a");
            command.add(intent.getAction());
        }

        command.add("-f");
        command.add(String.valueOf(intent.getFlags()));

        if (extras != null) {
            for (String key : extras.keySet()) {
                if (key == null || key.isEmpty()) {
                    throw new IllegalArgumentException("Activity extra has an empty key");
                }

                Object value = extras.get(key);

                if (value instanceof String) {
                    command.add("--es");
                    command.add(key);
                    command.add((String) value);
                } else if (value instanceof Boolean) {
                    command.add("--ez");
                    command.add(key);
                    command.add(String.valueOf(value));
                } else if (value instanceof Integer) {
                    command.add("--ei");
                    command.add(key);
                    command.add(String.valueOf(value));
                } else if (value instanceof Long) {
                    command.add("--el");
                    command.add(key);
                    command.add(String.valueOf(value));
                } else if (value instanceof Float) {
                    command.add("--ef");
                    command.add(key);
                    command.add(String.valueOf(value));
                } else {
                    throw new IllegalArgumentException(
                            "Unsupported Activity extra type for key "
                                    + key + ": "
                                    + (value == null
                                        ? "null"
                                        : value.getClass().getName())
                    );
                }
            }
        }

        java.lang.Process process = null;

        try {
            android.util.Log.i(TAG,
                    "Starting Activity via am: "
                            + intent.getComponent().flattenToShortString());

            process = new ProcessBuilder(command)
                    .redirectErrorStream(true)
                    .start();

            final java.lang.Process startedProcess = process;
            final ByteArrayOutputStream outputBuffer = new ByteArrayOutputStream();
            final java.util.concurrent.atomic.AtomicReference<Throwable> outputReadError =
                    new java.util.concurrent.atomic.AtomicReference<>();
            final java.util.concurrent.atomic.AtomicBoolean outputReadCancelled =
                    new java.util.concurrent.atomic.AtomicBoolean(false);

            Thread outputReader = new Thread(() -> {
                try (InputStream input = startedProcess.getInputStream()) {
                    byte[] buffer = new byte[1024];
                    int count;
                    while ((count = input.read(buffer)) != -1) {
                        outputBuffer.write(buffer, 0, count);
                    }
                } catch (Throwable error) {
                    if (!outputReadCancelled.get()) {
                        outputReadError.set(error);
                    }
                }
            }, "RootCore-am-output");
            outputReader.setDaemon(true);
            outputReader.start();

            if (!process.waitFor(15, TimeUnit.SECONDS)) {
                process.destroyForcibly();
                process.waitFor(1, TimeUnit.SECONDS);

                try {
                    process.getInputStream().close();
                } catch (Throwable ignored) {
                }

                outputReader.join(1_000L);
                throw new IllegalStateException("am start timed out after 15 seconds");
            }

            outputReader.join(1_000L);

            if (outputReader.isAlive()) {
                android.util.Log.w(TAG,
                        "am output reader did not finish; closing its stream");
                outputReadCancelled.set(true);

                try {
                    process.getInputStream().close();
                } catch (Throwable ignored) {
                }

                outputReader.join(1_000L);

                if (outputReader.isAlive()) {
                    throw new IllegalStateException(
                            "am output reader did not terminate after stream close"
                    );
                }
            }

            Throwable readError = outputReadError.get();
            if (readError != null) {
                throw new IllegalStateException(
                        "Failed to read am start output: "
                                + readError.getClass().getName()
                                + ": " + readError.getMessage(),
                        readError
                );
            }

            int exitCode = process.exitValue();

            String output = new String(
                    outputBuffer.toByteArray(),
                    StandardCharsets.UTF_8
            ).trim();

            android.util.Log.i(TAG,
                    "am start finished: exitCode=" + exitCode
                            + ", component="
                            + intent.getComponent().flattenToShortString());

            if (exitCode != 0) {
                throw new IllegalStateException(
                        "am start failed, exitCode=" + exitCode
                                + ": " + output
                );
            }

        } catch (Error error) {
            throw error;
        } catch (RuntimeException error) {
            throw error;
        } catch (Throwable error) {
            throw new IllegalStateException(
                    "Failed to execute am start: "
                            + error.getClass().getName()
                            + ": " + error.getMessage(),
                    error
            );
        } finally {
            if (process != null && process.isAlive()) {
                process.destroyForcibly();
            }
        }
    }

}
