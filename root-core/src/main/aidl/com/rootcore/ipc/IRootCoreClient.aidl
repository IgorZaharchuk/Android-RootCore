package com.rootcore.ipc;

import android.os.Bundle;

interface IRootCoreClient {
    int verifyRootPeer();
    Bundle invokeCallback(String sessionId, String callbackId, in Bundle value);
}
