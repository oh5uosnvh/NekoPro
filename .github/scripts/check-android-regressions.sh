#!/usr/bin/env bash
set -euo pipefail

if [[ ${ANDROID_SERIAL:-} != emulator-5554 ]] ||
   [[ $(adb -s "$ANDROID_SERIAL" shell getprop ro.kernel.qemu | tr -d '\r') != 1 ]]; then
  echo 'Android regression checks require the CI emulator.' >&2
  exit 1
fi

instrumentation_status=0
bash .github/scripts/check-editor-perf.sh "$1" || instrumentation_status=$?

upgrade_status=0
case "$GITHUB_REF" in
  refs/heads/feat/*|refs/heads/main|refs/tags/v*)
    bash .github/scripts/check-android-upgrade.sh "$2" || upgrade_status=$?
    ;;
esac

printf 'Android regression exit codes: instrumentation=%s upgrade=%s\n' "$instrumentation_status" "$upgrade_status"
(( instrumentation_status == 0 && upgrade_status == 0 ))
