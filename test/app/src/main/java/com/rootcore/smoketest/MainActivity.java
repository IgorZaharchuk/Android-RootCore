package com.rootcore.smoketest;

import android.app.Activity;
import android.content.ClipData;
import android.content.ClipboardManager;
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
import com.rootcore.RootCorePolicy;
import com.rootcore.RootCoreSession;

import java.io.File;
import java.io.FileOutputStream;
import java.io.IOException;
import java.io.PrintWriter;
import java.io.StringWriter;
import java.nio.charset.StandardCharsets;
import java.text.SimpleDateFormat;
import java.util.Date;
import java.util.Locale;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;

public final class MainActivity extends Activity {
    private final ExecutorService executor = Executors.newSingleThreadExecutor();
    private final ExecutorService logExecutor = Executors.newSingleThreadExecutor();
    private final Handler mainHandler = new Handler(Looper.getMainLooper());

    private TextView logView;
    private Button openButton;
    private Button closeButton;
    private volatile RootCoreSession session;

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
        title.setText("RootCore Smoke Test");
        title.setTextSize(22);
        content.addView(title);

        openButton = new Button(this);
        openButton.setText("Open RootCore session");
        content.addView(openButton);

        closeButton = new Button(this);
        closeButton.setText("Close session");
        closeButton.setEnabled(false);
        content.addView(closeButton);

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

        openButton.setOnClickListener(v -> openSession());
        closeButton.setOnClickListener(v -> closeSession());
        copyButton.setOnClickListener(v -> copyLog());
        shareButton.setOnClickListener(v -> shareLog());

        append("Ready. Root access is requested only when opening a session.");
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

    private void openSession() {
        openButton.setEnabled(false);
        append("Opening RootCore session...");

        executor.execute(() -> {
            try {
                RootCoreSession opened = RootCore.open(
                        getApplicationContext(),
                        RootCorePolicy.denyAll(),
                        30_000L
                );

                int uid = opened.ping();
                if (uid != 0) {
                    opened.close();
                    throw new SecurityException("Expected root UID 0, got " + uid);
                }

                session = opened;
                mainHandler.post(() -> {
                    append("PASS: Binder connected");
                    append("PASS: root process UID = " + uid);
                    closeButton.setEnabled(true);
                    openButton.setEnabled(false);
                });
            } catch (Throwable error) {
                mainHandler.post(() -> {
                    appendError("FAIL opening RootCore session", error);
                    openButton.setEnabled(true);
                });
            }
        });
    }

    private void closeSession() {
        closeButton.setEnabled(false);
        append("Closing session...");

        executor.execute(() -> {
            RootCoreSession current = session;
            session = null;

            try {
                if (current != null) current.close();
                mainHandler.post(() -> {
                    append("PASS: session closed");
                    openButton.setEnabled(true);
                });
            } catch (Throwable error) {
                mainHandler.post(() -> {
                    appendError("FAIL closing session", error);
                    openButton.setEnabled(true);
                });
            }
        });
    }

    private void append(String message) {
        String time = new SimpleDateFormat(
                "yyyy-MM-dd HH:mm:ss.SSS", Locale.US
        ).format(new Date());
        String line = time + "  " + message + "\n";

        mainHandler.post(() -> {
            logView.append(line);
            logView.post(() -> {
                if (logView.getParent() instanceof ScrollView) {
                    ((ScrollView) logView.getParent()).fullScroll(ViewGroup.FOCUS_DOWN);
                }
            });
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
                        "RootCore Smoke Test log", content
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
                send.putExtra(Intent.EXTRA_SUBJECT, "RootCore Smoke Test log");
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
