"""Gate the actual tagged libcore dependency graph, not the contents of a source directory.
SSR transport primitives used by the pinned upstream are not a second routing engine.
"""
import os
import subprocess
from pathlib import Path

root = Path(__file__).resolve().parents[1]
go = os.environ.get('GO', 'go')
cwd = root / 'NekoBox/libcore'
tags = 'with_conntrack,with_gvisor,with_quic,with_wireguard,with_utls,with_clash_api,no_tailscale'

def output(args):
    return subprocess.check_output([go, *args], cwd=cwd, text=True,
                                   env={**os.environ, 'GOOS': 'android', 'GOARCH': 'arm64', 'CGO_ENABLED': '1'}).strip()

packages = set(output(['list', '-mod=readonly', '-tags='+tags, '-deps', '.']).splitlines())
for name in sorted(packages):
    for prefix in ('github.com/sagernet/sing-box/protocol/mihomo_adapter',
                   'github.com/metacubex/mihomo/adapter', 'github.com/metacubex/mihomo/tunnel',
                   'github.com/metacubex/mihomo/hub'):
        if name == prefix or name.startswith(prefix+'/'):
            raise SystemExit('Unexpected legacy runtime dependency: '+name)
if 'github.com/sagernet/sing-box' not in packages:
    raise SystemExit('Expected native sing-box to be linked')
fmt = '{{if .Replace}}{{.Replace.Path}}@{{.Replace.Version}}{{else}}{{.Path}}@{{.Version}}{{end}}'
for mod, want in {'github.com/sagernet/sing-vmess':'github.com/starifly/sing-vmess@v0.2.8-mod.1',
                  'github.com/sagernet/sing-tun':'github.com/sagernet/sing-tun@v0.7.10'}.items():
    actual = output(['list','-mod=readonly','-m','-f',fmt,mod])
    if actual != want:
        raise SystemExit(f'{mod}: expected {want}, resolved {actual}')
print('PASS: tagged Android core uses the rev24 TUN and VMess pins; no Mihomo outbound adapter, hub or tunnel')
