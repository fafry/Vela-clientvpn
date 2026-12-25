package com.velavpn.client.core.vpn;

import android.os.Bundle;
import android.os.ParcelFileDescriptor;
import com.velavpn.client.core.vpn.IVpnHostBridge;

interface IVpnEngineWorker {
    void startEngine(
        String configJson,
        in ParcelFileDescriptor tunFdOrNull,
        String engineKind,
        in Bundle options,
        IVpnHostBridge host
    );
    void stopEngine();
    void resetNetwork();
    void queryStats();
    long measureDelay(String configJson, String testUrl);
}
