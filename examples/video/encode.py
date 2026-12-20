#!/usr/bin/env python3
"""Turns a video file into rom/video.bin for the player chip. Needs ffmpeg.

usage: encode.py VIDEO [OUTPUT]
"""
import os
import re
import subprocess
import sys

WIDTH, HEIGHT, FPS = 128, 96, 10
LIMIT = 1 << 20  # the player has 20 address bits

source = sys.argv[1]
output = sys.argv[2] if len(sys.argv) > 2 else os.path.join(os.path.dirname(__file__), "rom", "video.bin")
scale = (f"fps={FPS},scale={WIDTH}:{HEIGHT}:force_original_aspect_ratio=decrease,"
         f"pad={WIDTH}:{HEIGHT}:(ow-iw)/2:(oh-ih)/2,format=gray")
ffmpeg = subprocess.Popen(["ffmpeg", "-v", "error", "-i", source, "-vf", scale, "-f", "rawvideo", "-"],
                          stdout=subprocess.PIPE)
threshold = bytes(int(v >= 128) for v in range(256))
runs = re.compile(rb"\x00{1,127}|\x01{1,127}")
rom = bytearray()
frames = 0
while len(frame := ffmpeg.stdout.read(WIDTH * HEIGHT)) == WIDTH * HEIGHT:
    coded = bytes(run[0][0] << 7 | len(run[0]) for run in runs.finditer(frame.translate(threshold)))
    if len(rom) + len(coded) + 1 > LIMIT:
        print(f"cut after {frames / FPS:.0f} s: the ROM is full", file=sys.stderr)
        ffmpeg.kill()
        break
    rom += coded
    frames += 1
ffmpeg.wait()
if not frames:
    sys.exit("no frames; is this a video file?")
rom.append(0)
with open(output, "wb") as out:
    out.write(rom)
print(f"{output}: {frames} frames ({frames / FPS:.0f} s), {len(rom)} bytes")
