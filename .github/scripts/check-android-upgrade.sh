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
  mkdir -p "$RUNNER_TEMP/native-ui-evidence"
  "${adb_cmd[@]}" exec-out screencap -p > "$RUNNER_TEMP/native-ui-evidence/failure.png" || true
  ui_dump > "$RUNNER_TEMP/native-ui-evidence/failure.xml" || true
  "${adb_cmd[@]}" logcat -d -t 500 > "$RUNNER_TEMP/native-ui-evidence/logcat.txt" || true
  echo "Timed out waiting for $attr=$value" >&2
  return 1
}

"${adb_cmd[@]}" install -g "$old_apk"
"${adb_cmd[@]}" shell am start -W -n "$activity" -a android.intent.action.VIEW -d "socks://192.0.2.1:1080#$marker"
wait_for_view text 'Import profile' >/dev/null
read -r x y <<< "$(wait_for_view resource-id android:id/button1)"
"${adb_cmd[@]}" shell input tap "$x" "$y"
wait_for_view text "$marker" >/dev/null

# Import with the old APK, where Heysocks is still stored as a JSON ConfigBean.
legacy_xhttp=$(python3 -c 'from urllib.parse import urlencode; print("xhttp://192.0.2.2:443?" + urlencode({"password":"upgrade-fixture", "sess":"ab"*68, "auth":"cd"*49}) + "#Legacy-XHTTP-Smoke")')
"${adb_cmd[@]}" shell "am start -W -n '$activity' -a android.intent.action.VIEW -d '$legacy_xhttp'"
wait_for_view text 'Import profile' >/dev/null
read -r x y <<< "$(wait_for_view resource-id android:id/button1)"
"${adb_cmd[@]}" shell input tap "$x" "$y"
wait_for_view text 'Legacy-XHTTP-Smoke' >/dev/null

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

open_overflow() {
  read -r x y <<< "$(wait_for_view content-desc 'More options')"
  "${adb_cmd[@]}" shell input tap "$x" "$y"
}

wait_for_view text 'Neko' >/dev/null
xml=$(ui_dump)
python3 -c '
import sys, xml.etree.ElementTree as ET
removed = {"surge_status_card", "surge_active_ip_summary", "surge_active_profile", "surge_route_mode_chip"}
for node in ET.fromstring(sys.stdin.read()).iter("node"):
    assert node.get("resource-id", "").split("/")[-1] not in removed, "Removed connection header remains visible"
' <<< "$xml"

# Privacy is an overflow action now, not a top-level toolbar button.
wait_for_view resource-id "$pkg:id/profile_ip_info" >/dev/null
open_overflow
read -r x y <<< "$(wait_for_view text 'Hide addresses and topology (screenshot friendly)')"
"${adb_cmd[@]}" shell input tap "$x" "$y"
wait_for_view text "$marker" >/dev/null
xml=$(ui_dump)
python3 -c '
import sys, xml.etree.ElementTree as ET
for node in ET.fromstring(sys.stdin.read()).iter("node"):
    assert node.get("resource-id", "").split("/")[-1] != "profile_ip_info", "Hidden topology remains in the Android view tree"
' <<< "$xml"
open_overflow
read -r x y <<< "$(wait_for_view text 'Show addresses and topology')"
"${adb_cmd[@]}" shell input tap "$x" "$y"
wait_for_view resource-id "$pkg:id/profile_ip_info" >/dev/null
printf 'Android overflow privacy action hides and restores topology; old header is absent.\n'

wait_for_view text 'Legacy-XHTTP-Smoke' >/dev/null
read -r x y <<< "$(ui_dump | python3 .github/scripts/locate-card-action.py Legacy-XHTTP-Smoke edit)"
"${adb_cmd[@]}" shell input tap "$x" "$y"
wait_for_view text 'Gateway address' >/dev/null
wait_for_view text 'Gateway port' >/dev/null
wait_for_view text '192.0.2.2' >/dev/null
xml=$(ui_dump)
python3 -c '
import sys, xml.etree.ElementTree as ET
texts = {n.get("text", "") for n in ET.fromstring(sys.stdin.read()).iter("node")}
assert "Custom config" not in texts, "Legacy XHTTP still opens the JSON editor"
' <<< "$xml"
"${adb_cmd[@]}" shell input keyevent 4
wait_for_view text 'Legacy-XHTTP-Smoke' >/dev/null
printf 'Previous-release JSON XHTTP profile opens its native form after upgrade.\n'

for parent in 'TCPing' 'URL Test'; do
  open_overflow
  read -r x y <<< "$(wait_for_view text "$parent")"
  "${adb_cmd[@]}" shell input tap "$x" "$y"
  wait_for_view text 'Test all' >/dev/null
  wait_for_view text 'Retest failed' >/dev/null
  wait_for_view text 'Test untested' >/dev/null
  read -r x y <<< "$(wait_for_view content-desc "$parent")"
  "${adb_cmd[@]}" shell input tap "$x" "$y"
  wait_for_view text 'Speed and topology' >/dev/null
  "${adb_cmd[@]}" shell input keyevent 4
  wait_for_view text "$marker" >/dev/null
done
open_overflow
read -r x y <<< "$(wait_for_view text 'Speed and topology')"
"${adb_cmd[@]}" shell input tap "$x" "$y"
wait_for_view text 'Test speed' >/dev/null
wait_for_view text 'Test topology' >/dev/null
read -r x y <<< "$(wait_for_view content-desc 'Speed and topology')"
"${adb_cmd[@]}" shell input tap "$x" "$y"
wait_for_view text 'TCPing' >/dev/null
"${adb_cmd[@]}" shell input keyevent 4
wait_for_view text "$marker" >/dev/null
printf 'TCP, URL and combined speed/topology submenus expose the expected actions.\n'

read -r x y <<< "$(wait_for_view resource-id "$pkg:id/native_topbar_add")"
"${adb_cmd[@]}" shell input tap "$x" "$y"
wait_for_view text 'Scan QR code' >/dev/null
wait_for_view text 'Import from Clipboard' >/dev/null
wait_for_view text 'Import from file' >/dev/null
wait_for_view text 'New group' >/dev/null
wait_for_view text 'Manual Settings' >/dev/null
"${adb_cmd[@]}" shell input keyevent 4
wait_for_view text "$marker" >/dev/null
read -r x y <<< "$(wait_for_view resource-id "$pkg:id/native_topbar_search")"
"${adb_cmd[@]}" shell input tap "$x" "$y"
wait_for_view resource-id "$pkg:id/search_src_text" >/dev/null
"${adb_cmd[@]}" shell input text Legacy-XHTTP-Smoke
wait_for_view text 'Legacy-XHTTP-Smoke' >/dev/null
xml=$(ui_dump)
python3 -c '
import sys, xml.etree.ElementTree as ET
nodes = list(ET.fromstring(sys.stdin.read()).iter("node"))
assert any(n.get("resource-id", "").endswith("/profile_name") and n.get("text") == "Legacy-XHTTP-Smoke" for n in nodes), "Search result missing"
assert not any(n.get("resource-id", "").endswith("/profile_name") and n.get("text") == "NekoPro-Upgrade-Smoke" for n in nodes), "Search did not filter unrelated profile"
' <<< "$xml"
"${adb_cmd[@]}" shell input keyevent 4

mkdir -p "$RUNNER_TEMP/native-ui-evidence"
"${adb_cmd[@]}" exec-out screencap -p > "$RUNNER_TEMP/native-ui-evidence/configuration.png"
ui_dump > "$RUNNER_TEMP/native-ui-evidence/configuration.xml"
printf 'Native import menu and toolbar search opened successfully.\n'
