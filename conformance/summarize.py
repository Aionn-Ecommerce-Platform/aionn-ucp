# -*- coding: utf-8 -*-
"""Gom kết quả một lượt chạy conformance: mỗi test FAIL/ERROR kèm dòng lỗi đầu tiên và request cuối."""
import re
import sys
from collections import Counter

sys.stdout.reconfigure(encoding='utf-8')
path = sys.argv[1]
# NOSONAR: a local developer helper; the path is the run log the developer names on their own machine.
lines = open(path, encoding='utf-8', errors='replace').read().splitlines()  # NOSONAR
items = []
i = 0
while i < len(lines):
    m = re.match(r'^(FAIL|ERROR): (\S+) \((\S+)\)', lines[i])
    if m:
        name = m.group(3)
        msg, req = '', ''
        j = i + 1
        while j < len(lines) and not re.match(r'^(FAIL|ERROR): ', lines[j]) and not lines[j].startswith('=' * 20):
            s = lines[j].strip()
            if not msg and ('Error' in s or 'assert' in s.lower()) and not s.startswith('File '):
                msg = s
            if not req and s.startswith('> ') and ('POST' in s or 'GET' in s or 'PUT' in s or 'DELETE' in s or 'PATCH' in s):
                req = s
            if msg and s.startswith('< ') and req and 'for' in s:
                req = req + ' => ' + s
                break
            j += 1
        items.append((name, msg, req))
        i = j
        continue
    i += 1

key = Counter()
for name, msg, req in items:
    k = re.sub(r'[0-9A-Z]{20,}', '<id>', msg)[:110]
    key[k] += 1
print('TOTAL failing:', len(items))
for k, n in key.most_common(40):
    print(f'{n:4d}  {k}')
if '-v' in sys.argv:
    for name, msg, req in items:
        print('-', name, '|', msg[:140], '|', req[:160])
