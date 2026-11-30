#!/usr/bin/env python3
"""Locate an action in the same RecyclerView card as a stable fixture title."""
import re
import sys
import xml.etree.ElementTree as ET

root = ET.fromstring(sys.stdin.read())
parents = {child: parent for parent in root.iter() for child in parent}
for node in root.iter('node'):
    if node.get('text') != sys.argv[1]:
        continue
    current = node
    while current in parents:
        current = parents[current]
        actions = [n for n in current.iter('node') if n.get('resource-id', '').endswith('/' + sys.argv[2])]
        if actions:
            x1, y1, x2, y2 = map(int, re.findall(r'\d+', actions[0].attrib['bounds']))
            print((x1 + x2) // 2, (y1 + y2) // 2)
            sys.exit(0)
raise SystemExit('Named fixture card/action not visible')
