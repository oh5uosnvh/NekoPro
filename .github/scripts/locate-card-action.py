#!/usr/bin/env python3
"""Locate an action in the same RecyclerView card as a stable fixture title."""
import re
import sys
import xml.etree.ElementTree as ET

root = ET.fromstring(sys.stdin.read())
parents = {child: parent for parent in root.iter() for child in parent}


def normalized_text(value):
    return ''.join(ch for ch in value if ch not in '\u200b\u200c\u200d\ufeff')


def view_id(node):
    return node.get('resource-id', '').rsplit('/', 1)[-1]


def bounds(node):
    return tuple(map(int, re.findall(r'\d+', node.attrib['bounds'])))


def verify_layout(card, mode):
    views = {view_id(node): node for node in card.iter('node')}
    probe, protocol, status = (views[id_] for id_ in ('profile_ip_probe', 'profile_type', 'profile_status'))
    assert parents[probe] is parents[protocol] is parents[status], 'Expected a shared status row'
    assert bounds(probe)[2] <= bounds(protocol)[0], 'Topology should be left of protocol'
    assert bounds(protocol)[2] <= bounds(status)[0], 'Latency should be right of protocol'
    assert status.get('text') == '42ms', 'Expected the cached latency fixture'
    assert not views.keys() & {'profile_speed_test', 'profile_speed_result', 'profile_action_row'}
    if mode == 'single':
        assert {'profile_ip_info', 'traffic_text', 'edit', 'share', 'remove'} <= views.keys()
        assert 'double_column_menu' not in views
        assert parents[views['traffic_text']] is parents[views['title_text_container']], 'Traffic should occupy the title row'
    else:
        assert mode == 'dual'
        assert 'double_column_menu' in views
        assert not views.keys() & {'profile_ip_info', 'traffic_text', 'edit', 'share', 'remove'}

for node in root.iter('node'):
    if normalized_text(node.get('text', '')) != normalized_text(sys.argv[1]):
        continue
    current = node
    while current in parents:
        current = parents[current]
        if view_id(current) != 'content':
            continue
        actions = [n for n in current.iter('node') if view_id(n) == sys.argv[2]]
        if actions:
            if len(sys.argv) > 3:
                verify_layout(current, sys.argv[3])
            x1, y1, x2, y2 = bounds(actions[0])
            print((x1 + x2) // 2, (y1 + y2) // 2)
            sys.exit(0)
raise SystemExit('Named fixture card/action not visible')
