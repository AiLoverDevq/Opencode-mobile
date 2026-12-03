#!/usr/bin/env python3
"""Compare untouched original Linux viewport. Dev dependency: Pillow."""
import argparse
import hashlib
import json
from pathlib import Path
from PIL import Image, ImageChops

parser = argparse.ArgumentParser()
parser.add_argument('before', type=Path)
parser.add_argument('after', type=Path)
parser.add_argument('output', type=Path)
args = parser.parse_args()
before, after = (Image.open(p).convert('RGB') for p in [args.before, args.after])
if before.size != (1080, 1920) or before.size != after.size:
    raise SystemExit('Expected same API28 Pixel2 viewport: 1080x1920')
rect = (0, 64, 1080, 1150)
difference = ImageChops.difference(before.crop(rect), after.crop(rect))
pixels = difference.tobytes()
changed = sum(any(pixels[i:i+3]) for i in range(0, len(pixels), 3))
proof = dict(viewport=list(before.size), unchanged_rect=list(rect),
             region='App header + Alpine title/description/card; excludes system clock and inserted console',
             compared_pixels=(rect[2] - rect[0]) * (rect[3] - rect[1]),
             different_pixels=changed, identical=changed == 0,
             before_sha256=hashlib.sha256(args.before.read_bytes()).hexdigest(),
             after_sha256=hashlib.sha256(args.after.read_bytes()).hexdigest())
args.output.parent.mkdir(parents=True, exist_ok=True)
args.output.write_text(json.dumps(proof, indent=2) + '\n')
print(json.dumps(proof, indent=2))
if changed:
    raise SystemExit('Untouched original region changed')
