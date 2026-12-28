#!/usr/bin/env python3
# SPDX-License-Identifier: GPL-3.0-or-later
# Copyright the Replayer authors
"""Puts the licence lines at the top of each source file that has none (LicenceLinesTest says which those are): `tools/spdx.py`."""
import os
import re
import subprocess

LINES = ['SPDX-License-Identifier: GPL-3.0-or-later', 'Copyright the Replayer authors']
HASH = {'.sh', '.py', '.mk', '.pro', 'Dockerfile'}
SLASHES = {'.kt', '.kts', '.rs', '.c', '.h'}
# Compiled into libnfs.so and libsmb2.so, so also under their own licence. The wrappers only link to them.
INSIDE = {'native/nfs/config.h', 'native/smb/config.h'}

os.chdir(os.path.dirname(os.path.dirname(os.path.abspath(__file__))))
for name in subprocess.run(['git', 'ls-files', '-co', '--exclude-standard'], check=True, capture_output=True, text=True).stdout.splitlines():
    kind = os.path.splitext(name)[1] or os.path.basename(name)
    if kind not in HASH | SLASHES or not os.path.isfile(name):
        continue
    mark = '# ' if kind in HASH else '// '
    head = [LINES[0] + ' OR LGPL-2.1-or-later' * (name in INSIDE), LINES[1]]
    with open(name) as file:
        text = file.read()
    top = text.split('\n')[:4]
    first = re.match(r'#!.*\n', text)
    if all(mark + line in top for line in head):
        continue
    # One that had only some of them gets them all, once.
    text = text[first.end() if first else 0:]
    while text.startswith(tuple(mark + line for line in LINES)):
        text = text.split('\n', 1)[1]
    with open(name, 'w') as file:
        file.write((first.group() if first else '') + ''.join(mark + line + '\n' for line in head) + text)
    print(name)
