#!/usr/bin/env python3
"""Seed synthetic cached results only on the disposable CI emulator."""
import os
import pathlib
import sqlite3
import subprocess
import time

adb = ['adb', '-s', os.environ.get('ADB_SERIAL', 'emulator-5554')]
def run(*args, **kwargs):
    return subprocess.run(adb + list(args), check=True, **kwargs)
assert subprocess.check_output(adb + ['shell', 'getprop', 'ro.kernel.qemu']).strip() == b'1'
pkg = 'moe.nb4a.oh5uosnvh.mg'
run('root')
run('wait-for-device')
run('shell', 'am', 'force-stop', pkg)
remote = f'/data/user/0/{pkg}/databases/sager_net.db'
local = pathlib.Path(os.environ['RUNNER_TEMP']) / 'fixture-profile.db'
run('pull', remote, str(local))
with sqlite3.connect(local) as db:
    rows = db.execute('SELECT id, groupId FROM proxy_entities WHERE type = 0').fetchall()
    assert len(rows) == 1, 'Expected exactly one synthetic SOCKS fixture'
    db.execute('''UPDATE proxy_entities SET entryIp=?, entryProvider=?, exitIp=?,
        exitProvider=?, ipInfoUpdatedAt=?, speedTestMode=?,
        speedTestDownloadBitsPerSecond=?, speedTestUploadBitsPerSecond=? WHERE id=?''',
        ('192.0.2.1', 'US AS64500 Fixture Entry', '198.51.100.2',
         'JP AS64501 Fixture Exit', int(time.time()*1000), 'both', 12000000, 4000000, rows[0][0]))
    assert db.execute('PRAGMA integrity_check').fetchone()[0] == 'ok'
run('push', str(local), '/data/local/tmp/fixture-profile.db')
# Overwrite the existing inode to preserve the app UID, permissions and SELinux label.
run('shell', f'cat /data/local/tmp/fixture-profile.db > {remote}')
run('shell', 'rm', '/data/local/tmp/fixture-profile.db')
local.unlink()
print('Seeded a synthetic cached topology and speed result; no network probe performed.')
