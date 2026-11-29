package com.rootcore.smoketest;

import android.app.Activity;
import android.os.Bundle;
import android.os.Handler;
import android.os.Looper;
import android.view.ViewGroup;
import android.widget.Button;
import android.widget.LinearLayout;
import android.widget.ScrollView;
import android.widget.TextView;

import com.rootcore.RootCore;
import com.rootcore.RootCorePolicy;
import com.rootcore.RootCoreSession;

import java.text.SimpleDateFormat;
import java.util.Date;
import java.util.Locale;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;

public final class MainActivity extends Activity {
    private final ExecutorService executor = Executors.newSingleThreadExecutor();
    private final Handler mainHandler = new Handler(Looper.getMainLooper());

    private TextView logView;
    private Button openButton;
    private Button closeButton;
    private volatile RootCoreSession session;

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

        logView = new TextView(this);
        logView.setTextSize(13);

        ScrollView scroll = new ScrollView(this);
        scroll.addView(logView);
        content.addView(scroll, new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, 0, 1f
        ));

        setContentView(content);

        openButton.setOnClickListener(v -> openSession());
        closeButton.setOnClickListener(v -> closeSession());

        append("Ready. Root access is requested only when opening a session.");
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
                    append("FAIL: " + error.getClass().getName()
                            + ": " + error.getMessage());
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
                    append("FAIL closing session: " + error.getMessage());
                    openButton.setEnabled(true);
                });
            }
        });
    }

    private void append(String message) {
        String time = new SimpleDateFormat("HH:mm:ss", Locale.US)
                .format(new Date());
        mainHandler.post(() -> logView.append(time + "  " + message + "\n"));
    }

    @Override
    protected void onDestroy() {
        RootCoreSession current = session;
        session = null;

        executor.execute(() -> {
            if (current != null) current.close();
        });
        executor.shutdown();
        super.onDestroy();
    }
}
