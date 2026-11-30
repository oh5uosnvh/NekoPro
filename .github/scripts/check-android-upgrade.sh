#!/usr/bin/env bash
set -euo pipefail

# Never use an attached personal device for this regression test.
serial=emulator-5554
adb_cmd=(adb -s "$serial")
[[ $("${adb_cmd[@]}" shell getprop ro.kernel.qemu | tr -d '\r') == 1 ]]
expected_version=${3:-$(grep -E '^VERSION_NAME=' NekoBox/nb4a.properties | head -n1 | cut -d= -f2- | tr -d '\r\n ')}
new_apk=${2:-NekoBox/app/build/outputs/apk/oss/release/NekoBox-${expected_version}-x86_64.apk}
# A fresh fork has no old APK signed with its key. Verify reinstall data retention;
# later CI runs may pass a previous MG release as the first argument.
old_apk=${1:-$new_apk}
pkg=$(grep -E '^PACKAGE_NAME=' NekoBox/nb4a.properties | cut -d= -f2- | tr -d '\r\n ')
activity=$pkg/io.nekohasekai.sagernet.ui.MainActivity
marker=NekoPro-Upgrade-Smoke

export ADB_SERIAL=$serial

ui_dump() {
  "${adb_cmd[@]}" shell uiautomator dump /data/local/tmp/neko-upgrade-window.xml >/dev/null &&
    "${adb_cmd[@]}" exec-out cat /data/local/tmp/neko-upgrade-window.xml
}

wait_for_view() {
  local attr=$1 value=$2 xml result
  for ((attempt=0; attempt<12; attempt++)); do
    if xml=$(ui_dump) && result=$(python3 -c '
import sys, re, xml.etree.ElementTree as ET
for node in ET.fromstring(sys.stdin.read()).iter("node"):
    if node.get(sys.argv[1], "") == sys.argv[2]:
        x1, y1, x2, y2 = map(int, re.findall(r"\d+", node.attrib["bounds"]))
        print((x1+x2)//2, (y1+y2)//2)
        break
else:
    sys.exit(1)
' "$attr" "$value" <<< "$xml"); then
      printf '%s\n' "$result"
      return 0
    fi
    sleep 1
  done
  echo "Timed out waiting for $attr=$value" >&2
  return 1
}

"${adb_cmd[@]}" install -g "$old_apk"
"${adb_cmd[@]}" shell am start -W -n "$activity" -a android.intent.action.VIEW -d "socks://192.0.2.1:1080#$marker"
wait_for_view text 'Import profile' >/dev/null
read -r x y <<< "$(wait_for_view resource-id android:id/button1)"
"${adb_cmd[@]}" shell input tap "$x" "$y"
wait_for_view text "$marker" >/dev/null

# Keep the same application data directory: never uninstall or use pm clear.
"${adb_cmd[@]}" shell am force-stop "$pkg"
"${adb_cmd[@]}" install -r -g "$new_apk"
package_info=$("${adb_cmd[@]}" shell dumpsys package "$pkg")
if ! grep -Fq "versionName=${expected_version}" <<< "$package_info"; then
  echo "Installed version is not ${expected_version}." >&2
  exit 1
fi
"${adb_cmd[@]}" shell am start -W -n "$activity"
wait_for_view text "$marker" >/dev/null
printf 'Signed MG install/reinstall to %s preserved the imported test profile.\n' "$expected_version"

# A literal SOCKS entry renders topology without a network probe. Verify actual
# Android view removal, not just redacted text, and restore it with the same eye.
wait_for_view resource-id "$pkg:id/profile_ip_info" >/dev/null
read -r x y <<< "$(wait_for_view content-desc 'Hide addresses and topology (screenshot friendly)')"
"${adb_cmd[@]}" shell input tap "$x" "$y"
wait_for_view content-desc 'Show addresses and topology' >/dev/null
xml=$(ui_dump)
python3 -c '
import sys, xml.etree.ElementTree as ET
hidden = {"profile_ip_info", "surge_active_ip_summary"}
for node in ET.fromstring(sys.stdin.read()).iter("node"):
    assert node.get("resource-id", "").split("/")[-1] not in hidden, "Hidden topology is still in the Android view tree"
' <<< "$xml"
read -r x y <<< "$(wait_for_view content-desc 'Show addresses and topology')"
"${adb_cmd[@]}" shell input tap "$x" "$y"
wait_for_view content-desc 'Hide addresses and topology (screenshot friendly)' >/dev/null
wait_for_view resource-id "$pkg:id/profile_ip_info" >/dev/null
printf 'Android eye toggle removed topology views and restored the cached entry.\n'
