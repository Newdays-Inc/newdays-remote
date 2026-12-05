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

def disc(x, y, s):
    r = s * 0.28
    return (x - s / 2) ** 2 + (y - s / 2) ** 2 <= r * r

png("newdays/assets/icon.png", 1024, lambda x, y, s: (255, 255, 255, 255) if disc(x, y, s) else (43, 108, 176, 255))
png("newdays/assets/icon-foreground.png", 1024, lambda x, y, s: (255, 255, 255, 255) if disc(x, y, s) else (0, 0, 0, 0))
