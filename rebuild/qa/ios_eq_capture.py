#!/usr/bin/env python3
"""Generate and compare private synthetic near-ear EQ captures; no playback or networking."""
import argparse
from array import array
from dataclasses import dataclass
from functools import lru_cache
import hashlib
import json
import math
from pathlib import Path
import stat
import struct
import sys
import wave


RATES = (44_100, 48_000)
FREQUENCIES = (100, 1000, 2800, 5500)
# Independent checked-in golden transfer for the built-in Near Ear curve,
# rounded to 0.01 dB at coherent frequencies (see the QA instructions).
GOLDEN_DB = {
    44_100: (-13.00, -9.10, -5.58, -5.34),
    48_000: (-13.00, -9.10, -5.57, -5.33),
}
FIXTURE_VERSION = "eh-eq-capture-v1"
SOURCE_TONE = 0.125  # -18.06 dBFS peak.
MARKER_TONE = 0.0625
MARKER_FREQUENCY = 1500
MARKER_TICKS = (25, 470, 870, 1270, 1775)  # 10 ms per tick.
DURATION = 18
MAX_LEAD = 3
MAX_TAIL = 5
MIN_TAIL_TICKS = 10
MAX_BYTES = max(RATES) * 2 * 3 * (DURATION + MAX_LEAD + MAX_TAIL + 1) + 65_620
MIN_TONE = 0.001
MIN_SNR_DB = 40.0
MAX_BASE_LEAK_DB = -55.0
MAX_LEAK_INCREASE_DB = 3.0
MAX_REFERENCE_DRIFT_DB = 0.25
MAX_RESPONSE_ERROR_DB = 0.50
MAX_STEREO_GAIN_DB = 1.0
MAX_MARKER_SPREAD_TICKS = 2
MAX_MARKER_DRIFT_PPM = 1000
CLIP_PEAK = 0.999
ABS_NOISE_FLOOR_DB = -90.0


@dataclass(frozen=True)
class PCM:
    rate: int
    bits: int
    integer: array  # Interleaved signed samples, full-scale normalized only for analysis.
    digest: str

    @property
    def scale(self):
        return 1 << (self.bits - 1)

    @property
    def frames(self):
        return len(self.integer) // 2


class Rejected(ValueError):
    pass


def require(condition, reason):
    if not condition:
        raise Rejected(reason)


