package com.rootcore;

import android.os.RemoteException;

import com.rootcore.internal.RootCoreRequest;
import com.rootcore.internal.RootCoreResponse;

/** Test-only bridge for exercising malformed and policy-denied protocol requests. */
public final class SmokeTestProtocol {
    private SmokeTestProtocol() {}

    public static RootCoreResponse execute(
            RootCoreSession session, RootCoreRequest request
    ) throws RemoteException {
        return session.execute(request);
    }
}
