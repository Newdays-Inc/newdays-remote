#!/usr/bin/env python3
"""Writes the placeholder icons (no dependencies). Run once; outputs are committed."""
import struct, sys, zlib

def png(path, size, pixel):
    raw = bytearray()
    for y in range(size):
        raw.append(0)
        for x in range(size):
            raw += bytes(pixel(x, y, size))
    def chunk(t, d):
        c = struct.pack(">I", len(d)) + t + d
        return c + struct.pack(">I", zlib.crc32(t + d) & 0xFFFFFFFF)
    data = b"\x89PNG\r\n\x1a\n" + chunk(b"IHDR", struct.pack(">IIBBBBB", size, size, 8, 6, 0, 0, 0))
    data += chunk(b"IDAT", zlib.compress(bytes(raw), 9)) + chunk(b"IEND", b"")
    open(path, "wb").write(data)

# Placeholder launcher icon in Newdays colours (spec PHASE5 s14.3) until the owner supplies the final icon
# (open question 1): a sun (#FFC24B) over an ink (#0E2038) horizon, on paper (#FFFBF6). Inside the adaptive-icon
# safe zone (central 66%).
PAPER, SUN, INK, CLEAR = (255, 251, 246, 255), (255, 194, 75, 255), (14, 32, 56, 255), (0, 0, 0, 0)

def mark(x, y, s, bg):
    cx, cy, r = s / 2, s * 0.46, s * 0.16
    if (x - cx) ** 2 + (y - cy) ** 2 <= r * r:
        return SUN
    if s * 0.30 <= x <= s * 0.70 and s * 0.66 <= y <= s * 0.69:
        return INK
    return bg

png("newdays/assets/icon.png", 1024, lambda x, y, s: mark(x, y, s, PAPER))
png("newdays/assets/icon-foreground.png", 1024, lambda x, y, s: mark(x, y, s, CLEAR))
