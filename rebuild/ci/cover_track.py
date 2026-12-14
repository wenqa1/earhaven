"""Generate artwork tags for the small, disposable M4A used by the iOS simulator."""
from math import exp, hypot, sin
from pathlib import Path
import random
from struct import pack, unpack_from
import sys
import zlib


def cover():
    # Original moonlit valley. Keep the moon inside the portrait center crop.
    side = 960
    rng = random.Random(207)
    rows = bytearray()
    hills = []
    for i in range(side):
        x = i / side
        hills.append([
            .47 + .063 * n - (.28 + .04 * n) * abs(x - .51)
            + sum(.033 * sin((13 * x + 4 * n) * k + k * k) / k for k in (1, 2, 5, 12, 28, 69))
            for n in range(4)
        ])
    for j in range(side):
        y = j / side
        rows.append(0)  # PNG filter: none
        shimmer = rng.random()
        for i, ranges in enumerate(hills):
            x = i / side
            d = hypot(x - .52, y - .285)
            glow = exp(-30 * d * d)
            grain = rng.gauss(0, 1.7)
            if y < .56:
                horizon = (y / .56) ** 1.45
                light = 0
                if d < .072:
                    rgb = (255, 245 - 175 * (y - .21), 198 - 240 * (y - .21))
                else:
                    # Fine bands of warm cloud and pinpricks of starlight.
                    cloud = sin(111 * y + 2 * sin(9 * x)) + .5 * sin(238 * y + 3 * sin(13 * x))
                    light = 8 * cloud * glow + 18 * exp(-36 * abs(d - .072))
                    if y < .32 and rng.random() < .00065:
                        light += rng.uniform(42, 158)
                    rgb = (22 + 183 * horizon + 72 * glow, 29 + 108 * horizon + 42 * glow,
                           78 + 88 * horizon + 22 * glow)
                for n, line in enumerate(ranges):
                    if y > line:
                        rgb = ((108, 94, 157), (70, 75, 134), (40, 54, 105), (22, 37, 77))[n]
                        light = 80 * (y - line) + 26 * glow
            else:
                depth = exp(-10 * (y - .56))
                rgb = (9 + 86 * depth, 17 + 72 * depth, 40 + 112 * depth)
                light = depth * (120 * shimmer * exp(-38 * abs(x - .52)) + 5 * sin(93 * x + j))
            rows.extend(max(0, min(255, round(c + light + grain))) for c in rgb)

    def chunk(name, payload):
        return pack(">I", len(payload)) + name + payload + pack(">I", zlib.crc32(name + payload))

    return (b"\x89PNG\r\n\x1a\n" + chunk(b"IHDR", pack(">IIBBBBB", side, side, 8, 2, 0, 0, 0))
            + chunk(b"IDAT", zlib.compress(rows)) + chunk(b"IEND", b""))


def atom(name, payload):
    return pack(">I4s", len(payload) + 8, name) + payload


def tags(title="窗边细雨", artist="静听音频", album=None, artwork=True):
    # iTunes metadata: type 1 is UTF-8, type 14 is PNG.
    def tag(name, kind, data):
        return atom(name, atom(b"data", pack(">II", kind, 0) + data))

    entries = tag(b"\xa9nam", 1, title.encode("utf-8")) + tag(b"\xa9ART", 1, artist.encode("utf-8"))
    if album:
        entries += tag(b"\xa9alb", 1, album.encode("utf-8"))
    if artwork:
        entries += tag(b"covr", 14, cover())
    handler = atom(b"hdlr", bytes(8) + b"mdirappl" + bytes(9))
    return atom(b"udta", atom(b"meta", bytes(4) + handler + atom(b"ilst", entries)))


def boxes(data):
    # Only the runner's own fixed-length, non-fragmented encoder output.
    offset = 0
    while offset < len(data):
        size, name = unpack_from(">I4s", data, offset)
        header = 8
        if size == 1:
            size, = unpack_from(">Q", data, offset + 8)
            header = 16
        if size == 0:
            size = len(data) - offset
        if size < header or offset + size > len(data):
            raise ValueError("Unexpected box size in generated audio")
        payload = data[offset + header:offset + size]
        # Give a terminal size-zero atom an explicit length before appending.
        full = data[offset:offset + size] if header == 16 else atom(name, payload)
        yield name, full, payload
        offset += size


def embed(data, **metadata):
    top = list(boxes(data))
    if not any(name == b"mdat" for name, _, _ in top):
        raise ValueError("Missing audio data")
    movie, = (payload for name, _, payload in top if name == b"moov")
    tracks = b"".join(box for name, box, _ in boxes(movie) if name != b"udta")
    # Keep all audio offsets intact even when the original moov precedes mdat.
    unchanged = b"".join(atom(b"free", bytes(len(box) - 8)) if name == b"moov" else box
                         for name, box, _ in top)
    return unchanged + atom(b"moov", tracks + tags(**metadata))


if __name__ == "__main__":
    source, target = map(Path, sys.argv[1:])
    if source.stat().st_size > 2_000_000:
        raise SystemExit("Unexpected encoder output size")
    audio = embed(source.read_bytes())
    with target.open("xb") as output:
        output.write(audio)