def synthetic_frames(rate):
    """Build both-channel transport markers and L-only/R-only periodic tone bursts."""
    require(rate in RATES, "unsupported-source-rate")
    data = array("h", [0]) * (2 * rate * DURATION)
    tick = rate // 100
    # Asymmetric 40ms on, 20ms off, 80ms on allows phase-independent alignment.
    for start in MARKER_TICKS:
        for lo, hi in ((0, 4), (6, 14)):
            for sample in range(lo * tick, hi * tick):
                value = round(32768 * MARKER_TONE * math.sin(math.tau * MARKER_FREQUENCY * sample / rate))
                i = 2 * (start * tick + sample)
                data[i] = data[i+1] = value
    for ch in range(2):
        for slot, hz in enumerate(FREQUENCIES):
            begin = rate * (1 + 2 * (len(FREQUENCIES) * ch + slot))
            cycle = [
                round(32768 * SOURCE_TONE * math.sin(math.tau * hz * n / rate))
                for n in range(rate // math.gcd(rate, hz))
            ]
            # 1.50s of tone, including fixed ≤20ms ramps. The middle 1s is
            # coherent at both rates. Padding gives independent opposite-channel silence.
            for n in range(3 * rate // 2):
                ramp = min(1.0, n / (2 * tick), (3 * rate // 2 - 1 - n) / (2 * tick))
                data[2 * (begin + n) + ch] = round(cycle[n % len(cycle)] * ramp)
    return data


def generate(path, rate):
    samples = synthetic_frames(rate)
    if sys.byteorder != "little":
        samples.byteswap()
    payload = samples.tobytes()
    with path.open("xb") as raw:
        with wave.open(raw, "wb") as wav:
            wav.setparams((2, 2, rate, 0, "NONE", "not compressed"))
            wav.writeframes(payload)
    return hashlib.sha256(path.read_bytes()).hexdigest()


def parse_wav(path):
    """Strict, bounded little-endian PCM parser. Reject ambiguous or lossy input."""
    require(not path.is_symlink() and stat.S_ISREG(path.stat().st_mode), "not-a-regular-file")
    with path.open("rb") as f:
        raw = f.read(MAX_BYTES + 1)
    require(44 <= len(raw) <= MAX_BYTES, "wrong-size-or-truncated")
    require(raw[:4] == b"RIFF" and raw[8:12] == b"WAVE", "not-riff-wave")
    require(struct.unpack_from("<I", raw, 4)[0] + 8 == len(raw), "riff-size-mismatch")
    cursor, fmt, data = 12, None, None
    count, metadata = 0, 0
    while cursor < len(raw):
        count += 1
        require(count <= 32 and cursor + 8 <= len(raw), "chunk-header-or-count")
        name, size = struct.unpack_from("<4sI", raw, cursor)
        begin, end = cursor + 8, cursor + 8 + size
        refresh = end + (size & 1)
        require(refresh <= len(raw), "truncated-chunk")
        if name == b"fmt ":
            require(fmt is None and data is None and size in (16, 18), "duplicate-order-or-format")
            require(size == 16 or raw[begin+16:end] == b"\0\0", "unsupported-pcm-extension")
            fmt = struct.unpack_from("<HHIIHH", raw, begin)
        elif name == b"data":
            require(data is None and fmt is not None, "duplicate-or-missing-format")
            data = memoryview(raw)[begin:end]
        else:
            metadata += size
            require(name in (b"JUNK", b"LIST", b"bext", b"iXML", b"fact") and metadata <= 65_536,
                    "unsupported-wav-chunk-or-metadata")
        cursor = refresh
    require(fmt is not None and data is not None, "missing-format-or-data")
    kind, channels, rate, byte_rate, block, bits = fmt
    require(kind == 1 and channels == 2 and rate in RATES and bits in (16, 24),
            "unsupported-format-expected-stereo-16-or-24-bit-integer-pcm")
    require(block == 2 * (bits // 8) and byte_rate == rate * block and len(data) % block == 0,
            "invalid-frame-layout")
    frames = len(data) // block
    require(DURATION * rate <= frames <= (DURATION + MAX_LEAD + MAX_TAIL) * rate, "capture-duration")
    if bits == 16:
        pcm = array("h")
        pcm.frombytes(data)
        if sys.byteorder != "little":
            pcm.byteswap()
    else:
        def unsigned():
            for i in range(0, len(data), 3):
                v = data[i] | (data[i+1] << 8) | (data[i+2] << 16)
                yield v - (1 << 24) if v & 0x800000 else v
        pcm = array("i", unsigned())
    clip = CLIP_PEAK * (1 << (bits-1))
    require(max(pcm) < clip and min(pcm) > -clip, "clipped-or-nearly-clipped")
    return PCM(rate, bits, pcm, hashlib.sha256(raw).hexdigest())


def coherence(pcm, begin, count, freq, ch):
    """Phase-agnostic single-bin DFT with a DC-aware independent residual."""
    data, scale = pcm.integer, pcm.scale
    step = pcm.rate // math.gcd(pcm.rate, freq)
    sin, cos = oscillators(pcm.rate, freq, step)
    a = b = ss = mean = 0
    for n in range(count):
        v = data[2 * (begin + n) + ch] / scale
        j = n % step
        a += v * sin[j]
        b += v * cos[j]
        mean += v
        ss += v * v
    a, b = 2 * a / count, 2 * b / count
    peak = math.hypot(a, b)
    residual = math.sqrt(max(0.0, ss / count - (mean / count)**2 - peak**2 / 2))
    return peak, residual, abs(mean / count)


@lru_cache(maxsize=18)
def oscillators(rate, freq, step):
    angle = math.tau * freq / rate
    return tuple(math.sin(angle*n) for n in range(step)), tuple(math.cos(angle*n) for n in range(step))


def markers(pcm):
    """Coarse 10ms envelope plus coherent marker check in both recorded channels."""
    tick = pcm.rate // 100
    # Windows of interest: enough for a start delayed by up to 3s and the last
    # check. Integer energy only; do not cancel with an inverted capture channel.
    energy = []
    for pos in range(0, pcm.frames - tick + 1, tick):
        s = sum(abs(v) for v in pcm.integer[2*pos:2*(pos+tick)])
        energy.append(s / (2 * tick * pcm.scale))

    def find(lo, hi, preferred=None):
        best = None
        # Inspect anchored gap and shoulders; a single steady note doesn't fit.
        for i in range(max(lo, 4), min(hi, len(energy)-17)):
            high_cells = energy[i:i+4] + energy[i+6:i+14]
            core_cells = energy[i+1:i+3] + energy[i+7:i+13]
            quiet_cells = energy[i-3:i] + energy[i+4:i+6] + energy[i+14:i+17]
            high = sum(high_cells) / len(high_cells)
            if high < 0.0007 or min(core_cells) < high * 0.60 or max(quiet_cells) >= high * 0.65:
                continue
            score = (1.0 - max(quiet_cells) / high, -abs(i-preferred) if preferred is not None else -i)
            if best is None or score > best[0]:
                best = (score, i)
        require(best is not None, "missing-or-distorted-marker")
        index = best[1]
        for ch in range(2):
            for where in (index+1, index+8):
                amp, off, _ = coherence(pcm, where*tick, tick, MARKER_FREQUENCY, ch)
                require(amp >= MIN_TONE and amp >= 4.0 * off, "wrong-or-mono-marker")
        return index

    first = find(MARKER_TICKS[0]-1, MARKER_TICKS[0]+MAX_LEAD*100+2)
    offset = first - MARKER_TICKS[0]
    require(-1 <= offset <= MAX_LEAD*100+1, "capture-lead")
    found = [first]
    for expected in MARKER_TICKS[1:]:
        centered = offset + expected
        found.append(find(centered-5, centered+6, centered))
    phases = [actual - expected for actual, expected in zip(found, MARKER_TICKS)]
    spread = max(phases) - min(phases)
    drift_ppm = (phases[-1] - phases[0]) * 1_000_000 / (MARKER_TICKS[-1] - MARKER_TICKS[0])
    require(spread <= MAX_MARKER_SPREAD_TICKS and abs(drift_ppm) <= MAX_MARKER_DRIFT_PPM, "capture-clock-or-marker-spread")
    require(pcm.frames >= (found[-1]+14+MIN_TAIL_TICKS)*tick, "missing-tail")
    return max(0, offset)*tick, drift_ppm


def level_db(ratio):
    return 20 * math.log10(max(ratio, 1e-12))


def summary(pcm):
    offset, drift = markers(pcm)
    # 0.50s to 0.95s lies in the fixture's warm-up silence after start marker.
    quiet_at = offset + pcm.rate // 2
    quiet_count = 45 * pcm.rate // 100
    quiet = []
    for ch in range(2):
        power = sum((pcm.integer[2*n+ch]/pcm.scale)**2 for n in range(quiet_at, quiet_at + quiet_count))
        quiet.append(math.sqrt(power/quiet_count))
    response = []
    for ch in range(2):
        row = []
        for slot, hz in enumerate(FREQUENCIES):
            begin = offset + pcm.rate * (1 + 2 * (len(FREQUENCIES) * ch + slot)) + pcm.rate // 4
            require(begin + pcm.rate <= pcm.frames, "tone-window-truncated")
            active, off, dc = coherence(pcm, begin, pcm.rate, hz, ch)
            opposite, little, opposite_dc = coherence(pcm, begin, pcm.rate, hz, 1 - ch)
            require(active >= MIN_TONE, "silent-swapped-or-missing-channel")
            noise_ratio = max(off, quiet[ch], dc) / (active / math.sqrt(2))
            require(level_db(noise_ratio) <= -MIN_SNR_DB, "poor-snr-distortion-or-dc")
            # Quantization/noise hides tiny tones. Compare a detectable floor,
            # not fictitious -240 dB figures from mathematical silence.
            detectable = max(10 ** (ABS_NOISE_FLOOR_DB / 20), little * math.sqrt(2),
                             quiet[1-ch] * math.sqrt(2))
            leak = level_db(max(detectable, opposite) / active)
            detected_leak = level_db(opposite / active) if opposite >= 2 * detectable else None
            require(leak <= MAX_BASE_LEAK_DB, "stereo-leak-or-floor")
            require(level_db(max(little, quiet[1-ch], opposite_dc) / (active / math.sqrt(2))) <= -MIN_SNR_DB,
                    "opposite-channel-noise")
            row.append((active, leak, -level_db(noise_ratio), detected_leak))
        response.append(row)
    for left, right in zip(*response):
        require(abs(level_db(left[0]/right[0])) <= MAX_STEREO_GAIN_DB, "capture-channel-balance")
    return response, offset, drift


def compare(paths, source_rate, mode):
    require(source_rate in RATES and mode in ("near-ear", "bypass"), "unsupported-source-or-mode")
    require(len(paths) == 3 and len({p.resolve() for p in paths}) == 3,
            "requires-three-distinct-original-candidate-original-paths")
    files = [parse_wav(p) for p in paths]
    require(len({(f.rate, f.bits) for f in files}) == 1, "capture-rate-or-bits-mismatch")
    a, b, c = [summary(f) for f in files]
    expected = GOLDEN_DB[source_rate] if mode == "near-ear" else (0.0,) * len(FREQUENCIES)
    rows = {}
    for ch, name in enumerate(("L", "R")):
        rows[name] = []
        for freq, target, off, wet, restored in zip(FREQUENCIES, expected, a[0][ch], b[0][ch], c[0][ch]):
            base_delta = level_db(restored[0]/off[0])
            require(abs(base_delta) <= MAX_REFERENCE_DRIFT_DB, "original-reference-drift")
            delta = level_db(wet[0]/off[0])
            require(abs(delta - target) <= MAX_RESPONSE_ERROR_DB, "candidate-response-mismatch")
            if wet[3] is not None:
                require(wet[3] <= max(off[1], restored[1]) + MAX_LEAK_INCREASE_DB, "introduced-stereo-leak")
            rows[name].append({"frequency_hz": freq, "target_db": target, "candidate_db": round(delta, 3),
                               "restore_db": round(base_delta, 3), "candidate_snr_db": round(wet[2], 2),
                               "candidate_leak_or_floor_db": round(wet[1], 2), "leak_above_floor": wet[3] is not None})
    return {"status": "pass", "scope": "steady-state synthetic stereo capture, not route transition or hardware approval",
            "fixture": FIXTURE_VERSION, "mode": mode, "source_rate_hz": source_rate,
            "capture_rate_hz": files[0].rate, "capture_bits": files[0].bits, "rows": rows,
            "roles": {role: {"marker_lead_frames": item[1], "marker_drift_ppm_approx": round(item[2], 1),
                             "sha256": pcm.digest}
                      for role, item, pcm in zip(("original_before", "candidate", "original_after"), (a,b,c), files)}}


def main():
    parser = argparse.ArgumentParser(description=__doc__)
    sub = parser.add_subparsers(dest="job", required=True)
    create = sub.add_parser("generate")
    create.add_argument("--rate", type=int, choices=RATES, required=True)
    create.add_argument("out", type=Path)
    check = sub.add_parser("compare")
    check.add_argument("--source-rate", type=int, choices=RATES, required=True)
    check.add_argument("--mode", choices=("near-ear", "bypass"), required=True)
    check.add_argument("--original-before", type=Path, required=True)
    check.add_argument("--candidate", type=Path, required=True)
    check.add_argument("--original-after", type=Path, required=True)
    opts = parser.parse_args()
    try:
        if opts.job == "generate":
            outcome = {"status": "created", "fixture": FIXTURE_VERSION,
                       "source_rate_hz": opts.rate, "sha256": generate(opts.out, opts.rate)}
        else:
            outcome = compare((opts.original_before, opts.candidate, opts.original_after), opts.source_rate, opts.mode)
    except (OSError, Rejected) as error:
        # Use bounded failure codes, never reveal local file paths or record samples.
        print(json.dumps({"status": "rejected", "reason": str(error) if isinstance(error, Rejected) else "io"}))
        return 1
    print(json.dumps(outcome, allow_nan=False, sort_keys=True))
    return 0


if __name__ == "__main__":
    raise SystemExit(main())
