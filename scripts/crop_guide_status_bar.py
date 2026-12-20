#!/usr/bin/env python3
"""Crop the Android status bar (top 52 px) from 540x1170 guide screenshots.

Leaves the 4 older 540x1145 upstream screenshots untouched. Safe to re-run:
already-cropped images (540x1118) are skipped automatically.
"""
from pathlib import Path
from PIL import Image

GUIDE_DIR = Path(__file__).resolve().parent.parent / "pennywise-web/server/src/main/resources/static/guide"
STATUS_BAR_PX = 52
EXPECTED_UNCROPPED = (540, 1170)


def main() -> None:
    cropped = 0
    skipped = 0
    for p in sorted(GUIDE_DIR.glob("*.webp")):
        im = Image.open(p)
        if im.size != EXPECTED_UNCROPPED:
            skipped += 1
            continue
        out = im.crop((0, STATUS_BAR_PX, im.width, im.height))
        out.save(p, "WEBP", quality=88, method=6)
        cropped += 1
    print(f"Cropped {cropped} screenshot(s) to 540x{1170 - STATUS_BAR_PX}; skipped {skipped}.")


if __name__ == "__main__":
    main()
