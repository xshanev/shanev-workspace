#!/usr/bin/env python3
"""Create an entry-level delta patch between two Shanev Space APKs.

The patch lets the app reconstruct the *byte-identical* new APK from
the installed old APK plus only the changed zip entries. Because the
result is byte-identical, the APK v2 signature stays valid without
the signing key ever leaving CI.

Format: magic b"SHNVDLT1", 4-byte big-endian header length, JSON
header, then concatenated patch payload segments. The header lists
segments covering the new APK in order: {"src":"old","off":N,"len":N}
copied from the installed APK, or {"src":"patch","off":N,"len":N}
copied from the payload after the header. fromSha256/toSha256 pin
both ends; the app verifies before installing and falls back to the
full APK on any mismatch.

Usage: make-delta.py OLD.apk NEW.apk OUT.delta
"""

import hashlib
import json
import struct
import sys

MAGIC = b"SHNVDLT1"


def parse_entries(data: bytes):
    """Yield (name, start, end) for each local zip entry in order.

    Stops at the first non-local-header signature (APK signing block
    / central directory); the caller treats the rest as one segment.
    """
    entries = []
    pos = 0
    while data[pos:pos + 4] == b"PK\x03\x04":
        if pos + 30 > len(data):
            break
        (sig, _ver, flags, _method, _time, _date, _crc,
         comp_size, _raw_size, name_len, extra_len) = struct.unpack_from(
            "<IHHHHHIIIHH", data, pos)
        name_start = pos + 30
        name = data[name_start:name_start + name_len].decode(
            "utf-8", "replace")
        data_start = name_start + name_len + extra_len
        # Bit 3 (data descriptor) would make comp_size unreliable;
        # APK entries produced by AGP do not use it.
        if flags & 0x08:
            raise ValueError(f"data descriptor entry unsupported: {name}")
        end = data_start + comp_size
        entries.append((name, pos, end))
        pos = end
    return entries, pos


def sha256(data: bytes) -> str:
    return hashlib.sha256(data).hexdigest()


def make_patch(old: bytes, new: bytes) -> bytes:
    old_entries, _ = parse_entries(old)
    old_by_name = {}
    for name, start, end in old_entries:
        old_by_name.setdefault(name, []).append((start, end))

    new_entries, tail_start = parse_entries(new)
    segments = []
    payload = bytearray()

    def add_patch(chunk: bytes):
        if not chunk:
            return
        segments.append({
            "src": "patch", "off": len(payload), "len": len(chunk)})
        payload.extend(chunk)

    for name, start, end in new_entries:
        chunk = new[start:end]
        reused = None
        for old_start, old_end in old_by_name.get(name, []):
            if old[old_start:old_end] == chunk:
                reused = (old_start, old_end)
                break
        if reused:
            segments.append({
                "src": "old", "off": reused[0],
                "len": reused[1] - reused[0]})
        else:
            add_patch(chunk)
    # Signing block + central directory + EOCD: always from patch.
    add_patch(new[tail_start:])

    header = {
        "format": 1,
        "fromSha256": sha256(old),
        "toSha256": sha256(new),
        "toSize": len(new),
        "segments": segments,
    }
    header_bytes = json.dumps(header, separators=(",", ":")).encode()
    return (MAGIC + struct.pack(">I", len(header_bytes))
            + header_bytes + bytes(payload))


def apply_patch(old: bytes, patch: bytes) -> bytes:
    """Reference implementation; the app mirrors this in Kotlin."""
    assert patch[:8] == MAGIC
    header_len = struct.unpack_from(">I", patch, 8)[0]
    header = json.loads(patch[12:12 + header_len])
    payload = patch[12 + header_len:]
    assert sha256(old) == header["fromSha256"], "old APK mismatch"
    out = bytearray()
    for seg in header["segments"]:
        src = old if seg["src"] == "old" else payload
        out.extend(src[seg["off"]:seg["off"] + seg["len"]])
    assert len(out) == header["toSize"]
    assert sha256(bytes(out)) == header["toSha256"], "result mismatch"
    return bytes(out)


def main() -> int:
    if len(sys.argv) != 4:
        print(__doc__)
        return 2
    old = open(sys.argv[1], "rb").read()
    new = open(sys.argv[2], "rb").read()
    patch = make_patch(old, new)
    # Self-verify before writing anything.
    assert apply_patch(old, patch) == new
    with open(sys.argv[3], "wb") as fh:
        fh.write(patch)
    print(f"patch {len(patch)} bytes "
          f"({len(patch) / 1048576:.2f} MB) for new APK "
          f"{len(new) / 1048576:.2f} MB")
    return 0


if __name__ == "__main__":
    raise SystemExit(main())
