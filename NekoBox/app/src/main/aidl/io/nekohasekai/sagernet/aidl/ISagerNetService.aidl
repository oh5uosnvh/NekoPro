package io.nekohasekai.sagernet.aidl;

import io.nekohasekai.sagernet.aidl.ISagerNetServiceCallback;

interface ISagerNetService {
  int getState();
  String getProfileName();

  void registerCallback(in ISagerNetServiceCallback cb, int id);
  oneway void unregisterCallback(in ISagerNetServiceCallback cb);

  int urlTest();

  // Mode of this bound service, not the current settings value.
  String getServiceMode();
  // Successful Android TUN handoff + native startup for this connection, not an HTTP probe.
  boolean isVpnEstablished();
}
