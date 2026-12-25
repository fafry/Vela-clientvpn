package com.velavpn.client.core.vpn;

import android.os.ParcelFileDescriptor;
import com.velavpn.client.core.vpn.TunConfigSpec;

interface IVpnHostBridge {
    boolean protectSocket(in ParcelFileDescriptor socketFd);
    ParcelFileDescriptor openTun(in TunConfigSpec spec);
    void onEngineStarted(String version);
    void onEngineStopped(String reason);
    void onEngineError(String message);
    void onEngineLog(String line);
    void onTrafficStats(long uplinkBytes, long downlinkBytes, long uplinkBps, long downlinkBps);
    void onConnectionEvent(String host, int port, String network, String outbound, String core);
}
