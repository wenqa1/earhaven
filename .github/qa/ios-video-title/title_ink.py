"""Independent original PNG perimeter diagnostic; never a visual pass oracle."""
from itertools import groupby


def measure(path, crop, decode):
    x, y, w, h = crop
    if not (210 <= x and x+w <= 1110 and 192 <= y and y+h <= 2760 and w >= 360 and h >= 72):
        return {"status": "bad-window"}
    left, right, bottom = x-6, x+w+6, y+h
    bands, sides, title_spill = [], set(), set()
    nonneutral = nonopaque = False

    def observe(width, height, scan, pixels, depth):
        nonlocal nonneutral, nonopaque
        if (width, height) != (1320, 2868) or depth not in (3, 4):
            raise RuntimeError("wrong title raster geometry")
        if not y <= scan < bottom:
            return
        ink, core = 0, 0
        for col in range(left, right):
            k = col * depth
            r, g, b = pixels[k:k+3]
            if depth == 4 and pixels[k+3] != 255:
                nonopaque = True
            if r != g or g != b:
                nonneutral = True
            if r or g or b:
                ink += 1
                if col < left+2:
                    sides.add("left")
                if col >= right-2:
                    sides.add("right")
                if scan < y+2:
                    sides.add("top")
                if scan >= bottom-2:
                    sides.add("bottom")
                if col < x:
                    title_spill.add("left")
                if col >= x+w:
                    title_spill.add("right")
                if min(r, g, b) >= 160 and x <= col < x+w:
                    core += 1
        bands.append((ink > 0, core >= 8))

    try:
        decode(path, observe)
    except (OSError, ValueError, RuntimeError):
        return {"status": "unreadable"}
    if len(bands) != h:
        return {"status": "unreadable"}
    if nonopaque:
        return {"status": "nonopaque"}
    if nonneutral:
        return {"status": "nonneutral"}

    groups = [list(rows) for has_ink, rows in groupby(bands, key=lambda row: row[0]) if has_ink]
    # These are geometric bands, not confirmed lines/letters. Even an
    # icon, border or underline can create bands. No verdict or locations.
    return {
        "status": "measured" if groups else "blank",
        "crop_rim_ink": sorted(sides),
        "outside_title_ink": sorted(title_spill),
        "nonblack_bands": min(len(groups), 25),
        "core_bands": min(sum(sum(core for _, core in rows) >= 6 for rows in groups), 25),
    }

