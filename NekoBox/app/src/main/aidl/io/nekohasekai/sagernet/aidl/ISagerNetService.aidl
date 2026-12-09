package io.nekohasekai.sagernet.aidl;

import io.nekohasekai.sagernet.aidl.ISagerNetServiceCallback;
import io.nekohasekai.sagernet.aidl.ILatencyProbe;

interface ISagerNetService {
  int getState();
  String getProfileName();

  void registerCallback(in ISagerNetServiceCallback cb, int id);
  oneway void unregisterCallback(in ISagerNetServiceCallback cb);

  ILatencyProbe createLatencyProbe();

  // Mode of this bound service, not the current settings value.
  String getServiceMode();
  // Successful Android TUN handoff + native startup for this connection, not an HTTP probe.
  boolean isVpnEstablished();

  // Fixed HTTPS IPX self report over the active proxy outbound.
  byte[] queryExitReport(long profileId);
}
