"""Decodes the QR codes QrTest wrote (build-test-out/qr) with zxing-cpp; proves Snooplog's encoder scans."""
import glob, os, sys
import zxingcpp
from PIL import Image
d = sys.argv[1] if len(sys.argv) > 1 else os.path.join(os.path.dirname(__file__), '..', 'build-test-out', 'qr')
ok = True
for f in sorted(glob.glob(os.path.join(d, 'qr*.txt'))):
    rows = open(f).read().split('\n'); n = len(rows); s = 8; q = 4
    im = Image.new('L', ((n + 2 * q) * s,) * 2, 255)
    px = im.load()
    for y, r in enumerate(rows):
        for x, c in enumerate(r):
            if c == '#':
                for dy in range(s):
                    for dx in range(s): px[(x + q) * s + dx, (y + q) * s + dy] = 0
    im.save(f[:-4] + '.png')
    res = zxingcpp.read_barcodes(im)
    want = open(f[:-4] + '.expected').read()
    got = res[0].text if res else None
    good = got == want
    ok &= good
    print(('OK  ' if good else 'FAIL'), os.path.basename(f), f'{n}x{n}', (res[0].ec_level if res else ''), (got or '')[:60])
sys.exit(0 if ok else 1)
