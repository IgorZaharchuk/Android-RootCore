package com.rootcore.bootstrap;

import android.content.Context;
import android.os.Looper;
import android.os.UserHandle;

import java.io.File;
import java.io.ByteArrayOutputStream;
import java.io.FileInputStream;
import java.nio.charset.StandardCharsets;
import java.lang.reflect.Method;

public final class RootServerMain {

    private static final int PER_USER_UID_RANGE = 100_000;

    // Keep the Binder stub strongly reachable for the lifetime of this process.
    private static volatile Object server;

    private RootServerMain() {}

    public static void main(String[] args) {
        try {
            if (args == null || args.length != 4) {
                throw new IllegalArgumentException(
                        "Expected package, client UID, user ID and config path"
                );
            }

            String packageName = args[0];
            int clientUid = Integer.parseInt(args[1]);
            int userId = Integer.parseInt(args[2]);
            if (packageName.trim().isEmpty() || clientUid < 0 || userId < 0
                    || userId != clientUid / PER_USER_UID_RANGE) {
                throw new IllegalArgumentException(
                        "Invalid client package, UID or Android user"
                );
            }

            String[] config = readSessionConfig(args[3]);
            String sessionId = config[0];
            String encodedPolicy = config[1];

            Looper.prepareMainLooper();

            Class<?> activityThreadClass =
                    Class.forName("android.app.ActivityThread");
            Method systemMainMethod =
                    activityThreadClass.getDeclaredMethod("systemMain");
            systemMainMethod.setAccessible(true);
            Object activityThread = systemMainMethod.invoke(null);

            Method getSystemContext =
                    activityThreadClass.getDeclaredMethod("getSystemContext");
            getSystemContext.setAccessible(true);
            Context systemContext =
                    (Context) getSystemContext.invoke(activityThread);

            Context packageContext = createPackageContext(
                    systemContext, packageName, userId
            );

            ClassLoader loader = packageContext.getClassLoader();
            Class<?> serverClass = loader.loadClass(
                    "com.rootcore.internal.RootCoreServer"
            );

            server = serverClass
                    .getConstructor(
                            Context.class,
                            int.class,
                            String.class,
                            String.class
                    )
                    .newInstance(
                            packageContext,
                            clientUid,
                            sessionId,
                            encodedPolicy
                    );

            serverClass.getMethod("start").invoke(server);
            Looper.loop();

        } catch (Throwable error) {
            android.util.Log.e(
                    "RootCore", "Root server bootstrap failed", error
            );
            System.exit(70);
        }
    }

    private static String[] readSessionConfig(String path)
            throws Exception {
        File file = new File(path);
        try {
            if (!file.isFile() || file.length() <= 0
                    || file.length() > 128 * 1024) {
                throw new IllegalArgumentException(
                        "Invalid Root Core bootstrap config size"
                );
            }

            byte[] buffer = new byte[4096];
            int total = 0;
            ByteArrayOutputStream output = new ByteArrayOutputStream();
            try (FileInputStream input = new FileInputStream(file)) {
                int count;
                while ((count = input.read(buffer)) != -1) {
                    total += count;
                    if (total > 128 * 1024) {
                        throw new IllegalArgumentException(
                                "Root Core bootstrap config is too large"
                        );
                    }
                    output.write(buffer, 0, count);
                }
            }

            String content = StandardCharsets.UTF_8.newDecoder()
                    .onMalformedInput(java.nio.charset.CodingErrorAction.REPORT)
                    .onUnmappableCharacter(java.nio.charset.CodingErrorAction.REPORT)
                    .decode(java.nio.ByteBuffer.wrap(output.toByteArray()))
                    .toString();
            int firstNewline = content.indexOf('\n');
            int secondNewline = firstNewline < 0
                    ? -1 : content.indexOf('\n', firstNewline + 1);

            if (firstNewline <= 0
                    || secondNewline != content.length() - 1
                    || content.indexOf('\n', secondNewline + 1) != -1) {
                throw new IllegalArgumentException(
                        "Invalid Root Core bootstrap config format"
                );
            }

            String sessionId = content.substring(0, firstNewline);
            String policy = content.substring(firstNewline + 1, secondNewline);

            if (!sessionId.matches(
                    "[0-9a-fA-F]{8}-[0-9a-fA-F]{4}-[0-9a-fA-F]{4}-[0-9a-fA-F]{4}-[0-9a-fA-F]{12}"
            ) || policy.isEmpty() || policy.length() > 90 * 1024) {
                throw new IllegalArgumentException(
                        "Invalid Root Core bootstrap config values"
                );
            }

            return new String[] { sessionId, policy };
        } finally {
            if (file.exists() && !file.delete()) {
                android.util.Log.w(
                        "RootCore", "Could not delete bootstrap config file"
                );
            }
        }
    }

    private static Context createPackageContext(
            Context systemContext,
            String packageName,
            int userId
    ) throws Exception {
        try {
            Method userHandleOf =
                    UserHandle.class.getDeclaredMethod("of", int.class);
            userHandleOf.setAccessible(true);
            UserHandle user =
                    (UserHandle) userHandleOf.invoke(null, userId);

            Method createForUser = Context.class.getMethod(
                    "createPackageContextAsUser",
                    String.class,
                    int.class,
                    UserHandle.class
            );

            return (Context) createForUser.invoke(
                    systemContext,
                    packageName,
                    Context.CONTEXT_INCLUDE_CODE
                            | Context.CONTEXT_IGNORE_SECURITY,
                    user
            );
        } catch (Throwable error) {
            throw new IllegalStateException(
                    "Cannot create package context for Android user " + userId,
                    error
            );
        }
    }
}
