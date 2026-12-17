"""Generated fixed-geometry PNGs only. No media or native screenshots."""
from pathlib import Path
import struct
import tempfile
import unittest
import zlib

from native import phone
from title_ink import measure


def image(areas, *, depth=3, width=1320, height=2868):
    def chunk(name, data):
        return struct.pack(">I", len(data)) + name + data + struct.pack(">I", zlib.crc32(name + data))
    data = bytearray((b"\0" + (b"\0"*3 + (b"\xff" if depth==4 else b""))*width)*height)
    stride = width * depth + 1
    for l, t, r, b, color in areas:
        for y in range(t, b):
            start = y*stride + 1 + l*depth
            data[start:start+(r-l)*depth] = bytes(color)*(r-l)
    header = struct.pack(">IIBBBBB", width, height, 8, 2 if depth==3 else 6, 0, 0, 0)
    return b"\x89PNG\r\n\x1a\n" + chunk(b"IHDR", header) + chunk(b"IDAT", zlib.compress(data)) + chunk(b"IEND", b"")


class InkTest(unittest.TestCase):
    def test_original_ink_vs_dark_crop(self):
        crop = (250, 300, 380, 240)
        rows = [(257, y, 540, y+14, (225,)*3) for y in (310,350,390,430,470)]
        fixtures = [
            (rows, {"status":"measured","crop_rim_ink":[],"outside_title_ink":[],"nonblack_bands":5,"core_bands":5}),
            (rows+[(244,310,245,311,(1,)*3), (619,539,622,540,(1,)*3)],
             {"status":"measured","crop_rim_ink":["bottom","left"],"outside_title_ink":["left"],"nonblack_bands":6,"core_bands":5}),
            (rows+[(247,310,248,311,(1,)*3)], 
             {"status":"measured","crop_rim_ink":[],"outside_title_ink":["left"],"nonblack_bands":5,"core_bands":5}),
            (rows+[(258,300,259,301,(1,)*3), (634,310,635,311,(1,)*3)],
             {"status":"measured","crop_rim_ink":["right","top"],"outside_title_ink":["right"],"nonblack_bands":6,"core_bands":5}),
            ([(260,301,540,302,(220,)*3)], 
             {"status":"measured","crop_rim_ink":["top"],"outside_title_ink":[],"nonblack_bands":1,"core_bands":0}),
            ([(244,301,245,302,(250,0,0))], {"status":"nonneutral"}),
            ([], {"status":"blank","crop_rim_ink":[],"outside_title_ink":[],"nonblack_bands":0,"core_bands":0}),
            ([(200,250,240,270,(250,0,0))], {"status":"blank","crop_rim_ink":[],"outside_title_ink":[],"nonblack_bands":0,"core_bands":0}),
        ]
        with tempfile.TemporaryDirectory() as work:
            path=Path(work)/"native.png"
            for areas, expected in fixtures:
                path.write_bytes(image(areas))
                self.assertEqual(measure(path,crop,phone.thumbnail), expected)
            path.write_bytes(image([(250,310,251,311,(50,50,50,254))],depth=4))
            self.assertEqual(measure(path,crop,phone.thumbnail), {"status":"nonopaque"})
            path.write_bytes(image(rows,width=1319))
            self.assertEqual(measure(path,crop,phone.thumbnail), {"status":"unreadable"})
            self.assertEqual(measure(path,(0,0,1,1),phone.thumbnail), {"status":"bad-window"})
            path.write_bytes(b"wrong")
            self.assertEqual(measure(path,crop,phone.thumbnail), {"status":"unreadable"})
