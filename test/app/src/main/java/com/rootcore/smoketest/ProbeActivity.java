package com.rootcore.smoketest;

import android.app.Activity;
import android.os.Bundle;

public final class ProbeActivity extends Activity {
    public static volatile boolean received;
    public static volatile String receivedComponent;
    public static volatile String receivedAction;
    public static volatile int receivedFlags;
    public static volatile String receivedText;
    public static volatile int receivedInt;
    public static volatile boolean receivedBoolean;

    public static void reset() {
        received = false;
        receivedComponent = null;
        receivedAction = null;
        receivedFlags = 0;
        receivedText = null;
        receivedInt = 0;
        receivedBoolean = false;
    }

    @Override
    protected void onCreate(Bundle state) {
        super.onCreate(state);

        receivedComponent = getComponentName().flattenToString();
        receivedAction = getIntent().getAction();
        receivedFlags = getIntent().getFlags();
        receivedText = getIntent().getStringExtra("probe_text");
        receivedInt = getIntent().getIntExtra("probe_int", 0);
        receivedBoolean = getIntent().getBooleanExtra("probe_bool", false);
        received = true;

        finish();
    }
}
