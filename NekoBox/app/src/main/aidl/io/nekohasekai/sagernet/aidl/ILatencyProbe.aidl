package io.nekohasekai.sagernet.aidl;

interface ILatencyProbe {
  int measure();
  oneway void cancel();
}
