#!/usr/bin/env bash
# Sourced by the upgrade smoke while the seeded Hosts editor is open.
tap_editor_view() {
  local x y
  read -r x y <<< "$(wait_for_view "$1" "$2")"
  "${adb_cmd[@]}" shell input tap "$x" "$y"
}
assert_editor_draft() {
  ui_dump | python3 -c '
import sys, xml.etree.ElementTree as ET
nodes = list(ET.parse(sys.stdin).iter("node"))
field, = [n for n in nodes if n.get("resource-id", "").endswith(":id/large_editor_input")]
assert field.get("focused") == "false", "Editor took focus without a tap"
assert (sys.argv[1] in field.get("text", "")) == (sys.argv[2] == "present"), "Unexpected draft text"
' "$1" "$2"
}
wait_for_editor_default() {
  local first_line
  IFS= read -r first_line < NekoBox/app/src/main/assets/built-in-templates/conversion.txt
  for ((attempt=0; attempt<12; attempt++)); do
    if assert_editor_draft "$first_line" present 2>/dev/null; then return; fi
  done
  assert_editor_draft "$first_line" present
}

assert_editor_draft '192.0.2.53' present
tap_editor_view content-desc 'Clear draft'
assert_editor_draft '192.0.2.53' absent
tap_editor_view text 'DoH'
assert_editor_draft 'https://resolver.fixture.example/dns-query' present
tap_editor_view text 'Hosts'
assert_editor_draft '192.0.2.53' absent
tap_editor_view content-desc 'Close editor'
open_overflow
tap_editor_view text 'DoH and hosts'
tap_editor_view text 'Hosts'
assert_editor_draft '192.0.2.53' present

tap_editor_view content-desc 'Subscription Config File'
tap_editor_view resource-id "$pkg:id/btn_extract_dns"
wait_for_view text 'DoH and Hosts Manager' >/dev/null
ui_dump | python3 -c '
import sys, xml.etree.ElementTree as ET
nodes = list(ET.parse(sys.stdin).iter("node"))
assert any(n.get("content-desc") == "Detect" for n in nodes), "Manager Detect missing"
assert not any(n.get("content-desc") == "Subscription Config File" for n in nodes), "Config links back to its own editor"
'
tap_editor_view content-desc 'Close editor'
"${adb_cmd[@]}" shell input keyevent 4
# Returning from Subscription Config reveals the original Hosts editor.
wait_for_view content-desc 'Subscription Config File' >/dev/null
assert_editor_draft '192.0.2.53' present
tap_editor_view content-desc 'Close editor'
wait_for_view text "$marker" >/dev/null

tap_editor_view content-desc 'Navigation menu'
tap_editor_view text 'Built-in templates'
wait_for_view text 'Built-in Templates' >/dev/null
tap_editor_view content-desc 'Navigation menu'
wait_for_view text 'Smart routing' >/dev/null
"${adb_cmd[@]}" shell input keyevent 4
tap_editor_view text 'Conversion Script'
wait_for_view content-desc 'Reset to defaults' >/dev/null
tap_editor_view content-desc 'Clear draft'
tap_editor_view resource-id "$pkg:id/large_editor_input"
"${adb_cmd[@]}" shell input text 'TemplateSmokeFixture'
wait_for_view text 'TemplateSmokeFixture' >/dev/null
tap_editor_view content-desc 'Save'
wait_for_view text 'Built-in Templates' >/dev/null

tap_editor_view text 'Conversion Script'
wait_for_view text 'TemplateSmokeFixture' >/dev/null
tap_editor_view content-desc 'Reset to defaults'
wait_for_view content-desc 'Upload file' >/dev/null
wait_for_editor_default
tap_editor_view content-desc 'Close editor'
tap_editor_view text 'Conversion Script'
wait_for_view text 'TemplateSmokeFixture' >/dev/null
tap_editor_view content-desc 'Reset to defaults'
wait_for_editor_default
tap_editor_view content-desc 'Save'
wait_for_view text 'Built-in Templates' >/dev/null
tap_editor_view text 'Conversion Script'
wait_for_editor_default
tap_editor_view content-desc 'Close editor'
tap_editor_view content-desc 'Navigation menu'
tap_editor_view text 'Configuration'
wait_for_view text "$marker" >/dev/null
open_overflow
tap_editor_view text 'DoH and hosts'
wait_for_view text 'DoH and Hosts Manager' >/dev/null
printf 'DoH/Hosts drafts survive tab changes and discard on close. Template reset persists only on Save.\n'
