#!/usr/bin/env python3
"""Redacts secrets in a Playwright trace zip, in place: JWTs, merchant API keys and webhook signing secrets.

Text entries are rewritten; images (screencast frames) cannot be, so credentials created by a test are revoked by
that test. Usage: redact-trace.py <trace.zip>...
"""
import re, sys, zipfile, os, tempfile

PATTERNS = [
    (re.compile(rb'eyJ[A-Za-z0-9_-]{5,}\.[A-Za-z0-9_-]+\.[A-Za-z0-9_-]+'), lambda m: m.group(0)[:10] + '…'.encode()),
    (re.compile(rb'sk_(?:live|test)_[A-Za-z0-9_-]{9,}'), lambda m: m.group(0)[:16] + '…[redacted]'.encode()),
    (re.compile(rb'whsec_[A-Za-z0-9_-]{4,}'), lambda m: 'whsec_…[redacted]'.encode()),
]
TEXT = (b'{', b'[', b'<', b'"')

def redact(path):
    hits = 0
    fd, tmp = tempfile.mkstemp(dir=os.path.dirname(path) or '.', suffix='.zip')
    os.close(fd)
    with zipfile.ZipFile(path) as src, zipfile.ZipFile(tmp, 'w', zipfile.ZIP_DEFLATED) as dst:
        for info in src.infolist():
            data = src.read(info)
            if not info.filename.endswith(('.jpeg', '.jpg', '.png', '.webp', '.woff', '.woff2')):
                for rx, fn in PATTERNS:
                    data, n = rx.subn(fn, data)
                    hits += n
            dst.writestr(info, data)
    os.replace(tmp, path)
    return hits

if __name__ == '__main__':
    for p in sys.argv[1:]:
        print(f'{os.path.basename(p)}: {redact(p)} redacted')
